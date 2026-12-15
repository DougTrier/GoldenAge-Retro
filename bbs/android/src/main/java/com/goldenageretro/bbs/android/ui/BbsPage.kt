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

import com.goldenageretro.bbs.android.ui.modem.ModemPresentationController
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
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
import com.goldenageretro.peer.relay.NostrEvent

/**
 * The BBS page (IMPLEMENTATION-BASELINE-77; the approved drawings, r2): Home with the on/off switch, the incoming
 * call while
 * a caller waits, and the BBS's name and welcome. The look is the bundled theme's terminal roles (never colours here).
 */
@Composable
fun BbsPage(theme: Theme, host: BbsUiHost) {
    androidx.compose.runtime.CompositionLocalProvider(LocalBbsUiHost provides host) { BbsPageContent(theme) }
}

@Composable
internal fun rememberLifecycleStarted(): Boolean {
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
    return started
}

@Composable
internal fun BbsPageContent(theme: Theme) {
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
    val started = rememberLifecycleStarted()
    val runningEngine by BbsService.runningFlow.collectAsState()
    LaunchedEffect(refresh, started, section, runningEngine) {
        if (!started) return@LaunchedEffect
        localAllowed = LocalNetworkAccess.allowed(context)
        val initial = withContext(Dispatchers.IO) { AndroidBbs.view(context) }
        view = initial
        var live = runningEngine != null || initial.on || AndroidBbs.call != null || section == Section.CONNECT
        while (live) {
            delay(POLL_MS)
            localAllowed = LocalNetworkAccess.allowed(context)
            val next = withContext(Dispatchers.IO) { AndroidBbs.view(context) }
            view = next
            live = BbsService.current != null || next.on || AndroidBbs.call != null || section == Section.CONNECT
        }
    }
    val shown = view
    val host = LocalBbsUiHost.current
    val onDeckState = host.onDeckState
    val modemController = remember { com.goldenageretro.bbs.android.ui.modem.ModemPresentationController() }
    SyncModemWhenOutsideConnect(modemController, shown, section) { refresh++ }
    val frameShape = RoundedCornerShape(6.dp)
    val innerShape = RoundedCornerShape(4.dp)
    DisposableEffect(onDeckState) { onDispose { onDeckState?.invoke(null) } }
    val termRole = if (shown?.green == true) ColorRole.TERMINAL_GREEN else ColorRole.TERMINAL_TEXT
    androidx.compose.runtime.CompositionLocalProvider(
        LocalTermText provides termRole,
        com.goldenageretro.bbs.android.ui.modem.LocalModemController provides modemController,
    ) {
    val frameInk = theme.ink(LocalTermText.current)
    Column(Modifier.fillMaxSize().testTag(FRAME_TAG)
        .background(theme.ink(ColorRole.TERMINAL).copy(alpha = 0.96f), frameShape)
        .border(1.5.dp, frameInk.copy(alpha = 0.72f), frameShape)
        .padding(4.dp)
        .border(0.8.dp, frameInk.copy(alpha = 0.28f), innerShape)
        .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (shown == null) { Term(stringResource(R.string.bbs_reading), theme); return@Column }
        if (shown.storageProblem != null) {
            Term(stringResource(R.string.bbs_storage_unavailable), theme, size = MetricRole.HEAD, bold = true)
            Term(stringResource(R.string.bbs_storage_recovery), theme)
            return@Column
        }
        // The local network reason is said where it applies: on every screen that calls or shares, and on Home while
        // the BBS
        // is on (INV-328). On an off Home it applies to nothing yet and pushed the choices past the bottom of a phone
        // held
        // upright (Android 17, baseline 535; INV-309); Turn on asks Android first.
        if (!localAllowed && (shown.on ||
            section != Section.HOME)) Term(stringResource(R.string.bbs_local_network_off), theme)
        if (shown.writeFailed || shown.acknowledgmentFailed) {
            Term(stringResource(R.string.bbs_write_pending), theme, bold = true)
        }
        fun act(block: () -> Unit) = scope.launch { performStateAction(block); refresh++ }
        val connectedCall = AndroidBbs.call?.view?.status == BbsDialer.Status.CONNECTED
        val navEnabled = !(section == Section.HOME && shown.on && shown.waiting.isNotEmpty())
        fun navigateBbs(destination: Section) {
            if (!navEnabled) return
            // Navigation never hangs up or grants access. A caller's Chat/Files stay on that exact call.
            if (connectedCall && destination in setOf(Section.CHAT, Section.FILES)) {
                callerTab.value = if (destination == Section.FILES) CallTab.FILES else CallTab.CHAT
                section = Section.CONNECT
            } else section = destination
        }
        val modemCfg = com.goldenageretro.bbs.android.ui.modem.ModemSettingsStore.rememberConfig()
        val modemVisible = modemCfg.enabled &&
            modemCfg.timingProfile != com.goldenageretro.bbs.ModemTimingProfile.DISABLED
        // Only own incoming ring audio here when incoming calls are rendered on-page (Section.HOME);
        // otherwise ShowIncomingBoard's IncomingRingSmartmodemStrip owns it so we never double-ring.
        com.goldenageretro.bbs.android.ui.modem.ModemLifecycleDriver(
            controller = modemController,
            shown = shown,
            started = started,
            ownsIncomingRingAudio = section == Section.HOME,
        )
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
                        Section.entries.firstOrNull { it.name == key }?.let(::navigateBbs)
                    },
                    modemPanel = if (modemVisible) {
                        { mod ->
                            com.goldenageretro.bbs.android.ui.modem.DualScreenSmartmodemPanel(
                                controller = modemController,
                                shown = shown,
                                onOpenConnect = { navigateBbs(Section.CONNECT) },
                                onHaptic = host.onModemHaptic,
                                modifier = mod,
                            )
                        }
                    } else null,
                    waitingCount = shown.waiting.size,
                    devicesCount = shown.devices.size,
                )
            )
        }
        if (!host.hasSecondaryDeck) {
            com.goldenageretro.bbs.android.ui.modem.SingleScreenSmartmodemSlot(
                controller = modemController,
                shown = shown,
                onHaptic = host.onModemHaptic,
            )
        }
        val navSection = if (section == Section.CONNECT && connectedCall) when (callerTab.value) {
            CallTab.CHAT -> Section.CHAT
            CallTab.FILES -> Section.FILES
            CallTab.BOARDS -> Section.MORE
        } else section
        BbsNavigation(theme, navSection, enabled = navEnabled, onNavigate = ::navigateBbs) {
        when {
            section == Section.MORE -> More(theme, onBack = { section = Section.HOME }, onOpen = { section = it })
            section == Section.HOTLINE -> HotlineSection(theme) { section = Section.HOME; refresh++ }
            section == Section.MANAGE -> Manage(theme, shown, onGreen = { green -> act { AndroidBbs.setGreen(context,
                green) } },
                onSounds = { on -> act { AndroidBbs.setSounds(context, on) } }) {
                section = Section.HOME; refresh++
            }
            section == Section.CONNECT -> Connect(theme, onBack = { section = Section.HOME; refresh++ },
                tabState = callerTab)
            section == Section.BOARDS -> Boards(theme, shown, onChanged = { refresh++ },
                onBack = { section = Section.HOME; refresh++ })
            section == Section.FILES -> SharedFiles(theme, shown, onChanged = { refresh++ },
                onBack = { section = Section.HOME; refresh++ })
            section == Section.VOICE -> Voice(theme, shown, onChanged = { refresh++ },
                onBack = { section = Section.HOME; refresh++ })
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
                onConnect = { section = Section.CONNECT }, onChat = { section = Section.CHAT },
                    onVoice = { section = Section.VOICE },
                onBoards = { section = Section.BOARDS }, onFiles = { section = Section.FILES },
                onHotline = { section = Section.HOTLINE })
        }
        }
    }
    }
}

internal enum class Section { HOME, MANAGE, DEVICES, CONNECT, CHAT, VOICE, BOARDS, FILES, HOTLINE, MORE }

/** Common tasks stay reachable without taking a row of space from every compact BBS screen. */
@Composable
internal fun ColumnScope.BbsNavigation(theme: Theme, section: Section, enabled: Boolean, onNavigate: (Section) -> Unit,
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
        val ruleColor = theme.ink(LocalTermText.current).copy(alpha = 0.35f)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (wide) {
                Column(
                    Modifier.width(138.dp).fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    choices.forEach { (destination, label) ->
                        val active = section == destination
                        TermButton(
                            label = stringResource(label),
                            theme = theme,
                            modifier = Modifier.fillMaxWidth(),
                            selected = active,
                            compact = true,
                            fillWidth = true,
                            prefix = if (active) ">" else " ",
                        ) { navigate(destination) }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(ruleColor))
            }
            Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
internal fun ColumnScope.More(theme: Theme, onBack: () -> Unit, onOpen: (Section) -> Unit) {
    PageHeading(stringResource(R.string.bbs_nav_more), theme, onBack)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        listOf(Section.BOARDS to R.string.bbs_boards, Section.VOICE to R.string.bbs_voice,
            Section.DEVICES to R.string.bbs_devices, Section.MANAGE to R.string.bbs_manage,
            Section.HOTLINE to R.string.hotline_quick_dial).forEachIndexed { idx, (destination, label) ->
            TermButton(
                label = stringResource(label),
                theme = theme,
                modifier = Modifier.fillMaxWidth(),
                fillWidth = true,
                prefix = "[${idx + 1}]",
            ) { onOpen(destination) }
        }
    }
}

@Composable
internal fun PageHeading(title: String, theme: Theme, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(title, theme, Modifier.weight(1f).semantics { heading() }, size = MetricRole.HEAD, bold = true)
    }
}

/** One explicit operation waits for Android's answer; disposal prevents a delayed answer starting a departed action. */
@Composable
internal fun rememberLocalNetworkAction(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val pending = remember(lifecycle) { PendingNetworkAction() }
    // The several-permission contract keeps the permission's name in the answer, so a prompt Android took away
    // unanswered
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
     * Android's reply to this screen's request. Only a reply that names the permission is an answer, allowed or not;
     * one
     * naming nothing is Android's documented interruption (the prompt taken away unanswered: Home while Goldenage is
     * the
     * Home app, Goldenage opened again over its prompt, Android ending it). That is no answer, so the action is
     * dropped,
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
internal val LocalTermText = androidx.compose.runtime.staticCompositionLocalOf { ColorRole.TERMINAL_TEXT }
internal enum class Choice { HOUR, DAY, ALWAYS, DECLINE, BLOCK }

/** Whether the BBS page is showing its own incoming-call panel (then the prompt over Goldenage is not shown). */
internal val incomingOnPage = androidx.compose.runtime.mutableStateOf(false)

/**
 * The incoming call, answered from anywhere in Goldenage (Doug, 2026-09-29: "if you are in BBS even in file share you
 * should get a prompt that there is an incoming call and you can accept from any location", and "even when browsing
 * game
 * you should see a notification of incoming call that you can make choices on"; INV-316). Drawn over whatever page is
 * open:
 * who is calling, their number and how long they have waited, the same five choices as the BBS page, and Not now, which
 * hides it until another caller rings (the caller keeps waiting on the BBS page). Focus lands on the caller, never on a
 * choice, and stays inside the prompt while it is up (INV-286). While a game or another app is in front, the call is
 * the
 * silent notice instead (INV-296); this prompt is Goldenage's own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IncomingCallPrompt(theme: Theme, host: BbsUiHost) {
    androidx.compose.runtime.CompositionLocalProvider(LocalBbsUiHost provides host) { IncomingCallContent(theme) }
}

/** True when outside Connect and Abuse Hotline so the 1s BBS host poll never clobbers Hotline LEDs (GEM-AUDIT-014). */
internal fun shouldSyncBbsModemOutsideConnect(section: Section): Boolean =
    section != Section.CONNECT && section != Section.HOTLINE

@Composable
private fun SyncModemWhenOutsideConnect(
    modemController: ModemPresentationController,
    shown: AndroidBbs.View?,
    section: Section,
    onRefresh: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(shown, section) {
        if (shouldSyncBbsModemOutsideConnect(section)) {
            val active = AndroidBbs.call
            modemController.activeCallStatus = active?.view?.status
            modemController.activeCallTarget = active?.view?.let { it.bbsName.ifBlank { it.number } }.orEmpty()
            modemController.onHangUpCall = if (active != null) {
                {
                    val target = active
                    scope.launch {
                        modemController.noteHangUp()
                        withContext(Dispatchers.IO) { AndroidBbs.hangUp(expectedCall = target) }
                        onRefresh()
                    }
                }
            } else null
        }
    }
}

@Composable
internal fun IncomingCallContent(theme: Theme) {
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    var waiting by remember { mutableStateOf<List<BbsDesk.Waiting>>(emptyList()) }
    var green by remember { mutableStateOf(false) }
    // Key hidden caller prompts by (fingerprint, waiting.since) and prune on expiry/stop (ASTRA-BBS-08).
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var full by remember { mutableStateOf<Int?>(null) }
    val started = rememberLifecycleStarted()
    val activeEngine by BbsService.runningFlow.collectAsState()
    LaunchedEffect(activeEngine, started) {
        val engine = activeEngine
        if (engine == null) {
            waiting = emptyList()
            hidden = emptySet()
            if (started && AndroidBbs.inFront) withContext(Dispatchers.IO) { AndroidBbs.retryPendingWrite() }
            return@LaunchedEffect
        }
        if (!started) return@LaunchedEffect
        while (true) {
            if (AndroidBbs.inFront) withContext(Dispatchers.IO) { AndroidBbs.retryPendingWrite() }
            val nextWaiting = withContext(Dispatchers.IO) {
                runCatching {
                    engine.inspect { desk, host ->
                        full = host.limit.takeIf { host.connected().size >= it }
                        desk.waiting()
                    }
                }.getOrDefault(emptyList())
            }
            waiting = nextWaiting
            val activeKeys = nextWaiting.mapTo(HashSet()) { "${NostrEvent.hex(it.fingerprint)}:${it.since}" }
            if (hidden.any { it !in activeKeys }) {
                hidden = hidden.filterTo(HashSet()) { it in activeKeys }
            }
            green = engine.state.green
            delay(POLL_MS)
        }
    }
    val caller = waiting.firstOrNull { "${NostrEvent.hex(it.fingerprint)}:${it.since}" !in hidden } ?: return
    if (incomingOnPage.value) return
    val key = "${NostrEvent.hex(caller.fingerprint)}:${caller.since}"
    fun answer(choice: Choice) {
        val engine = BbsService.current ?: return
        hidden = hidden + key
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                when (choice) {
                    Choice.HOUR -> engine.approve(caller.fingerprint, TrustStore.Length.HOUR)
                    Choice.DAY -> engine.approve(caller.fingerprint, TrustStore.Length.DAY)
                    Choice.ALWAYS -> engine.approve(caller.fingerprint, TrustStore.Length.ALWAYS)
                    Choice.DECLINE -> engine.decline(caller.fingerprint)
                    Choice.BLOCK -> engine.block(caller.fingerprint)
                }
            }
            if (outcome.isFailure) {
                withContext(kotlinx.coroutines.Dispatchers.Main) { hidden = hidden - key }
            }
        }
    }
    val here = remember(key) { FocusRequester() }
    LaunchedEffect(key) { runCatching { here.requestFocus() } }
    // The desk times a wait on the monotonic clock (INV-222): measured here on the same one, never the wall clock.
    val waited = ((AndroidBbs.elapsed() - caller.since) / 1000).coerceAtLeast(0)
    androidx.compose.runtime.CompositionLocalProvider(LocalTermText provides if (green) ColorRole.TERMINAL_GREEN else ColorRole.TERMINAL_TEXT) {
        // The page behind is dimmed and takes no touches while the call is asked about.
        Box(Modifier.fillMaxSize().testTag(PROMPT_TAG).background(theme.ink(ColorRole.BACKGROUND).copy(alpha =
            PROMPT_SCRIM))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent()
                .changes.forEach { it.consume() } } },
            contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(PROMPT_WIDTH).background(theme.ink(ColorRole.TERMINAL))
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(LocalTermText.current)).padding(gap)
                .verticalScroll(rememberScrollState())
                .semantics { isTraversalGroup = true }
                .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                Box(Modifier.semantics { heading() }) {
                    Term(stringResource(R.string.bbs_incoming), theme, size = MetricRole.HEAD, bold = true)
                }
                com.goldenageretro.bbs.android.ui.modem.IncomingRingSmartmodemStrip(
                    callerCount = waiting.size,
                    started = started,
                    soundsAllowed = activeEngine?.state?.sounds != false,
                    onHaptic = LocalBbsUiHost.current.onModemHaptic,
                )
                Boxed(theme, Modifier.fillMaxWidth().focusRequester(here).focusable()
                    .semantics { contentDescription = "${caller.name} ${caller.number}" }) {
                    Term(caller.name, theme, size = MetricRole.TITLE, bold = true)
                    Term(stringResource(R.string.bbs_caller_number, caller.number), theme)
                    Term(stringResource(R.string.bbs_waiting_for, waited / 60, waited % 60), theme)
                }
                Term(stringResource(R.string.bbs_let_in_for, caller.name), theme, bold = true)
                full?.let { Term(stringResource(R.string.bbs_incoming_full, it), theme, bold = true) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                    TermButton(stringResource(R.string.bbs_one_hour), theme) { answer(Choice.HOUR) }
                    TermButton(stringResource(R.string.bbs_one_day), theme) { answer(Choice.DAY) }
                    TermButton(stringResource(R.string.bbs_always), theme) { answer(Choice.ALWAYS) }
                    TermButton(stringResource(R.string.bbs_decline), theme) { answer(Choice.DECLINE) }
                    TermButton(stringResource(R.string.bbs_block), theme) { answer(Choice.BLOCK) }
                    TermButton(stringResource(R.string.bbs_not_now), theme) { hidden = hidden + key }
                }
                // Two calls at once: the next one comes up as soon as this one is answered.
                val more = waiting.count { "${NostrEvent.hex(it.fingerprint)}:${it.since}" !in hidden } - 1
                if (more > 0) Term(stringResource(R.string.bbs_also_waiting, more), theme, bold = true)
            }
        }
    }
}

/** The prompt, for tests that it is shown over other pages. */
/** Stable semantics identifier for the incoming-call screen. */
const val PROMPT_TAG = "bbs-incoming-prompt"
internal const val PROMPT_SCRIM = 0.72f
internal const val PROMPT_WIDTH = 0.86f
internal const val POLL_MS = 1_000L

/** Terminal text in the theme's fixed-width face. */
@Composable
internal fun Term(text: String, theme: Theme, modifier: Modifier = Modifier, size: MetricRole = MetricRole.BODY,
    bold: Boolean = false,
    color: ColorRole = LocalTermText.current, centred: Boolean = false) {
    val type = theme.typography(TypeRole.TERMINAL)
    androidx.compose.foundation.text.BasicText(text, modifier, style = TextStyle(color = theme.ink(color),
        fontSize = theme.metric(size).sp,
        fontFamily = LocalBbsUiHost.current.fontFamily(type), fontWeight = FontWeight(if (bold) 700 else type.weight),
        textAlign =
            if (centred) androidx.compose.ui.text.style.TextAlign.Center
            else androidx.compose.ui.text.style.TextAlign.Unspecified))
}
