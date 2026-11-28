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
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.goldenageretro.persistence.LibraryGenreFailure
import com.goldenageretro.persistence.LibraryGenreEditor
import com.goldenageretro.persistence.LibraryGenreOpen
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.LibraryGenreUnavailable
import com.goldenageretro.persistence.LibraryGenreView
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/** Why an editor cannot be displayed; fixed reasons contain no private values or exception text. */
internal enum class GenreUnavailable { GAME_CHANGED, STORAGE, RECOVERY_REQUIRED, TOO_MANY_UNFINISHED, DAMAGED_RECOVERY }

/** Loading is not an absent choice, and an unavailable editor never enables writes. */
internal sealed interface GenreOpenState {
    data object Loading : GenreOpenState
    data class Opened(val session: GenreSession) : GenreOpenState
    data class Unavailable(val reason: GenreUnavailable) : GenreOpenState
}

/** A single acknowledged action's semantic inverse, usable only at its actual current revision. */
internal class GenreUndo(val before: List<String>?, val after: List<String>?, val revision: Long) {
    fun matches(current: LibraryGenreView): Boolean = current.status == LibraryGenreStatus.KEPT &&
        current.durableRevision == revision && current.desired == after
}

/** The actual store state and any separately recovered, unacknowledged selection. */
internal data class GenreSessionView(val stored: LibraryGenreView, val recovered: GenreDraft?,
    val recoveryMatches: Boolean, val undo: GenreUndo?, val savedChoiceVisible: Boolean,
    val readFailure: LibraryGenreUnavailable?) {
    val desired: List<String>? get() = if (recovered != null) recovered.desired else stored.desired
    val mustReload: Boolean get() = readFailure != null || !recoveryMatches || stored.failure in setOf(
        LibraryGenreFailure.CONFLICT, LibraryGenreFailure.IDENTITY_CHANGED, LibraryGenreFailure.WRONG_GENERATION,
        LibraryGenreFailure.EXPIRED, LibraryGenreFailure.NOT_PUBLISHED, LibraryGenreFailure.CLOSED)
    val editable: Boolean get() = !mustReload
}

/**
 * One live editor and its UI intent (baseline141; INV-21/89–96/332), owned by [GenreWorkspace]. Calls and observation
 * run on Main; the existing store owns accepted writes. Closing observation cannot cancel them. Recovery is visibly
 * separate and never replayed; one Undo is bound to the latest actual acknowledgment, not an optimistic revision.
 */
internal class GenreSession(private val editor: LibraryGenreEditor, private val scope: CoroutineScope,
    recovered: GenreDraft?, private val changed: (GenreSession) -> Unit) {
    private var recovery = recovered
    private var undo: GenreUndo? = null
    private var inverse: GenreDraft? = null
    private var submitted: GenreDraft? = null
    private var showingSaved = false
    private var readFailure: LibraryGenreUnavailable? = null
    private var focusId = recovered?.focusId ?: GenreDraft.CLOSE
    private var firstId = recovered?.firstId ?: GenreDraft.CLOSE
    private var scrollOffset = recovered?.scrollOffset ?: 0
    private val shown = MutableStateFlow(project(editor.state.value))
    private val observer = scope.launch {
        editor.state.collect { publish() }
    }

    val state: StateFlow<GenreSessionView> = shown.asStateFlow()
    val identity get() = editor.identity
    val focusedGenre: String get() = focusId
    val navigation: GenreDraft? get() = GenreDraft.create(identity, editor.state.value.durableRevision,
        shown.value.desired, focusId, firstId, scrollOffset)

    /** Ordinary user action: freeze before submission, show no success until the actual core state confirms it. */
    fun choose(ids: Collection<String>?) {
        if (!shown.value.editable) return
        val before = editor.state.value
        val command = GenreDraft.create(identity, before.durableRevision, ids) ?: return
        val prior = if (before.status == LibraryGenreStatus.PENDING) before.desired else before.durable
        inverse = GenreDraft.create(identity, before.durableRevision, prior)
        submitted = command
        undo = null
        recovery = null
        showingSaved = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            editor.edit(command.desired)
            publish()
        }
    }

    /** Live failure retries exactly; recovered intent requires the same observed scope/base and an explicit action. */
    fun retry() {
        val restored = recovery
        if (restored != null) {
            if (restored.matches(identity, editor.state.value.durableRevision) && readFailure == null) {
                choose(restored.desired)
            }
        } else if (editor.state.value.status == LibraryGenreStatus.FAILED) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { editor.retry(); publish() }
        }
    }

    /** Exact retained receipt may repair a live unknown result; a read shows the durable base without losing intent. */
    fun checkSavedChoice() {
        scope.launch {
            if (recovery == null && editor.state.value.status == LibraryGenreStatus.FAILED) editor.reconcile()
            readFailure = editor.refresh()
            showingSaved = true
            publish()
        }
    }

    /** A semantic inverse is a new ordinary edit, only while its acknowledged revision and value are still current. */
    fun undo() {
        val target = undo ?: return
        val current = editor.state.value
        if (recovery != null || !target.matches(current)) return
        choose(target.before)
        // This scope offers one Undo, rather than silently turning it into a redo history.
        inverse = null
        undo = null
        publish()
    }

    /** Remember only a validated canonical navigation key and bounded scroll offset. */
    fun position(focus: String, first: String, offset: Int) {
        val valid = GenreDraft.create(identity, editor.state.value.durableRevision, shown.value.desired,
            focus, first, offset) ?: return
        focusId = valid.focusId
        firstId = valid.firstId
        scrollOffset = valid.scrollOffset
        changed(this)
    }

    /** Header and rows share this navigation authority; subsequent scrolling preserves the actual focus key. */
    fun focus(id: String) { position(id, firstId, scrollOffset) }

    /** A small recovery selection while unfinished; actual kept choices are already in the store. */
    fun snapshot(): GenreDraft? {
        val current = editor.state.value
        return recovery?.let {
            GenreDraft.create(it.identity, it.revision, it.desired, focusId, firstId, scrollOffset)
        } ?: if (current.status != LibraryGenreStatus.KEPT) {
            GenreDraft.create(identity, current.durableRevision, current.desired, focusId, firstId, scrollOffset)
        } else null
    }

    /** Detach observers/facade only; the shared store and its accepted work remain open. */
    fun close() { observer.cancel(); editor.close() }

    private fun publish() {
        val current = editor.state.value
        val asked = submitted
        val before = inverse
        val acknowledged = asked?.takeIf {
            current.status == LibraryGenreStatus.KEPT &&
                current.durableRevision > it.revision && current.desired == it.desired
        }
        if (recovery == null && acknowledged != null && before != null) {
            undo = GenreUndo(before.desired, acknowledged.desired, current.durableRevision)
            submitted = null
            inverse = null
        }
        val target = undo
        if (target != null && !target.matches(current)) undo = null
        shown.value = project(current)
        changed(this)
    }

    private fun project(current: LibraryGenreView): GenreSessionView = GenreSessionView(current, recovery,
        recovery?.matches(identity, current.durableRevision) ?: true, undo, showingSaved, readFailure)
}

/**
 * The activity's bounded genre workspace (baseline141; INV-21/90/96/199). At most eight active/unfinished targets,
 * with Android saved-state IDs only; no eviction of failed intent, polling, disk journal or second writer. Main owns
 * this UI state. Configuration recreation retains it; process recreation restores visibly unacknowledged intent.
 */
internal class GenreWorkspace(context: Context, private val saved: SavedStateHandle) : ViewModel() {
    private val editors = GenreEditorAccess(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slots = LinkedHashMap<UUID, Slot>()
    private val drafts = LinkedHashMap<UUID, GenreDraft>()
    private var damagedRecovery = false

    init {
        when (val restored = GenreRecovery.decode(saved.get<Any>(RECOVERY_KEY))) {
            is GenreRestore.Ready -> restored.drafts.forEach { drafts[it.identity.gameId] = it }
            GenreRestore.Unavailable -> damagedRecovery = true
        }
    }

    /** Acquire the current game, retaining previous unfinished intent and refusing a ninth target visibly. */
    fun acquire(gameId: UUID, link: Long, editable: Boolean): StateFlow<GenreOpenState> {
        val existing = slots[gameId]
        val targets = drafts.keys + slots.keys
        val refusal = when {
            damagedRecovery -> GenreUnavailable.DAMAGED_RECOVERY
            !editable || link < 1 -> GenreUnavailable.GAME_CHANGED
            existing != null && existing.link != link -> GenreUnavailable.GAME_CHANGED
            gameId !in targets && targets.size >= GenreRecovery.MAX_UNFINISHED -> GenreUnavailable.TOO_MANY_UNFINISHED
            else -> null
        }
        return when {
            refusal != null -> unavailable(refusal)
            existing != null -> { existing.viewers++; existing.output }
            else -> openSlot(gameId, link)
        }
    }

    private fun openSlot(gameId: UUID, link: Long): StateFlow<GenreOpenState> {
        val slot = Slot(link)
        slots[gameId] = slot
        slot.opening = scope.launch { open(gameId, slot) }
        return slot.output
    }

    /** Ordinary navigation: unfinished sessions stay; kept inactive ones can be released safely. */
    fun release(gameId: UUID, acquired: StateFlow<GenreOpenState>) {
        val slot = slots[gameId] ?: return
        if (slot.output !== acquired) return
        slot.viewers = (slot.viewers - 1).coerceAtLeast(0)
        if (slot.viewers == 0 && slot.session == null) {
            slot.opening?.cancel()
            slots.remove(gameId)
        } else retireIfKept(gameId, slot)
        persist()
    }

    /** Explicit recovery choice only; accepted pending work cannot be discarded by navigation. */
    fun discard(gameId: UUID): Boolean {
        val slot = slots[gameId]
        if (slot?.session?.state?.value?.stored?.status == LibraryGenreStatus.PENDING) return false
        slot?.opening?.cancel()
        slot?.session?.close()
        slots.remove(gameId)
        drafts.remove(gameId)
        persist()
        return true
    }

    /** Explicitly discard unreadable Android recovery input; durable genre rows are untouched. */
    fun discardUnreadableRecovery() {
        if (!damagedRecovery) return
        saved.remove<Any>(RECOVERY_KEY)
        damagedRecovery = false
    }

    override fun onCleared() {
        slots.values.forEach { it.session?.close() }
        scope.cancel()
        super.onCleared()
    }

    private suspend fun open(gameId: UUID, slot: Slot) {
        var unowned: LibraryGenreEditor? = null
        try {
            when (val result = editors.open(gameId, slot.link, UUID.randomUUID())) {
                is LibraryGenreOpen.Unavailable -> slot.state.value = GenreOpenState.Unavailable(reason(result.reason))
                is LibraryGenreOpen.Opened -> {
                    unowned = result.editor
                    coroutineContext.ensureActive()
                    if (slots[gameId] !== slot) return
                    val session = GenreSession(result.editor, scope, drafts[gameId], ::changed)
                    slot.session = session
                    unowned = null
                    slot.state.value = GenreOpenState.Opened(session)
                }
            }
        } finally {
            unowned?.close()
            slot.opening = null
        }
    }

    private fun changed(session: GenreSession) {
        val gameId = session.identity.gameId
        val slot = slots[gameId] ?: return
        if (slot.session !== session) return
        val draft = session.snapshot()
        if (draft == null) drafts.remove(gameId) else drafts[gameId] = draft
        retireIfKept(gameId, slot)
        persist()
    }

    private fun retireIfKept(gameId: UUID, slot: Slot) {
        val session = slot.session ?: return
        if (slot.viewers == 0 && session.snapshot() == null) {
            session.close()
            slots.remove(gameId)
            drafts.remove(gameId)
        }
    }

    private fun persist() {
        if (damagedRecovery) return
        val records = GenreRecovery.encode(drafts.values)
        if (records == null) {
            damagedRecovery = true
        } else {
            saved[RECOVERY_KEY] = records
        }
    }

    private class Slot(val link: Long) {
        val state = MutableStateFlow<GenreOpenState>(GenreOpenState.Loading)
        val output: StateFlow<GenreOpenState> = state.asStateFlow()
        var viewers = 1
        var session: GenreSession? = null
        var opening: Job? = null
    }

    companion object {
        internal const val RECOVERY_KEY = "genre-unfinished-v1"

        /** Activity saved-state owner, application Context only; no new runtime dependency or I/O test hook. */
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { GenreWorkspace(context.applicationContext, createSavedStateHandle()) }
        }

        private fun unavailable(reason: GenreUnavailable): StateFlow<GenreOpenState> =
            MutableStateFlow<GenreOpenState>(GenreOpenState.Unavailable(reason)).asStateFlow()

        private fun reason(reason: LibraryGenreUnavailable): GenreUnavailable = when (reason) {
            LibraryGenreUnavailable.IDENTITY_CHANGED, LibraryGenreUnavailable.INVALID -> GenreUnavailable.GAME_CHANGED
            LibraryGenreUnavailable.RECOVERY_REQUIRED -> GenreUnavailable.RECOVERY_REQUIRED
            else -> GenreUnavailable.STORAGE
        }
    }
}

/** Android editor opening owns application context; the activity ViewModel owns only UI sessions/recovery. */
private class GenreEditorAccess(context: Context) {
    private val app = context.applicationContext

    suspend fun open(gameId: UUID, link: Long, editorId: UUID): LibraryGenreOpen =
        LibraryGenreEditor.open(app, gameId, link, editorId)
}
