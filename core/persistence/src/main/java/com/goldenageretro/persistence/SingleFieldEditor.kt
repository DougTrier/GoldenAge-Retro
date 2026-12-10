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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Whether a single-field editor's shown value is an exact durable read or receipt, waiting, or not saved. */
internal enum class FieldStatus { Kept, Pending, Failed }

/** Why a single-field editor's shown value is not saved. */
internal enum class FieldFailure { Unavailable, Conflict, Busy, Unknown, Closed, Invalid }

/** Which global field a [SingleFieldEditor] edits, and where its retained drafts live. */
internal class FieldSlot(val key: SettingKey, val workspace: UUID, val kind: DraftKind) {
    /** Whether [draft] is one of this field's own retained drafts. */
    fun owns(draft: EditorDraft): Boolean = draft.content.workspaceId == workspace && draft.content.kind == kind &&
        draft.content.fields.size == 1 && draft.content.fields.single().key == key
}

/**
 * The editing protocol for one global setting, on the process-shared store's [EditQueue], [EditPresentation] and
 * [Drafts] (baseline 283; INV-89–96), shared by every editor of a single field ([CoverStyleEditor],
 * [ReelSystemsEditor]) so it is written and fixed once.
 *
 * Opening only reads: the durable value and any unresolved draft, which is shown for inspection and never executed.
 * [edit] is the ordinary edit: shown pending at once, submitted with no Save step, and Kept only on the store's own
 * receipt for that exact operation. An edit made while another is still pending waits on that write's actual revision.
 * A failed or uncertain value stays visible; where it can be retried it is also retained as a draft so it survives
 * process death, and when even that is refused nothing claims it was retained. [retry] resubmits exactly the shown
 * operation (same identity, same expected revision), so it resolves an uncertain outcome through its receipt and can
 * never overwrite a newer revision. [useCurrent] is the explicit disposition that drops the unsaved intent and its
 * draft and shows the current durable value; nothing reverts automatically. [close] detaches only this editor: the
 * shared store, queue and any admitted work carry on.
 *
 * [render] turns the shown state into the editor's public view: the desired and durable values, the status, the
 * failure if any, and the publication sequence.
 */
internal class SingleFieldEditor<V>(
    private val store: DurableStore,
    private val queue: EditQueue,
    snapshot: StoreSnapshot,
    recovered: List<EditorDraft>,
    private val slot: FieldSlot,
    private val render: (desired: FieldValue, durable: FieldValue, FieldStatus, FieldFailure?, sequence: Long) -> V,
) {
    /** The exact operation the shown value stands for, kept so a retry is the same operation. */
    private data class Shown(val operationId: UUID, val value: FieldValue, val expected: RevisionCondition,
        val resolved: Long?)

    private val key = slot.key
    private val lock = Any()
    private val submitting = Mutex()
    private val origin = UUID.randomUUID()
    private val generation = snapshot.generation
    private val epoch = snapshot.epoch
    // Awaits this editor's own admitted tickets; cancelling it would never cancel their store work.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var presentation = EditPresentation.from(snapshot, key)
    private var shown: Shown? = null
    /** This editor's newest admitted field write (an edit or a draft finish) and the newest one that has answered. */
    private var latest: FieldRevisionTicket? = null
    private var settled: FieldRevisionTicket? = null
    /**
     * Advances whenever the shown intent changes owner (a submission, a draft apply or an explicit disposition). A
     * follow-up captured for an older intent never retains or discards drafts once this has moved on.
     */
    private var intent = 0L
    /** The newest unresolved draft for this field known to this editor, inspection only. */
    private var draft: EditorDraft? = recovered.maxByOrNull { it.revision }
    /** Other unresolved drafts for this field found at open, disposed only together with [draft]. */
    private var others: List<EditorDraft> = recovered.filter { it !== draft }
    /** True while the view presents the recovered draft's intent rather than a newer local value. */
    private var draftShown = draft != null
    private var refusal: FieldFailure? = null
    private var closed = false
    private var viewSequence = 0L
    private val view = MutableStateFlow(viewOf())

    /** What to show; observing it is optional and never needed for a value to be written. */
    val state: StateFlow<V> = view.asStateFlow()

    /**
     * Shows the value [next] gives for the shown (desired) value pending, and submits it as an ordinary edit; the
     * store's receipt alone makes it Kept. [next] runs under the editor's lock; null submits nothing.
     */
    suspend fun edit(next: (desired: FieldValue) -> FieldValue?) {
        val caller = coroutineContext
        caller.ensureActive()
        submitting.withLock {
            caller.ensureActive()
            val plan = synchronized(lock) {
                if (closed) return
                val value = next(presentation.desired) ?: return
                // Until this editor has its latest edit's answer, a newer edit waits on that edit's actual revision.
                val predecessor = latest?.takeIf { it !== settled }
                val expected = predecessor?.let { RevisionCondition.After(it) }
                    ?: RevisionCondition.At(presentation.durable.revision)
                EditPlan(generation, epoch, UUID.randomUUID(), origin, key.owner,
                    listOf(PlannedField(key, expected, value)))
            }
            val change = plan.changes.single()
            submit(plan, change.value, (change.expected as? RevisionCondition.At)?.revision)
        }
    }

    /**
     * Resubmits exactly the shown failed operation, or, for an inspected draft with no newer local value, applies the
     * draft's own preview at its own base revision. Either can only conflict with a newer revision, never overwrite it.
     */
    suspend fun retry() {
        val caller = coroutineContext
        caller.ensureActive()
        submitting.withLock {
            caller.ensureActive()
            val (exact, recovered) = synchronized(lock) {
                if (closed || presentation.status is WriteStatus.Pending) return
                val failed = refusal != null || presentation.status is WriteStatus.Failed
                val current = shown?.takeIf { failed }
                current to draft?.takeIf { current == null && (draftShown || failed) }
            }
            when {
                exact != null -> {
                    // An executed command is resent byte for byte, so its receipt answers it. One never executed waits
                    // on its own still-unanswered predecessor, else uses that predecessor's actual revision, else the
                    // last durable one known; it never jumps ahead of this editor's in-flight write.
                    val condition = exact.resolved?.let { RevisionCondition.At(it) }
                        ?: when (val expected = exact.expected) {
                        is RevisionCondition.At -> expected
                        is RevisionCondition.After -> expected.ticket.durableRevision()
                            ?.let { RevisionCondition.At(it) }
                            ?: expected.takeIf { !answered(it.ticket) }
                            ?: RevisionCondition.At(synchronized(lock) { presentation.durable.revision })
                    }
                    submit(EditPlan(generation, epoch, exact.operationId, origin, key.owner,
                        listOf(PlannedField(key, condition, exact.value))), exact.value,
                        (condition as? RevisionCondition.At)?.revision)
                }
                recovered != null -> applyDraft(recovered)
            }
        }
    }

    /**
     * The explicit disposition of an unsaved value: its retained draft is discarded and the current durable value is
     * read and shown as Kept. Refused while a write is pending; a refused discard keeps the draft and says why.
     */
    suspend fun useCurrent() {
        val caller = coroutineContext
        caller.ensureActive()
        submitting.withLock {
            caller.ensureActive()
            val disposing = synchronized(lock) {
                if (closed || presentation.status is WriteStatus.Pending) return
                // The explicit disposition owns the intent from here: an older follow-up can no longer retain it.
                intent++
                listOfNotNull(draft) + others
            }
            withContext(NonCancellable) {
                for (retained in disposing) {
                    val result = drafted(queue.submit(discard(retained), origin))
                    if (result !is DraftResult.Durable) {
                        synchronized(lock) { refusal = editFailure(asEdit(result)); publish() }
                        return@withContext
                    }
                    synchronized(lock) { forget(retained) }
                }
                val current = verifiedSnapshot()
                synchronized(lock) {
                    if (current == null) {
                        refusal = FieldFailure.Unavailable
                    } else {
                        presentation = EditPresentation.from(current, key)
                        shown = null
                        draftShown = false
                        refusal = null
                    }
                    publish()
                }
            }
        }
    }

    /** Refuses new edits from this editor; admitted ones still finish on the store, which stays open. */
    fun close() = synchronized(lock) { closed = true }

    /** Admits [plan] for the shown [value], under [submitting]; admission itself is not cancellable once begun. */
    private suspend fun submit(plan: EditPlan, value: FieldValue, resolved: Long?) {
        val admission = withContext(NonCancellable) { queue.submit(plan) }
        synchronized(lock) {
            intent++
            presentation = presentation.pending(plan.operationId, value)
            shown = Shown(plan.operationId, value, plan.changes.single().expected, resolved)
            draftShown = false
            when (admission) {
                is EditAdmission.Accepted -> {
                    latest = admission.ticket
                    refusal = null
                    scope.launch { finished(admission.ticket) }
                }
                is EditAdmission.Rejected -> {
                    presentation = presentation.rejected(plan.operationId, admission.reason)
                    refusal = null
                }
            }
            publish()
        }
    }

    /**
     * The store's answer to one of this editor's edit tickets. Its draft follow-up runs serialized with [edit],
     * [retry] and [useCurrent], and only while the intent it was captured for still owns the view; it completes before
     * the answer is shown.
     */
    private suspend fun finished(ticket: EditTicket) {
        val outcome = try {
            ticket.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            EditOutcome(EditResult.OutcomeUnknown, null, null)
        }
        val (followUp, token) = synchronized(lock) {
            if (ticket === latest) settled = ticket
            val exact = shown?.takeIf { it.operationId == ticket.operationId }
            val used = outcome.command?.changes?.firstOrNull { it.key == key }?.expectedRevision
            if (exact != null && used != null) shown = exact.copy(resolved = used)
            // Only the shown operation's own answer can acknowledge it; an earlier one only moves the durable base.
            presentation = presentation.completed(ticket.operationId, outcome)
            val status = presentation.status
            val next = when {
                exact == null -> FollowUp.None
                status == WriteStatus.Kept -> FollowUp.Dispose
                status is WriteStatus.Failed && retainable(status.reason) ->
                    FollowUp.Retain(exact.value, used ?: exact.resolved ?: presentation.durable.revision)
                else -> FollowUp.None
            }
            next to intent
        }
        if (followUp != FollowUp.None) submitting.withLock {
            try {
                when (followUp) {
                    FollowUp.Dispose -> disposeSuperseded(ticket.operationId, token)
                    is FollowUp.Retain -> retain(ticket.operationId, token, followUp.value, followUp.base)
                    FollowUp.None -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A draft reply that could not be read is never reported as retained or discarded.
            }
        }
        synchronized(lock) { publish() }
    }

    private sealed interface FollowUp {
        data object None : FollowUp
        data object Dispose : FollowUp
        data class Retain(val value: FieldValue, val base: Long) : FollowUp
    }

    /** Under [lock]: the intent captured as [token] for [operationId] still owns the view, with [status] shown. */
    private fun owns(token: Long, operationId: UUID, status: (WriteStatus) -> Boolean): Boolean =
        intent == token && shown?.operationId == operationId && status(presentation.status)

    /**
     * Retains [value] at [base] as this editor's draft, under [submitting], only while the failed intent captured as
     * [token] for [operationId] still owns the view; true only on the store's own draft receipt.
     */
    private suspend fun retain(operationId: UUID, token: Long, value: FieldValue, base: Long): Boolean {
        val existing = synchronized(lock) {
            if (!owns(token, operationId) { it is WriteStatus.Failed && it.operationId == operationId }) return false
            draft
        }
        val content = DraftContent(slot.workspace, slot.kind, listOf(DraftField(key, base, preview = value)))
        val stored = UUID.randomUUID()
        val command = if (existing == null) StoreDraftCommand(generation, epoch, stored, stored, 0, content)
            else StoreDraftCommand(generation, epoch, stored, existing.id, existing.revision, content, rebase = true)
        val result = drafted(queue.submit(command, origin))
        if (result !is DraftResult.Durable || result.operationId != stored) return false
        // Still under [submitting]: no newer edit or disposition can have taken the intent meanwhile.
        synchronized(lock) { draft = EditorDraft(command.draftId, result.revision, content, emptySet()) }
        return true
    }

    /**
     * After the shown value is Kept, its superseded drafts are discarded at their exact revisions, under [submitting]
     * and only while that Kept intent captured as [token] still owns the view; refusals keep them.
     */
    private suspend fun disposeSuperseded(operationId: UUID, token: Long) {
        val superseded = synchronized(lock) {
            if (!owns(token, operationId) { it == WriteStatus.Kept }) return
            listOfNotNull(draft) + others
        }
        for (retained in superseded) {
            val result = drafted(queue.submit(discard(retained), origin))
            if (result is DraftResult.Durable) synchronized(lock) { forget(retained) }
        }
    }

    /** The command that discards [retained] at its exact revision. */
    private fun discard(retained: EditorDraft) = FinishDraftCommand(generation, epoch, UUID.randomUUID(), retained.id,
        slot.workspace, retained.revision, listOf(key), FinishDraftAction.Discard)

    /** Under [lock]: [retained] is gone from the store, so this editor stops showing or disposing it. */
    private fun forget(retained: EditorDraft) {
        if (draft?.id == retained.id) draft = null
        others = others.filter { it.id != retained.id }
    }

    /**
     * Applies the inspected [recovered] draft's preview through the store's own draft finish, at its base revision,
     * under [submitting]. The finish becomes this editor's latest field write, so a newer [edit] waits on its actual
     * revision instead of conflicting with it; its answer settles only its own still-pending intent.
     */
    private suspend fun applyDraft(recovered: EditorDraft) {
        val preview = recovered.content.fields.single().preview ?: return
        val operationId = UUID.randomUUID()
        val admission = withContext(NonCancellable) {
            queue.submit(FinishDraftCommand(generation, epoch, operationId, recovered.id, slot.workspace,
                recovered.revision, listOf(key), FinishDraftAction.UsePreview), origin)
        }
        synchronized(lock) {
            intent++
            presentation = presentation.pending(operationId, preview)
            shown = null
            draftShown = false
            refusal = null
            when (admission) {
                is CommandAdmission.Accepted -> {
                    latest = admission.ticket
                    scope.launch { draftFinished(admission.ticket, recovered, operationId, preview) }
                }
                is CommandAdmission.Rejected ->
                    presentation = presentation.rejected(operationId, asEdit(admission.reason))
            }
            publish()
        }
    }

    /**
     * The answer to a draft finish. Its receipt may move the durable value forward (never back) whoever owns the view,
     * but only its own still-pending intent is settled: a newer value shown meanwhile is neither acknowledged nor
     * replaced, exactly as [EditPresentation.completed] treats an earlier edit.
     */
    private suspend fun draftFinished(ticket: CommandTicket<FinishDraftCommand, DraftResult>, recovered: EditorDraft,
        operationId: UUID, preview: FieldValue) {
        val outcome = try {
            ticket.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val result = outcome?.result ?: DraftResult.OutcomeUnknown
        synchronized(lock) {
            if (ticket === latest) settled = ticket
            val owned = presentation.status == WriteStatus.Pending(operationId)
            outcome?.snapshot?.let { presentation = presentation.observe(it) }
            if (result is DraftResult.Durable && result.operationId == operationId) {
                // The store deleted the draft with this commit; its receipt is authoritative for exactly this preview.
                if (draft?.id == recovered.id) draft = null
                if (result.revision > presentation.durable.revision) {
                    presentation = presentation.copy(durable = FieldState(preview, result.revision))
                }
                if (owned) {
                    presentation = presentation.copy(desired = presentation.durable.value, status = WriteStatus.Kept)
                }
            } else {
                // Changes nothing unless this finish still owns the view.
                presentation = presentation.rejected(operationId, asEdit(result))
            }
            publish()
        }
    }

    /** Whether [ticket] has answered, successfully or not. */
    private fun answered(ticket: FieldRevisionTicket): Boolean =
        (ticket as? EditTicket)?.outcome != null || (ticket as? CommandTicket<*, *>)?.outcome != null

    /** Under [lock]: shows the current state. */
    private fun publish() {
        check(viewSequence < Long.MAX_VALUE)
        viewSequence++
        view.value = viewOf()
    }

    /** Under [lock] (or at construction): the view of the current presentation, refusal and inspected draft. */
    private fun viewOf(): V {
        val durable = presentation.durable.value
        val inspected = draft?.takeIf { draftShown && refusal == null && presentation.status == WriteStatus.Kept }
        if (inspected != null) {
            val field = inspected.content.fields.single()
            val conflict = key in inspected.conflicts || field.baseRevision != presentation.durable.revision
            return render(field.preview ?: FieldValue.Unset, durable, FieldStatus.Failed,
                if (conflict) FieldFailure.Conflict else FieldFailure.Unknown, viewSequence)
        }
        val status = when {
            refusal != null -> FieldStatus.Failed
            presentation.status == WriteStatus.Kept -> FieldStatus.Kept
            presentation.status is WriteStatus.Pending -> FieldStatus.Pending
            else -> FieldStatus.Failed
        }
        val failure = refusal ?: (presentation.status as? WriteStatus.Failed)?.reason?.let(::editFailure)
        return render(presentation.desired, durable, status, failure, viewSequence)
    }

    /** One exact read of the shared store, or null when it cannot be read. */
    private suspend fun verifiedSnapshot(): StoreSnapshot? = try {
        store.snapshot()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    /** A draft reply in the edit vocabulary, so one failure mapping serves both. */
    private fun asEdit(result: DraftResult): EditResult = when (result) {
        is DraftResult.EditRejected -> result.reason
        is DraftResult.Conflict -> EditResult.Conflict(key, result.actualRevision ?: 0)
        is DraftResult.CurrentChanged -> EditResult.Conflict(result.key, result.actualRevision)
        DraftResult.Invalid -> EditResult.InvalidCommand
        DraftResult.OperationIdReused -> EditResult.OperationIdReused
        DraftResult.WrongGeneration -> EditResult.WrongGeneration
        DraftResult.RecoveryRequired -> EditResult.RecoveryRequired
        DraftResult.OutcomeExpired -> EditResult.OutcomeExpired
        DraftResult.Capacity -> EditResult.RecoveryCapacity
        DraftResult.Busy -> EditResult.Busy
        DraftResult.Closed -> EditResult.Closed
        DraftResult.OutcomeUnknown, is DraftResult.Durable -> EditResult.OutcomeUnknown
    }

    companion object {
        /** [block], with a store that cannot be opened or read given as [unavailable]; cancellation propagates. */
        suspend fun <T> guarded(unavailable: T, block: suspend () -> T): T = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable
        }

        /**
         * The verified durable value of [key] as [decode] gives it, while collected: one removable user_field observer,
         * whose hints only trigger an exact read. Emits null when the store or value is unavailable, and ends when its
         * database closes. No polling and no write.
         */
        fun <T : Any> observing(key: SettingKey, open: () -> DurableStore, decode: (FieldValue) -> T): Flow<T?> = flow {
            val store = open()
            emitAll(store.userFieldHints().map { verified(store, key, decode) })
        }.catch { if (it is CancellationException) throw it; emit(null) }.distinctUntilChanged()

        private suspend fun <T : Any> verified(store: DurableStore, key: SettingKey, decode: (FieldValue) -> T): T? =
            try {
            decode(store.snapshot().fields.getValue(key).value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }

        private suspend fun <C> drafted(admission: CommandAdmission<C, DraftResult>): DraftResult = when (admission) {
            is CommandAdmission.Accepted -> admission.ticket.await().result
            is CommandAdmission.Rejected -> admission.reason
        }

        /** Failures a retained draft can usefully carry; conflicts, invalid and unavailable values are not retried. */
        private fun retainable(reason: EditResult): Boolean = reason == EditResult.OutcomeUnknown ||
            reason == EditResult.Busy || reason == EditResult.OutcomeExpired || reason == EditResult.RecoveryCapacity ||
            reason is EditResult.PredecessorFailed

        private fun editFailure(reason: EditResult): FieldFailure = when (reason) {
            is EditResult.Conflict, is EditResult.PresetChanged -> FieldFailure.Conflict
            EditResult.Busy -> FieldFailure.Busy
            EditResult.Closed -> FieldFailure.Closed
            EditResult.InvalidCommand, EditResult.OperationIdReused, EditResult.AssetUnavailable,
            EditResult.ImportMismatch, is EditResult.Durable -> FieldFailure.Invalid
            EditResult.WrongGeneration, EditResult.RecoveryRequired -> FieldFailure.Unavailable
            EditResult.OutcomeUnknown, EditResult.OutcomeExpired, EditResult.RecoveryCapacity,
            EditResult.UndoUnavailable, is EditResult.PredecessorFailed -> FieldFailure.Unknown
        }
    }
}
