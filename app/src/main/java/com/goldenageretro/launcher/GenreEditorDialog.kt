/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.ViewModelProvider
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** Details' ordinary Genres action; its activity owner survives navigation and configuration changes. */
@Composable
internal fun GenreEntry(theme: Theme, game: LibraryGamePreview, allowed: () -> Boolean = { true },
    onVisibilityChanged: (Boolean) -> Unit = {}, entryOwner: Any? = null,
    openState: androidx.compose.runtime.MutableState<Boolean>? = null) {
    // [openState], when given, is the caller's own, held across a rebuild wherever the entry is laid out (INV-659).
    val saved = rememberSaveable(game.gameId.toString()) { mutableStateOf(false) }
    var open by (openState ?: saved)
    val owner = remember(game.gameId, game.identityLinkRevision, entryOwner) { Any() }
    val currentOwner by rememberUpdatedState(owner)
    val currentAllowed by rememberUpdatedState(allowed)
    val visibility by rememberUpdatedState(onVisibilityChanged)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    var started by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }
    var active by remember(owner) { mutableStateOf(true) }
    DisposableEffect(owner, lifecycle) {
        val capturedVisibility = onVisibilityChanged
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) started = true
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) started = false
        }
        lifecycle.addObserver(observer)
        onDispose {
            active = false
            lifecycle.removeObserver(observer)
            capturedVisibility(false)
        }
    }
    fun canOpen(): Boolean = active && owner === currentOwner && started && window.isWindowFocused && currentAllowed()
    val activity = LocalActivity.current as? ComponentActivity
    val app = LocalContext.current.applicationContext
    val workspace = remember(activity, app) {
        activity?.let { ViewModelProvider(it, GenreWorkspace.factory(app))[GenreWorkspace::class.java] }
    }
    val press = rememberOwnedPress(owner) {
        if (it === owner && game.editable && canOpen()) {
            open = true
            visibility(true)
        }
    }
    GenreControl(theme, R.string.genre_title, enabled = game.editable && allowed(), press = press) {}
    // Occupancy survives configuration restoration; the editor's existing lease/draft ownership remains unchanged.
    LaunchedEffect(open, owner) { visibility(open && workspace != null) }
    if (open && workspace != null) GenreEditorDialog(theme, game, workspace) {
        if (active && owner === currentOwner) {
            open = false
            visibility(false)
        }
    }
}

/** Full-screen editor, with a pinned Close target and a lease bound to this exact acquired flow (INV-19/21/51). */
@Composable
internal fun GenreEditorDialog(theme: Theme, game: LibraryGamePreview, workspace: GenreWorkspace, done: () -> Unit) {
    var reload by remember { mutableIntStateOf(0) }
    val acquired = remember(workspace, game.gameId, game.identityLinkRevision, game.editable, reload) {
        workspace.acquire(game.gameId, game.identityLinkRevision, game.editable)
    }
    DisposableEffect(workspace, game.gameId, acquired) {
        onDispose { workspace.release(game.gameId, acquired) }
    }
    val opened by acquired.collectAsState()
    val close = remember { FocusRequester() }
    val reloadGame = {
        if (workspace.discard(game.gameId)) reload++
    }
    val closeFocused: () -> Unit = { (opened as? GenreOpenState.Opened)?.session?.focus(GenreDraft.CLOSE) }
    CompanionDialog(done) {
        OwnedDialogInput()
        Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)).padding(theme.tight())
            .themedSurface(theme)
            .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            GenreHeader(theme, game.title.orEmpty(), close, done, closeFocused)
            when (val current = opened) {
                GenreOpenState.Loading -> Copy(stringResource(R.string.genre_loading), theme, color = ColorRole.MUTED)
                is GenreOpenState.Unavailable -> GenreUnavailableContent(theme, current.reason) {
                    if (current.reason == GenreUnavailable.DAMAGED_RECOVERY) workspace.discardUnreadableRecovery()
                    reloadGame()
                }
                is GenreOpenState.Opened -> GenreSessionContent(theme, current.session, done, reloadGame)
            }
        }
        LaunchedEffect(close) { close.requestFocus() }
    }
}

/**
 * Own this dialog's input callback only; delayed releases and late disposal cannot enter a replacement window. Shared by
 * the Genres and Edit details windows, so a controller press there means what it means everywhere (INV-321).
 */
@Composable
internal fun OwnedDialogInput() {
    val activity = LocalActivity.current as? MainActivity
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(activity, window) {
        val previous = window?.callback
        val installed = if (activity != null && previous != null) object : Window.Callback by previous {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = activity.dispatchControllerInput(event) {
                if (window.callback === this) previous.dispatchKeyEvent(it) else true
            }
        } else null
        if (window != null && installed != null) window.callback = installed
        onDispose {
            if (window != null && installed != null && window.callback === installed) window.callback = previous
        }
    }
}

/** Close remains composed in loading, failure and scrolling states; essential long title wraps independently. */
@Composable
private fun GenreHeader(theme: Theme, title: String, close: FocusRequester,
    done: () -> Unit, closeFocused: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Copy(stringResource(R.string.genre_title), theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
            Copy(title, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
        }
        GenreControl(theme, R.string.view_close,
            modifier = Modifier.focusRequester(close).testTag("genre-close")
                .onFocusChanged { if (it.isFocused) closeFocused() }, action = done)
    }
}

/** One actual store view, with recovered intent and durable base visibly separate; no Save or lifecycle flush. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.GenreSessionContent(theme: Theme, session: GenreSession,
    done: () -> Unit, reload: () -> Unit) {
    val view by session.state.collectAsState()
    val navigation = remember(session) { session.navigation }
    val labels by rememberGenreSqlLabels()
    val first = GenreLabels.rows.indexOfFirst { it.id == navigation?.firstId }.coerceAtLeast(0)
    val list = rememberLazyListState(first, navigation?.scrollOffset ?: 0)
    Copy(stringResource(R.string.genre_auto_save), theme, MetricRole.CAPTION, ColorRole.MUTED)
    GenreChoices(theme, session, list, Modifier.weight(1f), labels = labels)
    val inherited = view.desired == null && !view.mustReload && view.stored.status == LibraryGenreStatus.KEPT
    val context = LocalContext.current.applicationContext
    val observedGenres by key(session, inherited, view.stored.durableRevision) {
        produceState<Set<String>?>(null) {
            if (inherited) value = resultOrNull {
                checkNotNull(LibraryBackgroundWork.run {
                    withContext(Dispatchers.IO) {
                        LibraryEffectiveGenreSearchInput.genresOf(context, session.identity.gameId,
                            session.identity.identityLinkRevision)
                    }
                })
            }
        }
    }
    GenreStatus(theme, view, labels, observedGenres.takeIf { inherited })
    GenreRecoveryActions(theme, session, view, reload)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        GenreControl(theme, R.string.genre_undo, enabled = view.undo != null, action = session::undo)
        GenreControl(theme, R.string.genre_none, enabled = view.editable) { session.choose(emptyList()) }
        GenreControl(theme, R.string.genre_metadata, enabled = view.editable) { session.choose(null) }
        GenreControl(theme, R.string.genre_done, action = done)
    }
}

/** Virtualized canonical rows; checked state has one source, and stable IDs bind focus across reordering. */
@Composable
internal fun GenreChoices(theme: Theme, session: GenreSession, list: LazyListState, modifier: Modifier = Modifier,
    rows: List<GenreLabel> = GenreLabels.rows, labels: GenreSqlLabels? = null) {
    val view by session.state.collectAsState()
    val restoreId = remember(session) { session.navigation?.focusId }
    val restoredFocus = remember(session) { FocusRequester() }
    LazyColumn(modifier.fillMaxWidth().testTag("genre-list"), state = list,
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        items(rows, key = { it.id }) { row ->
            val focus = Modifier.onFocusChanged { if (it.isFocused) session.focus(row.id) }
                .then(if (row.id == restoreId) Modifier.focusRequester(restoredFocus) else Modifier)
            GenreChoice(theme, row, row.id in view.desired.orEmpty(), view.editable,
                modifier = focus,
                label = labels?.label(LocalResources.current, row.id) ?: stringResource(row.resource)) { checked ->
                val wanted = view.desired.orEmpty().toMutableSet()
                if (checked) wanted.add(row.id) else wanted.remove(row.id)
                session.choose(wanted)
            }
        }
    }
    LaunchedEffect(session) {
        // Lazy placement binds the saved visible row; an absent/offscreen target keeps the pinned Close fallback.
        withFrameNanos { }
        if (list.layoutInfo.visibleItemsInfo.any { it.key == restoreId }) restoredFocus.requestFocus()
    }
    LaunchedEffect(session, rows) {
        snapshotFlow { Triple(session.focusedGenre, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }
            .collect { (focus, index, offset) ->
                session.position(focus, rows.getOrNull(index)?.id ?: GenreDraft.CLOSE,
                    offset.coerceAtMost(GenreDraft.MAX_OFFSET))
        }
    }
}

/** A real checkbox semantic target at the theme action size, with an indented child and visible controller focus. */
@Composable
private fun GenreChoice(theme: Theme, row: GenreLabel, checked: Boolean, enabled: Boolean,
    modifier: Modifier, label: String, change: (Boolean) -> Unit) {
    var hasFocus by remember(row.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.tight())
    val outline = if (hasFocus) ColorRole.FOCUS else ColorRole.INSET
    val color = when {
        !enabled -> ColorRole.MUTED
        checked -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    val textColor = if (enabled) ColorRole.TEXT else ColorRole.MUTED
    val indentation = if (row.parent != null) theme.metric(MetricRole.GAP).dp else 0.dp
    Row(modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(ColorRole.INSET), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(outline), shape)
        .testTag("genre-${row.id}").onFocusChanged { hasFocus = it.isFocused }
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change)
        .padding(horizontal = theme.tight(), vertical = (theme.metric(MetricRole.GAP) * 0.25f).dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
        Box(Modifier.clearAndSetSemantics { }) { Copy(if (checked) "☑" else "☐", theme, color = color) }
        Column(Modifier.weight(1f).padding(start = indentation)) {
            Copy(label, theme, color = textColor)
        }
    }
}

/** Resource-backed saving and recovery copy follows acknowledgment, never equality of a restored selection. */
@Composable
private fun GenreStatus(theme: Theme, view: GenreSessionView, labels: GenreSqlLabels, observedGenres: Set<String>?) {
    val text = when {
        view.mustReload -> R.string.genre_conflict
        view.recovered != null -> R.string.genre_recovered
        view.stored.status == LibraryGenreStatus.PENDING -> R.string.genre_saving
        view.stored.status == LibraryGenreStatus.FAILED -> R.string.genre_not_saved
        view.stored.durableKnown -> R.string.genre_saved
        else -> R.string.genre_initial
    }
    Copy(stringResource(text), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    if (view.desired == null) {
        val message = if (observedGenres.isNullOrEmpty()) stringResource(R.string.genre_metadata_hint)
            else stringResource(R.string.genre_inherited_value,
                GenreLabels.choice(LocalResources.current, observedGenres.sorted(), labels))
        Copy(message, theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    if (view.savedChoiceVisible) Copy(stringResource(R.string.genre_actual_saved,
        GenreLabels.choice(LocalResources.current, view.stored.durable, labels)), theme,
        MetricRole.CAPTION, ColorRole.MUTED)
}

/** Explicit recovery routes preserve intent; a foreign scope is never silently rebased or automatically retried. */
@Composable
private fun GenreRecoveryActions(theme: Theme, session: GenreSession, view: GenreSessionView, reload: () -> Unit) {
    if (view.recovered == null && view.stored.status != LibraryGenreStatus.FAILED && !view.mustReload) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        if (view.mustReload) GenreControl(theme, R.string.genre_discard_reload, action = reload)
        else GenreControl(theme, R.string.genre_retry, action = session::retry)
        GenreControl(theme, R.string.genre_check_saved, action = session::checkSavedChoice)
    }
}

/** Fixed unavailable reasons contain no exception text, private path or false empty-library result. */
@Composable
private fun GenreUnavailableContent(theme: Theme, reason: GenreUnavailable, reload: () -> Unit) {
    val message = when (reason) {
        GenreUnavailable.GAME_CHANGED -> R.string.genre_game_changed
        GenreUnavailable.STORAGE -> R.string.genre_storage_unavailable
        GenreUnavailable.RECOVERY_REQUIRED -> R.string.genre_recovery_required
        GenreUnavailable.TOO_MANY_UNFINISHED -> R.string.genre_capacity
        GenreUnavailable.DAMAGED_RECOVERY -> R.string.genre_damaged_recovery
    }
    Copy(stringResource(message), theme, color = ColorRole.MUTED)
    if (reason == GenreUnavailable.DAMAGED_RECOVERY) {
        GenreControl(theme, R.string.genre_discard_recovery, action = reload)
    }
}

/** Shared editor action styling comes entirely from the bundled/imported theme roles, including disabled and focus. */
@Composable
private fun GenreControl(theme: Theme, label: Int, modifier: Modifier = Modifier,
    enabled: Boolean = true, press: OwnedPress? = null, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.tight())
    val color = if (!enabled) ColorRole.MUTED else if (focused) ColorRole.FOCUS else ColorRole.TEXT
    Row(modifier.defaultMinSize(minWidth = theme.metric(MetricRole.ACTION).dp,
        minHeight = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(if (enabled) ColorRole.INSET else ColorRole.SURFACE), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp,
            theme.ink(if (focused) ColorRole.FOCUS else ColorRole.SURFACE), shape)
        .onFocusChanged { focused = it.isFocused }
        .then(if (press != null && enabled) Modifier.ownedPress(press, Role.Button) else
            Modifier.clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClick = action))
        .padding(horizontal = theme.tight()), verticalAlignment = Alignment.CenterVertically) {
        Copy(stringResource(label), theme, color = color)
    }
}
