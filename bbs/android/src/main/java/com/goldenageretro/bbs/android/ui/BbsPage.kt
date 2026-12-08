/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import com.goldenageretro.peer.meet.Rendezvous

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.bbs.BbsDesk
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.RelayFileDisposition
import com.goldenageretro.bbs.RelayFileRoute
import com.goldenageretro.bbs.PhoneBook
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.bbs.android.AbuseHotline
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import com.goldenageretro.bbs.android.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import com.goldenageretro.bbs.ConnectPacing
import com.goldenageretro.bbs.android.CallSounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup

/**
 * The BBS page (IMPLEMENTATION-BASELINE-77; the approved drawings, r2): Home with the on/off switch, the incoming call while
 * a caller waits, and the BBS's name and welcome. The look is the bundled theme's terminal roles (never colours here).
 */
@Composable
fun BbsPage(theme: Theme, host: BbsUiHost) {
    androidx.compose.runtime.CompositionLocalProvider(LocalBbsUiHost provides host) { BbsPageContent(theme) }
}

@Composable
private fun BbsPageContent(theme: Theme) {
    val context = LocalContext.current
    var view by remember { mutableStateOf<AndroidBbs.View?>(null) }
    var refused by remember { mutableStateOf(false) }
    var section by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(Section.HOME) }
    val callerTab = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(CallTab.CHAT) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val withLocalAccess = rememberLocalNetworkAction()
    var localAllowed by remember { mutableStateOf(LocalNetworkAccess.allowed(context)) }
    // The section's Back matches its visible control; keep Connect's deeper call/board/file states outside this return.
    BackHandler(enabled = section != Section.HOME && section != Section.CONNECT) {
        section = Section.HOME; refresh++
    }
    // Read immediately on entry, section change, or user action. Keep live polling active only while started and
    // either the BBS is online, a call is active, or Connect is open — zero idle IO polling in standby/background.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var started by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            started = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refresh, started, section) {
        if (!started) return@LaunchedEffect
        localAllowed = LocalNetworkAccess.allowed(context)
        val initial = withContext(Dispatchers.IO) { AndroidBbs.view(context) }
        view = initial
        var live = initial.on || AndroidBbs.call != null || section == Section.CONNECT
        while (live) {
            delay(POLL_MS)
            localAllowed = LocalNetworkAccess.allowed(context)
            val next = withContext(Dispatchers.IO) { AndroidBbs.view(context) }
            view = next
            live = next.on || AndroidBbs.call != null || section == Section.CONNECT
        }
    }
    val shown = view
    val onDeckState = LocalBbsUiHost.current.onDeckState
    val frameShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp * 0.75f)
    DisposableEffect(onDeckState) { onDispose { onDeckState?.invoke(null) } }
    val termRole = if (shown?.green == true) ColorRole.TERMINAL_GREEN else ColorRole.TERMINAL_TEXT
    androidx.compose.runtime.CompositionLocalProvider(LocalTermText provides termRole) {
    Column(Modifier.fillMaxSize().testTag(FRAME_TAG)
        .background(theme.ink(ColorRole.TERMINAL).copy(alpha = 0.94f), frameShape)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(LocalTermText.current).copy(alpha = 0.55f), frameShape)
        .padding(theme.metric(MetricRole.GAP).dp / 2),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        if (shown == null) { Term(stringResource(R.string.bbs_reading), theme); return@Column }
        if (shown.storageProblem != null) {
            Term(stringResource(R.string.bbs_storage_unavailable), theme, size = MetricRole.HEAD, bold = true)
            Term(stringResource(R.string.bbs_storage_recovery), theme)
            return@Column
        }
        // The local network reason is said where it applies: on every screen that calls or shares, and on Home while the BBS
        // is on (INV-328). On an off Home it applies to nothing yet and pushed the choices past the bottom of a phone held
        // upright (Android 17, baseline 535; INV-309); Turn on asks Android first.
        if (!localAllowed && (shown.on || section != Section.HOME)) Term(stringResource(R.string.bbs_local_network_off), theme)
        if (shown.writeFailed || shown.acknowledgmentFailed) {
            Term(stringResource(R.string.bbs_write_pending), theme, bold = true)
        }
        fun act(block: () -> Unit) = scope.launch { performStateAction(block); refresh++ }
        androidx.compose.runtime.SideEffect {
            onDeckState?.invoke(
                BbsDeckBridge(
                    online = shown.on,
                    boardName = shown.name,
                    number = shown.number,
                    friendsOn = shown.friendsOn,
                    limit = shown.limit,
                    missed = shown.missed.size,
                    activeSection = section.name,
                    onTogglePower = {
                        if (shown.on) act { BbsService.turnOff(context) }
                        else withLocalAccess { refused = !BbsService.turnOn(context); refresh++ }
                    },
                    onOpenSection = { key ->
                        Section.entries.firstOrNull { it.name == key }?.let { section = it }
                    },
                )
            )
        }
        val connectedCall = AndroidBbs.call?.view?.status == BbsDialer.Status.CONNECTED
        val navSection = if (section == Section.CONNECT && connectedCall) when (callerTab.value) {
            CallTab.CHAT -> Section.CHAT
            CallTab.FILES -> Section.FILES
            CallTab.BOARDS -> Section.MORE
        } else section
        BbsNavigation(theme, navSection,
            enabled = !(section == Section.HOME && shown.on && shown.waiting.isNotEmpty()),
                onNavigate = { destination ->
            // Navigation never hangs up or grants access. A caller's Chat/Files stay on that exact call.
            if (connectedCall && destination in setOf(Section.CHAT, Section.FILES)) {
                callerTab.value = if (destination == Section.FILES) CallTab.FILES else CallTab.CHAT
                section = Section.CONNECT
            } else section = destination
        }) {
        when {
            section == Section.MORE -> More(theme, onBack = { section = Section.HOME }, onOpen = { section = it })
            section == Section.HOTLINE -> HotlineSection(theme) { section = Section.HOME; refresh++ }
            section == Section.MANAGE -> Manage(theme, shown, onGreen = { green -> act { AndroidBbs.setGreen(context, green) } },
                onSounds = { on -> act { AndroidBbs.setSounds(context, on) } }) {
                section = Section.HOME; refresh++
            }
            section == Section.CONNECT -> Connect(theme, onBack = { section = Section.HOME; refresh++ },
                tabState = callerTab)
            section == Section.BOARDS -> Boards(theme, shown, onChanged = { refresh++ }, onBack = { section = Section.HOME; refresh++ })
            section == Section.FILES -> SharedFiles(theme, shown, onChanged = { refresh++ }, onBack = { section = Section.HOME; refresh++ })
            section == Section.VOICE -> Voice(theme, shown, onChanged = { refresh++ }, onBack = { section = Section.HOME; refresh++ })
            section == Section.CHAT -> Chat(theme, shown, onSend = { line -> act { AndroidBbs.sysopChat(line) } },
                onBack = { section = Section.HOME; refresh++ })
            section == Section.DEVICES -> Devices(theme, shown,
                onLimit = { limit -> act { AndroidBbs.setLimit(context, limit) } },
                onDecide = { key, decision -> act { AndroidBbs.decide(context, key, decision) } },
                onBack = { section = Section.HOME; refresh++ })
            shown.on && shown.waiting.isNotEmpty() -> Incoming(theme, shown, onChoose = { caller, choice ->
                val engine = BbsService.current ?: return@Incoming
                act {
                    when (choice) {
                        Choice.HOUR -> engine.approve(caller.fingerprint, TrustStore.Length.HOUR)
                        Choice.DAY -> engine.approve(caller.fingerprint, TrustStore.Length.DAY)
                        Choice.ALWAYS -> engine.approve(caller.fingerprint, TrustStore.Length.ALWAYS)
                        Choice.DECLINE -> engine.decline(caller.fingerprint)
                        Choice.BLOCK -> engine.block(caller.fingerprint)
                    }
                }
            })
            else -> Home(theme, shown, refused,
                onSwitch = {
                    if (shown.on) act { BbsService.turnOff(context) }
                    else withLocalAccess { refused = !BbsService.turnOn(context); refresh++ }
                },
                onManage = { section = Section.MANAGE }, onDevices = { section = Section.DEVICES },
                onConnect = { section = Section.CONNECT }, onChat = { section = Section.CHAT }, onVoice = { section = Section.VOICE },
                onBoards = { section = Section.BOARDS }, onFiles = { section = Section.FILES },
                onHotline = { section = Section.HOTLINE })
        }
        }
    }
    }
}

private enum class Section { HOME, MANAGE, DEVICES, CONNECT, CHAT, VOICE, BOARDS, FILES, HOTLINE, MORE }

/** Common tasks stay reachable without taking a row of space from every compact BBS screen. */
@Composable
private fun ColumnScope.BbsNavigation(theme: Theme, section: Section, enabled: Boolean, onNavigate: (Section) -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp / 2
    var menu by remember { mutableStateOf(false) }
    val menuFocus = remember { FocusRequester() }
    val firstFocus = remember { FocusRequester() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    // A caller awaiting approval owns first focus; navigation must not become the controller's default target.
    if (!enabled) {
        LaunchedEffect(Unit) { menu = false }
        content()
        return
    }
    val choices = listOf(Section.HOME to R.string.bbs_nav_home, Section.CHAT to R.string.bbs_nav_chat,
        Section.FILES to R.string.bbs_nav_files, Section.CONNECT to R.string.bbs_nav_connect,
            Section.MORE to R.string.bbs_nav_more)
    fun navigate(destination: Section) { focus.clearFocus(); menu = false; onNavigate(destination) }
    BackHandler(enabled = menu) { menu = false; runCatching { menuFocus.requestFocus() } }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val wide = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f) >= 780.dp &&
            maxHeight >= theme.metric(MetricRole.ACTION).dp * 5 + gap * 4
        LaunchedEffect(menu, wide) {
            if (wide) menu = false
            else if (menu) runCatching { firstFocus.requestFocus() }
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (wide) Column(Modifier.width(132.dp).fillMaxSize().weight(0.19f, fill = false)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                choices.forEach { (destination, label) ->
                    TermButton(stringResource(label), theme, Modifier.fillMaxWidth(),
                        selected = section == destination) { navigate(destination) }
                }
            }
            Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                if (!wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    TermButton(stringResource(if (menu) R.string.bbs_nav_close else R.string.bbs_nav_menu), theme,
                        Modifier.focusRequester(menuFocus), compact = true) {
                        menu = !menu
                    }
                    Term(stringResource(R.string.bbs_navigation), theme, size = MetricRole.CAPTION)
                }
                content()
            }
        }
        if (menu && !wide) androidx.compose.ui.window.Dialog(onDismissRequest = {
            menu = false; runCatching { menuFocus.requestFocus() }
        }) {
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .background(theme.ink(ColorRole.TERMINAL))
                .border(theme.metric(MetricRole.OUTLINE).dp / 2, theme.ink(LocalTermText.current))
                .padding(gap).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                choices.forEachIndexed { index, (destination, label) ->
                    TermButton(stringResource(label), theme, Modifier.fillMaxWidth()
                        .testTag("bbs-nav-${destination.name.lowercase()}")
                        .then(if (index == 0) Modifier.focusRequester(firstFocus) else Modifier),
                        selected = section == destination) { navigate(destination) }
                }
                TermButton(stringResource(R.string.bbs_nav_close), theme) {
                    menu = false; runCatching { menuFocus.requestFocus() }
                }

            }
        }
    }
}

@Composable
private fun ColumnScope.More(theme: Theme, onBack: () -> Unit, onOpen: (Section) -> Unit) {
    PageHeading(stringResource(R.string.bbs_nav_more), theme, onBack)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        listOf(Section.BOARDS to R.string.bbs_boards, Section.VOICE to R.string.bbs_voice,
            Section.DEVICES to R.string.bbs_devices, Section.MANAGE to R.string.bbs_manage,
            Section.HOTLINE to R.string.hotline_quick_dial).forEach { (destination, label) ->
            TermButton(stringResource(label), theme, Modifier.fillMaxWidth()) { onOpen(destination) }
        }
    }
}

@Composable
private fun PageHeading(title: String, theme: Theme, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(title, theme, Modifier.weight(1f), size = MetricRole.HEAD, bold = true)
    }
}

/** One explicit operation waits for Android's answer; disposal prevents a delayed answer starting a departed action. */
@Composable
private fun rememberLocalNetworkAction(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val pending = remember(lifecycle) { PendingNetworkAction() }
    // The several-permission contract keeps the permission's name in the answer, so a prompt Android took away unanswered
    // (no names at all) is told apart from a refusal (baseline 535).
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        pending.answer(answers)
    }
    DisposableEffect(pending, lifecycle) {
        val watch = pending.watch(lifecycle)
        onDispose { watch.close() }
    }
    return { action ->
        if (LocalNetworkAccess.allowed(context)) action()
        else if (pending.begin(action)) request.launch(arrayOf(LocalNetworkAccess.PERMISSION))
    }
}

/** UI-thread owner of an in-flight permission action (INV-140, INV-328, INV-367). No answer is stored as authority. */
class PendingNetworkAction {
    private var action: (() -> Unit)? = null
    private var waiting = false
    private var closed = false
    /** Admit at most one explicit action while the Android permission answer is pending. */
    fun begin(next: () -> Unit): Boolean {
        if (closed || waiting) return false
        action = next
        waiting = true
        return true
    }
    /**
     * Android's reply to this screen's request. Only a reply that names the permission is an answer, allowed or not; one
     * naming nothing is Android's documented interruption (the prompt taken away unanswered: Home while Goldenage is the
     * Home app, Goldenage opened again over its prompt, Android ending it). That is no answer, so the action is dropped,
     * never continued as a refusal, and the next explicit press may ask again (baseline 535).
     */
    fun answer(answers: Map<String, Boolean>) {
        if (LocalNetworkAccess.PERMISSION in answers) finish() else abandon()
    }
    /** Consume an answer once; a cancelled or closed action cannot return. */
    fun finish() {
        val next = action
        action = null
        waiting = false
        if (!closed) next?.invoke()
    }
    /** The request ended without an answer: its action is dropped and the barrier opens for a fresh explicit press. */
    fun abandon() {
        action = null
        waiting = false
    }
    /** Leaving the foreground withdraws the action, while retaining the pending-answer barrier. */
    fun cancel() { action = null }
    /** Disposal permanently withdraws this screen's action. */
    fun close() { closed = true; cancel() }
    /** Bind withdrawal/disposal to the screen's actual lifecycle. */
    fun watch(lifecycle: androidx.lifecycle.Lifecycle): AutoCloseable {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) cancel()
        }
        lifecycle.addObserver(observer)
        return AutoCloseable { lifecycle.removeObserver(observer); close() }
    }
}

/** The terminal text role for the SYSOP's chosen look: 1990s (light) or Green screen (baseline 80). */
private val LocalTermText = androidx.compose.runtime.staticCompositionLocalOf { ColorRole.TERMINAL_TEXT }
private enum class Choice { HOUR, DAY, ALWAYS, DECLINE, BLOCK }

/** Whether the BBS page is showing its own incoming-call panel (then the prompt over Goldenage is not shown). */
private val incomingOnPage = androidx.compose.runtime.mutableStateOf(false)

/**
 * The incoming call, answered from anywhere in Goldenage (Doug, 2026-09-29: "if you are in BBS even in file share you
 * should get a prompt that there is an incoming call and you can accept from any location", and "even when browsing game
 * you should see a notification of incoming call that you can make choices on"; INV-316). Drawn over whatever page is open:
 * who is calling, their number and how long they have waited, the same five choices as the BBS page, and Not now, which
 * hides it until another caller rings (the caller keeps waiting on the BBS page). Focus lands on the caller, never on a
 * choice, and stays inside the prompt while it is up (INV-286). While a game or another app is in front, the call is the
 * silent notice instead (INV-296); this prompt is Goldenage's own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IncomingCallPrompt(theme: Theme, host: BbsUiHost) {
    androidx.compose.runtime.CompositionLocalProvider(LocalBbsUiHost provides host) { IncomingCallContent(theme) }
}

@Composable
private fun IncomingCallContent(theme: Theme) {
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    var waiting by remember { mutableStateOf<List<BbsDesk.Waiting>>(emptyList()) }
    var green by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var full by remember { mutableStateOf<Int?>(null) }
    val activeEngine by BbsService.runningFlow.collectAsState()
    LaunchedEffect(activeEngine) {
        val engine = activeEngine
        if (engine == null) {
            waiting = emptyList()
            if (AndroidBbs.inFront) withContext(Dispatchers.IO) { AndroidBbs.retryPendingWrite() }
            return@LaunchedEffect
        }
        while (true) {
            if (AndroidBbs.inFront) withContext(Dispatchers.IO) { AndroidBbs.retryPendingWrite() }
            waiting = withContext(Dispatchers.IO) {
                runCatching {
                    engine.inspect { desk, host ->
                        full = host.limit.takeIf { host.connected().size >= it }
                        desk.waiting()
                    }
                }.getOrDefault(emptyList())
            }
            green = engine.state.green
            delay(POLL_MS)
        }
    }
    val caller = waiting.firstOrNull { com.goldenageretro.peer.relay.NostrEvent.hex(it.fingerprint) !in hidden } ?: return
    if (incomingOnPage.value) return
    val key = com.goldenageretro.peer.relay.NostrEvent.hex(caller.fingerprint)
    fun answer(choice: Choice) {
        val engine = BbsService.current ?: return
        hidden = hidden + key
        scope.launch(Dispatchers.IO) {
            runCatching {
                when (choice) {
                    Choice.HOUR -> engine.approve(caller.fingerprint, TrustStore.Length.HOUR)
                    Choice.DAY -> engine.approve(caller.fingerprint, TrustStore.Length.DAY)
                    Choice.ALWAYS -> engine.approve(caller.fingerprint, TrustStore.Length.ALWAYS)
                    Choice.DECLINE -> engine.decline(caller.fingerprint)
                    Choice.BLOCK -> engine.block(caller.fingerprint)
                }
            }
        }
    }
    val here = remember(key) { FocusRequester() }
    LaunchedEffect(key) { runCatching { here.requestFocus() } }
    // The desk times a wait on the monotonic clock (INV-222): measured here on the same one, never the wall clock.
    val waited = ((AndroidBbs.elapsed() - caller.since) / 1000).coerceAtLeast(0)
    androidx.compose.runtime.CompositionLocalProvider(LocalTermText provides if (green) ColorRole.TERMINAL_GREEN else ColorRole.TERMINAL_TEXT) {
        // The page behind is dimmed and takes no touches while the call is asked about.
        Box(Modifier.fillMaxSize().testTag(PROMPT_TAG).background(theme.ink(ColorRole.BACKGROUND).copy(alpha = PROMPT_SCRIM))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
            contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(PROMPT_WIDTH).background(theme.ink(ColorRole.TERMINAL))
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(LocalTermText.current)).padding(gap)
                .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                Term(stringResource(R.string.bbs_incoming), theme, size = MetricRole.HEAD, bold = true)
                Boxed(theme, Modifier.fillMaxWidth().focusRequester(here).focusable()
                    .semantics { contentDescription = "${caller.name} ${caller.number}" }) {
                    Term(caller.name, theme, size = MetricRole.TITLE, bold = true)
                    Term(stringResource(R.string.bbs_caller_number, caller.number), theme)
                    Term(stringResource(R.string.bbs_waiting_for, waited / 60, waited % 60), theme)
                }
                Term(stringResource(R.string.bbs_let_in_for, caller.name), theme, bold = true)
                full?.let { Term(stringResource(R.string.bbs_incoming_full, it), theme, bold = true) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                    TermButton(stringResource(R.string.bbs_one_hour), theme) { answer(Choice.HOUR) }
                    TermButton(stringResource(R.string.bbs_one_day), theme) { answer(Choice.DAY) }
                    TermButton(stringResource(R.string.bbs_always), theme) { answer(Choice.ALWAYS) }
                    TermButton(stringResource(R.string.bbs_decline), theme) { answer(Choice.DECLINE) }
                    TermButton(stringResource(R.string.bbs_block), theme) { answer(Choice.BLOCK) }
                    TermButton(stringResource(R.string.bbs_not_now), theme) { hidden = hidden + key }
                }
                // Two calls at once: the next one comes up as soon as this one is answered.
                val more = waiting.count { com.goldenageretro.peer.relay.NostrEvent.hex(it.fingerprint) !in hidden } - 1
                if (more > 0) Term(stringResource(R.string.bbs_also_waiting, more), theme, bold = true)
            }
        }
    }
}

/** The prompt, for tests that it is shown over other pages. */
/** Stable semantics identifier for the incoming-call screen. */
const val PROMPT_TAG = "bbs-incoming-prompt"
private const val PROMPT_SCRIM = 0.72f
private const val PROMPT_WIDTH = 0.86f
private const val POLL_MS = 1_000L

/** Terminal text in the theme's fixed-width face. */
@Composable
private fun Term(text: String, theme: Theme, modifier: Modifier = Modifier, size: MetricRole = MetricRole.BODY, bold: Boolean = false,
    color: ColorRole = LocalTermText.current, centred: Boolean = false) {
    val type = theme.typography(TypeRole.TERMINAL)
    androidx.compose.foundation.text.BasicText(text, modifier, style = TextStyle(color = theme.ink(color), fontSize = theme.metric(size).sp,
        fontFamily = LocalBbsUiHost.current.fontFamily(type), fontWeight = FontWeight(if (bold) 700 else type.weight),
        textAlign = if (centred) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Unspecified))
}

/**
 * The hotline opened from Home's button (INV-758): its own call sounds, released when it closes; leaving the front ends
 * the call, so nothing plays over a game (INV-213).
 */
@Composable
private fun ColumnScope.HotlineSection(theme: Theme, onBack: () -> Unit) {
    val context = LocalContext.current
    val sounds = remember { CallSounds(context.applicationContext) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                sounds.setForeground(false)
                onBack()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); sounds.release() }
    }
    HotlineCall(theme, sounds, onBack)
}

/** Where the hotline call is. */
private enum class HotlineStage { DIALING, CONNECTING, PLAYING, NO_VOICE, SOUNDS_OFF, ENDED }

/**
 * The App Abuse Hotline's call (IMP-25.09): the recorded dial and connection sounds, then the message spoken on the
 * device through a telephone filter, its words shown as it plays. With call sounds off it is shown, not spoken. Local
 * only; hanging up stops every sound at once.
 */
@Composable
private fun ColumnScope.HotlineCall(theme: Theme, sounds: CallSounds, onHangUp: () -> Unit) {
    val context = LocalContext.current
    val voice = remember { com.goldenageretro.bbs.android.HotlineVoice(context.applicationContext) }
    val words = stringResource(R.string.hotline_message)
    var stage by remember { mutableStateOf(HotlineStage.DIALING) }
    DisposableEffect(Unit) { onDispose { voice.release(); sounds.stop() } }
    LaunchedEffect(Unit) {
        val on = withContext(Dispatchers.IO) { AndroidBbs.view(context).sounds }
        if (on) {
            withContext(Dispatchers.IO) { runCatching { sounds.play(ConnectPacing.Phase.DIALING) } }
            delay(withContext(Dispatchers.IO) { sounds.dialMs })
            stage = HotlineStage.CONNECTING
            withContext(Dispatchers.IO) { runCatching { sounds.play(ConnectPacing.Phase.HANDSHAKE) } }
            delay(withContext(Dispatchers.IO) { sounds.handshakeMs })
            sounds.stop()
            stage = HotlineStage.PLAYING
            stage = if (voice.speak(words)) HotlineStage.ENDED else HotlineStage.NO_VOICE
        } else stage = HotlineStage.SOUNDS_OFF
    }
    Term(stringResource(R.string.hotline_title), theme, bold = true)
    Term(stringResource(when (stage) {
        HotlineStage.DIALING -> R.string.hotline_dialing
        HotlineStage.CONNECTING -> R.string.hotline_connecting
        HotlineStage.PLAYING -> R.string.hotline_playing
        HotlineStage.NO_VOICE -> R.string.hotline_no_voice
        HotlineStage.SOUNDS_OFF -> R.string.hotline_sounds_off
        HotlineStage.ENDED -> R.string.hotline_ended
    }), theme)
    if (stage >= HotlineStage.PLAYING) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
        Term(words, theme)
    } else Spacer(Modifier.weight(1f))
    TermButton(stringResource(if (stage >= HotlineStage.NO_VOICE) R.string.bbs_call_done
        else R.string.bbs_hang_up), theme, primary = true, onClick = onHangUp)
}

/** A terminal button, as drawn: an outline in the text colour, filled (text on the screen colour) while focused. */
@Composable
private fun TermButton(label: String, theme: Theme, modifier: Modifier = Modifier,
    primary: Boolean = false, enabled: Boolean = true, centred: Boolean = false,
    selected: Boolean = false, compact: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val text = LocalTermText.current
    val fill = if (focused || selected) text else ColorRole.TERMINAL
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp / 2)
    Box(modifier.defaultMinSize(minWidth = theme.metric(MetricRole.ACTION).dp,
        minHeight = theme.metric(if (compact) MetricRole.COMPACT else MetricRole.ACTION).dp)
        .then(if (primary) LocalBbsUiHost.current.primaryFocus else Modifier)
        .onFocusChanged { focused = it.isFocused }
        .semantics { this.selected = selected }
        .clickable(enabled = enabled, interactionSource = null, indication = null,
            role = Role.Button, onClick = onClick)
        .background(theme.ink(fill), shape).border(theme.metric(MetricRole.OUTLINE).dp / 2, theme.ink(text), shape)
        .padding(horizontal = theme.metric(MetricRole.GAP).dp / 2, vertical = theme.metric(MetricRole.GAP).dp / 3),
        contentAlignment = Alignment.Center) {
        val type = theme.typography(TypeRole.BODY)
        androidx.compose.foundation.text.BasicText(label, style = TextStyle(
            color = theme.ink(if (focused || selected) ColorRole.TERMINAL else text)
                .copy(alpha = if (enabled) 1f else 0.6f),
            fontSize = theme.metric(MetricRole.BODY).sp,
            fontFamily = LocalBbsUiHost.current.fontFamily(type),
            fontWeight = FontWeight(if (selected) 700 else type.weight),
            textAlign = if (centred) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text
                .style.TextAlign.Unspecified))
    }
}

@Composable
private fun Boxed(theme: Theme, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp / 2)
    Column(modifier.background(theme.ink(ColorRole.TERMINAL).copy(alpha = 0.72f), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp / 2, theme.ink(LocalTermText.current).copy(alpha = 0.50f), shape)
        .padding(horizontal = theme.metric(MetricRole.GAP).dp / 2, vertical = theme.metric(MetricRole.GAP).dp / 3),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3), content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Home(theme: Theme, view: AndroidBbs.View, refused: Boolean, onSwitch: () -> Unit, onManage: () -> Unit,
    onDevices: () -> Unit, onConnect: () -> Unit, onChat: () -> Unit, onVoice: () -> Unit, onBoards: () -> Unit, onFiles: () -> Unit,
    onHotline: () -> Unit) {
    // The Abuse Hotline sits at the right edge of the title row, one press from the BBS's first screen (Doug, 2026-11-03:
    // "Where it reads GoldenAge Retro BBS, to the right edge of that screen there is a Abuse hotline button"; INV-758).
    // On a screen too narrow for both on one line it is the last of the choices below instead: a row of its own under
    // the title pushed Manage my BBS out of the frame on a phone held upright (Doug, 2026-11-07: "Join the choices";
    // INV-309, INV-876, baseline 1171).
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val besideTitle = hotlineBesideTitle(maxWidth, theme)
        val title: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Term(view.name, theme, size = MetricRole.TITLE, bold = true, centred = true)
                Term(stringResource(R.string.bbs_private), theme, centred = true)
            }
        }
        if (besideTitle) Box(Modifier.fillMaxWidth()) {
            title()
            TermButton(stringResource(R.string.hotline_quick_dial), theme, modifier = Modifier.align(Alignment.CenterEnd),
                onClick = onHotline)
        } else title()
    }
    // Only the switch and its truthful state stay fixed; counts and timestamps never squeeze navigation to zero height.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        Term(stringResource(if (view.on) R.string.bbs_state_on else R.string.bbs_state_off), theme, bold = true,
            modifier = Modifier.align(Alignment.CenterVertically))
        TermButton(stringResource(if (view.on) R.string.bbs_turn_off else R.string.bbs_turn_on), theme,
            primary = true, onClick = onSwitch)
    }
    val connected = if (view.network) view.connected else emptyList()
    // The choices and the activity scroll together, so on a short screen (the Flip 2 at 1080 lines) the activity keeps
    // a readable height instead of collapsing to nothing (found on the real Odin-Flip call).
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
    if (refused) Term(stringResource(R.string.bbs_start_refused), theme, bold = true)
    // The fixed switch says Off; the explanation below it scrolls with the choices on a short screen (INV-140).
    if (!view.on) Term(stringResource(R.string.bbs_off_note), theme)
    // No network: said under the switch, and nobody is listed as connected while nobody can be reached (QA-09.16).
    if (view.on && !view.network) Term(stringResource(R.string.bbs_network_lost), theme, bold = true)
    Diagnostics(theme, view)
    // Wraps rather than pushing a choice off a narrow screen (INV-44).
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scaledWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = when {
            scaledWidth >= 600.dp -> 3
            scaledWidth >= 420.dp -> 2
            else -> 1
        }
        val actions = listOf(R.string.bbs_chat to onChat, R.string.bbs_files to onFiles,
            R.string.bbs_connect to onConnect, R.string.bbs_boards to onBoards,
            R.string.bbs_voice to onVoice, R.string.bbs_manage to onManage,
            R.string.bbs_devices to onDevices) +
            if (!hotlineBesideTitle(maxWidth, theme)) listOf(R.string.hotline_quick_dial to onHotline) else emptyList()
        Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
            actions.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    row.forEach { (label, action) -> TermButton(stringResource(label), theme, Modifier.weight(1f),
                        compact = columns >= 3, onClick = action) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }

    Boxed(theme, Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
            Term(view.number?.let { stringResource(R.string.bbs_number,
                it) } ?: stringResource(R.string.bbs_no_number), theme,
                modifier = Modifier.align(Alignment.CenterVertically))
            Term(if (view.on) stringResource(R.string.bbs_friends_on, view.friendsOn,
                view.limit) else stringResource(R.string.bbs_friends_none),
                theme, modifier = Modifier.align(Alignment.CenterVertically))
            Term(stringResource(R.string.bbs_missed, view.missed.size), theme,
                modifier = Modifier.align(Alignment.CenterVertically))
            Term(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date()), theme,
                modifier = Modifier.align(Alignment.CenterVertically))
        }
    }
    if (view.on && view.hostReceivingUnavailable)
        Term(stringResource(R.string.bbs_relay_host_receiving_unavailable), theme)
    // Who is on and who called, only when there is someone to list: the count sits in the line above, so an empty box
    // never pushes past the bottom of a 1080-line screen (Doug, on the Flip 2: "it is clipped and does not fit"; INV-309).
    if (connected.isNotEmpty() || view.missed.isNotEmpty()) Boxed(theme, Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
            if (connected.isNotEmpty()) {
                Term(stringResource(R.string.bbs_connected), theme, bold = true)
                connected.forEach { Term("● $it", theme) }
            }
            if (view.missed.isNotEmpty()) Term(stringResource(R.string.bbs_missed, view.missed.size), theme, bold = true)
            view.missed.forEach { Term("${it.name}  ${it.number}  ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.lastAt))}", theme) }
        }
    }
    }
}

/** The title and the hotline button share one line from this many action widths (INV-758). */
private const val TITLE_ROW_WIDTHS = 8

/** True when the Abuse Hotline fits beside the BBS's title in [width]; otherwise it is the last of the choices. */
@Composable
private fun hotlineBesideTitle(width: Dp, theme: Theme): Boolean =
    width / LocalDensity.current.fontScale.coerceAtLeast(1f) >= theme.metric(MetricRole.ACTION).dp * TITLE_ROW_WIDTHS

/**
 * A Home choice's share of its row: the characters its longer line needs when its words are split over two lines, plus
 * a margin for the button's padding (INV-759).
 */
fun twoLineShare(label: String): Float {
    val words = label.split(' ').filter { it.isNotEmpty() }
    val longest = words.maxOfOrNull { it.length } ?: 0
    var best = label.length
    for (cut in 1 until words.size) {
        val first = words.take(cut).joinToString(" ").length
        val second = words.drop(cut).joinToString(" ").length
        best = minOf(best, maxOf(first, second))
    }
    return (maxOf(longest, best) + 2).toFloat()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Incoming(theme: Theme, view: AndroidBbs.View, onChoose: (BbsDesk.Waiting, Choice) -> Unit) {
    val caller = view.waiting.first()
    // While this panel is up, the prompt over the rest of Goldenage stays away: the call is shown once.
    DisposableEffect(Unit) { incomingOnPage.value = true; onDispose { incomingOnPage.value = false } }
    // INV-286: focus arrives on the caller, never on a choice, so the first press lets nobody in.
    val here = remember(caller.number) { FocusRequester() }
    val inputModes = LocalInputModeManager.current
    val inputMode = inputModes.inputMode
    var panelHasFocus by remember(caller.number) { mutableStateOf(false) }
    val bindAnyButton = LocalBbsUiHost.current.bindAnyButton
    LaunchedEffect(caller.number, inputMode) { runCatching { here.requestFocus() } }
    DisposableEffect(caller.number, bindAnyButton, inputModes) {
        // Android can assign default focus while switching out of touch mode. That first press may only
        // restore caller focus; it must not activate a header action or an approval outside this panel.
        val unbind = bindAnyButton {
            if (inputModes.inputMode != InputMode.Keyboard || !panelHasFocus) {
                inputModes.requestInputMode(InputMode.Keyboard)
                runCatching { here.requestFocus() }
                true
            } else false
        }
        onDispose { unbind() }
    }
    val waited = ((AndroidBbs.elapsed() - caller.since) / 1000).coerceAtLeast(0)
    Term(stringResource(R.string.bbs_incoming), theme, size = MetricRole.HEAD, bold = true)
    Column(Modifier.weight(1f).fillMaxWidth().onFocusChanged { panelHasFocus = it.hasFocus }
        .focusGroup().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
    Boxed(theme, Modifier.fillMaxWidth().then(LocalBbsUiHost.current.primaryFocus).focusRequester(here).focusable()
        .semantics { contentDescription = "${caller.name} ${caller.number}" }) {
        Term(caller.name, theme, size = MetricRole.TITLE, bold = true)
        Term(stringResource(R.string.bbs_caller_number, caller.number), theme)
        Term(stringResource(R.string.bbs_waiting_for, waited / 60, waited % 60), theme)
        Term(stringResource(R.string.bbs_nothing_shared, view.friendsOn, view.limit), theme)
    }
    Term(stringResource(R.string.bbs_let_in_for, caller.name), theme, bold = true)
    // Letting someone into a full BBS tells them it is full: said before the choice, never learned afterwards (INV-318).
    if (view.friendsOn >= view.limit) Term(stringResource(R.string.bbs_incoming_full, view.limit), theme, bold = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        TermButton(stringResource(R.string.bbs_one_hour), theme) { onChoose(caller, Choice.HOUR) }
        TermButton(stringResource(R.string.bbs_one_day), theme) { onChoose(caller, Choice.DAY) }
        TermButton(stringResource(R.string.bbs_always), theme) { onChoose(caller, Choice.ALWAYS) }
        TermButton(stringResource(R.string.bbs_decline), theme) { onChoose(caller, Choice.DECLINE) }
        TermButton(stringResource(R.string.bbs_block), theme) { onChoose(caller, Choice.BLOCK) }
    }
    view.messages.firstOrNull { it.fingerprint == com.goldenageretro.peer.relay.NostrEvent.hex(caller.fingerprint) }?.let { message ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
            Term(stringResource(R.string.bbs_left_message, caller.name, message.durationMs / 1000 / 60, message.durationMs / 1000 % 60), theme)
            PlayButton(theme, message.audio)
        }
    }
    if (view.waiting.size > 1) {
        Term(stringResource(R.string.bbs_also_waiting, view.waiting.size - 1), theme, bold = true)
        view.waiting.drop(1).forEach { Term("${it.name}  ${it.number}", theme) }
    }
    Term(stringResource(R.string.bbs_incoming_foot), theme)
    }
}

/**
 * While waiting for the SYSOP (baseline 82): their greeting, played only when chosen, and this call's one voice message —
 * recorded here (the microphone open only while recording, INV-295), checked, then sent. The BBS's answer is said.
 */
@Composable
private fun WaitingVoice(theme: Theme, call: com.goldenageretro.bbs.BbsDialer.View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // This call's one message (INV-869): hidden, the recording ends and nothing of it is sent (baseline 548; INV-161);
    // leaving the page stops it (INV-295).
    val recording = remember { VoiceNoteRecording() }
    RecordingFollowsThePage(recording)
    fun record() {
        val r = com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir)
        recording.started(r)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (r.isCancelled) com.goldenageretro.bbs.android.VoiceRecorder.Result.Cancelled else AndroidBbs.pcm()?.let(r::record)
            }
            recording.ended(result, R.string.bbs_message_refused)?.let { made ->
                val sent = AndroidBbs.call?.leaveMessage(made.audio) == true
                recording.kept(if (sent) null else R.string.bbs_message_refused)
            }
        }
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else recording.noMicrophone()
    }
    call.greeting?.let { g ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            Term(stringResource(R.string.bbs_greeting_waiting), theme)
            PlayButton(theme, g)
        }
    }
    val r = recording.recorder
    when {
        call.messageResult != null -> Term(stringResource(when (call.messageResult) {
            com.goldenageretro.bbs.VoiceMail.Result.KEPT -> R.string.bbs_message_kept
            com.goldenageretro.bbs.VoiceMail.Result.OFF -> R.string.bbs_message_off
            com.goldenageretro.bbs.VoiceMail.Result.FULL -> R.string.bbs_message_full
            else -> R.string.bbs_message_refused
        }), theme, bold = true)
        call.messageSent -> Term(stringResource(R.string.bbs_message_sending), theme)
        r != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            val left = recording.secondsLeft()
            Term(androidx.compose.ui.res.pluralStringResource(R.plurals.bbs_recording_left, left, left), theme, bold = true)
            TermButton(stringResource(R.string.bbs_stop), theme) { r.stop() }
        }
        else -> TermButton(stringResource(R.string.bbs_leave_message), theme) {
            val allowed = (com.goldenageretro.bbs.android.DebugHookGuard.isDebuggable(context) && AndroidBbs.pcmForTesting != null) ||
                context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (allowed) record() else permission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    recording.note?.let { Term(stringResource(it), theme) }
}

/**
 * A recording on this page follows it (INV-295): Goldenage hidden ends it and keeps nothing (baseline 548; INV-161);
 * the page going away stops it at once. While it runs, the time it has run is read for the time left.
 */
@Composable
private fun RecordingFollowsThePage(recording: VoiceNoteRecording) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) recording.hidden()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); recording.leftPage() }
    }
    val following = recording.recorder
    LaunchedEffect(following) {
        val r = following ?: return@LaunchedEffect
        while (recording.follow(r, r.elapsedMs)) delay(RECORDING_POLL_MS)
    }
}

private const val RECORDING_POLL_MS = 200L

/**
 * Plays [audio] when chosen, never by itself (INV-212), and only if Goldenage's check accepts it now (INV-294). A refused
 * or unplayable file says so.
 */
@Composable
private fun PlayButton(theme: Theme, audio: ByteArray) {
    val context = LocalContext.current
    val player = remember { com.goldenageretro.bbs.android.VoicePlayer(context.cacheDir) }
    androidx.compose.runtime.DisposableEffect(player) { onDispose { player.stop() } }
    var failed by remember { mutableStateOf(false) }
    TermButton(stringResource(R.string.bbs_play), theme) { failed = !player.play(audio) }
    if (failed) Term(stringResource(R.string.bbs_cannot_play), theme)
}

/**
 * Voice mail (baseline 81): the greeting — Record (the microphone open only until Stop, 30 seconds or leaving the page,
 * with the time left shown; INV-295), Play, Delete — voice mail on or off (only with a greeting), and the messages.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Voice(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // The greeting's recording (INV-869): leaving the page stops it at once (INV-295). Goldenage hidden ends it and
    // keeps nothing of it: the greeting already kept stays as it was (baseline 548; INV-161), and the person is told on
    // return.
    val recording = remember { VoiceNoteRecording() }
    RecordingFollowsThePage(recording)
    fun record() {
        val r = com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir)
        recording.started(r)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (r.isCancelled) return@withContext com.goldenageretro.bbs.android.VoiceRecorder.Result.Cancelled
                val source = AndroidBbs.pcm() ?: return@withContext null
                r.record(source)
            }
            recording.ended(result, R.string.bbs_greeting_refused)?.let { made ->
                val saved = withContext(Dispatchers.IO) { AndroidBbs.setGreeting(context, made.audio) }
                recording.kept(if (saved) R.string.bbs_greeting_saved else R.string.bbs_greeting_refused)
            }
            onChanged()
        }
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else recording.noMicrophone()
    }
    fun act(block: () -> Unit) = scope.launch { performStateAction(block); onChanged() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_voice), theme, size = MetricRole.HEAD, bold = true)
    }
    Boxed(theme, Modifier.fillMaxWidth()) {
        Term(if (view.greeting != null) stringResource(R.string.bbs_greeting_length, view.greetingMs / 1000 / 60, view.greetingMs / 1000 % 60)
            else stringResource(R.string.bbs_no_greeting), theme, bold = true)
        val r = recording.recorder
        if (r != null) recording.secondsLeft().let { left ->
            Term(androidx.compose.ui.res.pluralStringResource(R.plurals.bbs_recording_left, left, left), theme, bold = true)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            if (r != null) TermButton(stringResource(R.string.bbs_stop), theme) { r.stop() }
            else TermButton(stringResource(R.string.bbs_record), theme) {
                val allowed = (com.goldenageretro.bbs.android.DebugHookGuard.isDebuggable(context) && AndroidBbs.pcmForTesting != null) ||
                    context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (allowed) record() else permission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
            view.greeting?.let { g ->
                PlayButton(theme, g)
                TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.clearGreeting(context) } }
            }
        }
        recording.note?.let { Term(stringResource(it), theme) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        Term(stringResource(if (view.voiceOn) R.string.bbs_voice_on else R.string.bbs_voice_off), theme, bold = true)
        if (view.voiceOn) TermButton(stringResource(R.string.bbs_turn_off), theme) { act { AndroidBbs.setVoiceOn(context, false) } }
        else if (view.greeting != null) TermButton(stringResource(R.string.bbs_turn_on), theme) { act { AndroidBbs.setVoiceOn(context, true) } }
    }
    if (view.greeting == null) Term(stringResource(R.string.bbs_voice_needs_greeting), theme)
    Term(stringResource(R.string.bbs_messages, view.messages.size), theme, bold = true)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        view.messages.forEach { message ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${message.name}  ${message.number}  ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(message.at))}  " +
                    "${message.durationMs / 1000 / 60}:${"%02d".format(message.durationMs / 1000 % 60)}", theme)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                    PlayButton(theme, message.audio)
                    TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.deleteMessage(context, message.fingerprint) } }
                }
            }
        }
    }
}

/**
 * The BBS chat as the SYSOP sees it (baseline 80; the approved chat drawing): every line from connected friends and the
 * SYSOP, and the SYSOP's own line to all of them. Text only, at most 500 characters (INV-145); the BBS must be on.
 */
@Composable
private fun ColumnScope.Chat(theme: Theme, view: AndroidBbs.View, onSend: (String) -> Unit, onBack: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    // The SYSOP's unsent line is typed text: a font, language, display-size or dark-mode change keeps it (INV-324, baseline
    // 552). Sent lines are never saved here.
    var line by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    Term(stringResource(R.string.bbs_chat), theme, size = MetricRole.HEAD, bold = true)
    // Input and choices above the conversation: an on-screen keyboard can only ever cover conversation (INV-292).
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        fun send() { val text = line.trim(); if (text.isNotEmpty()) { onSend(text); line = "" } }
        if (view.on) Field(line, stringResource(R.string.bbs_field_chat), theme, Modifier.weight(1f), onAction = ::send) { line = it }
        if (view.on) TermButton(stringResource(R.string.bbs_send), theme) { send() }
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
    }
    Boxed(theme, Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            if (!view.on) Term(stringResource(R.string.bbs_chat_off), theme)
            else if (view.chat.isEmpty()) Term(stringResource(R.string.bbs_chat_empty), theme)
            view.chat.asReversed().forEach { Term("${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.at))} ${it.fromName}: ${it.text}", theme) }
        }
    }
}

/**
 * The caller's boards (baseline 86): the boards this friend may see; a board's posts newest first, and a post of their own,
 * the field and its choices at the top (INV-293). Text only, cleaned by the BBS (INV-145, INV-300).
 */
@Composable
private fun ColumnScope.CallerBoards(theme: Theme, call: com.goldenageretro.bbs.BbsDialer.View, onHangUp: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    var board by remember { mutableStateOf<String?>(null) }
    val open = board?.let { id -> call.boards.firstOrNull { it.id == id } }
    if (open == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(gap / 2)) { TermButton(stringResource(R.string.bbs_hang_up), theme, onClick = onHangUp) }
        if (call.boards.isEmpty()) Term(stringResource(R.string.bbs_no_boards_caller), theme)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            call.boards.forEach { b -> TermButton(b.name, theme) { board = b.id; AndroidBbs.call?.read(b.id) } }
        }
    } else OpenBoard(theme, open, call.posts[open.id].orEmpty(), onBack = { board = null })
}

@Composable
private fun ColumnScope.OpenBoard(theme: Theme, open: com.goldenageretro.bbs.BbsGuest.Board,
    posts: List<com.goldenageretro.bbs.BbsGuest.Post>, onBack: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    val line = remember { TypedLine() }
    Term(open.name, theme, bold = true)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        fun post() { line.take()?.let { AndroidBbs.call?.post(open.id, it) } }
        Field(line.text, stringResource(R.string.bbs_field_post), theme, Modifier.weight(1f), onAction = ::post) {
            line.edit(it)
        }
        TermButton(stringResource(R.string.bbs_post), theme) { post() }
        TermButton(stringResource(R.string.bbs_back), theme, onClick = onBack)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        if (posts.isEmpty()) Term(stringResource(R.string.bbs_no_posts), theme)
        posts.sortedByDescending { it.at }.forEach { Term("${it.from}: ${it.text}", theme) }
    }
}

/**
 * The SYSOP's message boards (baseline 86; the approved Manage drawing): new boards, open or private; rename and remove;
 * who may see a private board (access removed takes effect at once, INV-211); every post, newest first, with Delete.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Boards(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // The board name being typed (INV-869): taken trimmed by New board, New private board or Rename.
    val name = remember { TypedLine() }
    fun act(block: () -> Unit) = scope.launch { performStateAction(block); onChanged() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_boards), theme, size = MetricRole.HEAD, bold = true)
    }
    Term(stringResource(R.string.bbs_board_name), theme, bold = true)
    // The name on its own line, its choices wrapping beneath: on one row a portrait screen squeezed the field to a sliver.
    Field(name.text, stringResource(R.string.bbs_board_name), theme, Modifier.fillMaxWidth()) { name.edit(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        TermButton(stringResource(R.string.bbs_new_board), theme) {
            name.take()?.let { n -> act { AndroidBbs.createBoard(context, n, false) } }
        }
        TermButton(stringResource(R.string.bbs_new_private_board), theme) {
            name.take()?.let { n -> act { AndroidBbs.createBoard(context, n, true) } }
        }
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        if (view.boards.isEmpty()) Term(stringResource(R.string.bbs_no_boards), theme)
        view.boards.forEach { board ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${board.name} · ${stringResource(if (board.isPrivate) R.string.bbs_board_private else R.string.bbs_board_open)}", theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_rename_board), theme) {
                        name.take()?.let { n -> act { AndroidBbs.renameBoard(context, board.id, n) } }
                    }
                    TermButton(stringResource(R.string.bbs_remove_board), theme) { act { AndroidBbs.removeBoard(context, board.id) } }
                }
                if (board.isPrivate) FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    view.devices.filter { !it.blocked }.forEach { device ->
                        val member = device.fingerprint in board.members
                        TermButton("${if (member) "✓" else "+"} ${device.name.ifEmpty { device.number }}", theme) {
                            act { AndroidBbs.setMember(context, board.id, device.fingerprint, !member) }
                        }
                    }
                }
                view.posts[board.id].orEmpty().sortedByDescending { it.at }.forEach { post ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                        Term("${post.fromName}: ${post.text}", theme, modifier = Modifier.weight(1f))
                        TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.deletePost(context, board.id, post.id) } }
                    }
                }
            }
        }
    }
}

/**
 * The caller's files (baseline 90): the areas this friend may see, an area's files with their sizes, one download at a
 * time into the Goldenage BBS folder picked once — checked and never replacing anything there (INV-143, INV-311, INV-312).
 */
@Composable
private fun ColumnScope.CallerFiles(theme: Theme, owner: BbsDialer, call: BbsDialer.View, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    var folder by remember(owner) { mutableStateOf<android.net.Uri?>(null) }
    var choosingFolder by remember(owner) { mutableStateOf(false) }
    // The area open, the file being picked to send and its preparation, each checked against the call (INV-869).
    val upload = remember(owner) { CallerUploadState(owner) }
    val sentNotice = remember(owner) { TransferFeedback() }
    val savedNotice = remember(owner) { TransferFeedback() }
    DisposableEffect(owner) { onDispose { upload.dispose() } }
    LaunchedEffect(owner) {
        owner.listAreas()
        folder = withContext(Dispatchers.IO) { AndroidBbs.folder(context) }
    }
    val choose = LocalBbsUiHost.current.selectFolder(theme) { picked ->
        val kept = withContext(Dispatchers.IO) {
            AndroidBbs.setFolder(context, picked).also { ok -> if (ok) AndroidBbs.updateCallDownloadFolder(context) }
        }
        if (kept) { folder = picked; choosingFolder = false }
        kept
    }
    if (choosingFolder) {
        BackHandler { choosingFolder = false }
        TermButton(stringResource(R.string.bbs_back), theme, primary = true) { choosingFolder = false }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(gap / 2)) {
            Term(stringResource(R.string.bbs_download_folder_title), theme, size = MetricRole.HEAD, bold = true)
            Term(stringResource(R.string.bbs_folder_needed), theme)
            TermButton(stringResource(R.string.bbs_folder_choose), theme) { choose() }
            InternalBbsFolderChoice(theme, updateCall = true) { picked, _ -> folder = picked; choosingFolder = false }
        }
        return
    }
    val open = upload.area?.let { id -> call.areas.firstOrNull { it.id == id } }
    val send = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { picked ->
        if (picked == null) { upload.pickerClosed(); sentNotice.cancel(); return@rememberLauncherForActivityResult }
        val sending = upload.picked(AndroidBbs.call) ?: return@rememberLauncherForActivityResult
        upload.preparingIn(scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AndroidBbs.uploadPicked(context, sending.owner, sending.area, picked)
                }
                // Submitted is only async dispatch, never a saved/sent claim.
                upload.prepared(sending, AndroidBbs.call, (result as? AndroidBbs.PickedUploadResult.Refused)?.reason)
            } finally { upload.preparationEnded() }
        })
    }
    fun back() { if (open == null) onBack() else upload.closeArea() }
    BackHandler(onBack = ::back)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = ::back)
        Term(open?.name ?: stringResource(R.string.bbs_files_caller), theme, modifier = Modifier.weight(1f),
            size = MetricRole.HEAD, bold = true)
        if (open != null && open.uploads && call.sending == null) TermButton(stringResource(R.string.bbs_send_file), theme,
            enabled = upload.canSend) {
            // Bound to this call BEFORE Android opens the picker.
            if (upload.choose(open.id, AndroidBbs.call)) {
                sentNotice.begin(call.sentRevision, call.notSent, call.relayFileDispositions["upload"]?.request)
                send.launch(arrayOf("*/*"))
            }
        }
    }
    call.sending?.let { u ->
        FileProgress(theme, stringResource(R.string.bbs_sending, (fileProgressFraction(u.sent, u.size) * 100).toInt()),
            fileProgressFraction(u.sent, u.size))
    }
    val transferActive = upload.choosing != null || upload.preparing || call.sending != null || call.downloading != null
    sentNotice.completed(call.sent, transferActive,
        upload.refusal != null || call.pickedUploadRefusal != null, revision = call.sentRevision)?.let {
        FileCompleted(theme, stringResource(R.string.bbs_sent_file, it))
    }
    if (upload.preparing) Term(stringResource(R.string.bbs_picked_upload_preparing), theme)
    call.downloading?.let { d ->
        val fraction = fileProgressFraction(d.written, d.size)
        FileProgress(theme, stringResource(R.string.bbs_downloading, d.name, (fraction * 100).toInt()), fraction)
    }
    savedNotice.completed(call.saved, transferActive, revision = call.savedRevision)?.let {
        FileCompleted(theme, stringResource(R.string.bbs_saved_file, it))
    }
    val refusal = upload.refusal ?: call.pickedUploadRefusal ?: call.relayFileRefusal ?: call.refusals.lastOrNull()
    val relayFailure = call.relayFileDispositions.values.firstOrNull { result ->
        val notice = if (result.direction == "upload") sentNotice else savedNotice
        notice.accepts(result.request) && result.result in setOf(
            RelayFileDisposition.Result.FAILED, RelayFileDisposition.Result.UNCONFIRMED)
    }
    // Prefer the observed reason to a second generic failure for the same file.
    if (!transferActive) when {
        refusal != null -> Term(fileRefusalText(refusal), theme)
        relayFailure?.result == RelayFileDisposition.Result.UNCONFIRMED ->
            Term(stringResource(R.string.bbs_relay_transfer_unconfirmed), theme)
        relayFailure != null -> Term(stringResource(
            if (relayFailure.direction == "upload") R.string.bbs_not_sent_file else R.string.bbs_not_saved_file), theme)
        sentNotice.failed(call.notSent, false) -> Term(stringResource(R.string.bbs_not_sent_file), theme)
        savedNotice.failed(call.notSaved, false) -> Term(stringResource(R.string.bbs_not_saved_file), theme)
        call.relayFileRoute == RelayFileRoute.ENDED -> Term(stringResource(R.string.bbs_relay_live_unavailable), theme)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        AndroidBbs.callerRelayChoice(owner)?.takeIf { it != AndroidBbs.RelayChoice.PERMITTED && it != AndroidBbs
            .RelayChoice.AUTOMATIC }?.let { choice ->
            Term(stringResource(when (choice) {
                AndroidBbs.RelayChoice.DISABLED -> R.string.bbs_relay_call_disabled
                AndroidBbs.RelayChoice.INVALID -> R.string.bbs_relay_call_invalid
                AndroidBbs.RelayChoice.NOT_PERMITTED -> R.string.bbs_relay_call_not_permitted
                AndroidBbs.RelayChoice.PENDING -> R.string.bbs_relay_call_pending
                AndroidBbs.RelayChoice.FAILED -> R.string.bbs_relay_call_failed
                AndroidBbs.RelayChoice.WAITING -> R.string.bbs_relay_call_waiting
                else -> R.string.bbs_relay_call_unavailable
            }), theme)
        }
        if (AndroidBbs.callerReceivingUnavailable(owner)) {
            Term(stringResource(R.string.bbs_relay_receiving_new_call), theme)
        }
        if (AndroidBbs.callerRelayChoice(owner) == AndroidBbs.RelayChoice.AUTOMATIC &&
            call.effectiveLane == Rendezvous.State.SLOW_LANE &&
            call.relayFileRoute == RelayFileRoute.WAITING)
            Term(stringResource(R.string.bbs_relay_automatic_preparing), theme)
        if (open == null) {
            if (call.areas.isEmpty()) Term(stringResource(R.string.bbs_no_areas_caller), theme)
            call.areas.forEach { a -> TermButton(a.name, theme) {
                if (upload.openArea(a.id, AndroidBbs.call)) owner.listFiles(a.id)
            } }
        } else {
            val files = call.files[open.id]
            if (files == null) Term(stringResource(R.string.bbs_files_reading), theme)
            else if (files.isEmpty()) Term(stringResource(R.string.bbs_no_files), theme)
            files.orEmpty().forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                    Term("${f.name} · ${android.text.format.Formatter.formatShortFileSize(context, f.size)}", theme, modifier = Modifier.weight(1f))
                    if (call.downloading == null) TermButton(stringResource(R.string.bbs_download), theme) {
                        if (folder == null) choosingFolder = true
                        else if (upload.admits(AndroidBbs.call)) {
                            savedNotice.begin(call.savedRevision, call.notSaved,
                                call.relayFileDispositions["download"]?.request)
                            owner.download(f.id)
                        }
                    }
                }
            }
        }
        TermButton(stringResource(R.string.bbs_download_folder_title), theme,
            enabled = !transferActive) { choosingFolder = true }
    }
}

/** The normal transfer display uses progress and a confirmed result, without transport diagnostics. */
@Composable
private fun FileProgress(theme: Theme, label: String, fraction: Float) {
    Term(label, theme, bold = true)
    val ink = theme.ink(LocalTermText.current)
    Canvas(Modifier.fillMaxWidth().height(theme.metric(MetricRole.GAP).dp / 2).progressSemantics(fraction)) {
        drawRect(ink.copy(alpha = .2f))
        drawRect(ink, size = size.copy(width = size.width * fraction))
    }
}

@Composable
private fun FileCompleted(theme: Theme, message: String) {
    Term(message, theme, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, bold = true)
}

@Composable
private fun fileRefusalText(reason: String): String = stringResource(when (reason) {
    "unreadable" -> R.string.bbs_send_unreadable
    "source-changed" -> R.string.bbs_picked_upload_source_changed
    "call-changed" -> R.string.bbs_picked_upload_call_changed
    "preparation-busy" -> R.string.bbs_picked_upload_preparation_busy
    "relay-unavailable" -> R.string.bbs_picked_upload_relay_unavailable
    "relay-too-large" -> R.string.bbs_picked_upload_relay_too_large
    "unknown-size" -> R.string.bbs_picked_upload_unknown_size
    "busy" -> R.string.bbs_files_busy
    "area-unavailable" -> R.string.bbs_picked_upload_area_unavailable
    "malformed-request" -> R.string.bbs_picked_upload_malformed_request
    "needs-direct" -> R.string.bbs_picked_upload_needs_direct
    "target-unqualified" -> R.string.bbs_relay_request_target
    "access-or-target-revoked" -> R.string.bbs_relay_request_revoked
    "not-accepted" -> R.string.bbs_files_not_accepted
    "gone" -> R.string.bbs_files_gone
    else -> R.string.bbs_picked_upload_refused
})

/**
 * The SYSOP's shared files (baseline 88; the approved Manage drawing): areas open to every friend or private; files added
 * from Android's own picker and read where they are, never copied; each shows its size and whether it is still there
 * (INV-304). Nothing is shared until added here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.SharedFiles(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    val files = remember { SharedFilesState() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val backFocus = remember { FocusRequester() }
    fun act(after: () -> Unit = {}, block: () -> Unit) = scope.launch {
        performStateAction(block); after(); onChanged()
    }
    fun back() { focus.clearFocus(); if (!files.back()) onBack() }
    BackHandler(enabled = files.panel != SharedFilesPanel.LIST, onBack = ::back)
    LaunchedEffect(view.areas.map { it.id }) { files.reconcile(view.areas.map { it.id }.toSet()) }
    LaunchedEffect(files.panel, files.area) { runCatching { backFocus.requestFocus() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val area = files.picked(uris.size) ?: return@rememberLauncherForActivityResult
        scope.launch {
            files.shared(withContext(Dispatchers.IO) { AndroidBbs.share(context, area, uris) })
            onChanged()
        }
    }
    val area = view.areas.firstOrNull { it.id == files.area }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme,
            modifier = Modifier.focusRequester(backFocus), primary = true, onClick = ::back)
        Term(when (files.panel) {
            SharedFilesPanel.CREATE -> stringResource(R.string.bbs_area_create_title)
            SharedFilesPanel.RENAME -> stringResource(R.string.bbs_area_rename_title)
            SharedFilesPanel.AREA -> area?.name ?: stringResource(R.string.bbs_files)
            SharedFilesPanel.LIST -> stringResource(R.string.bbs_files)
        }, theme, modifier = Modifier.weight(1f), size = MetricRole.HEAD, bold = true)
    }
    // Only Back and the current title are fixed. Every task remains reachable on a short screen or above the keyboard.
    androidx.compose.runtime.key(files.panel, files.area) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        files.status?.let { Term(shareStatusText(it), theme) }
        when (files.panel) {
            SharedFilesPanel.CREATE, SharedFilesPanel.RENAME -> {
                Term(stringResource(R.string.bbs_area_name), theme, bold = true)
                Field(files.name.text, stringResource(R.string.bbs_area_name), theme, Modifier.fillMaxWidth()) {
                    files.name.edit(it)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    if (files.panel == SharedFilesPanel.CREATE) {
                        TermButton(stringResource(R.string.bbs_new_area), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::created)) { AndroidBbs
                                    .createArea(context, name, false) }
                            }
                        }
                        TermButton(stringResource(R.string.bbs_new_private_area), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::created)) { AndroidBbs
                                    .createArea(context, name, true) }
                            }
                        }
                    } else if (area != null) {
                        TermButton(stringResource(R.string.bbs_area_save_name), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::renamed)) { AndroidBbs
                                    .renameArea(context, area.id, name) }
                            }
                        }
                    }
                }
            }
            SharedFilesPanel.LIST -> {
                TermButton(stringResource(R.string.bbs_area_create_title), theme) { files.create() }
                if (view.areas.isEmpty()) Term(stringResource(R.string.bbs_no_areas), theme)
                view.areas.forEach { entry ->
                    Boxed(theme, Modifier.fillMaxWidth()) {
                        TermButton(entry.name, theme, modifier = Modifier.fillMaxWidth()) { files.open(entry.id) }
                        val count = view.shared[entry.id].orEmpty().size
                        Term(stringResource(if (entry.isPrivate) R.string.bbs_board_private else R.string
                            .bbs_board_open) +
                            " · " + pluralStringResource(R.plurals.bbs_area_file_count, count, count), theme)
                    }
                }
            }
            SharedFilesPanel.AREA -> if (area != null) {
                Term(stringResource(if (area.isPrivate) R.string.bbs_board_private else R.string.bbs_board_open), theme)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_add_files), theme) {
                        focus.clearFocus(); files.addTo(area.id); picker.launch(arrayOf("*/*"))
                    }
                    TermButton(stringResource(if (files.settings) R.string.bbs_area_hide_settings else R.string
                        .bbs_area_settings), theme) {
                        files.showSettings()
                    }
                }
                if (files.settings) Boxed(theme, Modifier.fillMaxWidth()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                        TermButton(stringResource(if (area.acceptsUploads) R.string.bbs_uploads_on else R.string
                            .bbs_uploads_off), theme) {
                            val turnOn = !area.acceptsUploads
                            scope.launch {
                                val ready = !turnOn || withContext(Dispatchers.IO) { AndroidBbs
                                    .folder(context) } != null
                                if (ready) { withContext(Dispatchers.IO) { AndroidBbs.setAreaUploads(context,
                                    area.id, turnOn) }; onChanged() }
                                else files.needsFolder()
                            }
                        }
                        TermButton(stringResource(R.string.bbs_area_rename_title), theme) { files.rename(area.name) }
                        TermButton(stringResource(R.string.bbs_remove_board), theme) {
                            act(after = files.ifStillHere(files::created)) { AndroidBbs.removeArea(context, area.id) }
                        }
                    }
                    if (area.isPrivate) FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                        view.devices.filter { !it.blocked }.forEach { device ->
                            val member = device.fingerprint in area.members
                            TermButton("${if (member) "✓" else "+"} ${device.name.ifEmpty { device.number }}", theme) {
                                act { AndroidBbs.setAreaMember(context, area.id, device.fingerprint, !member) }
                            }
                        }
                    }
                    if (area.acceptsUploads) Term(stringResource(R.string.bbs_uploads_land, area.name), theme)
                }
                val shared = view.shared[area.id].orEmpty()
                if (shared.isEmpty()) Term(stringResource(R.string.bbs_no_files), theme)
                shared.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                        val size = android.text.format.Formatter.formatShortFileSize(context, file.size)
                        Term(if (file.available) "${file.name} · $size" else "${file.name} · ${stringResource(R.string.bbs_file_missing)}",
                            theme, modifier = Modifier.weight(1f))
                        TermButton(stringResource(R.string.bbs_remove_board), theme) { act { AndroidBbs.unshare(context, file.id) } }
                    }
                }
            }
        }
    }
    }
}

/**
 * The shared files screen's status line ([SharedFilesState.status]): adding, what was added and each refusal, or why
 * uploads cannot turn on.
 */
@Composable
private fun shareStatusText(status: ShareStatus): String = when (status) {
    is ShareStatus.Adding -> stringResource(R.string.bbs_files_adding, status.count)
    ShareStatus.NeedsFolder -> stringResource(R.string.bbs_uploads_need_folder)
    is ShareStatus.Added -> buildString {
        append(stringResource(R.string.bbs_files_added, status.added))
        status.refused.forEach { r ->
            append('\n')
            append(stringResource(when (r.reason) {
                AndroidBbs.Reason.UNREADABLE -> R.string.bbs_files_unreadable
                AndroidBbs.Reason.FULL -> R.string.bbs_files_full
                AndroidBbs.Reason.ALREADY_SHARED -> R.string.bbs_files_already
                AndroidBbs.Reason.BAD_NAME -> R.string.bbs_files_bad_name
            }, r.name))
        }
    }
}

/** XXX-XXX-XXXX from what was typed, or null until it has exactly ten digits. */
internal fun bbsNumber(typed: String): String? = typed.filter(Char::isDigit).takeIf { it.length == 10 }
    ?.let { "${it.substring(0, 3)}-${it.substring(3, 6)}-${it.substring(6)}" }

private data class CallerPresentation(val owner: BbsDialer, val view: BbsDialer.View)

/**
 * Connect to a Friend and the caller's view (baseline 79; the approved drawings, r2): dial a number or a remembered BBS,
 * the call's status in plain words, then the BBS's name, welcome and chat, and Hang up. A BBS whose key changed is refused
 * with no way on from here; Forget in the list is the only way (INV-290).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Connect(theme: Theme, onBack: () -> Unit,
    tabState: androidx.compose.runtime.MutableState<CallTab>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val withLocalAccess = rememberLocalNetworkAction()
    val gap = theme.metric(MetricRole.GAP).dp
    // The number being typed, the unsent chat line and which of the call's screens is open survive a font, language,
    // display-size or dark-mode change, as the call itself does (INV-324, baseline 552). Only typed text and two
    // choices are saved: never the caller, keys, identity or chat history (INV-368). The App Abuse Hotline (IMP-25.09)
    // is a local call, never the network. Their rules are in one holder (INV-869).
    val typed = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val chatLine = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val tab = tabState
    val hotlineOpen = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val screen = remember { CallScreenState(typed, chatLine, tab, hotlineOpen) }
    val hotline by screen::onHotline
    var call by remember { mutableStateOf(AndroidBbs.call?.let { CallerPresentation(it, it.view) }) }
    var book by remember { mutableStateOf(emptyList<com.goldenageretro.bbs.PhoneBook.Entry>()) }
    // A Forget that was not saved: what can be said (still remembered, or not confirmed) and its number.
    var forgetNote by remember { mutableStateOf<ForgetNote?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    // The paced call (baseline 87; INV-302): dial tone and keypad, ringing while it waits, the dial-up connection, then
    // Connected. Only what is shown and heard is paced; the real call underneath is never held.
    val sounds = remember { CallSounds(context.applicationContext) }
    // The pacing, its phase and how often the screen left the front, with their rules (INV-869).
    val pacedCall = remember { PacedCallState() }
    val phase by pacedCall::phase
    fun skip() = pacedCall.skip()
    // Never over a game (INV-213): leaving the front skips the pacing and stops the sound; leaving the page releases it.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val bindAnyButton = LocalBbsUiHost.current.bindAnyButton
    DisposableEffect(lifecycle) {
        sounds.setForeground(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> sounds.setForeground(true)
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE, androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    pacedCall.leftTheFront(); sounds.setForeground(false)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        // Any controller button skips, wherever focus is (INV-213): the activity hands this screen the first press.
        val unbind = bindAnyButton { if (phase != ConnectPacing.Phase.DONE) { skip(); true } else false }
        onDispose { lifecycle.removeObserver(observer); unbind(); sounds.release() }
    }
    // The recordings decoded while the person types a number, not when Dial is pressed.
    LaunchedEffect(sounds) { withContext(Dispatchers.IO) { runCatching { sounds.prepare() } } }
    LaunchedEffect(tick) {
        while (true) {
            val owner = AndroidBbs.call
            call = owner?.let { CallerPresentation(it, it.view) }
            pacedCall.follow(call?.view?.status, AndroidBbs.elapsed())
            // A device that cannot play a sound still gets its call: the sound is skipped, never the screen. The hotline plays
            // its own sounds; this loop leaves them alone (INV-757: it stopped them every half second on the Thor).
            if (!hotline && withContext(Dispatchers.IO) { runCatching { sounds.play(phase) }.isFailure }) skip()
            book = withContext(Dispatchers.IO) { AndroidBbs.book(context).all() }
            delay(if (phase == ConnectPacing.Phase.DONE) CALL_POLL_MS else PACING_TICK_MS)
        }
    }
    // Hanging up waits for the call's worker to stop: never on the main thread, so the screen never freezes.
    fun hangUp() = scope.launch { withContext(Dispatchers.IO) { AndroidBbs.hangUp() }; tick++ }
    fun dial(number: String) {
        if (!screen.dial(AbuseHotline.answers(number))) return
        withLocalAccess { scope.launch {
        val epoch = pacedCall.dialStarted()
        val paced = withContext(Dispatchers.IO) {
            val on = AndroidBbs.view(context).sounds
            // Paced on the monotonic clock: a clock set back mid-dial never holds the connect screen (INV-322).
            ConnectPacing(if (on) CallSounds.DIAL_MS else 0, if (on) CallSounds.HANDSHAKE_MS else 0, on, AndroidBbs.elapsed())
        }
        if (screen.dialed(withContext(Dispatchers.IO) { AndroidBbs.dial(context, number) })) {
            pacedCall.dialed(paced, epoch, lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        }
        tick++
    } }
    }
    if (hotline) { HotlineCall(theme, sounds) { screen.hotlineEnded() }; return }
    val presentation = call
    val current = presentation?.view
    // Read through the phase state so the screen follows every phase change (found by the paced-call test: stuck on Dialing…).
    val shown = current?.let { c -> pacedCall.shown(c.status) }
    if (current != null && shown == com.goldenageretro.bbs.BbsDialer.Status.CONNECTED) {
        // Connected: one line for the BBS, then the input and its choices in one row, then the conversation. Whatever an
        // on-screen keyboard leaves, the choices are at its top; the keyboard only ever covers conversation (INV-292).
        // The BBS's line alone, then Chat and Boards wrapping: on one row a long name squeezed the choices to nothing and
        // pushed every control below off a portrait screen (found by BbsPageTest on the API 37 phone profile).
        Term("${current.bbsName.ifEmpty { current.number }} · ${stringResource(R.string.bbs_call_connected)}", theme, bold = true)
        if (!current.network) Term(stringResource(R.string.bbs_call_network_lost), theme, bold = true)
        if (screen.shown == CallTab.FILES) {
            CallerFiles(theme, checkNotNull(presentation).owner, current,
                onBack = { screen.show(CallTab.CHAT) }); return
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            TermButton(stringResource(R.string.bbs_chat), theme) { screen.show(CallTab.CHAT) }
            TermButton(stringResource(R.string.bbs_boards), theme) { screen.show(CallTab.BOARDS) }
            TermButton(stringResource(R.string.bbs_files_caller), theme) { screen.show(CallTab.FILES) }
        }
        if (screen.shown == CallTab.BOARDS) { CallerBoards(theme, current, onHangUp = { hangUp() }); return }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            fun send() { screen.takeLine()?.let { AndroidBbs.call?.chat(it) } }
            Field(screen.chatLine, stringResource(R.string.bbs_field_chat), theme, Modifier.weight(1f),
                onAction = ::send) {
                screen.editLine(it)
            }
            TermButton(stringResource(R.string.bbs_send), theme) { send() }
            TermButton(stringResource(R.string.bbs_hang_up), theme) { hangUp() }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            current.chat.asReversed().forEach { Term("${it.from}: ${it.text}", theme) }
            if (current.welcome.isNotEmpty()) Term(current.welcome, theme, bold = true)
        }
        return
    }
    Term(stringResource(R.string.bbs_connect), theme, size = MetricRole.HEAD, bold = true)
    if (current != null && shown != null) Column(Modifier.weight(1f).fillMaxWidth()
        // A touch skips the call sounds straight to the real state (INV-213); buttons reach the activity's any-button.
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press) skip()
                }
            }
        }, verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        Boxed(theme, Modifier.fillMaxWidth()) {
            Term(if (current.bbsName.isNotEmpty()) current.bbsName else current.number, theme, size = MetricRole.TITLE, bold = true)
            Term(current.number, theme)
            // Why the call ended, in place of its status, for every reason the engine reports: the network (QA-09.16), the
            // friend's time up, a kick, or the BBS closing it (baseline 548; BBS-CONNECTION-CONTRACT.md §6).
            val ending = if (shown == current.status) current.ending else null
            Term(stringResource(if (phase == ConnectPacing.Phase.DIALING) R.string.bbs_call_dialing
                else ending?.let(::endingWords) ?: callStatus(shown)), theme, bold = true)
            if (current.status == com.goldenageretro.bbs.BbsDialer.Status.NOT_THE_SAME_BBS) Term(stringResource(R.string.bbs_call_changed_why), theme)
            if (!current.network && current.status in setOf(com.goldenageretro.bbs.BbsDialer.Status.LOOKING,
                    com.goldenageretro.bbs.BbsDialer.Status.WAITING, com.goldenageretro.bbs.BbsDialer.Status.CONNECTING))
                Term(stringResource(R.string.bbs_call_network_lost), theme)
            // A transfer the call's end cut short is reported, never dropped silently (QA-09.16).
            if (current.notSaved > 0) Term(stringResource(R.string.bbs_not_saved_file), theme)
            if (current.notSent > 0) Term(stringResource(R.string.bbs_not_sent_file), theme)
            if (current.welcome.isNotEmpty()) Term(current.welcome, theme)
        }
        if (shown == com.goldenageretro.bbs.BbsDialer.Status.WAITING) WaitingVoice(theme, current)
        run {
            Spacer(Modifier.weight(1f))
            val live = shown in setOf(com.goldenageretro.bbs.BbsDialer.Status.LOOKING, com.goldenageretro.bbs.BbsDialer.Status.WAITING,
                com.goldenageretro.bbs.BbsDialer.Status.CONNECTING)
            TermButton(stringResource(if (live) R.string.bbs_hang_up else R.string.bbs_call_done), theme, primary = true) { hangUp() }
        }
    }
    if (current != null) return
    // Only the idle dial form leaves Connect; an active call keeps its own controls.
    BackHandler(onBack = onBack)
    // The form and saved contacts share the available height. A fixed form can otherwise leave
    // a short handheld's contact list too small to reveal even one complete action.
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        Term(stringResource(R.string.bbs_dial_label), theme, bold = true)
        // Dial never does nothing: a number that is not ten digits is answered with what a BBS number is (surface run,
        // 2026-10-28; INV-638). The note goes once the person types again.
        fun tryDial() { screen.dialTyped()?.let(::dial) }
        Field(screen.number, stringResource(R.string.bbs_dial_label), theme, Modifier.fillMaxWidth(),
            onAction = ::tryDial) {
            screen.editNumber(it)
        }
        if (screen.incomplete) Term(stringResource(R.string.bbs_dial_incomplete), theme, bold = true)
        if (screen.noIdentity) Term(stringResource(R.string.bbs_no_number), theme)
        Row(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            TermButton(stringResource(R.string.bbs_dial), theme, primary = true) { tryDial() }
            TermButton(stringResource(R.string.bbs_back), theme, onClick = onBack)
        }
        Term(stringResource(R.string.bbs_dial_hint), theme)
        Term(stringResource(R.string.bbs_recent, book.size), theme, bold = true)
        forgetNote?.let { Term(stringResource(it.text, it.number), theme, bold = true) }
        book.forEach { entry ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${entry.name.ifEmpty { entry.number }}  ${entry.number}", theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                    TermButton(stringResource(R.string.bbs_dial), theme) { dial(entry.number) }
                    TermButton(stringResource(R.string.bbs_forget), theme) {
                        scope.launch {
                            val forgetting =
                                withContext(Dispatchers.IO) { AndroidBbs.book(context).forget(entry.number) }
                            forgetNote = when (forgetting) {
                                PhoneBook.Forgetting.FORGOTTEN -> null
                                PhoneBook.Forgetting.KEPT -> ForgetNote(R.string.bbs_forget_failed, entry.number)
                                PhoneBook.Forgetting.UNCONFIRMED ->
                                    ForgetNote(R.string.bbs_forget_unconfirmed, entry.number)
                            }
                            tick++
                        }
                    }
                }
            }
        }
    }
}

private const val CALL_POLL_MS = 500L

/** What the dial page says after a Forget that was not saved: [text] about [number] (finding 13-02). */
private data class ForgetNote(val text: Int, val number: String)

/** The BBS page's terminal frame, for tests that everything fits inside it (INV-309). */
/** Stable semantics identifier for the BBS page frame. */
const val FRAME_TAG = "bbs-frame"
private const val PACING_TICK_MS = 100L

/**
 * The words for why a call ended (IMPLEMENTATION-BASELINE-548): each [com.goldenageretro.bbs.BbsDialer.Ending] has its own, so a
 * new one cannot be added without them. The time-up words begin with BBS-CONNECTION-CONTRACT.md §6's own.
 */
fun endingWords(ending: com.goldenageretro.bbs.BbsDialer.Ending): Int = when (ending) {
    com.goldenageretro.bbs.BbsDialer.Ending.TIME_UP -> R.string.bbs_call_time_up
    com.goldenageretro.bbs.BbsDialer.Ending.KICKED -> R.string.bbs_call_kicked
    com.goldenageretro.bbs.BbsDialer.Ending.CLOSED -> R.string.bbs_call_closed
    com.goldenageretro.bbs.BbsDialer.Ending.NETWORK -> R.string.bbs_call_ended_network
}

private fun callStatus(status: com.goldenageretro.bbs.BbsDialer.Status): Int = when (status) {
    com.goldenageretro.bbs.BbsDialer.Status.LOOKING -> R.string.bbs_call_looking
    com.goldenageretro.bbs.BbsDialer.Status.NOT_FOUND -> R.string.bbs_call_not_found
    com.goldenageretro.bbs.BbsDialer.Status.WAITING -> R.string.bbs_call_waiting
    com.goldenageretro.bbs.BbsDialer.Status.CONNECTING -> R.string.bbs_call_connecting
    com.goldenageretro.bbs.BbsDialer.Status.CONNECTED -> R.string.bbs_call_connected
    com.goldenageretro.bbs.BbsDialer.Status.FULL -> R.string.bbs_call_full
    com.goldenageretro.bbs.BbsDialer.Status.DECLINED -> R.string.bbs_call_declined
    com.goldenageretro.bbs.BbsDialer.Status.UNAVAILABLE -> R.string.bbs_call_unavailable
    com.goldenageretro.bbs.BbsDialer.Status.NOT_THE_SAME_BBS -> R.string.bbs_call_changed
    com.goldenageretro.bbs.BbsDialer.Status.ENDED -> R.string.bbs_call_ended
}

/**
 * Trusted Devices (baseline 78; the approved drawing, r2): how many friends at once, every device decided on with how long
 * it is let in, and missed calls that can be let in later. Each choice acts at once and is kept (INV-289).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Devices(theme: Theme, view: AndroidBbs.View, onLimit: (Int) -> Unit,
    onDecide: (String, AndroidBbs.Decision) -> Unit, onBack: () -> Unit) {
    var expanded by remember { mutableStateOf<String?>(null) }
    val gap = theme.metric(MetricRole.GAP).dp
    PageHeading(stringResource(R.string.bbs_devices), theme, onBack)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        Term(stringResource(R.string.bbs_friends_at_once), theme)
        TermButton(stringResource(R.string.bbs_fewer_friends), theme,
            enabled = view.limit > 1) { onLimit(view.limit - 1) }
        Term(view.limit.toString(), theme, bold = true)
        TermButton(stringResource(R.string.bbs_more_friends), theme,
            enabled = view.limit < 10) { onLimit(view.limit + 1) }
        Term(stringResource(R.string.bbs_one_to_ten), theme)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        if (view.devices.isEmpty()) Term(stringResource(R.string.bbs_no_devices), theme)
        view.devices.forEach { device ->
            val connected = device.fingerprint in view.connectedKeys
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${if (connected) "●" else "○"} ${device.name.ifEmpty { device.number }}  ${device.number}", theme, bold = true)
                Term(allowed(device), theme)
                TermButton(stringResource(R.string.bbs_device_actions), theme,
                    selected = expanded == device.fingerprint) {
                    expanded = if (expanded == device.fingerprint) null else device.fingerprint
                }
                if (expanded == device.fingerprint) {
                // Kick, which comes and goes with the friend, is last: nothing slides under a finger as they leave (INV-558).
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    com.goldenageretro.bbs.DeviceChoices.of(device.blocked, device.paused, connected, device.length != null).forEach { choice ->
                        val (label, decision) = when (choice) {
                            com.goldenageretro.bbs.DeviceChoices.Choice.UNBLOCK -> R.string.bbs_unblock to AndroidBbs.Decision.UNBLOCK
                            com.goldenageretro.bbs.DeviceChoices.Choice.PAUSE -> R.string.bbs_pause to AndroidBbs.Decision.PAUSE
                            com.goldenageretro.bbs.DeviceChoices.Choice.RESUME -> R.string.bbs_resume to AndroidBbs.Decision.RESUME
                            com.goldenageretro.bbs.DeviceChoices.Choice.REMOVE -> R.string.bbs_remove to AndroidBbs.Decision.REMOVE
                            com.goldenageretro.bbs.DeviceChoices.Choice.BLOCK -> R.string.bbs_block to AndroidBbs.Decision.BLOCK
                            com.goldenageretro.bbs.DeviceChoices.Choice.KICK -> R.string.bbs_kick to AndroidBbs.Decision.KICK
                        }
                        TermButton(stringResource(label), theme) { onDecide(device.fingerprint, decision) }
                    }
                }
                }
            }
        }
        if (view.missed.isNotEmpty()) Term(stringResource(R.string.bbs_missed, view.missed.size), theme, bold = true)
        view.missed.forEach { call ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${call.name}  ${call.number}  ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(call.lastAt))}", theme)
                Term(stringResource(R.string.bbs_let_in_for, call.name), theme)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_one_hour), theme) { onDecide(call.fingerprint, AndroidBbs.Decision.HOUR) }
                    TermButton(stringResource(R.string.bbs_one_day), theme) { onDecide(call.fingerprint, AndroidBbs.Decision.DAY) }
                    TermButton(stringResource(R.string.bbs_always), theme) { onDecide(call.fingerprint, AndroidBbs.Decision.ALWAYS) }
                    TermButton(stringResource(R.string.bbs_block), theme) { onDecide(call.fingerprint, AndroidBbs.Decision.BLOCK) }
                }
            }
        }
    }
}

/** How long a device is let in, as the drawing says it: Always, time left, not started, Paused, Blocked. */
@Composable
private fun allowed(device: com.goldenageretro.bbs.TrustStore.Device): String = when {
    device.blocked -> stringResource(R.string.bbs_allowed_blocked)
    device.paused -> stringResource(R.string.bbs_allowed_paused)
    device.length == com.goldenageretro.bbs.TrustStore.Length.ALWAYS -> stringResource(R.string.bbs_always)
    device.endsAt == null -> stringResource(R.string.bbs_allowed_not_started,
        stringResource(if (device.length == com.goldenageretro.bbs.TrustStore.Length.HOUR) R.string.bbs_one_hour else R.string.bbs_one_day))
    // On the trust store's own clock (INV-222): a clock set back never shows more time left than the approval has.
    else -> ((checkNotNull(device.endsAt) - AndroidBbs.steady()) / 60_000).coerceAtLeast(0).let { minutes ->
        if (minutes >= 60) stringResource(R.string.bbs_allowed_hours_left, minutes / 60, minutes % 60)
        else stringResource(R.string.bbs_allowed_minutes_left, minutes)
    }
}

/** An explicit app-owned choice remains reachable even when Android supplies a system tree picker. */
@Composable
private fun InternalBbsFolderChoice(theme: Theme, updateCall: Boolean = false,
    chosen: (android.net.Uri, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // One choice per press, busy from the press itself: a quick second press never writes the folder twice (INV-879).
    val choosing = remember { BusyAction() }
    TermButton(stringResource(R.string.bbs_folder_internal), theme, enabled = !choosing.busy) {
        if (choosing.start()) scope.launch {
            try {
                val kept = withContext(Dispatchers.IO) {
                    val uri = com.goldenageretro.bbs.android.OwnedBbsStorage.uri(context, "internal", "")
                    if (!AndroidBbs.setFolder(context, uri)) null else {
                        if (updateCall) AndroidBbs.updateCallDownloadFolder(context)
                        uri to AndroidBbs.folderName(context, uri)
                    }
                }
                if (kept == null) choosing.fail() else chosen(kept.first, kept.second)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                choosing.fail()
            } finally {
                choosing.end()
            }
        }
    }
    if (choosing.failed) Term(stringResource(R.string.bbs_folder_internal_failed), theme, bold = true)
}

/** The BBS's name and welcome, saved as soon as typing pauses (INV-283; automatic persistence), with what happened said. */
private enum class SettingsPanel { ROOT, IDENTITY, STORAGE, APPEARANCE, CONNECTION }

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ColumnScope.Manage(theme: Theme, view: AndroidBbs.View, onGreen: (Boolean) -> Unit, onSounds: (Boolean) -> Unit,
    onBack: () -> Unit) {
    var panel by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsPanel.ROOT) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun back() { focus.clearFocus(); if (panel == SettingsPanel.ROOT) onBack() else panel = SettingsPanel.ROOT }
    BackHandler(enabled = panel != SettingsPanel.ROOT, onBack = ::back)
    if (panel == SettingsPanel.IDENTITY) { ManageName(theme, view, ::back); return }
    val title = when (panel) {
        SettingsPanel.ROOT -> R.string.bbs_manage
        SettingsPanel.STORAGE -> R.string.bbs_settings_storage
        SettingsPanel.APPEARANCE -> R.string.bbs_settings_appearance
        SettingsPanel.CONNECTION -> R.string.bbs_settings_connection
        SettingsPanel.IDENTITY -> R.string.bbs_settings_identity
    }
    PageHeading(stringResource(title), theme, ::back)
    androidx.compose.runtime.key(panel) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        val context = LocalContext.current
        when (panel) {
            SettingsPanel.ROOT -> listOf(SettingsPanel.IDENTITY to R.string.bbs_settings_identity,
                SettingsPanel.STORAGE to R.string.bbs_settings_storage,
                SettingsPanel.APPEARANCE to R.string.bbs_settings_appearance,
                SettingsPanel.CONNECTION to R.string.bbs_settings_connection).forEach { (destination, label) ->
                TermButton(stringResource(label), theme, Modifier.fillMaxWidth()) { panel = destination }
            }
            SettingsPanel.STORAGE -> {
                // The Goldenage BBS folder, chosen here before any call as well as from a call's
                // Files (baseline 90; INV-314).
                var folderLine by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) {
                    folderLine = withContext(Dispatchers.IO) {
                        AndroidBbs.folder(context)?.let { AndroidBbs.folderName(context, it) }
                    } ?: ""
                }
                val chooseFolder = LocalBbsUiHost.current.selectFolder(theme) { picked ->
                    val name = withContext(Dispatchers.IO) {
                        if (AndroidBbs.setFolder(context, picked)) AndroidBbs.folderName(context, picked) else null
                    }
                    if (name != null) folderLine = name
                    name != null
                }
                Term(stringResource(R.string.bbs_folder_title), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_folder_choose), theme) { chooseFolder() }
                    InternalBbsFolderChoice(theme) { _, name -> folderLine = name }
                    folderLine?.let { Term(if (it.isEmpty()) stringResource(R.string
                        .bbs_folder_none) else stringResource(R.string.bbs_folder_is, it), theme) }
                }
                Term(stringResource(R.string.bbs_folder_internal_note), theme)
            }
            SettingsPanel.APPEARANCE -> {
                Term(stringResource(R.string.bbs_look), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_look_1990s), theme) { onGreen(false) }
                    TermButton(stringResource(R.string.bbs_look_green), theme) { onGreen(true) }
                    Term(stringResource(if (view.green) R.string.bbs_look_now_green else R.string
                        .bbs_look_now_1990s), theme)
                }
                Term(stringResource(R.string.bbs_sounds), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_sounds_on), theme) { onSounds(true) }
                    TermButton(stringResource(R.string.bbs_sounds_off), theme) { onSounds(false) }
                    Term(stringResource(if (view.sounds) R.string.bbs_sounds_now_on else R.string
                        .bbs_sounds_now_off), theme)
                }
                KeepOn(theme)
            }
            SettingsPanel.CONNECTION -> RelaySettings(theme, view)
            SettingsPanel.IDENTITY -> Unit
        }
    }
    }
}

@Composable
private fun ColumnScope.ManageName(theme: Theme, view: AndroidBbs.View, onBack: () -> Unit) {
    val context = LocalContext.current
    // The name and welcome as typed, and what their last write came to (INV-283, INV-91).
    val retained = remember {
        AndroidBbs.nameEditForUi()?.takeIf {
            it.write != AndroidBbs.NameEditWrite.SAVED || view.nameEdit != it
        }
    }
    val draft = remember {
        BbsNameDraft(retained?.edit?.name ?: view.name, retained?.edit?.welcome ?: view.welcome)
    }
    var nameEdit by remember { mutableStateOf(retained?.edit) }
    fun edited() {
        nameEdit = AndroidBbs.editName(draft.name, draft.welcome)
        if (nameEdit != null) draft.saving() else draft.wrote(NameWrite.NOT_SAVED)
    }
    LaunchedEffect(nameEdit) {
        val edit = nameEdit ?: return@LaunchedEffect
        delay(SAVE_AFTER_MS)
        AndroidBbs.readyNameEdit(edit)
    }
    // Read the stable state delegate at disposal, including an edit made before its next recomposition.
    DisposableEffect(draft) { onDispose { nameEdit?.let(AndroidBbs::readyNameEdit) } }
    LaunchedEffect(view.nameEdit) {
        val observed = view.nameEdit
        if (observed != null && observed.edit === nameEdit) when (observed.write) {
            AndroidBbs.NameEditWrite.PENDING -> draft.saving()
            AndroidBbs.NameEditWrite.SAVED -> draft.wrote(NameWrite.SAVED)
            AndroidBbs.NameEditWrite.NOT_SAVED -> draft.wrote(NameWrite.NOT_SAVED)
            AndroidBbs.NameEditWrite.FAILED -> draft.wrote(NameWrite.FAILED)
        }
    }
    LaunchedEffect(view.on, view.writeFailed, view.name, view.welcome, draft.name, draft.welcome) {
        draft.observed(view.writeFailed, view.name, view.welcome)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
        // Back first: an on-screen keyboard over the lower half never hides the way out (INV-292).
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_settings_identity), theme, size = MetricRole.HEAD, bold = true)
    }
    // Below Back, everything scrolls: on a short screen (the Odin) the lower choices stay reachable (INV-309).
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        Term(stringResource(R.string.bbs_name_label), theme, bold = true)
        Field(draft.name, stringResource(R.string.bbs_name_label), theme, Modifier.fillMaxWidth()) {
            draft.editName(it)
            edited()
        }
        Term(stringResource(R.string.bbs_welcome_label), theme, bold = true)
        Field(draft.welcome, stringResource(R.string.bbs_welcome_label), theme, Modifier.fillMaxWidth()) {
            draft.editWelcome(it)
            edited()
        }
        draft.status?.let { Term(stringResource(it), theme) }
    }
}

/**
 * Keep my BBS on (baseline 653; INV-45 as amended): off by default, kept at once. On, the BBS turns on each time Goldenage
 * starts and a call reaches the person as a short notice wherever they are; Android 13+ is asked for notifications when it
 * is turned on, and the page says when they are off, so a call is never silently unseen.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun KeepOn(theme: Theme) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Whether it is kept on and whether a call's notice can show, with when to ask and when to warn (INV-869).
    val keepOn = remember { KeepOnState() }
    fun noticesAllowed() = context.getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() != false
    LaunchedEffect(Unit) {
        keepOn.loaded(withContext(Dispatchers.IO) { AndroidBbs.keptOn(context) }, noticesAllowed())
    }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        keepOn.noticesChecked(noticesAllowed())
    }
    fun choose(on: Boolean) = scope.launch {
        keepOn.chose(on, withContext(Dispatchers.IO) { AndroidBbs.setKeptOn(context, on) })
        // The version check stays in this condition, where Android lint sees it guard the API 33 permission.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            keepOn.asksForNotices(on, noticesAllowed(), canAsk = true)) {
            ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    Term(stringResource(R.string.bbs_keep_on), theme, bold = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2), verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        TermButton(stringResource(R.string.bbs_sounds_on), theme) { choose(true) }
        TermButton(stringResource(R.string.bbs_sounds_off), theme) { choose(false) }
        keepOn.kept?.let {
            Term(stringResource(if (it) R.string.bbs_sounds_now_on else R.string.bbs_sounds_now_off), theme)
        }
    }
    Term(stringResource(R.string.bbs_keep_on_line), theme)
    if (keepOn.warnsNoNotices) Term(stringResource(R.string.bbs_keep_on_no_notices), theme, bold = true)
}

/** Edits reserve at the real input event; the existing process foreground retry owns persistence after disposal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RelaySettings(theme: Theme, view: AndroidBbs.View) {
    var revision by remember { mutableIntStateOf(0) }
    var refusal by remember { mutableStateOf<Int?>(null) }
    val policy = remember(view.relayPolicy, revision) { AndroidBbs.relayPolicyForUi() ?: view.relayPolicy }
    Term(stringResource(R.string.bbs_relay_settings), theme, bold = true)
    Term(stringResource(R.string.bbs_relay_next_lifetime), theme)
    Term(stringResource(R.string.bbs_relay_no_secrets), theme)
    if (policy == null) {
        Term(stringResource(R.string.bbs_relay_settings_unavailable), theme)
        return
    }
    fun edit(text: String, consent: BbsState.RelayConsent) {
        refusal = when (AndroidBbs.editRelayPolicy(text, consent)) {
            AndroidBbs.RelayEditResult.ACCEPTED -> null
            AndroidBbs.RelayEditResult.TOO_LARGE -> R.string.bbs_relay_too_long
            AndroidBbs.RelayEditResult.INVALID_TEXT -> R.string.bbs_relay_invalid_text
            AndroidBbs.RelayEditResult.INVALID_PERMISSION -> R.string.bbs_relay_invalid
            AndroidBbs.RelayEditResult.UNAVAILABLE -> R.string.bbs_relay_settings_unavailable
        }
        revision++
    }
    val addressLabel = stringResource(R.string.bbs_relay_address)
    Term(addressLabel, theme, bold = true)
    Field(policy.draft, addressLabel, theme, Modifier.fillMaxWidth()) {
        edit(it, BbsState.RelayConsent.KEEP)
    }
    refusal?.let { Term(stringResource(it), theme) }
    Term(stringResource(when {
        policy.draft.isEmpty() -> R.string.bbs_relay_disabled
        !policy.valid -> R.string.bbs_relay_invalid
        !policy.permitted -> R.string.bbs_relay_permission_needed
        else -> R.string.bbs_relay_permission_granted
    }), theme)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        TermButton(stringResource(R.string.bbs_relay_permit), theme, enabled = policy.valid && !policy.permitted) {
            edit(policy.draft, BbsState.RelayConsent.PERMIT)
        }
        TermButton(stringResource(R.string.bbs_relay_disable), theme, enabled = policy.permitted) {
            edit(policy.draft, BbsState.RelayConsent.DISABLE)
        }
    }
    Term(stringResource(when (policy.write) {
        BbsState.RelayWrite.DURABLE -> R.string.bbs_relay_saved
        BbsState.RelayWrite.PENDING -> R.string.bbs_relay_saving
        BbsState.RelayWrite.FAILED -> R.string.bbs_relay_save_failed
    }), theme)
    if (view.relaySaveWaiting) Term(stringResource(R.string.bbs_relay_write_waiting), theme)
    if (view.on) HostFileRoutes(theme, view)
}

/** Actual current host settings and exact current friend channels, separately from next-connection configuration. */
@Composable
private fun HostFileRoutes(theme: Theme, view: AndroidBbs.View) {
    val status = view.hostRelay ?: return
    Term(stringResource(if (status.configured) R.string.bbs_relay_host_configured else R.string.bbs_relay_host_unconfigured), theme)
    if (!status.matchesNext) Term(stringResource(R.string.bbs_relay_host_earlier), theme)
    if (view.hostReceivingUnavailable) Term(stringResource(R.string.bbs_relay_host_receiving_unavailable), theme)
    status.peers.forEach { peer ->
        Term(stringResource(R.string.bbs_relay_peer_route, peer.name,
            fileRouteText(peer.lane, peer.limit != null, peer.limit, peer.refused)), theme)
    }
}

/** Uses only observed core fields: a saved preference is never advertised as a ready live file route. */
@Composable
private fun fileRouteText(lane: Rendezvous.State?, ready: Boolean,
    limit: Long?, refused: Boolean): String = when {
    lane == Rendezvous.State.DIRECT -> stringResource(R.string.bbs_relay_live_direct)
    refused || lane == Rendezvous.State.ENDED -> stringResource(R.string.bbs_relay_live_unavailable)
    lane == Rendezvous.State.SLOW_LANE && ready && limit != null ->
        pluralStringResource(R.plurals.bbs_relay_live_ready, minOf(limit, Int.MAX_VALUE.toLong()).toInt(), limit)
    else -> stringResource(R.string.bbs_relay_live_unconfirmed)
}

private const val SAVE_AFTER_MS = 600L

@Composable
private fun Field(value: String, label: String, theme: Theme, modifier: Modifier = Modifier, onAction: (() -> Unit)? = null,
    onChange: (String) -> Unit) {
    val type = theme.typography(TypeRole.TERMINAL)
    // The keyboard opens only when asked: A or a touch on the field, never focus alone (INV-307).
    val entry = LocalBbsUiHost.current.keyboard()
    Box(modifier.then(entry.first)) {
        // A handheld's landscape keyboard fills the screen and hides the button beside the field, so its action key must
        // send, post or dial on its own (found on the Flip 2, 2026-09-29; INV-319).
        // Every field says what it is for: a screen reader announces this name, not just "edit box" (surface run, 2026-10-28).
        BasicTextField(value, onChange, Modifier.fillMaxWidth().then(entry.second).semantics { contentDescription = label },
            singleLine = onAction != null,
            keyboardOptions = if (onAction != null) androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send)
                else androidx.compose.foundation.text.KeyboardOptions.Default,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onAny = { onAction?.invoke() }),
            textStyle = TextStyle(color = theme.ink(LocalTermText.current), fontSize = theme.metric(MetricRole.BODY).sp, fontFamily = LocalBbsUiHost.current.fontFamily(type)),
            cursorBrush = SolidColor(theme.ink(LocalTermText.current)),
            decorationBox = { innerTextField ->
                Box(Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(LocalTermText.current))
                    .padding(theme.metric(MetricRole.GAP).dp / 2)) {
                    innerTextField()
                }
            })
    }
}

/** Delegates the screen's colour roles to the unchanged Apache theme renderer. */
@Composable
private fun Theme.ink(role: ColorRole) = LocalBbsUiHost.current.ink(this, role)

/** Recovery scrolls with the choices; the on/off control stays in Home's fixed region. */
@Composable
private fun Diagnostics(theme: Theme, view: AndroidBbs.View) {
    val scope = rememberCoroutineScope()
    val acknowledging = remember { BusyAction() }
    if (view.startProblem == BbsService.Problem.NO_IDENTITY) {
        Term(stringResource(R.string.bbs_identity_unavailable), theme, bold = true)
    }
    if (view.startProblem == BbsService.Problem.STORAGE_UNAVAILABLE) {
        Term(stringResource(R.string.bbs_start_storage_failed), theme, bold = true)
    }
    if (view.startProblem == BbsService.Problem.STILL_STOPPING) {
        Term(stringResource(R.string.bbs_still_stopping), theme, bold = true)
    }
    if (view.writeFailed || view.acknowledgmentFailed) Boxed(theme, Modifier.fillMaxWidth()) {
        Term(stringResource(R.string.bbs_write_failed), theme, bold = true)
    }
    if (view.notices.isNotEmpty()) Boxed(theme, Modifier.fillMaxWidth()) {
        Term(stringResource(R.string.bbs_recovery), theme, bold = true)
        view.notices.forEach { notice -> Term(recoveryText(notice), theme) }
        TermButton(stringResource(if (acknowledging.busy) R.string.bbs_acknowledging else R.string.bbs_got_it),
            theme, enabled = !acknowledging.busy) {
            if (acknowledging.start()) scope.launch {
                try { withContext(Dispatchers.IO) { AndroidBbs.acknowledgeNotices(view.notices) } }
                finally { acknowledging.end() }
            }
        }
    }
    NoticeHistoryDiagnostics(theme, view)
}

/**
 * The separate in-game notice record (INV-296, INV-369): damage kept aside is shown with its own explicit, D-pad reachable
 * acknowledgment of exactly the shown occurrence; never automatic and never the BBS state's own notices.
 */
@Composable
private fun NoticeHistoryDiagnostics(theme: Theme, view: AndroidBbs.View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val acknowledging = remember { BusyAction() }
    when (val history = view.noticeHistory) {
        is AndroidBbs.NoticeHistory.Damaged -> Boxed(theme, Modifier.fillMaxWidth()) {
            Term(stringResource(R.string.bbs_notice_history_damaged), theme, bold = true)
            Term(pluralStringResource(R.plurals.bbs_notice_history_kept_aside, history.recovery.keptAside,
                history.recovery.keptAside), theme)
            Term(stringResource(R.string.bbs_notice_history_after_ack), theme)
            if (view.noticeAcknowledgmentFailed) Term(stringResource(R.string.bbs_notice_history_ack_failed), theme, bold = true)
            TermButton(stringResource(if (acknowledging.busy) R.string.bbs_acknowledging
                else R.string.bbs_notice_history_got_it), theme, enabled = !acknowledging.busy) {
                val shown = history.recovery
                if (acknowledging.start()) scope.launch {
                    try { withContext(Dispatchers.IO) { AndroidBbs.acknowledgeNoticeHistory(context, shown) } }
                    finally { acknowledging.end() }
                }
            }
        }
        is AndroidBbs.NoticeHistory.Paused -> Term(stringResource(R.string.bbs_notice_history_paused), theme)
        is AndroidBbs.NoticeHistory.Unavailable -> Term(stringResource(R.string.bbs_notice_history_unavailable), theme, bold = true)
        is AndroidBbs.NoticeHistory.Clear -> Unit
    }
    if (view.noticeAdmissionFailed) Term(stringResource(R.string.bbs_notice_admission_failed), theme)
}

@Composable
private fun recoveryText(notice: BbsState.Notice): String {
    val (resource, count) = when (notice) {
        is BbsState.Notice.Unreadable -> R.plurals.bbs_state_unreadable to notice.keptAside
        is BbsState.Notice.AudioSkipped -> R.plurals.bbs_audio_skipped to notice.count
        is BbsState.Notice.BoardPostsLost -> R.plurals.bbs_posts_lost to notice.boards
    }
    return pluralStringResource(resource, count, count)
}

/** Metadata writes publish their failed state; only those I/O failures are handled here, never cancellation. */
private suspend fun performStateAction(block: () -> Unit) {
    try { withContext(Dispatchers.IO) { block() } }
    catch (_: java.io.IOException) { /* The shared pending-write marker stays visible. */ }
    catch (e: java.util.concurrent.ExecutionException) {
        if (e.cause !is java.io.IOException) throw e
    }
}
