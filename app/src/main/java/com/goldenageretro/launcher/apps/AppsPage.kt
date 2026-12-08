/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.LocalThorDeckBus
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.TalkQuestion
import com.goldenageretro.launcher.ThorAppsDeckState
import com.goldenageretro.launcher.asking
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.primaryFocus
import com.goldenageretro.launcher.rememberTalkHold
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.goldenageretro.launcher.GamepadHintBar
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.IconPacks

/** The Apps grid's test tag. */
internal const val APPS_GRID = "apps-grid"
internal const val APPS_ACTIONS = "apps-actions"

/** Below this window height, in dp, the Apps page keeps its actions on one scrolling line (INV-658). */
internal const val SHORT_WINDOW_DP = 480f

/** Whether a window this tall keeps the Apps page's actions on one line: a phone sideways is about 410 dp. */
internal fun oneLineActions(windowHeightDp: Float): Boolean = windowHeightDp < SHORT_WINDOW_DP

/**
 * The Apps page (IMPLEMENTATION-BASELINE-54, approved design `apps-approved.png`; INV-191; baseline 244): every app
 * with
 * a launcher icon, in glass tiles with the app's own Android icon and name, A to Z, over the theme's backdrop. A or a
 * touch opens an app; holding Y and saying "open <app>" opens it by voice when exactly one app matches. New, updated
 * and
 * removed apps follow while the page is open; Refresh reads again on request. The page says when the list is loading,
 * may be incomplete, could not be read or could not be refreshed, and never shows "no apps" for a failed read. The list
 * scrolls, as games do; the rest of the page does not (INV-175). App sources (baseline 257) opens a dialog that hands
 * one
 * reviewed HTTPS source address to the official Obtainium app; while it is open it owns input, and nothing is
 * installed,
 * saved or launched here.
 *
 * App actions (baseline 258): X released on a tile (or Menu, a TalkBack action, or choosing a tile after the header's
 * App
 * actions) opens Open, App info and Close for that exact activity and profile; Android's own App info screen decides
 * what can be changed or removed. Open Android home screen lists the other Home screens Android shows Goldenage on this
 * profile for an explicit choice, and Change default launcher asks Android for its own Home settings. Every dialog
 * shares
 * one modal authority. Tiles show Android's profile-badged name and icon when they can be read (258 C2), else the app's
 * own name and its initial; the app's own name stays what voice matches.
 *
 * Ownership: the package callback belongs to this page; when it leaves, the callback's authority is retired first and
 * then it is unregistered (an ordinary refusal to unregister never crashes the page). Each read runs off the main
 * thread
 * in an effect keyed on the latest change, so a newer change or leaving the page cancels an older read and only the
 * latest result is shown. A complete or partial read replaces the tiles with what it could read (a partial one says
 * so); a read that fails as a whole keeps the previous tiles. The list is read again when the screen starts after a
 * stop. There is no per-package bookkeeping, polling, retry loop or app-wide service.
 */
@Composable
internal fun AppsPage(theme: Theme) {
    val context = LocalContext.current
    val installed = remember { InstalledApps(context) }
    AppsPage(theme, installed)
}

/**
 * The same Apps page over [installed] (baseline 388): every behaviour above, unchanged. Production always passes the
 * normal [InstalledApps] the entry above remembers; only a qualification test supplies one whose Android calls carry a
 * labelled injected failure.
 */
@Composable
internal fun AppsPage(theme: Theme, installed: InstalledApps) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // One revision for the list and the icons: every package change and every Refresh reads again, and shown tiles
    // reload
    // their icon, so an updated app's new art appears even when its name, activity and profile are unchanged.
    var refreshes by remember { mutableIntStateOf(0) }
    var live by remember { mutableStateOf(true) }
    DisposableEffect(installed) {
        val stop = installed.watch { refreshes++ }
        live = stop != null
        onDispose { stop?.invoke() }
    }
    // Which dialog was open, saved with the screen ("sources", "home", or "actions:" and the app's component): after
    // Android rebuilds the screen (a rotation) it opens again through its own path, never the old dialog (INV-659).
    val reopen = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // Who owns input (baseline 258, INV-869): the page's one active dialog, memory only (while one is open it owns
    // input: no app opens, nothing refreshes on request and no microphone starts underneath it); the occurrence of the
    // list shown, replaced whenever a complete or partial read replaces the apps, so no tile callback or App actions
    // request rendered for an older list can act on a newer one (258 C2; a failed read keeps the tiles and the
    // occurrence); the press epoch, which advances on stop, any dialog opening and list replacement, so an X/Menu press
    // armed before it never acts; and where focus may return when a dialog closes, with the list occurrence it was
    // recorded under.
    val input = remember(reopen) { AppsPageInput(reopen) }
    val modal by input::modal
    val occurrence by input::occurrence
    val pressEpoch by input::pressEpoch
    val returnTo by input::returnTo
    val isRebuilding = com.goldenageretro.launcher.rebuilding()
    var view by remember { mutableStateOf(AppsView.LOADING) }
    LaunchedEffect(installed, refreshes) {
        val read = withContext(Dispatchers.IO) { installed.read() }
        val next = view.after(read)
        if (next.apps !== view.apps) {
            val replaced = input.listReplaced()
            (modal as? AppsModal.Actions)?.modal?.let { it.listChanged(replaced,
                next.apps?.contains(it.entry) == true) }
        }
        view = next
    }
    var message by remember { mutableStateOf<String?>(null) }
    // The page's own known lifecycle owner, supplied by Compose (257 C2), and whether this page is still composed: a
    // person's action is admitted only while both say the page is live in the foreground; unknown fails closed.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val alive = remember { AliveFlag() }
    DisposableEffect(alive) { onDispose { alive.value = false } }
    fun foreground(): Boolean = alive.value && liveStarted(lifecycle)
    fun listed(entry: AppEntry): Boolean = view.apps?.contains(entry) == true
    // A tile, voice or menu request acts only for the list occurrence it was rendered or matched under, the same entry
    // still listed in it, no dialog and a live foreground page (258 C2): an equal entry in a newer list never counts.
    fun current(entry: AppEntry, rendered: Any, renderedEpoch: Int): Boolean =
        input.admits(rendered, renderedEpoch) && listed(entry) && foreground()
    fun open(entry: AppEntry, rendered: Any, renderedEpoch: Int) {
        if (!current(entry, rendered, renderedEpoch)) return
        message = if (installed.open(entry)) null else resources.getString(R.string.apps_open_failed, entry.label)
    }
    // A person's Refresh; package-change and return-to-screen reads still follow by themselves.
    fun refresh() { if (modal == null && foreground()) refreshes++ }
    // Hold Y and say "open <app>": the same talk session as game search; the words are matched to the apps shown, and
    // several equally good matches (one app in two profiles, or two activities) ask for a tile instead of picking one.
    // The shared hold's live predicate fences every press route centrally, unhandled Y included (baseline 257).
    val voice = rememberTalkHold(enabled = { modal == null && foreground() }) { heard ->
        if (modal != null || !foreground()) return@rememberTalkHold
        // Matched against the list shown now, so the occurrence that list belongs to is the current one.
        val matchedUnder = occurrence
        when (val spoken = InstalledApps.match(heard, view.apps.orEmpty())) {
            is SpokenApp.Unique -> open(spoken.entry, matchedUnder, pressEpoch)
            is SpokenApp.Ambiguous -> { message = resources.getString(R.string.apps_ambiguous, heard) }
            SpokenApp.None -> { message = resources.getString(R.string.apps_not_heard, heard) }
        }
    }
    val talk = voice.controller.talk
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val iconPx = with(LocalDensity.current) { ICON.roundToPx() }
    val allApps = view.apps
    val categories = AppCategory.entries
    var activeCategory by remember { mutableStateOf(AppCategory.ALL) }
    var focusedApp by remember { mutableStateOf<AppEntry?>(null) }
    val apps = remember(allApps, activeCategory) {
        if (allApps == null || activeCategory == AppCategory.ALL) allApps
        else allApps.filter { classifyAppCategory(it) == activeCategory }
    }
    val bridge = remember { ObtainiumBridge(context) }
    val management = remember { AppManagement(context) }
    val scope = rememberCoroutineScope()
    // One grid state for the page, kept while loading, a question or an empty list replaces the grid for a moment.
    val grid = rememberLazyGridState()
    val windowInfo = LocalWindowInfo.current
    // Focus targets, attached directly to their actions; the tile one only to the tile App actions was opened from.
    val sources = remember { FocusRequester() }
    val manage = remember { FocusRequester() }
    val homeControl = remember { FocusRequester() }
    val tileFocus = remember { FocusRequester() }
    var focusTileKey by remember { mutableStateOf<String?>(null) }
    // The header's App actions: the next tile chosen opens its actions instead of the app (touch and assistive focus).
    var choosing by input::choosing
    BackHandler(enabled = choosing && modal == null) { choosing = false }

    // A dialog takes input at once (baseline 258): the microphone closes, any older dialog and its unsent work retire,
    // armed presses and pending focus returns end, choosing ends, and the new dialog begins; only from a live
    // foreground page with no dialog open.
    fun takeInput(next: AppsModal, from: FocusReturn): Boolean {
        if (modal != null || !foreground()) return false
        voice.controller.cancel()
        input.take(next, from)
        return true
    }
    fun closeModal(which: AppsModal) {
        input.close(which, isRebuilding())
    }
    fun openSources() {
        val opened = takeInput(AppsModal.Sources(ObtainiumModal()), FocusReturn.Control(sources))
        if (opened) input.remember(AppsReopen.Sources)
    }
    fun actionsFor(entry: AppEntry) {
        val key = tileKey(entry)
        if (takeInput(AppsModal.Actions(AppActionsModal(entry, occurrence)), FocusReturn.Tile(key))) {
            focusTileKey = key; input.remember(AppsReopen.Actions(entry.component.flattenToString()))
        }
    }
    fun openActions(entry: AppEntry, rendered: Any, renderedEpoch: Int) {
        if (!current(entry, rendered, renderedEpoch)) return
        actionsFor(entry)
    }
    fun openHomeChooser() {
        val home = HomeModal()
        if (takeInput(AppsModal.Home(home), FocusReturn.Control(homeControl))) {
            input.remember(AppsReopen.Home); readHomes(home, management, scope, ::foreground)
        }
    }
    // After a rebuild, the dialog that was open opens again once the apps are read and the page is in front (INV-659).
    LaunchedEffect(reopen.value, apps) {
        val wanted = input.reopenWanted ?: return@LaunchedEffect
        if (modal != null || !foreground()) return@LaunchedEffect
        when (wanted) {
            AppsReopen.Sources -> openSources()
            AppsReopen.Home -> openHomeChooser()
            is AppsReopen.Actions -> apps?.firstOrNull { it.component.flattenToString() == wanted.component }
                ?.let(::actionsFor) ?: run { if (apps != null) input.forgetReopen() }
        }
    }
    // Android's own Home settings, from the page: a separate explicit action; the answer is said, never a role change.
    fun homeSettings() {
        if (modal != null || !foreground()) return
        message = resources.getString(outcomeText(management.homeSettings()))
    }
    // Leaving the screen retires a dialog's unsent work, armed presses and pending focus returns; nothing resumes or
    // retries on return. The list is read again when the screen starts after a stop, so apps changed meanwhile (also in
    // App info) appear as they actually are.
    val resumeRead = remember { AliveFlag().also { it.value = false } }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                input.stop()
                resumeRead.value = true
            }
            if (event == Lifecycle.Event.ON_START && resumeRead.value) { resumeRead.value = false; refreshes++ }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) { onDispose { modal?.retire() } }
    // A closed dialog's focus goes back only to its still-current origin (258 C2), once the page owns input again: no
    // dialog, a live foreground page and actual window focus, all observed within one bounded wait. A still-listed tile
    // scrolled out of view is brought into view once and focused only when that exact tile is laid out under the same
    // list occurrence. A stop, a dialog, a list replacement, leaving the page or a newer token cancels it; timing out
    // moves nothing.
    LaunchedEffect(returnTo) {
        val token = returnTo ?: return@LaunchedEffect
        fun live(): Boolean = input.returnLive(token) && foreground() && windowInfo.isWindowFocused
        withTimeoutOrNull(FOCUS_WAIT_MS) {
            snapshotFlow { input.returnLive(token) && windowInfo.isWindowFocused }
                .first { it }
            if (!live()) return@withTimeoutOrNull
            when (val target = token.target) {
                is FocusReturn.Control -> focusIfPossible(target.requester)
                is FocusReturn.Tile -> {
                    val index = view.apps?.indexOfFirst { tileKey(it) == target.key } ?: -1
                    if (index < 0 || focusTileKey != target.key) return@withTimeoutOrNull
                    if (grid.layoutInfo.visibleItemsInfo.none { it.key == target.key }) grid.scrollToItem(index)
                    snapshotFlow { live() &&
                        grid.layoutInfo.visibleItemsInfo.any { it.key == target.key } }.first { it }
                    // Its requester attaches with the tile's composition; one frame lets that settle.
                    withFrameNanos { }
                    if (live()) focusIfPossible(tileFocus)
                }
            }
        }
        input.returned(token)
    }

    val deckBus = LocalThorDeckBus.current
    val highlightedApp = focusedApp?.takeIf { apps?.contains(it) == true } ?: apps?.firstOrNull()
    val categoryLabels = categories.map { resources.getString(it.labelRes) }
    val activeCategoryLabel = resources.getString(activeCategory.labelRes)
    SideEffect {
        deckBus?.apps = ThorAppsDeckState(
            totalCount = allApps?.size ?: 0,
            activeCategory = activeCategoryLabel,
            categories = categoryLabels,
            focusedAppName = highlightedApp?.label,
            onSelectCategory = { picked ->
                val idx = categoryLabels.indexOf(picked)
                if (idx >= 0) activeCategory = categories[idx]
            },
            onOpenFocused = highlightedApp?.let { entry -> { open(entry, occurrence, pressEpoch) } },
            onInfoFocused = highlightedApp?.let { entry -> { openActions(entry, occurrence, pressEpoch) } },
            onRefresh = { refresh() },
            onOpenSources = { openSources() },
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.apps = null } }
    Column(Modifier.fillMaxSize().pointerInput(Unit) {
        // A new touch retires an outstanding focus return without consuming the person's gesture.
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.pressed && !it.previousPressed }) input.inputArrived()
            }
        }
    }.onPreviewKeyEvent { event ->
        // New page input always wins over a delayed dialog focus return.
        if (event.type == KeyEventType.KeyDown) input.inputArrived()
        // Y held anywhere on the page talks, as the hint says; no control on the page uses Y. While a dialog owns
        // input,
        // Y does nothing here (its window takes keys; this is the fence for any that arrive).
        if (event.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_Y) return@onPreviewKeyEvent false
        if (modal != null) return@onPreviewKeyEvent true
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) voice.down()
        if (event.type == KeyEventType.KeyUp) voice.controller.release()
        true
    }.padding(horizontal = SIDE), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // One line when it fits; on a small screen or with large text the parts wrap whole onto further lines. In a
        // short
        // window (a phone turned sideways) they stay on one line that scrolls sideways, so the apps keep the height
        // (INV-658: on a phone in landscape the wrapped actions left the grid a sliver).
        val title: @Composable () -> Unit = {
            Copy(stringResource(R.string.apps_title), theme, color = ColorRole.ACCENT, weight = 600, maxLines = 1)
        }
        val count: @Composable () -> Unit = {
            apps?.let { Copy(pluralStringResource(R.plurals.apps_count, it.size, numbers.format(it.size)), theme,
                MetricRole.CAPTION,
                ColorRole.MUTED, maxLines = 1) }
        }
        val windowHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
            androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp()
        }
        // The page's actions in one dropdown, so none sits off the edge to scroll to (baseline 1148, INV-837; Doug,
        // 2026-11-05). Focus that returned to an action after its dialog now returns to the dropdown's button.
        val menuItems = listOf(
            // App actions: choose a tile to manage it, by touch or assistive focus as well as by X.
            AppsMenuItem(stringResource(R.string.apps_actions_choose),
                stringResource(R.string.apps_actions_choose_name)) {
                if (modal == null && foreground() && !apps.isNullOrEmpty()) choosing = !choosing
            },
            // App sources: send one app's source address to Obtainium for review (baseline 257).
            AppsMenuItem(stringResource(R.string.apps_sources),
                stringResource(R.string.apps_sources_name)) { openSources() },
            // Leave Goldenage for another Home screen the person chooses; and Android's own default-launcher settings.
            AppsMenuItem(stringResource(R.string.apps_home_open)) { openHomeChooser() },
            AppsMenuItem(stringResource(R.string.apps_home_settings)) { homeSettings() })
        val actions: @Composable () -> Unit = {
            AppsActionsDropdown(theme, menuItems, Modifier.focusRequester(manage).focusRequester(sources)
                .focusRequester(homeControl))
            // Refresh stays a button of its own: the page's warnings say "Choose Refresh", and it is the first control
            // when there are no tiles to land on (INV-837 keeps the D-pad route the earlier tests prove).
            Action(stringResource(R.string.apps_refresh), theme, primary = apps.isNullOrEmpty(),
                compact = true) { refresh() }
        }
        if (oneLineActions(windowHeight.value)) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .testTag(APPS_ACTIONS), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            title(); count(); actions()
        } else FlowRow(Modifier.fillMaxWidth().defaultMinSize(minHeight = 32.dp).testTag(APPS_ACTIONS),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            title(); Spacer(Modifier.weight(1f)); count(); actions()
        }
        if (choosing) FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Copy(stringResource(R.string.apps_actions_choosing), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            Action(stringResource(R.string.apps_actions_done), theme, compact = true) { choosing = false }
        }
        val listening = talk is TalkState.Listening || talk is TalkState.Finishing
        (if (listening) resources.getString(R.string.browser_listening) else message)?.let {
            Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
        }
        statusText(view.status, live)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED,
            maxLines = 2) }
        if (!allApps.isNullOrEmpty() && !oneLineActions(windowHeight.value)) {
            FlowRow(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                categories.forEach { cat ->
                    Action(stringResource(cat.labelRes), theme, compact = true, primary = cat == activeCategory) {
                        activeCategory = cat
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            when {
                talk.asking() -> Column(Modifier.fillMaxSize().background(theme.glass(),
                    RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                    .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TalkQuestion(theme, talk, voice.controller, voice.allow)
                }
                apps == null -> Copy(stringResource(if (view.status == AppsStatus.Unavailable) R.string.apps_unavailable
                    else R.string.apps_loading), theme, color = ColorRole.MUTED)
                apps.isEmpty() -> Copy(stringResource(if (view.status == AppsStatus.Complete) R.string.apps_none
                    else R.string.apps_none_readable), theme, color = ColorRole.MUTED)
                else -> LazyVerticalGrid(GridCells.Adaptive(TILE_MIN), Modifier.fillMaxSize().testTag(APPS_GRID),
                    state = grid,
                    contentPadding = PaddingValues(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(apps, key = { _, app -> tileKey(app) }) { index, app ->
                        // The occurrence this tile is rendered under; its callbacks act only while it is still current.
                        val rendered = occurrence
                        val renderedEpoch = pressEpoch
                        AppTile(theme, app, management, iconPx, refreshes, primary = index == 0, rendered = rendered,
                            focus = tileFocus.takeIf { tileKey(app) == focusTileKey }, epoch = { pressEpoch },
                            onFocused = { focusedApp = app },
                            onActions = { openActions(app, rendered, renderedEpoch) }) {
                            focusedApp = app
                            if (choosing) openActions(app, rendered, renderedEpoch) else open(app, rendered,
                                renderedEpoch)
                        }
                    }
                }
            }
        }
        GamepadHintBar(theme, stringResource(R.string.apps_hint_actions))
    }
    // The App actions title's badged name, read for exactly the dialog shown and used only with it (258 C2).
    val actionsModal = (modal as? AppsModal.Actions)?.modal
    val actionsLabel by produceState<Pair<AppActionsModal, String?>?>(null, actionsModal) {
        value = null
        val shown = actionsModal ?: return@produceState
        value = shown to presentationOrNull { management.label(shown.entry) }
    }
    when (val current = modal) {
        is AppsModal.Sources -> ObtainiumSourcesDialog(theme, current.modal,
            // Each callback acts only for this exact live opening on a live foreground page (257 C2); Close always
            // ends it.
            onSend = { if (modal === current && foreground()) sendToObtainium(current.modal, bridge, scope,
                ::foreground) },
            onWebsite = {
                if (modal === current && current.modal.pending == null &&
                    foreground()) current.modal.website(bridge.openWebsite())
            },
            onClose = { closeModal(current) })
        is AppsModal.Actions -> {
            val actions = current.modal
            AppActionsDialog(theme, actions, actionsLabel?.takeIf { it.first === actions }?.second,
                // Open: admitted only for the exact rendered actions, entry still listed in the same occurrence, on a
                // live
                // page; the admission retires that rendering at once, then the dialog closes on success.
                onOpen = { rendered ->
                    if (modal === current && foreground() && listed(actions.entry) && actions.admit(rendered,
                        occurrence)) {
                        if (installed.open(actions.entry)) { message = null
                        closeModal(current) } else actions.openFailed()
                    }
                },
                onInfo = { rendered ->
                    if (modal === current && foreground() && listed(actions.entry) && actions.admit(rendered,
                        occurrence)) {
                        openAppInfo(actions, management, scope, { occurrence }, { listed(actions.entry) }, ::foreground)
                    }
                },
                onClose = { closeModal(current) })
        }
        is AppsModal.Home -> {
            val home = current.modal
            AndroidHomeDialog(theme, home,
                // The chosen target object from the exact rendered read; admission retires that rendering, then the
                // adapter re-resolves the component before its explicit start.
                onChoose = { rendered, target ->
                    if (modal === current && foreground() && home.admitChoice(rendered,
                        target)) home.answered(management.openHome(target))
                },
                onReadAgain = { rendered ->
                    if (modal === current && foreground() && home.admitAction(rendered)) readHomes(home, management,
                        scope, ::foreground)
                },
                onSettings = { rendered ->
                    if (modal === current && foreground() &&
                        home.admitAction(rendered)) home.answered(management.homeSettings())
                },
                onClose = { closeModal(current) })
        }
        null -> Unit
    }
}

/**
 * Whether the Apps page is still composed; cleared on disposal so no old callback acts afterwards (257 C2). Main
 * only.
 */
private class AliveFlag { var value = true }

/** One armed X or Menu press: exactly this key, device, down time and page press epoch (258 C2). */
private data class TileArm(val code: Int, val device: Int, val downTime: Long, val epoch: Int)

/** The status line under the title: an incomplete list, a failed refresh, or no live updates; null when all is well. */
private fun statusText(status: AppsStatus, live: Boolean): Int? = when {
    status == AppsStatus.Partial -> R.string.apps_partial
    status == AppsStatus.RefreshFailed -> R.string.apps_refresh_failed
    !live -> R.string.apps_live_unavailable
    else -> null
}

/**
 * One app: Android's profile-badged icon and name when they can be read for this exact activity and profile (258 C2),
 * else its initial and its own name, and the focus ring when chosen. Both are read again, cleared first, after any
 * package change or Refresh ([iconRevision]), a new [rendered] occurrence or a new icon size, and only for tiles shown.
 * A or a touch is [onOpen]. X or Menu acts as [onActions] only on the key-up matching an unrepeated key-down made on
 * this focused tile (same key, device and down time), not cancelled, in the same press [epoch]; a key-down alone never
 * acts, and a press that began elsewhere, before a stop, a dialog or a list change never counts. TalkBack offers App
 * actions too.
 */
@Composable
private fun AppTile(theme: Theme, app: AppEntry, management: AppManagement, iconPx: Int, iconRevision: Int,
    primary: Boolean, rendered: Any, focus: FocusRequester?, epoch: () -> Int,
    onFocused: () -> Unit = {}, onActions: () -> Unit, onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    var arm by remember(rendered) { mutableStateOf<TileArm?>(null) }
    val look by Appearance.shown.collectAsState()
    val iconChanges by IconPacks.changes.collectAsState()
    val badged by produceState<String?>(null, app, rendered, iconRevision) {
        value = null
        value = presentationOrNull { management.label(app) }
    }
    val icon by produceState<ImageBitmap?>(null, app, rendered, iconPx, iconRevision,
        look.iconDependency, iconChanges) {
        value = null
        value = presentationOrNull { management.icon(app, iconPx) }
    }
    val name = badged ?: app.label
    val shape = RoundedCornerShape(14.dp)
    val open = stringResource(R.string.apps_open, name)
    val actionsName = stringResource(R.string.apps_actions_for, name)
    Column(Modifier.fillMaxWidth().height(TILE_HEIGHT).background(theme.glass(), shape)
        .border(if (focused) theme.metric(MetricRole.OUTLINE).dp else 1.dp,
            if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.TEXT).copy(alpha = 0.16f), shape)
        .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
        .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() else arm = null }
        .onPreviewKeyEvent { event ->
            val native = event.nativeKeyEvent
            val code = native.keyCode
            if (code != KeyEvent.KEYCODE_BUTTON_X && code != KeyEvent.KEYCODE_MENU) return@onPreviewKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> if (native.repeatCount == 0) {
                    arm = if (focused) TileArm(code, native.deviceId, native.downTime, epoch()) else null
                }
                KeyEventType.KeyUp -> {
                    val armed = arm
                    arm = null
                    val matches = armed != null && armed.code == code && armed.device == native.deviceId &&
                        armed.downTime == native.downTime && armed.epoch == epoch() && native.repeatCount == 0 &&
                        native.flags and KeyEvent.FLAG_CANCELED == 0
                    if (matches) onActions()
                }
            }
            true
        }
        .clickable(role = Role.Button, onClick = onOpen)
        .semantics {
            contentDescription = open
            customActions = listOf(CustomAccessibilityAction(actionsName) { onActions(); true })
        },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp,
            Alignment.CenterVertically)) {
        val picture = icon
        if (picture != null) Image(picture, contentDescription = null, modifier = Modifier.size(ICON))
        else Box(Modifier.size(ICON).background(theme.ink(ColorRole.SURFACE), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            Copy(name.take(1).uppercase(), theme, weight = 600, maxLines = 1)
        }
        Box(Modifier.padding(horizontal = 6.dp)) {
            Copy(name, theme, MetricRole.CAPTION, if (focused) ColorRole.FOCUS else ColorRole.TEXT, maxLines = 1,
                centred = true)
        }
    }
}

/** The approved render's sizes: 52 dp icons in 112 dp tiles, six across the Odin; the page's side margin. */
private val ICON = 52.dp
private val TILE_HEIGHT = 112.dp
private val TILE_MIN = 100.dp
private val SIDE = 16.dp

/** How long a closed dialog's focus return may wait for the page to own input and its tile to be laid out. */
private const val FOCUS_WAIT_MS = 2_000L

private enum class AppCategory(@param:androidx.annotation.StringRes val labelRes: Int) {
    ALL(R.string.apps_cat_all),
    EMULATORS(R.string.apps_cat_emulators),
    GAMES(R.string.apps_cat_games),
    TOOLS(R.string.apps_cat_tools),
}

private fun classifyAppCategory(app: AppEntry): AppCategory {
    val key = "${app.component.packageName} ${app.label}".lowercase()
    return when {
        listOf("retroarch", "dolphin", "ppsspp", "duckstation", "nethersx", "aethersx", "azahar", "citra",
            "melonds", "drastic", "flycast", "yaba", "vita3k", "eden", "sudachi", "cemu", "rpcs", "scummvm",
            "mupen", "pizza", "snes9x", "nes.emu", "gba.emu", "md.emu", "pce.emu", "gbc.emu", "2600.emu",
            "c64.emu", "msx.emu", "neo.emu", "ngp.emu", "saturn.emu", "swan.emu", "lemuroid", "dosbox",
            "myboy", "myoldboy", "redream", "emulator")
            .any { it in key } -> AppCategory.EMULATORS
        listOf("game", "steam", "moonlight", "xbox", "playstation", "geforce", "minecraft", "roblox", "arcade")
            .any { it in key } -> AppCategory.GAMES
        else -> AppCategory.TOOLS
    }
}
