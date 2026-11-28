/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementPreview
import com.goldenageretro.hardware.ArrangementState
import com.goldenageretro.hardware.PreviewOutcome
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The one current owner of Arrange your screens: a new lease, with a new epoch, for every attempt, every set of screens
 * and every Check again (baseline 164; INV-21/22/66). Reads, writes and second-screen callbacks started under another
 * lease change nothing when they finish; cancelling them is not relied on.
 */
internal class SetupLease(val epoch: UUID, val digest: String?)

/** What the page says about a kept layout: nothing, or remembering, remembered, not remembered or unconfirmed. */
internal enum class RememberStatus { None, Remembering, Remembered, NotRemembered, Unconfirmed }

/** The line shown with the Keep question when a timely Keep could not ask the store. */
internal enum class KeepNote { None, StorageNotReady, SavedUnreadable, CannotRemember }

/** What a Keep did, for the page: nothing, the preview reverted, the choice is being remembered, or a note is shown. */
internal enum class KeepResult { Nothing, Reverted, Remembering, Noted }

/** The store's saved layout for one set of screens: the record and the settled state it is, or Unreadable. */
internal sealed interface SavedLayout {
    class Read(val store: DisplayArrangements, val record: DisplayArrangementRecord?,
        val settled: ArrangementState.Settled) : SavedLayout
    data object Unreadable : SavedLayout
}

/**
 * [record] as a settled state: nothing saved when there is no record, else its arrangement and Undo decoded exactly.
 * Null when either text does not decode: a malformed saved layout is never an empty one (INV-90, INV-96).
 */
internal fun settledFrom(record: DisplayArrangementRecord?): ArrangementState.Settled? {
    if (record == null) return ArrangementState.Settled(null, null)
    val current = ArrangementCodec.decode(record.encoded)
    val previousText = record.previousEncoded
    val previous = previousText?.let(ArrangementCodec::decode)
    return if (current == null || (previousText != null && previous == null)) null
    else ArrangementState.Settled(current, previous)
}

/** The saved layout for [digest], or Unreadable when the store cannot be opened or read, or the record is malformed. */
internal suspend fun readSaved(context: Context, digest: String, openStore: suspend (Context) -> DisplayArrangements):
    SavedLayout = try {
    val store = openStore(context)
    val record = store.read(digest)
    settledFrom(record)?.let { SavedLayout.Read(store, record, it) } ?: SavedLayout.Unreadable
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    // A store that cannot be read is not an empty one: nothing can be remembered until it reads (INV-90).
    SavedLayout.Unreadable
}

/** The composition's Keep; null when the codec refuses the arrangement (too large to save): nothing is prepared. */
private fun keepOrRefused(current: ScreenArrangementConfirmation, nowMs: Long, ready: Boolean): ConfirmationStep? =
    try {
        current.keep(nowMs, UUID.randomUUID(), ready)
    } catch (_: IllegalArgumentException) {
        null
    }

/** [read] adopted under [context]: a start, or a take-over from [prior] for the same screens; null when refused. */
private fun adopted(prior: ScreenArrangementConfirmation?, context: ArrangementContext, read: SavedLayout.Read):
    ScreenArrangementConfirmation? =
    if (prior == null) ScreenArrangementConfirmation.start(context, read.record, read.settled)
    else prior.replace(context, read.record, read.settled).takeIf { it.outcome == ConfirmationOutcome.Replaced }
        ?.confirmation

/**
 * [waiting], a preview started before the store was read, continued under [next] with exactly its own deadline: it
 * is proposed again as of the moment it began (its deadline less the unchanged window), so the read never gives it
 * new time, and one that has already expired reverts at its next tick or Keep (baseline 164 C1; INV-22, INV-40).
 */
private fun continued(next: ScreenArrangementConfirmation, waiting: ArrangementState.Previewing) =
    next.propose(waiting.candidate, waiting.deadlineMs - ArrangementPreview.WINDOW_MS, gameplayActive = false)
        .confirmation

private fun statusOf(acknowledged: AcknowledgementStatus) = when (acknowledged) {
    AcknowledgementStatus.Kept -> RememberStatus.Remembered
    AcknowledgementStatus.Failed -> RememberStatus.NotRemembered
    AcknowledgementStatus.Unknown -> RememberStatus.Unconfirmed
    AcknowledgementStatus.Pending -> RememberStatus.Remembering
    AcknowledgementStatus.Ready -> RememberStatus.None
}

/**
 * The page's arrangement owner. ArrangementPreview decides timed consent and ScreenArrangementConfirmation (with the
 * acknowledgement) decides requests and receipts; this holds them for the current lease ([leases]). Until the store has
 * been read, a preview runs on its own and a timely Keep only says why nothing can be remembered yet. Only a Kept
 * receipt is shown as remembered; a lost reply is Unconfirmed until Check again reads the store under a new lease.
 */
internal class ScreenSetupAcknowledgementOwner(private val scope: CoroutineScope, private val clock: () -> Long,
    private val beforeConfirm: suspend (ArrangementRequest) -> Unit) {
    var confirmation by mutableStateOf<ScreenArrangementConfirmation?>(null)
        private set
    /** The preview before the store has been read; unused once [confirmation] exists. */
    var local by mutableStateOf<ArrangementState>(ArrangementState.Settled(null, null))
        private set
    var status by mutableStateOf(RememberStatus.None)
        private set
    var note by mutableStateOf(KeepNote.None)
        private set
    /** The current lease's read failed or found a malformed layout: nothing can be remembered under it. */
    var unreadable by mutableStateOf(false)
        private set
    /** Bumped by Check again and by Try again, so the page makes a new lease with its own read. */
    var rechecks by mutableIntStateOf(0)
        private set
    private var rechecking = false
    /**
     * The previous lease's composition while the current lease reads: never in effect, never written or answered,
     * kept only so the next valid read carries its waiting choice as the withdrawn draft (baseline 164 C1).
     */
    private var retired by mutableStateOf<ScreenArrangementConfirmation?>(null)
    val leases = Leases()

    /** The preview state in effect. */
    val preview: ArrangementState get() = confirmation?.preview ?: local

    /** The confirmed layout a status speaks of, kept in view while a new lease reads (Check again, Try again). */
    val inUse: Arrangement? get() = ((confirmation ?: retired)?.preview as? ArrangementState.Settled)?.confirmed

    private val notReady get() = if (unreadable) KeepNote.SavedUnreadable else KeepNote.StorageNotReady

    /** Check again: one new read under a new lease; never a confirm, replay or retry. */
    fun recheck() {
        if (status != RememberStatus.Unconfirmed) return
        rechecking = true
        rechecks++
    }

    /**
     * Try again after a choice was not remembered: the page starts a new identification under a new lease, whose own
     * read is what a new choice continues from. The choice that failed is never retried or rebased.
     */
    fun dismiss() {
        if (status != RememberStatus.NotRemembered) return
        status = RememberStatus.None
        rechecks++
    }

    /** A new candidate; true when it is now previewing. */
    fun propose(candidate: Arrangement): Boolean {
        note = KeepNote.None
        val current = confirmation
        if (current == null) {
            val step = ArrangementPreview.propose(local, candidate, clock(), gameplayActive = false)
            local = step.state
            return step.outcome == PreviewOutcome.Previewing
        }
        val step = current.propose(candidate, clock(), gameplayActive = false)
        confirmation = step.confirmation
        return step.outcome == ConfirmationOutcome.Preview(PreviewOutcome.Previewing)
    }

    fun keep(): KeepResult = confirmation?.let(::keepConfirmed) ?: keepLocally()

    /** Undo; true when the preview was withdrawn. */
    fun undo(): Boolean {
        note = KeepNote.None
        val current = confirmation
        val reverted = if (current == null) {
            val step = ArrangementPreview.cancel(local)
            local = step.state
            step.outcome == PreviewOutcome.Reverted
        } else {
            val step = current.cancel()
            confirmation = step.confirmation
            step.outcome == ConfirmationOutcome.Preview(PreviewOutcome.Reverted)
        }
        return reverted
    }

    /** The preview's deadline at [clock]; true when it reverted. */
    fun tick(): Boolean {
        val current = confirmation
        val reverted = if (current == null) {
            val step = ArrangementPreview.tick(local, clock())
            local = step.state
            step.outcome == PreviewOutcome.Reverted
        } else {
            val step = current.tick(clock())
            confirmation = step.confirmation
            step.outcome == ConfirmationOutcome.Preview(PreviewOutcome.Reverted)
        }
        if (reverted) note = KeepNote.None
        return reverted
    }

    /** Before the store is read the deadline still decides, and a timely Keep only says why it can't be remembered. */
    private fun keepLocally(): KeepResult {
        val ticked = ArrangementPreview.tick(local, clock())
        local = ticked.state
        val result = when {
            ticked.outcome == PreviewOutcome.Reverted -> KeepResult.Reverted
            local is ArrangementState.Previewing -> KeepResult.Noted
            else -> KeepResult.Nothing
        }
        note = if (result == KeepResult.Noted) notReady else KeepNote.None
        return result
    }

    private fun keepConfirmed(current: ScreenArrangementConfirmation): KeepResult {
        val target = leases.writable()
        val step = keepOrRefused(current, clock(), target != null)
        if (step == null) {
            note = KeepNote.CannotRemember
            return KeepResult.Noted
        }
        confirmation = step.confirmation
        val outcome = step.outcome
        note = when (outcome) {
            ConfirmationOutcome.Blocked -> notReady
            ConfirmationOutcome.Refused -> KeepNote.CannotRemember
            else -> KeepNote.None
        }
        return when {
            outcome is ConfirmationOutcome.Prepared && target != null -> {
                status = RememberStatus.Remembering
                leases.send(target.first, target.second, outcome.request)
                KeepResult.Remembering
            }
            outcome == ConfirmationOutcome.Preview(PreviewOutcome.Reverted) -> KeepResult.Reverted
            note != KeepNote.None -> KeepResult.Noted
            else -> KeepResult.Nothing
        }
    }

    /** The current lease, the store read under it, and the one write a Keep sends. */
    inner class Leases {
        private var lease: SetupLease? = null
        private var store: Pair<SetupLease, DisplayArrangements>? = null

        fun isCurrent(owner: SetupLease) = lease === owner

        /** The current lease with the store read under it, or null when nothing can be written now. */
        fun writable() = lease?.let { owner -> store?.takeIf { it.first === owner } }

        /** [next] becomes the only current owner, with no writable store until its own read; then that one read. */
        suspend fun load(next: SetupLease, context: Context, openStore: suspend (Context) -> DisplayArrangements) {
            lease = next
            store = null
            // Until its own read, nothing from an earlier lease is in effect: its composition is only a draft.
            confirmation?.let { retired = it }
            confirmation = null
            val digest = next.digest ?: return
            val saved = readSaved(context, digest, openStore)
            if (lease === next) install(next, digest, saved as? SavedLayout.Read)
        }

        /** The screens changed or the page left: no earlier lease counts, and an open preview is withdrawn. */
        fun revoke() {
            lease = null
            store = null
            rechecking = false
            status = RememberStatus.None
            note = KeepNote.None
            confirmation?.let { confirmation = it.cancel().confirmation }
            local = ArrangementPreview.cancel(local).state
        }

        /** The one request, sent once to the store read under [owner]; its answer counts only while [owner] leads. */
        fun send(owner: SetupLease, target: DisplayArrangements, request: ArrangementRequest) {
            scope.launch {
                val result = try {
                    beforeConfirm(request)
                    target.confirm(request.context.configurationDigest, request.encoded, request.previousEncoded,
                        request.expectedRevision, request.operationId)
                } catch (cancelled: CancellationException) {
                    answer(owner) { it.lostReply(owner.epoch, request.operationId) }
                    throw cancelled
                } catch (_: Exception) {
                    // The write may or may not have happened: Unconfirmed, never failed and never remembered (INV-91).
                    null
                }
                answer(owner) {
                    if (result == null) it.lostReply(owner.epoch, request.operationId)
                    else it.complete(owner.epoch, request.operationId, result)
                }
            }
        }

        private fun answer(owner: SetupLease, event: (ScreenArrangementConfirmation) -> ConfirmationStep) {
            val current = confirmation?.takeIf { lease === owner } ?: return
            val step = event(current)
            if (step.outcome != ConfirmationOutcome.Answered) return
            confirmation = step.confirmation
            status = statusOf(step.confirmation.acknowledgement.status)
        }

        /**
         * The read under [owner] adopted, taking over from the current or retired composition so its waiting choice
         * is carried as the withdrawn draft; a preview started before the read continues with its own deadline.
         */
        private fun install(owner: SetupLease, digest: String, read: SavedLayout.Read?) {
            val prior = confirmation ?: retired
            val next = read?.let { adopted(prior, ArrangementContext(owner.epoch, digest), it) }
            unreadable = next == null
            if (read != null && next != null) {
                store = owner to read.store
                retired = null
                val waiting = local as? ArrangementState.Previewing
                local = ArrangementPreview.cancel(local).state
                confirmation = waiting?.let { continued(next, it) } ?: next
                if (rechecking) status = checked(next, read)
            }
            rechecking = false
        }

        /** Check again's answer: remembered only when the store now holds exactly the choice that was waiting. */
        private fun checked(next: ScreenArrangementConfirmation, read: SavedLayout.Read): RememberStatus {
            val chosen = next.withdrawn
            return if (chosen != null && read.settled.confirmed == chosen) RememberStatus.Remembered
            else RememberStatus.NotRemembered
        }
    }
}
