/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryFavoriteAction
import com.goldenageretro.persistence.LibraryFavoriteCommand
import com.goldenageretro.persistence.LibraryFavoriteResult
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteStart
import com.goldenageretro.persistence.LibraryFavorites
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The process-local Favorite execution owner (baseline 266). Main thread only, except the backend's admission callback,
 * which may arrive on any thread and is reconciled through an atomic phase. Durable records alone never recreate a
 * running handle: a restored or inspected job is never Running, and nothing here resumes, retries or rolls back by
 * itself. Only the explicit Add's own initial Resume and explicit controls are executed. An explicit Retire (baseline
 * 274) forgets one finished job's history: it is exclusive, never a run and never a grant, and a Retired outcome is only
 * reported, with no snapshot, refresh or follow-up action.
 */
internal object LibraryFavoriteWork {
    /**
     * The one exclusive run shown now: [operationId] is the request or, once admitted, the execution UUID; [jobId] is null
     * for a Start until it is recorded; [granted] only after the backend durably admitted the command; [handle] is the
     * actual coroutine. A Cancel never becomes the run; an Undo replaces the run only on its own admission.
     */
    data class Run(val operationId: UUID, val jobId: UUID?, val inputOwner: Any, val granted: Boolean, val handle: Job)

    /** One exact Start or control command, kept unchanged while its outcome is uncertain. */
    private class Request(val start: LibraryFavoriteStart? = null, val control: LibraryFavoriteCommand? = null) {
        val id: UUID get() = start?.operationId ?: checkNotNull(control).operationId
        /**
         * The job this request concerns when known before its outcome: a control's expected job. A Start's operation
         * UUID is its backend job ID, but it is reported as the job only once the Start is Recorded.
         */
        val jobId: UUID? get() = control?.expected?.jobId
        /** Set (main thread) once [submit] has its outcome, so a late admission bookkeeping step cannot settle it again. */
        var finished = false
    }

    private enum class Phase { PREPARING, ADMITTED, ABANDONED }

    /**
     * One launched unit of work for one explicit action: a Start (with its initial Resume), a control, or a read-only
     * resolution. [phase] moves once, from PREPARING to ADMITTED (the backend admitted its command) or ABANDONED (its
     * input owner was lost first), by compare-and-set, so input loss can never cancel an admitted command and a late
     * admission after abandonment grants nothing. [replaces] is the live run an exact Undo handoff would replace.
     * [exclusive] marks an explicit Retire (baseline 274): never admitted (no callback), so it stays PREPARING until it
     * ends, and while it exists no other Start, control or resolution is admitted.
     */
    private class Slot(val key: UUID, val inputOwner: Any, val ownsRun: Boolean, val replaces: Job?,
        val exclusive: Boolean = false) {
        val phase = AtomicReference(Phase.PREPARING)
        lateinit var handle: Job
        /** The request this slot submitted last (main thread). */
        var current: Request? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slots = mutableMapOf<UUID, Slot>()
    private var uncertain by mutableStateOf<Map<UUID, Request>>(emptyMap())
    var active by mutableStateOf<Run?>(null)
        private set
    var result by mutableStateOf<LibraryFavoriteResult?>(null)
        private set
    var resultJobId by mutableStateOf<UUID?>(null)
        private set
    /** True while any exact Start/control remains uncertain; only an explicit read-only [resolve] settles it. */
    val pending: Boolean get() = uncertain.isNotEmpty()
    /** The request whose outcome [result] reports: the one most recently submitted by an explicit action. */
    private var resultOwner: UUID? = null

    /** Running only for the actual live handle, durably granted, of exactly this job and execution. */
    fun isRunning(snapshot: LibraryFavoriteSnapshot): Boolean = active?.let {
        it.granted && it.handle.isActive && it.jobId == snapshot.jobId && it.operationId == snapshot.executionId
    } == true

    /**
     * The explicit Add: records the Start from the Ready [capture] (its generation/epoch; the backend validates current
     * authority), then, only while the original input still holds ([live]), its single initial Resume. Refused while
     * any run, preparation or uncertainty exists.
     */
    fun start(favorites: LibraryFavorites, capture: LibraryCapturedSnapshot, inputOwner: Any, live: () -> Boolean): Boolean {
        if (!live() || active?.handle?.isActive == true || pending || slots.isNotEmpty()) return false
        val begin = Request(start = LibraryFavoriteStart(UUID.randomUUID(), capture.generation, capture.epoch, capture))
        return launch(begin.id, null, inputOwner, live, ownsRun = true, replaces = null) { slot ->
            val started = submit(slot, begin) { favorites.start(checkNotNull(begin.start)) }
            if (started !is LibraryFavoriteResult.Recorded || started.superseded) return@launch
            val now = active
            if (now != null && now.handle === slot.handle) active = now.copy(jobId = started.snapshot.jobId)
            // Still the original Add: no restored record or resolution ever reaches this Resume.
            if (!live()) return@launch
            val resume = Request(control = LibraryFavoriteCommand(UUID.randomUUID(), started.snapshot,
                LibraryFavoriteAction.Resume))
            submit(slot, resume) {
                favorites.execute(checkNotNull(resume.control)) { snapshot -> admitted(slot, resume, snapshot) }
            }
        }
    }

    /**
     * An explicit Cancel, Resume, Undo, Resume Undo or Retire of [expected]. Cancel may run beside a live run. Undo may
     * hand off only from the live granted run of exactly this job and execution; otherwise everything but Cancel needs
     * no run, preparation or uncertainty. Retire (baseline 274) is exclusive and never runs: it needs no live or
     * preparing run, no other slot (a Cancel or resolution included) and no uncertain request; while it is in flight
     * nothing else, Cancel included, is admitted here. It never becomes [active], never passes an admission callback
     * and never grants execution. A refusal publishes Busy for that job without taking result ownership.
     */
    fun control(favorites: LibraryFavorites, expected: LibraryFavoriteSnapshot, action: LibraryFavoriteAction,
        inputOwner: Any, live: () -> Boolean): Boolean {
        if (!live()) return false
        val running = active?.takeIf { it.handle.isActive }
        val cancel = action == LibraryFavoriteAction.Cancel
        val retire = action == LibraryFavoriteAction.Retire
        val handoff = action == LibraryFavoriteAction.Undo && running != null && running.granted &&
            running.jobId == expected.jobId && running.operationId == expected.executionId
        val preparing = slots.values.count { it.phase.get() == Phase.PREPARING }
        val retiring = slots.values.any { it.exclusive }
        if (retiring || uncertain.size >= MAX_UNCERTAIN || preparing >= MAX_PREPARING ||
            retire && (pending || slots.isNotEmpty() || running != null) ||
            !cancel && (pending || preparing > 0 || running != null && !handoff)) {
            resultJobId = expected.jobId
            result = LibraryFavoriteResult.Busy
            return false
        }
        val request = Request(control = LibraryFavoriteCommand(UUID.randomUUID(), expected, action))
        if (retire) {
            // Non-running: no run descriptor, no admission callback, no grant. Input loss before the outcome cancels it
            // and keeps the exact request uncertain for a read-only resolve; a definite outcome settles it.
            return launch(request.id, expected.jobId, inputOwner, live, ownsRun = false, replaces = null, exclusive = true) { slot ->
                submit(slot, request) { favorites.execute(checkNotNull(request.control)) }
            }
        }
        return launch(request.id, expected.jobId, inputOwner, live, ownsRun = !cancel,
            replaces = running?.handle?.takeIf { handoff }) { slot ->
            submit(slot, request) {
                favorites.execute(checkNotNull(request.control)) { snapshot -> admitted(slot, request, snapshot) }
            }
        }
    }

    /**
     * Re-reads every retained uncertain request exactly, read-only: a Start through its full Start identity, a control
     * through its original command (an uncertain Retire through the backend's read-only retirement resolution, which can
     * answer Retired). Never executes, resumes, retires or reserves; NotRecorded is reported as it is, never as a
     * rollback. May run beside an admitted run; refused while anything is still preparing, an in-flight Retire included.
     * Input loss cancels it.
     */
    fun resolve(favorites: LibraryFavorites, inputOwner: Any, live: () -> Boolean): Boolean {
        if (!live() || !pending || slots.values.any { it.phase.get() == Phase.PREPARING }) return false
        val requests = uncertain.values.toList()
        return launch(UUID.randomUUID(), null, inputOwner, live, ownsRun = false, replaces = null) { slot ->
            for (request in requests) {
                if (!live()) break
                if (!uncertain.containsKey(request.id)) continue
                submit(slot, request) {
                    request.start?.let { favorites.resolve(it) } ?: favorites.resolve(checkNotNull(request.control))
                }
            }
        }
    }

    /** Input loss: cancels only still-preparing work of exactly [inputOwner]; an admitted command is never cancelled. */
    fun abandon(inputOwner: Any) {
        slots.values.toList().forEach { slot ->
            if (slot.inputOwner === inputOwner && slot.phase.compareAndSet(Phase.PREPARING, Phase.ABANDONED)) slot.handle.cancel()
        }
    }

    /**
     * Launches one slot. Its handle exists (lazily) before anything runs; a plain exclusive run is shown at once as an
     * ungranted [Run], while an Undo handoff keeps the old run shown until its own admission. Only this slot's own
     * completion clears its own descriptor and map entry, so an old finally can never clear a replacement.
     */
    private fun launch(key: UUID, jobId: UUID?, inputOwner: Any, live: () -> Boolean, ownsRun: Boolean, replaces: Job?,
        exclusive: Boolean = false, work: suspend (Slot) -> Unit): Boolean {
        val slot = Slot(key, inputOwner, ownsRun, replaces, exclusive)
        val handle = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (live()) work(slot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unexpected failure is not a negative acknowledgment: the exact request stays (or again becomes)
                // uncertain, also after a known admission, until an explicit read-only resolve.
                slot.current?.let { request ->
                    request.finished = true
                    uncertain = uncertain + (request.id to request)
                    if (resultOwner == request.id) { resultJobId = request.jobId ?: resultJobId; result = LibraryFavoriteResult.Unknown(request.id) }
                }
            } finally {
                if (slots[slot.key] === slot) slots.remove(slot.key)
                returnOwnership(slot)
            }
        }
        slot.handle = handle
        slots[key] = slot
        if (ownsRun && replaces == null) active = Run(key, jobId, inputOwner, false, handle)
        handle.invokeOnCompletion { onMain { if (active?.handle === handle) active = null } }
        handle.start()
        return true
    }

    /**
     * Submits [request] as this slot's current exact command and the newest result owner. It is uncertain from now until
     * a definite outcome. Unknown and exceptions keep it uncertain — also when the backend had already admitted it (the
     * run's later outcome is unacknowledged), in which case it is put back — so an explicit read-only [resolve] is offered
     * and new normal work waits for it. Cancellation keeps a not-yet-admitted request uncertain; cancellation after a
     * known admission leaves it settled and the job inspection-only, never resumed automatically.
     */
    private suspend fun submit(slot: Slot, request: Request, call: suspend () -> LibraryFavoriteResult): LibraryFavoriteResult {
        slot.current = request
        resultOwner = request.id
        resultJobId = request.jobId
        result = null
        uncertain = uncertain + (request.id to request)
        val outcome = try {
            call()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LibraryFavoriteResult.Unknown(request.id)
        }
        request.finished = true
        uncertain = if (outcome is LibraryFavoriteResult.Unknown) uncertain + (request.id to request) else uncertain - request.id
        if (resultOwner == request.id) {
            // Only a Recorded outcome supplies a snapshot's job. Every other outcome, Retired(jobId) and
            // RecoveryProtected included, is reported against this exact request's own job; no snapshot is reconstructed.
            resultJobId = (outcome as? LibraryFavoriteResult.Recorded)?.snapshot?.jobId ?: request.jobId
            result = outcome
        }
        return outcome
    }

    /**
     * The backend durably admitted [request] (root-verified: called after its admission transaction returns, before the
     * first step; never for Cancel). Wins only against a still-preparing slot; afterwards input loss cannot cancel it.
     * Its admission is then known, so it leaves the uncertain set (unless [submit] already finished it, e.g. Unknown,
     * which keeps it); an exclusive slot becomes the granted run, replacing the old run only for an exact Undo handoff.
     */
    private fun admitted(slot: Slot, request: Request, snapshot: LibraryFavoriteSnapshot) {
        if (!slot.phase.compareAndSet(Phase.PREPARING, Phase.ADMITTED)) return
        onMain {
            if (!request.finished) uncertain = uncertain - request.id
            if (!slot.ownsRun || !slot.handle.isActive) return@onMain
            val now = active
            if (now == null || now.handle === slot.handle || slot.replaces != null && now.handle === slot.replaces) {
                active = Run(request.id, snapshot.jobId, slot.inputOwner, true, slot.handle)
            }
        }
    }

    /**
     * A refused (never admitted) Undo handoff hands result ownership back to the old run if it is still the live run, so
     * that run's own later outcome is still reported; nothing else changes.
     */
    private fun returnOwnership(slot: Slot) {
        val old = slot.replaces ?: return
        if (slot.phase.get() == Phase.ADMITTED || resultOwner != slot.current?.id) return
        val now = active
        if (now != null && now.handle === old && old.isActive) resultOwner = now.operationId
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else scope.launch { block() }
    }

    /** Bounds: uncertain exact requests retained, and slots still preparing at once. */
    private const val MAX_UNCERTAIN = 3
    private const val MAX_PREPARING = 3
}
