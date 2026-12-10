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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.coroutineContext

/**
 * Store-owned automatic collection metadata editor (baseline 287, C1/C2; INV-08/89–96/332).
 *
 * Manages the independent lifecycle, desired state, and acknowledged persistence for [CollectionAction.NAME],
 * [CollectionAction.ORDER], and [CollectionAction.ACTIVE] fields of a collection. Each field operates an independent
 * dependency chain; an edit to one field never blocks, cancels, or alters the desired or durable state of another.
 *
 * Edits are admitted directly to the store-owned queue without requiring a manual Save or Apply step. Pre-admission
 * cancellation leaves all editor fields untouched. Acknowledged persistence requires exact command digest and
 * matching Durable receipts. Unfinished or invalid bounded name drafts are kept as raw durable drafts without renaming
 * the collection's durable title, while unbounded drafts are refused without retention.
 */
public class LibraryCollectionEditor internal constructor(
    private val queue: CollectionEditQueue,
    initial: LibraryCollectionView,
    editorId: UUID = UUID.randomUUID(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    public val identity: CollectionEditorIdentity = CollectionEditorIdentity(
        initial.stamp.generation,
        initial.stamp.epoch,
        initial.collectionId,
        editorId
    )

    private var closed = false
    private var publication = 1L
    private var outstandingCallbacks = 0L

    // NAME field state
    private var nameDesired: String = initial.draftName
    private var nameDurableDraft: String = initial.draftName
    private var nameDurableName: String = initial.name
    private var nameDraftRevision: Long = initial.draftRevision
    private var nameRevision: Long = initial.nameRevision
    private var nameCurrentCommand: CollectionCommand? = null
    private var nameLatestTicket: CollectionEditTicket? = null
    private var nameWaitingOnTicket: CollectionEditTicket? = null
    private var nameSettledTicket: CollectionEditTicket? = null
    private var nameRefusal: CollectionEditorFailure? = null

    // ORDER (position) field state
    private var orderDesired: Long = initial.position
    private var durablePosition: Long = initial.position
    private var orderRevision: Long = initial.orderRevision
    private var orderCurrentCommand: CollectionCommand? = null
    private var orderLatestTicket: CollectionEditTicket? = null
    private var orderWaitingOnTicket: CollectionEditTicket? = null
    private var orderSettledTicket: CollectionEditTicket? = null
    private var orderRefusal: CollectionEditorFailure? = null

    // ACTIVE field state
    private var activeDesired: Boolean = initial.active
    private var durableActive: Boolean = initial.active
    private var activeRevision: Long = initial.activeRevision
    private var activeCurrentCommand: CollectionCommand? = null
    private var activeLatestTicket: CollectionEditTicket? = null
    private var activeWaitingOnTicket: CollectionEditTicket? = null
    private var activeSettledTicket: CollectionEditTicket? = null
    private var activeRefusal: CollectionEditorFailure? = null

    private val viewFlow = MutableStateFlow(
        CollectionEditorView(
            identity = identity,
            name = CollectionNameView(
                desired = initial.draftName,
                durableDraft = initial.draftName,
                durableName = initial.name,
                draftRevision = initial.draftRevision,
                nameRevision = initial.nameRevision,
                status = CollectionEditorStatus.KEPT,
                failure = null
            ),
            position = CollectionPositionView(
                desired = initial.position,
                durable = initial.position,
                revision = initial.orderRevision,
                status = CollectionEditorStatus.KEPT,
                failure = null
            ),
            active = CollectionActiveView(
                desired = initial.active,
                durable = initial.active,
                revision = initial.activeRevision,
                status = CollectionEditorStatus.KEPT,
                failure = null
            ),
            publication = 1L
        )
    )

    public val state: StateFlow<CollectionEditorView> = viewFlow.asStateFlow()

    private fun hasHeadroomForAdmission(): Boolean {
        val needed = outstandingCallbacks + 2L
        return Long.MAX_VALUE - publication >= needed
    }

    private fun hasHeadroomForSingleEmission(): Boolean {
        val needed = outstandingCallbacks + 1L
        return Long.MAX_VALUE - publication >= needed
    }

    /** Submits a new desired collection name draft; bounded raw text is preserved even when invalid as a title. */
    suspend fun rename(text: String): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (!LibraryCollectionCommands.boundedRaw(text)) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
            }
            if (!hasHeadroomForAdmission()) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            }
            val predecessor = nameLatestTicket?.takeIf { it !== nameSettledTicket }
            val expectedRevision = if (predecessor != null) 0L else nameDraftRevision
            val command = CollectionCommand(
                generation = identity.generation,
                epoch = identity.epoch,
                operationId = UUID.randomUUID(),
                collectionId = identity.collectionId,
                action = CollectionAction.NAME,
                expectedRevision = expectedRevision,
                committedAtMillis = now(),
                name = text
            )
            val expected = if (predecessor != null) {
                CollectionRevisionCondition.After(predecessor)
            } else {
                CollectionRevisionCondition.At(expectedRevision)
            }
            val plan = CollectionEditPlan(command, identity.editorId, expected)
            val admission = queue.enqueue(plan, ::onTicketFinished, caller)
            when (admission) {
                is CollectionQueueAdmission.Accepted -> {
                    outstandingCallbacks++
                    nameDesired = text
                    nameCurrentCommand = command
                    nameLatestTicket = admission.ticket
                    nameWaitingOnTicket = predecessor
                    nameRefusal = null
                    publish()
                    CollectionEditorEdit.Accepted
                }
                is CollectionQueueAdmission.Rejected -> {
                    val failure = mapQueueRefusal(admission.reason)
                    nameDesired = text
                    nameCurrentCommand = if (predecessor != null) null else command
                    nameRefusal = failure
                    if (hasHeadroomForSingleEmission()) {
                        publish()
                    }
                    CollectionEditorEdit.Refused(failure)
                }
            }
        }
    }

    /** Submits a new desired display position for this collection. */
    suspend fun reposition(value: Long): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (value < 0 || value > LibraryCollectionCommands.MAX_POSITION) {
                if (!hasHeadroomForSingleEmission()) {
                    return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
                }
                orderDesired = value
                orderRefusal = CollectionEditorFailure.INVALID
                publish()
                return CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
            }
            if (!hasHeadroomForAdmission()) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            }
            val predecessor = orderLatestTicket?.takeIf { it !== orderSettledTicket }
            val expectedRevision = if (predecessor != null) 0L else orderRevision
            val command = CollectionCommand(
                generation = identity.generation,
                epoch = identity.epoch,
                operationId = UUID.randomUUID(),
                collectionId = identity.collectionId,
                action = CollectionAction.ORDER,
                expectedRevision = expectedRevision,
                committedAtMillis = now(),
                position = value
            )
            val expected = if (predecessor != null) {
                CollectionRevisionCondition.After(predecessor)
            } else {
                CollectionRevisionCondition.At(expectedRevision)
            }
            val plan = CollectionEditPlan(command, identity.editorId, expected)
            val admission = queue.enqueue(plan, ::onTicketFinished, caller)
            when (admission) {
                is CollectionQueueAdmission.Accepted -> {
                    outstandingCallbacks++
                    orderDesired = value
                    orderCurrentCommand = command
                    orderLatestTicket = admission.ticket
                    orderWaitingOnTicket = predecessor
                    orderRefusal = null
                    publish()
                    CollectionEditorEdit.Accepted
                }
                is CollectionQueueAdmission.Rejected -> {
                    val failure = mapQueueRefusal(admission.reason)
                    orderDesired = value
                    orderCurrentCommand = if (predecessor != null) null else command
                    orderRefusal = failure
                    if (hasHeadroomForSingleEmission()) {
                        publish()
                    }
                    CollectionEditorEdit.Refused(failure)
                }
            }
        }
    }

    /** Submits a new desired active status; can restore an inactive collection or deactivate an active one. */
    suspend fun setActive(value: Boolean): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (!hasHeadroomForAdmission()) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            }
            val predecessor = activeLatestTicket?.takeIf { it !== activeSettledTicket }
            val expectedRevision = if (predecessor != null) 0L else activeRevision
            val command = CollectionCommand(
                generation = identity.generation,
                epoch = identity.epoch,
                operationId = UUID.randomUUID(),
                collectionId = identity.collectionId,
                action = CollectionAction.ACTIVE,
                expectedRevision = expectedRevision,
                committedAtMillis = now(),
                active = value
            )
            val expected = if (predecessor != null) {
                CollectionRevisionCondition.After(predecessor)
            } else {
                CollectionRevisionCondition.At(expectedRevision)
            }
            val plan = CollectionEditPlan(command, identity.editorId, expected)
            val admission = queue.enqueue(plan, ::onTicketFinished, caller)
            when (admission) {
                is CollectionQueueAdmission.Accepted -> {
                    outstandingCallbacks++
                    activeDesired = value
                    activeCurrentCommand = command
                    activeLatestTicket = admission.ticket
                    activeWaitingOnTicket = predecessor
                    activeRefusal = null
                    publish()
                    CollectionEditorEdit.Accepted
                }
                is CollectionQueueAdmission.Rejected -> {
                    val failure = mapQueueRefusal(admission.reason)
                    activeDesired = value
                    activeCurrentCommand = if (predecessor != null) null else command
                    activeRefusal = failure
                    if (hasHeadroomForSingleEmission()) {
                        publish()
                    }
                    CollectionEditorEdit.Refused(failure)
                }
            }
        }
    }

    /** Submits the exact shown failed command again, without advancing its expected revision or mutating its fields. */
    suspend fun retry(field: CollectionAction): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (field != CollectionAction.NAME && field != CollectionAction.ORDER && field != CollectionAction.ACTIVE) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
            }
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (!hasHeadroomForAdmission()) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            }
            val (command, running, canRetry) = when (field) {
                CollectionAction.NAME -> {
                    val isRunning = nameLatestTicket != null && nameLatestTicket !== nameSettledTicket && nameRefusal == null
                    val retryable = nameCurrentCommand != null && (nameRefusal != null || nameDesired != nameDurableDraft)
                    Triple(nameCurrentCommand, isRunning, retryable)
                }
                CollectionAction.ORDER -> {
                    val isRunning = orderLatestTicket != null && orderLatestTicket !== orderSettledTicket && orderRefusal == null
                    val retryable = orderCurrentCommand != null && (orderRefusal != null || orderDesired != durablePosition)
                    Triple(orderCurrentCommand, isRunning, retryable)
                }
                CollectionAction.ACTIVE -> {
                    val isRunning = activeLatestTicket != null && activeLatestTicket !== activeSettledTicket && activeRefusal == null
                    val retryable = activeCurrentCommand != null && (activeRefusal != null || activeDesired != durableActive)
                    Triple(activeCurrentCommand, isRunning, retryable)
                }
            }
            when {
                running || command == null -> CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
                !canRetry -> CollectionEditorEdit.Refused(CollectionEditorFailure.CONFLICT)
                else -> {
                    val admission = queue.enqueueRetry(command, identity.editorId, ::onTicketFinished, caller)
                    when (admission) {
                        is CollectionQueueAdmission.Accepted -> {
                            outstandingCallbacks++
                            when (field) {
                                CollectionAction.NAME -> {
                                    nameLatestTicket = admission.ticket
                                    nameWaitingOnTicket = null
                                    nameRefusal = null
                                }
                                CollectionAction.ORDER -> {
                                    orderLatestTicket = admission.ticket
                                    orderWaitingOnTicket = null
                                    orderRefusal = null
                                }
                                CollectionAction.ACTIVE -> {
                                    activeLatestTicket = admission.ticket
                                    activeWaitingOnTicket = null
                                    activeRefusal = null
                                }
                            }
                            publish()
                            CollectionEditorEdit.Accepted
                        }
                        is CollectionQueueAdmission.Rejected -> {
                            val failure = mapQueueRefusal(admission.reason)
                            when (field) {
                                CollectionAction.NAME -> nameRefusal = failure
                                CollectionAction.ORDER -> orderRefusal = failure
                                CollectionAction.ACTIVE -> activeRefusal = failure
                            }
                            if (hasHeadroomForSingleEmission()) {
                                publish()
                            }
                            CollectionEditorEdit.Refused(failure)
                        }
                    }
                }
            }
        }
    }

    /** Queries the store for the exact attempted command's retained receipt to resolve an uncertain outcome. */
    suspend fun reconcile(field: CollectionAction): CollectionEditorEdit {
        val caller = coroutineContext
        caller.ensureActive()
        if (field != CollectionAction.NAME && field != CollectionAction.ORDER && field != CollectionAction.ACTIVE) {
            return CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)
        }
        val request = synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            // No headroom refuses before the receipt read, which waits for the store's writer (INV-413).
            if (!hasHeadroomForSingleEmission()) {
                return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
            }
            when (field) {
                CollectionAction.NAME -> nameCurrentCommand
                CollectionAction.ORDER -> orderCurrentCommand
                CollectionAction.ACTIVE -> activeCurrentCommand
            }
        } ?: return CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID)

        val receipt = try {
            queue.receipt(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        caller.ensureActive()
        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED)
            if (receipt != null) {
                if (!hasHeadroomForSingleEmission()) {
                    return CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED)
                }
                when (field) {
                    CollectionAction.NAME -> {
                        if (nameCurrentCommand === request && receipt.operationId == request.operationId &&
                            receipt.revision > request.expectedRevision) {
                            val requestedName = checkNotNull(request.name) { "NAME command missing name" }
                            if (receipt.revision < nameDraftRevision) {
                                // Monotonic: never reduce observed durable revision.
                            } else if (receipt.revision == nameDraftRevision && requestedName != nameDurableDraft) {
                                nameRefusal = CollectionEditorFailure.CONFLICT
                            } else {
                                nameDraftRevision = receipt.revision
                                nameDurableDraft = requestedName
                                if (receipt.outcome == CollectionOutcome.APPLIED) {
                                    if (receipt.revision > nameRevision) {
                                        nameRevision = receipt.revision
                                        nameDurableName = requestedName
                                    }
                                }
                                nameRefusal = null
                                nameSettledTicket = nameLatestTicket
                            }
                            publish()
                        }
                    }
                    CollectionAction.ORDER -> {
                        if (orderCurrentCommand === request && receipt.operationId == request.operationId &&
                            receipt.revision > request.expectedRevision &&
                            receipt.outcome == CollectionOutcome.APPLIED) {
                            val requestedPos = checkNotNull(request.position) { "ORDER command missing position" }
                            if (receipt.revision < orderRevision) {
                                // Monotonic: never reduce observed durable revision.
                            } else if (receipt.revision == orderRevision && requestedPos != durablePosition) {
                                orderRefusal = CollectionEditorFailure.CONFLICT
                            } else {
                                orderRevision = receipt.revision
                                durablePosition = requestedPos
                                orderRefusal = null
                                orderSettledTicket = orderLatestTicket
                            }
                            publish()
                        }
                    }
                    CollectionAction.ACTIVE -> {
                        if (activeCurrentCommand === request && receipt.operationId == request.operationId &&
                            receipt.revision > request.expectedRevision &&
                            receipt.outcome == CollectionOutcome.APPLIED) {
                            val requestedActive = checkNotNull(request.active) { "ACTIVE command missing active" }
                            if (receipt.revision < activeRevision) {
                                // Monotonic: never reduce observed durable revision.
                            } else if (receipt.revision == activeRevision && requestedActive != durableActive) {
                                activeRefusal = CollectionEditorFailure.CONFLICT
                            } else {
                                activeRevision = receipt.revision
                                durableActive = requestedActive
                                activeRefusal = null
                                activeSettledTicket = activeLatestTicket
                            }
                            publish()
                        }
                    }
                }
            }
            val status = when (field) {
                CollectionAction.NAME -> nameStatus()
                CollectionAction.ORDER -> orderStatus()
                CollectionAction.ACTIVE -> activeStatus()
            }
            if (status == CollectionEditorStatus.KEPT && refusalFor(field) == null) {
                CollectionEditorEdit.Accepted
            } else {
                CollectionEditorEdit.Refused(CollectionEditorFailure.UNKNOWN)
            }
        }
    }

    /** Reads the stored collection metadata to advance durable bases monotonically without losing unsaved input. */
    suspend fun refresh(): CollectionEditorUnavailable? {
        val caller = coroutineContext
        caller.ensureActive()
        // Its own refusals answer before the read, which waits for the store's writer (INV-413); checked again after.
        synchronized(lock) {
            if (closed) return CollectionEditorUnavailable.CLOSED
            if (!hasHeadroomForSingleEmission()) return CollectionEditorUnavailable.STORAGE
        }
        val readResult: Pair<CollectionOneRead?, CollectionEditorUnavailable?> = try {
            queue.read(identity.collectionId) to null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: DatabaseRecoveryRequired) {
            null to CollectionEditorUnavailable.RECOVERY_REQUIRED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            null to CollectionEditorUnavailable.CLOSED
        } catch (_: Exception) {
            null to CollectionEditorUnavailable.STORAGE
        }

        return synchronized(lock) {
            caller.ensureActive()
            if (closed) return CollectionEditorUnavailable.CLOSED
            if (!hasHeadroomForSingleEmission()) {
                return CollectionEditorUnavailable.STORAGE
            }
            if (readResult.second != null) return readResult.second
            when (val oneRead = readResult.first) {
                null -> CollectionEditorUnavailable.STORAGE
                is CollectionOneRead.NotFound -> CollectionEditorUnavailable.NOT_FOUND
                is CollectionOneRead.Unknown -> CollectionEditorUnavailable.UNREADABLE
                is CollectionOneRead.Ready -> {
                    val view = oneRead.view
                    if (view.collectionId != identity.collectionId ||
                        view.stamp.generation != identity.generation ||
                        view.stamp.epoch != identity.epoch) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    // Validate monotonicity and reject contradictory equal-revision payloads
                    if (view.draftRevision < nameDraftRevision || view.nameRevision < nameRevision) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.draftRevision == nameDraftRevision && view.draftName != nameDurableDraft) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.nameRevision == nameRevision && view.name != nameDurableName) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.orderRevision < orderRevision) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.orderRevision == orderRevision && view.position != durablePosition) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.activeRevision < activeRevision) {
                        return CollectionEditorUnavailable.CHANGED
                    }
                    if (view.activeRevision == activeRevision && view.active != durableActive) {
                        return CollectionEditorUnavailable.CHANGED
                    }

                    // Advance durable bases monotonically, preserving unsaved desired input
                    var changed = false
                    if (view.draftRevision > nameDraftRevision) {
                        val wasKept = nameStatus() == CollectionEditorStatus.KEPT
                        nameDraftRevision = view.draftRevision
                        nameDurableDraft = view.draftName
                        nameRevision = view.nameRevision
                        nameDurableName = view.name
                        if (wasKept) {
                            nameDesired = view.draftName
                        }
                        changed = true
                    }
                    if (view.orderRevision > orderRevision) {
                        val wasKept = orderStatus() == CollectionEditorStatus.KEPT
                        orderRevision = view.orderRevision
                        durablePosition = view.position
                        if (wasKept) {
                            orderDesired = view.position
                        }
                        changed = true
                    }
                    if (view.activeRevision > activeRevision) {
                        val wasKept = activeStatus() == CollectionEditorStatus.KEPT
                        activeRevision = view.activeRevision
                        durableActive = view.active
                        if (wasKept) {
                            activeDesired = view.active
                        }
                        changed = true
                    }
                    if (changed) {
                        publish()
                    }
                    null
                }
            }
        }
    }

    /** Refuses further edits and detaches view updates; already-accepted queue work completes on the shared store. */
    fun close() = synchronized(lock) {
        closed = true
    }

    private fun validateActualCommand(expected: CollectionCommand, actual: CollectionCommand): Boolean {
        if (actual.generation != expected.generation ||
            actual.epoch != expected.epoch ||
            actual.operationId != expected.operationId ||
            actual.collectionId != expected.collectionId ||
            actual.action != expected.action ||
            actual.committedAtMillis != expected.committedAtMillis ||
            actual.name != expected.name ||
            actual.position != expected.position ||
            actual.active != expected.active ||
            actual.gameId != expected.gameId ||
            actual.identityLinkRevision != expected.identityLinkRevision ||
            actual.present != expected.present) {
            return false
        }
        return if (expected.expectedRevision > 0L) {
            actual.expectedRevision == expected.expectedRevision
        } else {
            actual.expectedRevision >= 0L
        }
    }

    private fun onTicketFinished(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) = synchronized(lock) {
        if (outstandingCallbacks > 0L) {
            outstandingCallbacks--
        }
        when (ticket.request.action) {
            CollectionAction.NAME -> onNameFinished(ticket, outcome)
            CollectionAction.ORDER -> onOrderFinished(ticket, outcome)
            CollectionAction.ACTIVE -> onActiveFinished(ticket, outcome)
            else -> Unit
        }
        if (publication < Long.MAX_VALUE) {
            publish()
        }
    }

    private fun onNameFinished(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        if (ticket === nameLatestTicket) {
            nameSettledTicket = ticket
        }
        if (ticket === nameLatestTicket && nameCurrentCommand?.operationId == ticket.request.operationId) {
            finishedLatestName(ticket, outcome)
        } else {
            finishedEarlierName(ticket, outcome)
        }
    }

    private fun finishedLatestName(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val actual = outcome.request
        when (val result = outcome.result) {
            is CollectionQueueResult.PredecessorFailed -> {
                nameCurrentCommand = null
                nameRefusal = CollectionEditorFailure.DEPENDENCY
            }
            is CollectionQueueResult.Unknown -> {
                nameCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                nameRefusal = CollectionEditorFailure.UNKNOWN
            }
            is CollectionQueueResult.Written -> {
                nameCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                val write = result.write
                if (write is CollectionWrite.Durable) {
                    if (actual == null ||
                        !validateActualCommand(ticket.request, actual) ||
                        write.operationId != actual.operationId ||
                        write.revision <= actual.expectedRevision) {
                        nameRefusal = CollectionEditorFailure.INVALID_ACKNOWLEDGMENT
                    } else {
                        val requestedName = checkNotNull(actual.name) { "NAME write missing name" }
                        if (write.revision < nameDraftRevision) {
                            // Do not reduce.
                        } else if (write.revision == nameDraftRevision && requestedName != nameDurableDraft) {
                            nameRefusal = CollectionEditorFailure.CONFLICT
                        } else {
                            nameDraftRevision = write.revision
                            nameDurableDraft = requestedName
                            if (write.outcome == CollectionOutcome.APPLIED) {
                                if (write.revision > nameRevision) {
                                    nameRevision = write.revision
                                    nameDurableName = requestedName
                                }
                            }
                            nameRefusal = null
                        }
                    }
                } else {
                    nameRefusal = mapWriteFailure(write)
                }
            }
        }
    }

    private fun finishedEarlierName(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val write = (outcome.result as? CollectionQueueResult.Written)?.write as? CollectionWrite.Durable
        val actual = outcome.request
        if (write != null && actual != null) {
            if (validateActualCommand(ticket.request, actual) &&
                write.operationId == actual.operationId &&
                write.revision > actual.expectedRevision) {
                val requestedName = checkNotNull(actual.name) { "NAME write missing name" }
                if (write.revision > nameDraftRevision) {
                    nameDraftRevision = write.revision
                    nameDurableDraft = requestedName
                }
                if (write.outcome == CollectionOutcome.APPLIED) {
                    if (write.revision > nameRevision) {
                        nameRevision = write.revision
                        nameDurableName = requestedName
                    }
                }
                if (ticket === nameWaitingOnTicket) {
                    nameWaitingOnTicket = null
                }
            }
        }
    }

    private fun onOrderFinished(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        if (ticket === orderLatestTicket) {
            orderSettledTicket = ticket
        }
        if (ticket === orderLatestTicket && orderCurrentCommand?.operationId == ticket.request.operationId) {
            finishedLatestOrder(ticket, outcome)
        } else {
            finishedEarlierOrder(ticket, outcome)
        }
    }

    private fun finishedLatestOrder(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val actual = outcome.request
        when (val result = outcome.result) {
            is CollectionQueueResult.PredecessorFailed -> {
                orderCurrentCommand = null
                orderRefusal = CollectionEditorFailure.DEPENDENCY
            }
            is CollectionQueueResult.Unknown -> {
                orderCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                orderRefusal = CollectionEditorFailure.UNKNOWN
            }
            is CollectionQueueResult.Written -> {
                orderCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                val write = result.write
                if (write is CollectionWrite.Durable) {
                    if (actual == null ||
                        !validateActualCommand(ticket.request, actual) ||
                        write.operationId != actual.operationId ||
                        write.revision <= actual.expectedRevision ||
                        write.outcome != CollectionOutcome.APPLIED) {
                        orderRefusal = CollectionEditorFailure.INVALID_ACKNOWLEDGMENT
                    } else {
                        val requestedPos = checkNotNull(actual.position) { "ORDER write missing position" }
                        if (write.revision < orderRevision) {
                            // Do not reduce.
                        } else if (write.revision == orderRevision && requestedPos != durablePosition) {
                            orderRefusal = CollectionEditorFailure.CONFLICT
                        } else {
                            orderRevision = write.revision
                            durablePosition = requestedPos
                            orderRefusal = null
                        }
                    }
                } else {
                    orderRefusal = mapWriteFailure(write)
                }
            }
        }
    }

    private fun finishedEarlierOrder(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val write = (outcome.result as? CollectionQueueResult.Written)?.write as? CollectionWrite.Durable
        val actual = outcome.request
        if (write != null && actual != null) {
            if (validateActualCommand(ticket.request, actual) &&
                write.operationId == actual.operationId &&
                write.revision > actual.expectedRevision &&
                write.outcome == CollectionOutcome.APPLIED) {
                val requestedPos = checkNotNull(actual.position) { "ORDER write missing position" }
                if (write.revision > orderRevision) {
                    orderRevision = write.revision
                    durablePosition = requestedPos
                }
                if (ticket === orderWaitingOnTicket) {
                    orderWaitingOnTicket = null
                }
            }
        }
    }

    private fun onActiveFinished(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        if (ticket === activeLatestTicket) {
            activeSettledTicket = ticket
        }
        if (ticket === activeLatestTicket && activeCurrentCommand?.operationId == ticket.request.operationId) {
            finishedLatestActive(ticket, outcome)
        } else {
            finishedEarlierActive(ticket, outcome)
        }
    }

    private fun finishedLatestActive(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val actual = outcome.request
        when (val result = outcome.result) {
            is CollectionQueueResult.PredecessorFailed -> {
                activeCurrentCommand = null
                activeRefusal = CollectionEditorFailure.DEPENDENCY
            }
            is CollectionQueueResult.Unknown -> {
                activeCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                activeRefusal = CollectionEditorFailure.UNKNOWN
            }
            is CollectionQueueResult.Written -> {
                activeCurrentCommand = if (actual != null && validateActualCommand(ticket.request, actual)) actual else null
                val write = result.write
                if (write is CollectionWrite.Durable) {
                    if (actual == null ||
                        !validateActualCommand(ticket.request, actual) ||
                        write.operationId != actual.operationId ||
                        write.revision <= actual.expectedRevision ||
                        write.outcome != CollectionOutcome.APPLIED) {
                        activeRefusal = CollectionEditorFailure.INVALID_ACKNOWLEDGMENT
                    } else {
                        val requestedActive = checkNotNull(actual.active) { "ACTIVE write missing active" }
                        if (write.revision < activeRevision) {
                            // Do not reduce.
                        } else if (write.revision == activeRevision && requestedActive != durableActive) {
                            activeRefusal = CollectionEditorFailure.CONFLICT
                        } else {
                            activeRevision = write.revision
                            durableActive = requestedActive
                            activeRefusal = null
                        }
                    }
                } else {
                    activeRefusal = mapWriteFailure(write)
                }
            }
        }
    }

    private fun finishedEarlierActive(ticket: CollectionEditTicket, outcome: CollectionQueueOutcome) {
        val write = (outcome.result as? CollectionQueueResult.Written)?.write as? CollectionWrite.Durable
        val actual = outcome.request
        if (write != null && actual != null) {
            if (validateActualCommand(ticket.request, actual) &&
                write.operationId == actual.operationId &&
                write.revision > actual.expectedRevision &&
                write.outcome == CollectionOutcome.APPLIED) {
                val requestedActive = checkNotNull(actual.active) { "ACTIVE write missing active" }
                if (write.revision > activeRevision) {
                    activeRevision = write.revision
                    durableActive = requestedActive
                }
                if (ticket === activeWaitingOnTicket) {
                    activeWaitingOnTicket = null
                }
            }
        }
    }

    private fun mapQueueRefusal(reason: CollectionQueueRefusal): CollectionEditorFailure = when (reason) {
        CollectionQueueRefusal.Invalid -> CollectionEditorFailure.INVALID
        CollectionQueueRefusal.Dependency -> CollectionEditorFailure.DEPENDENCY
        CollectionQueueRefusal.Busy -> CollectionEditorFailure.BUSY
        CollectionQueueRefusal.Closed -> CollectionEditorFailure.CLOSED
    }

    private fun mapWriteFailure(write: CollectionWrite): CollectionEditorFailure = when (write) {
        is CollectionWrite.Conflict -> CollectionEditorFailure.CONFLICT
        CollectionWrite.Inactive -> CollectionEditorFailure.INACTIVE
        CollectionWrite.InvalidCommand -> CollectionEditorFailure.INVALID
        CollectionWrite.OperationIdReused -> CollectionEditorFailure.OPERATION_REUSED
        CollectionWrite.WrongGeneration -> CollectionEditorFailure.WRONG_GENERATION
        CollectionWrite.OutcomeExpired -> CollectionEditorFailure.EXPIRED
        CollectionWrite.Capacity -> CollectionEditorFailure.CAPACITY
        CollectionWrite.RevisionExhausted -> CollectionEditorFailure.REVISION_EXHAUSTED
        CollectionWrite.Changed -> CollectionEditorFailure.CONFLICT
        CollectionWrite.IdentityChanged -> CollectionEditorFailure.INVALID
        CollectionWrite.NotPublished -> CollectionEditorFailure.INVALID
        CollectionWrite.NotFound -> CollectionEditorFailure.NOT_FOUND
        is CollectionWrite.Durable -> CollectionEditorFailure.UNKNOWN
    }

    private fun refusalFor(field: CollectionAction): CollectionEditorFailure? = when (field) {
        CollectionAction.NAME -> nameRefusal
        CollectionAction.ORDER -> orderRefusal
        CollectionAction.ACTIVE -> activeRefusal
        else -> null
    }

    private fun nameStatus(): CollectionEditorStatus = when {
        nameRefusal != null -> CollectionEditorStatus.FAILED
        nameLatestTicket != null && nameLatestTicket !== nameSettledTicket -> CollectionEditorStatus.PENDING
        nameDesired != nameDurableDraft -> CollectionEditorStatus.FAILED
        else -> CollectionEditorStatus.KEPT
    }

    private fun nameFailure(): CollectionEditorFailure? = when {
        nameRefusal != null -> nameRefusal
        nameStatus() == CollectionEditorStatus.FAILED -> CollectionEditorFailure.UNKNOWN
        else -> null
    }

    private fun orderStatus(): CollectionEditorStatus = when {
        orderRefusal != null -> CollectionEditorStatus.FAILED
        orderLatestTicket != null && orderLatestTicket !== orderSettledTicket -> CollectionEditorStatus.PENDING
        orderDesired != durablePosition -> CollectionEditorStatus.FAILED
        else -> CollectionEditorStatus.KEPT
    }

    private fun orderFailure(): CollectionEditorFailure? = when {
        orderRefusal != null -> orderRefusal
        orderStatus() == CollectionEditorStatus.FAILED -> CollectionEditorFailure.UNKNOWN
        else -> null
    }

    private fun activeStatus(): CollectionEditorStatus = when {
        activeRefusal != null -> CollectionEditorStatus.FAILED
        activeLatestTicket != null && activeLatestTicket !== activeSettledTicket -> CollectionEditorStatus.PENDING
        activeDesired != durableActive -> CollectionEditorStatus.FAILED
        else -> CollectionEditorStatus.KEPT
    }

    private fun activeFailure(): CollectionEditorFailure? = when {
        activeRefusal != null -> activeRefusal
        activeStatus() == CollectionEditorStatus.FAILED -> CollectionEditorFailure.UNKNOWN
        else -> null
    }

    private fun publish() {
        if (closed) return
        if (publication < Long.MAX_VALUE) {
            publication++
        }
        viewFlow.value = CollectionEditorView(
            identity = identity,
            name = CollectionNameView(
                desired = nameDesired,
                durableDraft = nameDurableDraft,
                durableName = nameDurableName,
                draftRevision = nameDraftRevision,
                nameRevision = nameRevision,
                status = nameStatus(),
                failure = nameFailure()
            ),
            position = CollectionPositionView(
                desired = orderDesired,
                durable = durablePosition,
                revision = orderRevision,
                status = orderStatus(),
                failure = orderFailure()
            ),
            active = CollectionActiveView(
                desired = activeDesired,
                durable = durableActive,
                revision = activeRevision,
                status = activeStatus(),
                failure = activeFailure()
            ),
            publication = publication
        )
    }
}
