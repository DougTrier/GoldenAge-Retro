/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryCaptureCursor
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibrarySelectionCommand
import com.goldenageretro.persistence.LibrarySelectionCopy
import com.goldenageretro.persistence.LibrarySelectionResult
import com.goldenageretro.persistence.LibrarySelectionSnapshot
import com.goldenageretro.persistence.LibraryShelf
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** A successful capture advances the store stamp. Keep its original input alive through the handoff. */
internal class LibraryCaptureRefresh(private val refresh: () -> Unit) {
    var pending by mutableStateOf(false)
        private set

    fun request() { pending = true }

    fun release(owner: Any, current: Any?, chooser: Any?, favorite: Any?) {
        if (!pending || current !== owner || chooser === owner || favorite === owner) return
        pending = false
        refresh()
    }
}

/** One exact query's durable draft. Its process-local action dies on Exit/navigation; committed targets remain. */
internal class LibrarySelectionOwner(
    val query: LibraryGameQuery,
    shelf: LibraryShelf,
    private val scope: CoroutineScope,
    private val refreshSelectionRead: () -> Unit,
    private val reportCaptureFailure: (Int) -> Unit,
) {
    val captureRefresh = LibraryCaptureRefresh(refreshSelectionRead)
    val context = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
    val drafts = shelf.selections()
    val captures = shelf.bulkCapture()
    var snapshot by mutableStateOf<LibrarySelectionSnapshot?>(null)
        private set
    var visible by mutableStateOf<Set<UUID>>(emptySet())
        private set
    var knownIds by mutableStateOf<List<UUID>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    private var actionNote by mutableStateOf<Int?>(null)
    private var readFailed by mutableStateOf(false)
    var note: Int?
        get() = if (readFailed && (actionNote == null || actionNote == R.string.selection266_retained)) {
            R.string.selection266_unavailable
        } else actionNote
        private set(value) { actionNote = value }
    var token by mutableStateOf(Any())
        private set
    var copied by mutableStateOf(0L)
        private set
    private var job: Job? = null
    private var actionTurn: Any? = null
    private var pendingEdit: LibrarySelectionCommand? = null
    private var pendingCopy: LibrarySelectionCopy? = null
    private var pendingCapture by mutableStateOf<LibraryCaptureCommand?>(null)
    /** A capture is in flight: retiring now stops it with nothing added (INV-425). */
    val capturing: Boolean get() = busy && pendingCapture != null
    private var retired = false
    private var readTurn: Any? = null
    val uncertain: Boolean get() = pendingEdit != null || pendingCopy != null || pendingCapture != null

    suspend fun refresh(ids: List<UUID>) {
        // The action publishes its own counts and rotates token on exit for a fresh read of the visible cards.
        if (retired || busy) return
        val turn=Any(); readTurn=turn
        try {
            val (read, checked) = drafts.readVisible(context, ids)
            val held = snapshot
            if (!retired && readTurn===turn && (held == null || read.generation != held.generation || read.epoch != held.epoch || read.revision >= held.revision)) {
                if(snapshot != read || visible != checked || knownIds != ids) token=Any()
                snapshot=read; visible=checked; knownIds=ids
                readFailed = false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if(!retired && readTurn===turn) unavailable() }
    }

    fun unavailable() {
        if (retired || readFailed) return
        knownIds = emptyList()
        readFailed = true
        token = Any()
    }

    fun edit(action: LibrarySelectionAction, game: LibraryGamePreview? = null, live: () -> Boolean) {
        val expected = snapshot ?: return
        if(busy || uncertain || retired || !live()) return
        if(game != null && game.gameId !in knownIds) return
        val command = LibrarySelectionCommand(UUID.randomUUID(),expected,action,game?.gameId,game?.identityLinkRevision)
        launchAction(live) {
            pendingEdit=command
            val result=drafts.edit(command)
            accept(result)
            if(result !is LibrarySelectionResult.Unknown) pendingEdit=null
        }
    }

    /** A Ready seal is passed to one current explicit consumer, never reconstructed from loaded cards. */
    fun capture(command: LibraryCaptureCommand, copyToDraft: Boolean, live: () -> Boolean,
        onReady: (LibraryCapturedSnapshot) -> Unit = {}) {
        if (busy || uncertain || retired || captureRefresh.pending || command.expected != snapshot || !live()) return
        launchAction(live, refreshAfter = copyToDraft) {
            copied = 0
            pendingCapture=command
            val result = captures.capture(command)
            if(result is LibraryCaptureResult.Unknown) { note=R.string.selection266_uncertain; return@launchAction }
            pendingCapture=null
            val sealed = (result as? LibraryCaptureResult.Recorded)?.snapshot
            if(sealed == null || sealed.state != LibraryCaptureState.Ready) {
                val failure = if (copyToDraft) R.string.batch_select_all_failed
                    else R.string.selection266_capture_failed
                note = failure
                if (!retired && live()) {
                    reportCaptureFailure(failure)
                    if (!copyToDraft) refreshSelectionRead()
                }
                return@launchAction
            }
            if (!copyToDraft && !retired) captureRefresh.request()
            if(!live() || retired) return@launchAction
            if(!copyToDraft) { onReady(sealed); return@launchAction }
            val use = captures.use(sealed) ?: run { note=R.string.selection266_unavailable; return@launchAction }
            try {
            var cursor: LibraryCaptureCursor? = null
            var copyingDraft=command.expected
            do {
                if(!live() || retired) return@launchAction
                val page = captures.page(sealed,cursor)
                if(!live() || retired) return@launchAction
                if(page.targets.isEmpty()) break
                val copy = LibrarySelectionCopy(UUID.randomUUID(),copyingDraft,sealed,cursor)
                pendingCopy=copy
                val result=drafts.copy(copy)
                val saved=accept(result)
                if(result !is LibrarySelectionResult.Unknown) pendingCopy=null
                if(!saved) return@launchAction
                copyingDraft=(result as LibrarySelectionResult.Durable).snapshot
                copied+=page.targets.size
                cursor=page.next
                yield()
            } while(cursor != null)
            note=R.string.selection266_retained
            onReady(sealed)
            } finally { use.close() }
        }
    }

    /** Explicit Retry only resolves its original uncertain command; it never resumes copying or scraping. */
    fun resolve(live: () -> Boolean) {
        if(busy || retired || !uncertain || !live()) return
        launchAction(live, refreshAfter = pendingCapture != null || pendingCopy != null) {
            pendingEdit?.let { val result=drafts.resolve(it); accept(result); if(result !is LibrarySelectionResult.Unknown)pendingEdit=null; return@launchAction }
            pendingCopy?.let { val result=drafts.resolve(it); accept(result); if(result !is LibrarySelectionResult.Unknown)pendingCopy=null; return@launchAction }
            pendingCapture?.let {
                if (captures.resolve(it) is LibraryCaptureResult.Unknown) {
                    note = R.string.selection266_uncertain
                } else {
                    pendingCapture = null
                    note = R.string.selection266_retained
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        knownIds = emptyList()
        token = Any()
        note = if (uncertain) R.string.selection_stopped_pending else R.string.selection266_retained
    }
    fun retire() { retired=true; stop() }

    private fun launchAction(live: () -> Boolean, refreshAfter: Boolean = false, action: suspend () -> Unit) {
        readTurn = null
        readFailed = false
        busy=true; token=Any(); note=null
        val turn=Any(); actionTurn=turn
        job=scope.launch {
            try { if(live() && !retired) action() }
            catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { if(!retired) note=if(uncertain)R.string.selection266_uncertain else R.string.selection266_unavailable }
            finally {
                if (!retired && actionTurn === turn) {
                    busy = false
                    job = null
                    actionTurn = null
                    token = Any()
                    // Even cancelled captures can advance the journal. Resolve uncertain operations first.
                    // A new action must still match the full stamp of the newly displayed view.
                    if (refreshAfter && !uncertain && live()) refreshSelectionRead()
                }
            }
        }
    }

    private fun accept(result: LibrarySelectionResult): Boolean {
        if(retired) return false
        when(result) {
            is LibrarySelectionResult.Durable -> { snapshot=result.snapshot; knownIds=emptyList(); token=Any(); return true }
            is LibrarySelectionResult.Conflict -> { snapshot=result.current; note=R.string.selection266_changed }
            is LibrarySelectionResult.Superseded -> { snapshot=result.current; note=R.string.selection266_changed }
            is LibrarySelectionResult.Unknown -> note=R.string.selection266_uncertain
            else -> note=R.string.selection266_not_saved
        }
        knownIds=emptyList(); token=Any()
        return false
    }
}
