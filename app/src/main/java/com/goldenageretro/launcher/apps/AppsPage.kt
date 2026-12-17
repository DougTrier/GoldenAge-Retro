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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.goldenageretro.launcher.rebuilding
import com.goldenageretro.launcher.rememberScreenViewModel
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
    val vm = rememberScreenViewModel(
        modelClass = AppsViewModel::class.java,
        factory = { AppsViewModel.factory },
        resetOnExit = AppsViewModel::resetForExit,
    )
    val ui by vm.state.collectAsState()
    DisposableEffect(installed) {
        val stop = installed.watch { vm.bumpRefresh() }
        vm.setLive(stop != null)
        onDispose { stop?.invoke() }
    }
    val reopen = rememberSaveable { mutableStateOf<String?>(null) }
    val input = remember(reopen) { AppsPageInput(reopen) }
    val modal by input::modal
    val occurrence by input::occurrence
    val pressEpoch by input::pressEpoch
    val isRebuilding = rebuilding()
    LaunchedEffect(installed, ui.refreshes) {
        val read = withContext(Dispatchers.IO) { installed.read() }
        val next = vm.current.view.after(read)
        if (next.apps !== vm.current.view.apps) {
            val replaced = input.listReplaced()
            (input.modal as? AppsModal.Actions)?.modal?.let {
                it.listChanged(replaced, next.apps?.contains(it.entry) == true)
            }
        }
        vm.applyView(next)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val alive = remember { AliveFlag() }
    DisposableEffect(alive) { onDispose { alive.value = false } }
    fun foreground(): Boolean = alive.value && liveStarted(lifecycle)
    fun listed(entry: AppEntry): Boolean = vm.current.view.apps?.contains(entry) == true
    fun current(entry: AppEntry, rendered: Any, renderedEpoch: Int): Boolean =
        input.admits(rendered, renderedEpoch) && listed(entry) && foreground()
    fun open(entry: AppEntry, rendered: Any, renderedEpoch: Int) {
        if (!current(entry, rendered, renderedEpoch)) return
        val nextMsg = if (installed.open(entry)) null else resources.getString(R.string.apps_open_failed, entry.label)
        vm.setMessage(nextMsg)
    }
    fun refresh() { if (input.modal == null && foreground()) vm.bumpRefresh() }
    val voice = rememberTalkHold(enabled = { input.modal == null && foreground() }) { heard ->
        if (input.modal != null || !foreground()) return@rememberTalkHold
        val matchedUnder = input.occurrence
        when (val spoken = InstalledApps.match(heard, vm.current.view.apps.orEmpty())) {
            is SpokenApp.Unique -> open(spoken.entry, matchedUnder, input.pressEpoch)
            is SpokenApp.Ambiguous -> vm.setMessage(resources.getString(R.string.apps_ambiguous, heard))
            SpokenApp.None -> vm.setMessage(resources.getString(R.string.apps_not_heard, heard))
        }
    }
    val talk = voice.controller.talk
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val iconPx = with(LocalDensity.current) { ICON.roundToPx() }
    val allApps = ui.view.apps
    val apps = ui.filteredApps
    val bridge = remember { ObtainiumBridge(context) }
    val management = remember { AppManagement(context) }
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val sources = remember { FocusRequester() }
    val manage = remember { FocusRequester() }
    val homeControl = remember { FocusRequester() }
    val tileFocus = remember { FocusRequester() }
    var choosing by input::choosing
    BackHandler(enabled = choosing && modal == null) { choosing = false }

    fun takeInput(next: AppsModal, from: FocusReturn): Boolean {
        if (input.modal != null || !foreground()) return false
        voice.controller.cancel()
        input.take(next, from)
        return true
    }
    fun openSources() {
        if (takeInput(AppsModal.Sources(ObtainiumModal()), FocusReturn.Control(sources))) {
            input.remember(AppsReopen.Sources)
        }
    }
    fun actionsFor(entry: AppEntry) {
        val key = tileKey(entry)
        if (takeInput(AppsModal.Actions(AppActionsModal(entry, input.occurrence)), FocusReturn.Tile(key))) {
            vm.setFocusTileKey(key)
            input.remember(AppsReopen.Actions(entry.component.flattenToString(), entry.userSerial))
        }
    }
    fun openActions(entry: AppEntry, rendered: Any, renderedEpoch: Int) {
        if (current(entry, rendered, renderedEpoch)) actionsFor(entry)
    }
    fun openHomeChooser() {
        val home = HomeModal()
        if (takeInput(AppsModal.Home(home), FocusReturn.Control(homeControl))) {
            input.remember(AppsReopen.Home); readHomes(home, management, scope, ::foreground)
        }
    }
    fun homeSettings() {
        if (input.modal != null || !foreground()) return
        vm.setMessage(resources.getString(outcomeText(management.homeSettings())))
    }

    AppsPageEffects(
        lifecycle = lifecycle, input = input, reopen = reopen.value, apps = apps, vm = vm, ui = ui,
        grid = grid, tileFocus = tileFocus, foreground = ::foreground, openSources = ::openSources,
        openHomeChooser = ::openHomeChooser, actionsFor = ::actionsFor, open = ::open,
        openActions = ::openActions, refresh = ::refresh,
    )

    Column(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed && !it.previousPressed }) input.inputArrived()
                }
            }
        }.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown) input.inputArrived()
            if (event.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_Y) return@onPreviewKeyEvent false
            if (input.modal != null) return@onPreviewKeyEvent true
            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) voice.down()
            if (event.type == KeyEventType.KeyUp) voice.controller.release()
            true
        }.padding(horizontal = SIDE),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val oneLine = oneLineActions(windowHeight.value)
        AppsHeaderBar(
            theme = theme, apps = apps, numbers = numbers, oneLine = oneLine, manage = manage, sources = sources,
            homeControl = homeControl,
            onToggleChoosing = {
                if (input.modal == null && foreground() && !apps.isNullOrEmpty()) choosing = !choosing
            },
            onOpenSources = ::openSources, onOpenHomeChooser = ::openHomeChooser,
            onHomeSettings = ::homeSettings, onRefresh = ::refresh,
        )
        if (choosing) FlowRow(
            Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Copy(stringResource(R.string.apps_actions_choosing), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            Action(stringResource(R.string.apps_actions_done), theme, compact = true) { choosing = false }
        }
        val listening = talk is TalkState.Listening || talk is TalkState.Finishing
        (if (listening) resources.getString(R.string.browser_listening) else ui.message)?.let {
            Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
        }
        statusText(ui.view.status, ui.live)?.let {
            Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
        }
        if (!allApps.isNullOrEmpty() && !oneLine) {
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                AppCategory.entries.forEach { cat ->
                    Action(stringResource(cat.labelRes), theme, compact = true, primary = cat == ui.activeCategory) {
                        vm.selectCategory(cat)
                    }
                }
            }
        }
        AppsGridViewport(
            theme = theme, talk = talk, voice = voice, view = ui.view, apps = apps, management = management,
            iconPx = iconPx, refreshes = ui.refreshes, occurrence = occurrence, pressEpoch = pressEpoch,
            getPressEpoch = { input.pressEpoch }, choosing = choosing, grid = grid, tileFocus = tileFocus,
            focusTileKey = ui.focusTileKey, onFocusedApp = vm::setFocusedApp, onOpenActions = ::openActions,
            onOpen = ::open, modifier = Modifier.weight(1f),
        )
        GamepadHintBar(theme, stringResource(R.string.apps_hint_actions))
    }
    AppsModalsHost(
        theme = theme, modal = modal, installed = installed, management = management, bridge = bridge,
        scope = scope, getOccurrence = { input.occurrence }, foreground = ::foreground, listed = ::listed,
        onClearMessage = { vm.setMessage(null) }, onCloseModal = { input.close(it, isRebuilding()) },
    )
}

@Composable
private fun AppsPageEffects(
    lifecycle: Lifecycle,
    input: AppsPageInput,
    reopen: String?,
    apps: List<AppEntry>?,
    vm: AppsViewModel,
    ui: AppsUiState,
    grid: androidx.compose.foundation.lazy.grid.LazyGridState,
    tileFocus: FocusRequester,
    foreground: () -> Boolean,
    openSources: () -> Unit,
    openHomeChooser: () -> Unit,
    actionsFor: (AppEntry) -> Unit,
    open: (AppEntry, Any, Int) -> Unit,
    openActions: (AppEntry, Any, Int) -> Unit,
    refresh: () -> Unit,
) {
    val resources = LocalResources.current
    val windowInfo = LocalWindowInfo.current
    val resumeRead = remember { AliveFlag().also { it.value = false } }
    LaunchedEffect(reopen, apps) {
        val wanted = input.reopenWanted ?: return@LaunchedEffect
        if (input.modal != null || !foreground()) return@LaunchedEffect
        when (wanted) {
            AppsReopen.Sources -> openSources()
            AppsReopen.Home -> openHomeChooser()
            is AppsReopen.Actions -> apps?.let { AppsReopen.resolveTarget(it, wanted) }
                ?.let(actionsFor) ?: run { if (apps != null) input.forgetReopen() }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { input.stop(); resumeRead.value = true }
            if (event == Lifecycle.Event.ON_START && resumeRead.value) { resumeRead.value = false; vm.bumpRefresh() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) { onDispose { input.modal?.retire() } }
    LaunchedEffect(input.returnTo) {
        val token = input.returnTo ?: return@LaunchedEffect
        fun live(): Boolean = input.returnLive(token) && foreground() && windowInfo.isWindowFocused
        withTimeoutOrNull(FOCUS_WAIT_MS) {
            snapshotFlow { input.returnLive(token) && windowInfo.isWindowFocused }.first { it }
            if (!live()) return@withTimeoutOrNull
            when (val target = token.target) {
                is FocusReturn.Control -> focusIfPossible(target.requester)
                is FocusReturn.Tile -> {
                    val index = findVisibleTileIndex(vm.current.filteredApps, target.key, ::tileKey)
                    if (index < 0 || vm.current.focusTileKey != target.key) return@withTimeoutOrNull
                    if (grid.layoutInfo.visibleItemsInfo.none { it.key == target.key }) grid.scrollToItem(index)
                    snapshotFlow {
                        live() && grid.layoutInfo.visibleItemsInfo.any { it.key == target.key }
                    }.first { it }
                    withFrameNanos { }
                    if (live()) focusIfPossible(tileFocus)
                }
            }
        }
        input.returned(token)
    }
    val deckBus = LocalThorDeckBus.current
    val categories = AppCategory.entries
    val categoryLabels = categories.map { resources.getString(it.labelRes) }
    val activeCategoryLabel = resources.getString(ui.activeCategory.labelRes)
    val highlightedApp = ui.highlightedApp
    SideEffect {
        deckBus?.apps = ThorAppsDeckState(
            totalCount = ui.view.apps?.size ?: 0,
            activeCategory = activeCategoryLabel,
            categories = categoryLabels,
            focusedAppName = highlightedApp?.label,
            onSelectCategory = { picked ->
                val idx = categoryLabels.indexOf(picked)
                if (idx >= 0) vm.selectCategory(categories[idx])
            },
            onOpenFocused = highlightedApp?.let { entry -> { open(entry, input.occurrence, input.pressEpoch) } },
            onInfoFocused = highlightedApp?.let { entry -> { openActions(entry, input.occurrence, input.pressEpoch) } },
            onRefresh = refresh,
            onOpenSources = openSources,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.apps = null } }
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
internal fun AppTile(theme: Theme, app: AppEntry, management: AppManagement, iconPx: Int, iconRevision: Int,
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
    Column(Modifier.fillMaxWidth().heightIn(min = TILE_HEIGHT).background(theme.glass(), shape)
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
            val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
            val initial = if (name.isEmpty()) "" else String(Character.toChars(name.codePointAt(0))).uppercase(locale)
            Copy(initial, theme, weight = 600, maxLines = 1)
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
internal val TILE_MIN = 100.dp
private val SIDE = 16.dp

/** How long a closed dialog's focus return may wait for the page to own input and its tile to be laid out. */
private const val FOCUS_WAIT_MS = 2_000L
