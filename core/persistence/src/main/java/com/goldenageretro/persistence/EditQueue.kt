/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.coroutineContext

internal sealed interface RevisionCondition {
    data class At(val revision: Long) : RevisionCondition
    data class After(val ticket: FieldRevisionTicket) : RevisionCondition
}

internal data class PlannedField(val key: SettingKey, val expected: RevisionCondition, val value: FieldValue,
    val importOperationId: UUID? = null) {
    constructor(key: SettingKey, expected: RevisionCondition, value: Boolean?) : this(key, expected, FieldValue.boolean(value))
}
internal data class EditPlan(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val origin: UUID,
    val owner: String,
    val changes: List<PlannedField>,
    val action: EditAction = EditAction.SetFields,
    val targetOperationId: UUID? = null,
)

internal data class EditOutcome(
    val result: EditResult,
    val command: EditCommand?,
    val snapshot: StoreSnapshot?,
)

internal data class StoreObservation(val snapshot: StoreSnapshot, val refreshFailed: Boolean = false)

internal class EditTicket internal constructor(
    override val queueId: UUID,
    override val operationId: UUID,
    override val origin: UUID,
    override val generation: UUID,
    override val epoch: Long,
    override val fields: Set<SettingKey>,
) : FieldRevisionTicket {
    private val completion = CompletableDeferred<EditOutcome>()
    @Volatile internal var outcome: EditOutcome? = null
        private set
    suspend fun await(): EditOutcome = completion.await()
    override fun durableRevision(): Long? = (outcome?.result as? EditResult.Durable)
        ?.takeIf { it.operationId == operationId }?.revision
    internal fun finish(value: EditOutcome) {
        outcome = value
        completion.complete(value)
    }
}

internal sealed interface EditAdmission {
    data class Accepted(val ticket: EditTicket) : EditAdmission
    data class Rejected(val reason: EditResult) : EditAdmission
}

/** Application-owned FIFO: accepted work is independent of the requesting screen's Job. */
internal class EditQueue(
    initial: StoreSnapshot,
    private val commit: suspend (EditCommand) -> EditResult,
    private val read: suspend () -> StoreSnapshot,
    private val named: suspend (PresetCommand) -> PresetResult,
    private val apply: suspend (ApplyPresetCommand) -> EditResult,
    private val undo: suspend (ScopedUndoCommand) -> EditResult,
    private val storeDraft: suspend (StoreDraftCommand) -> DraftResult,
    private val finishDraft: suspend (FinishDraftCommand) -> DraftResult,
) {
    private class Work<T : Any>(val run: suspend () -> T, val finish: (T) -> Unit,
        val unknown: () -> T) : WriterWork {
        private var result: T? = null
        override suspend fun execute() { result = run() }
        override fun complete() { finish(checkNotNull(result)) }
        override fun failed(error: Exception) { finish(unknown()) }
    }
    private val id = UUID.randomUUID()
    internal val scheduler = WriterScheduler()
    private val snapshots = MutableStateFlow(StoreObservation(initial))
    val current: StateFlow<StoreObservation> = snapshots.asStateFlow()

    suspend fun submit(plan: EditPlan): EditAdmission {
        coroutineContext.ensureActive()
        val frozen = plan.copy(changes = plan.changes.take(65).toList())
        if (!valid(frozen)) return EditAdmission.Rejected(EditResult.InvalidCommand)
        val ticket = EditTicket(id, frozen.operationId, frozen.origin, frozen.generation,
            frozen.epoch, frozen.changes.map { it.key }.toSet())
        val refused = scheduler.submit(Work({
            try {
                execute(frozen)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                EditOutcome(EditResult.OutcomeUnknown, null, null)
            }
        }, ticket::finish, { EditOutcome(EditResult.OutcomeUnknown, null, null) }))
        return when (refused) {
            SchedulerRefusal.Closed -> EditAdmission.Rejected(EditResult.Closed)
            SchedulerRefusal.Busy -> EditAdmission.Rejected(EditResult.Busy)
            null -> EditAdmission.Accepted(ticket)
            else -> error("Unexpected foreground refusal")
        }
    }

    suspend fun submit(command: PresetCommand, origin: UUID): CommandAdmission<PresetCommand, PresetResult> {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        try { frozen.digest() } catch (_: IllegalArgumentException) { return CommandAdmission.Rejected(PresetResult.Invalid) }
        return submitCommand(frozen, origin, frozen.generation, frozen.epoch, frozen.operationId, emptySet(),
            named, PresetResult.OutcomeUnknown, PresetResult.Busy, PresetResult.Closed) { null }
    }

    suspend fun submit(command: ApplyPresetCommand, origin: UUID): CommandAdmission<ApplyPresetCommand, EditResult> {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        try { frozen.digest() } catch (_: IllegalArgumentException) { return CommandAdmission.Rejected(EditResult.InvalidCommand) }
        return submitCommand(frozen, origin, frozen.generation, frozen.epoch, frozen.operationId,
            frozen.fields.map { it.key }.toSet(), apply, EditResult.OutcomeUnknown, EditResult.Busy, EditResult.Closed) {
            (it as? EditResult.Durable)?.takeIf { result -> result.operationId == frozen.operationId }?.revision
        }
    }

    suspend fun submit(command: ScopedUndoCommand, origin: UUID): CommandAdmission<ScopedUndoCommand, EditResult> {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        try { frozen.digest() } catch (_: IllegalArgumentException) { return CommandAdmission.Rejected(EditResult.InvalidCommand) }
        val fields = if (frozen.action == EditAction.Undo) frozen.fields.toSet() else emptySet()
        return submitCommand(frozen, origin, frozen.generation, frozen.epoch, frozen.operationId, fields,
            undo, EditResult.OutcomeUnknown, EditResult.Busy, EditResult.Closed) {
            (it as? EditResult.Durable)?.takeIf { result -> result.operationId == frozen.operationId }?.revision
        }
    }

    private fun <C, R> submitCommand(command: C, origin: UUID, generation: UUID, epoch: Long, operationId: UUID,
        fields: Set<SettingKey>, commit: suspend (C) -> R, unknown: R, busy: R, closed: R,
        revision: (R) -> Long?): CommandAdmission<C, R> {
        val ticket = CommandTicket<C, R>(id, operationId, origin, generation, epoch, fields, revision)
        val refused = scheduler.submit(Work({
            try {
                val result = try {
                    commit(command)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    unknown
                }
                CommandOutcome(result, command, fresh())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                CommandOutcome(unknown, command, null)
            }
        }, ticket::finish, { CommandOutcome(unknown, command, null) }))
        return when (refused) {
            SchedulerRefusal.Busy -> CommandAdmission.Rejected(busy)
            SchedulerRefusal.Closed -> CommandAdmission.Rejected(closed)
            null -> CommandAdmission.Accepted(ticket)
            else -> error("Unexpected foreground refusal")
        }
    }

    suspend fun submit(command: StoreDraftCommand, origin: UUID): CommandAdmission<StoreDraftCommand, DraftResult> {
        coroutineContext.ensureActive()
        val frozen = command.copy(content = command.content.copy(fields = command.content.fields.take(65).toList()),
            imports = command.imports.entries.take(65).associate { it.key to it.value })
        try { frozen.digest() } catch (_: IllegalArgumentException) { return CommandAdmission.Rejected(DraftResult.Invalid) }
        return submitCommand(frozen, origin, frozen.generation, frozen.epoch, frozen.operationId, emptySet(),
            storeDraft, DraftResult.OutcomeUnknown, DraftResult.Busy, DraftResult.Closed) { null }
    }

    suspend fun submit(command: FinishDraftCommand, origin: UUID): CommandAdmission<FinishDraftCommand, DraftResult> {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList(), values = command.values.take(65).toList())
        try { frozen.digest() } catch (_: IllegalArgumentException) { return CommandAdmission.Rejected(DraftResult.Invalid) }
        val fields = if (frozen.action == FinishDraftAction.Discard) emptySet() else frozen.fields.toSet()
        return submitCommand(frozen, origin, frozen.generation, frozen.epoch, frozen.operationId, fields,
            finishDraft, DraftResult.OutcomeUnknown, DraftResult.Busy, DraftResult.Closed) {
            (it as? DraftResult.Durable)?.takeIf { result -> result.operationId == frozen.operationId }?.revision
        }
    }

    suspend fun close() = scheduler.close()

    private fun valid(plan: EditPlan): Boolean =
        plan.epoch > 0 && SettingKey.entries.any { it.owner == plan.owner } &&
            (if (plan.action == EditAction.SetFields) plan.targetOperationId == null && plan.changes.size in 1..64
            else plan.targetOperationId != null && plan.targetOperationId != plan.operationId && plan.changes.isEmpty()) &&
            plan.changes.map { it.key }.distinct().size == plan.changes.size &&
            plan.changes.all { change ->
                change.key.owner == plan.owner && change.key.accepts(change.value) &&
                    (change.importOperationId == null || (change.value is FieldValue.Asset && change.importOperationId != plan.operationId)) && when (val expected = change.expected) {
                    is RevisionCondition.At -> expected.revision >= 0
                    is RevisionCondition.After -> expected.ticket.let {
                        it.queueId == id && it.origin == plan.origin && it.generation == plan.generation &&
                            it.epoch == plan.epoch && change.key in it.fields
                    }
                }
            }

    private suspend fun execute(plan: EditPlan): EditOutcome {
        val fields = mutableListOf<FieldEdit>()
        for (change in plan.changes) {
            val revision = when (val condition = change.expected) {
                is RevisionCondition.At -> condition.revision
                is RevisionCondition.After -> {
                    val revision = condition.ticket.durableRevision()
                    if (revision == null) {
                        return EditOutcome(EditResult.PredecessorFailed(condition.ticket.operationId), null, fresh())
                    }
                    revision
                }
            }
            fields += FieldEdit(change.key, revision, change.value, change.importOperationId)
        }
        val command = EditCommand(plan.generation, plan.epoch, plan.operationId, plan.owner, fields, plan.action, plan.targetOperationId)
        val result = try {
            commit(command)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            EditResult.OutcomeUnknown
        }
        return EditOutcome(result, command, fresh())
    }

    private suspend fun fresh(): StoreSnapshot? {
        val value = try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snapshots.value = snapshots.value.copy(refreshFailed = true)
            return null
        }
        val previous = snapshots.value.snapshot
        if (value.generation != previous.generation || value.revision >= previous.revision) {
            snapshots.value = StoreObservation(value)
        }
        return value
    }
}
