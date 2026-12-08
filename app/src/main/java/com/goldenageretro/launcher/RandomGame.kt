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
import android.content.res.Resources
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsFailure
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsStatus
import com.goldenageretro.persistence.ReelSystemsView
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Random game: a classic chrome slot-machine cabinet with four reels, Generation, Platform, Genre and Game (approved
 * design, LAUNCHER-PARITY-DECISIONS §5; Doug's reference of a chrome cabinet, October 15, 2026). Spin, A or the handle,
 * tapped or pulled down, turns the reels; they kick back, roll and stop left to right with a settle. A spin never
 * launches: people spin until they like the result, then Play launches it through the normal Play path and its Play with
 * choice. No coins, credits or winning: it picks a game (INV-573). The Systems panel switches systems off and on the
 * reels, kept without a Save step (INV-585). With Android's animations off (Reduce motion) the result appears at once and
 * nothing moves.
 */
@Composable
internal fun RandomGamePanel(theme: Theme, onHelp: (String) -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The library, the machine, each system's status, the Systems panel, the last launch message and the open chooser.
    val state = remember { RandomGamePanelState() }
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) state.retirePlay()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The person's switches (baseline 682, INV-585): read-only until a switch; null while reading, false when unreadable.
    // Which opening, the editor once opened, and whether they could be read, with Retry's rule (INV-869).
    val switches = remember { ReelSwitchesRead<ReelSystemsEditor>() }
    val reelsRead by switches::readable
    LaunchedEffect(switches.attempt) {
        var acquired: ReelSystemsEditor? = null
        var adopted = false
        try {
            withContext(Dispatchers.IO) {
                val opened = ReelSystemsEditor.open(app)
                if (opened is ReelSystemsOpen.Opened) acquired = opened.editor
            }
            ensureActive()
            switches.opened(acquired)
            adopted = true
        } finally {
            if (!adopted) acquired?.close()
        }
    }
    val reelEditor = switches.editor
    DisposableEffect(reelEditor) { onDispose { reelEditor?.close() } }
    val reelView: ReelSystemsView? = reelEditor?.state?.collectAsState()?.value
    // The shown set, saved or not: a spin follows what the person sees; unreadable switches leave every system on, and say so.
    val off = reelView?.off.orEmpty()
    val exclusions = remember { ReelExclusions(app) }
    val exclusionChanges = remember { Mutex() }
    var pendingExclusionWrites by remember { mutableIntStateOf(0) }
    var recovery by remember { mutableStateOf<ReelGame?>(null) }
    var viewing by remember { mutableStateOf<LibraryGamePreview?>(null) }
    var exclusionsReady by remember { mutableStateOf(false) }
    var exclusionsWarning by remember { mutableStateOf(false) }
    var exclusionsAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(exclusionsAttempt) {
        exclusionChanges.withLock {
            val read = withContext(Dispatchers.IO) { exclusions.read() }
            exclusionsWarning = read == null
            if (read != null) state.exclusions = read
            exclusionsReady = true
        }
    }

    fun saveExclusion(system: String, problem: PlatformLaunchProblem?) {
        pendingExclusionWrites++
        scope.launch {
            try {
                exclusionChanges.withLock {
                    val updated = withContext(Dispatchers.IO) { exclusions.change(system, problem) }
                    if (updated != null) state.exclusions = updated
                    exclusionsWarning = updated == null
                }
            } finally {
                pendingExclusionWrites--
            }
        }
    }
    LaunchedEffect(off, state.exclusions) { state.machine?.clearExhaustedSelection() }
    val drums = remember { Reel.entries.associateWith { Drum() } }
    val launcher = remember { GameLauncher.open(context) }
    val art = remember(app) { GameArt.shared(app) }
    var sounds by remember { mutableStateOf<SlotSounds?>(null) }
    DisposableEffect(Unit) {
        val making = scope.launch {
            val made = withContext(NonCancellable + Dispatchers.IO) { runCatching { SlotSounds(app) }.getOrNull() }
            if (isActive) sounds = made else made?.close()
        }
        onDispose { making.cancel(); sounds?.close(); sounds = null; launcher.close() }
    }
    val handle = remember { Animatable(0f) }
    val spinFocus = remember { FocusRequester() }
    val reduceMotion = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    // The library, read whole or said to be unreadable (INV-887); Spin reads it again after a failed read.
    LaunchedEffect(state.readAttempt) {
        val outcome = withContext(Dispatchers.IO) {
            try { RandomGameEngine.census(app) } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { CensusRead.Unavailable }
        }
        val read = (outcome as? CensusRead.Read)?.census ?: return@LaunchedEffect state.readFailed()
        val games = read.pool
        state.ready(read, SlotMachine(games, genreOf = { RandomGameEngine.genreLabel(app, resources, it) }))
        val pictures = withContext(Dispatchers.IO) {
            (ReelSymbols.generationLabels.map(ReelSymbols::generation) + GenreLabels.rows.map { ReelSymbols.genre(it.id) } +
                ReelSymbols.genre(null) + listOf(R.drawable.slot_badge_red, R.drawable.slot_badge_blue, R.drawable.slot_badge_black) +
                ReelFiller.SPRITES.values.flatten())
                .distinct().associateWith { runCatching { ImageBitmap.imageResource(resources, it) }.getOrNull() }
        }
        val generations = ReelSymbols.generationLabels.associateBy { resources.getString(it) }
        val genreIds = GenreLabels.rows.associate { resources.getString(it.resource) to it.id }
        val unknown = resources.getString(R.string.reel_unknown_genre)
        val systems = games.associate { ReelLabels.platform(it.platformId) to it.platformId }
        drums.getValue(Reel.Generation).look = { text ->
            generations[text]?.let { label -> pictures[ReelSymbols.generation(label)]?.let { RowArt(symbol = it, caption = text) } }
        }
        drums.getValue(Reel.Genre).centerOnly = { it == unknown }
        drums.getValue(Reel.Genre).look = { text ->
            if (text == unknown || text in genreIds) pictures[ReelSymbols.genre(genreIds[text])]?.let {
                // Keep the unknown label for reel identity and accessibility; the retro question gem needs no caption.
                RowArt(symbol = it, caption = if (text == unknown) "" else text)
            }
            else null
        }
        drums.getValue(Reel.Platform).look = { text ->
            systems[text]?.let { id -> pictures[ReelSymbols.badge(id)]?.let { RowArt(badge = it, caption = ReelLabels.shortPlatform(id)) } }
        }
        // Every reel carries Doug's period sprites as filler between its real values (INV-582).
        fun filler(text: String): RowArt? = ReelFiller.sprite(text)?.let { (decade, index) ->
            pictures[ReelFiller.SPRITES.getValue(decade)[index]]?.let { RowArt(symbol = it, caption = "") }
        }
        Reel.entries.forEach { reel ->
            val drum = drums.getValue(reel)
            val own = drum.look
            drum.look = { text -> filler(text) ?: own?.invoke(text) }
            // At rest: a star on the payline between two different sprites, until the first pull.
            val (under, over) = ReelFiller.around(Decade.entries.random(), Random.Default)
            drum.strip = ReelStrip.resting(under, REST_SYMBOL, over)
        }
    }
    @Composable
    fun systemsPanel(read: LibraryCensus, immersive: Boolean) {
        val done = { state.systemsOpen = false }
        SystemsModalWindow(immersive, done) {
            SystemsPanel(theme, read, shown(state.statuses, off), off, reelView, unreadable = reelsRead == false,
                exclusionsWarning = exclusionsWarning, recheckExclusions = { exclusionsAttempt++ },
                onReEnable = { system -> saveExclusion(system, null) },
                onSwitch = { system, on -> reelEditor?.let { scope.launch { it.switch(system, on) } } },
                onRetry = {
                    if (switches.retry() == ReelRetry.RetryEditor) reelEditor?.let { scope.launch { it.retry() } }
                },
                onUseSaved = { reelEditor?.let { scope.launch { it.useCurrent() } } }, onClose = done)
        }
    }

    fun shownOn(reel: Reel, landed: SpinResult.Landed): String = when (reel) {
        Reel.Generation -> resources.getString(landed.generation)
        Reel.Platform -> ReelLabels.platform(landed.game.platformId)
        Reel.Genre -> landed.genre ?: resources.getString(R.string.reel_unknown_genre)
        Reel.Title -> ReelLabels.title(landed.game.title)
    }

    fun spin() {
        if (!exclusionsReady || pendingExclusionWrites != 0) return
        val slot = when (val gate = state.spinGate(reelsRead)) {
            SpinGate.NotReady -> return
            // The library could not be read: Spin reads it again (INV-887).
            SpinGate.ReadAgain -> { state.readAgain(); return }
            SpinGate.Bounce -> {
                scope.launch { handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f)) }
                return
            }
            is SpinGate.Go -> gate.slot
        }
        // One pull at a time, admitted here on the main thread (INV-908), and counted before it starts elsewhere: an
        // older Play is retired at once (INV-888).
        if (!slot.claim()) return
        slot.off = off
        slot.excluded = state.exclusions.keys.toSet()
        state.spinBegun()
        val admittedSpin = state.spins
        state.status = null
        recovery = null
        scope.launch {
            sounds?.play(SlotCue.Ratchet)
            // The handle swings and springs back on its own; the result never waits for it.
            launch {
                if (reduceMotion) return@launch
                handle.animateTo(1f, tween(170, easing = FastOutSlowInEasing))
                handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f))
            }
            try {
                val shown = withContext(Dispatchers.IO) { slot.pull(claimed = true) } ?: return@launch
                val landed = shown as? SpinResult.Landed
                if (landed != null) {
                    // Every reel kicks back, rolls and stops, left to right.
                    coroutineScope {
                        Reel.entries.forEach { reel ->
                            launch {
                                val drum = drums.getValue(reel)
                                val now = drum.shown
                                val rows = if (reduceMotion) 0 else REEL_STOPS_MS[reel.ordinal] * PASSING_PER_SECOND / 1000
                                drum.strip = ReelFiller.strip(drum.strip.rows.getOrElse(drum.position.value.roundToInt() - 1) { "" },
                                    now, shownOn(reel, landed), Decade.of(landed.game.platformId), rows, Random.Default)
                                drum.position.snapTo(1f)
                                drum.cover = null
                                // The cover is read alongside; the reels never wait for it.
                                if (reel == Reel.Title) scope.launch {
                                val picture = art.cardOrEmpty(landed.game.id, COVER_PX).picture
                                if (state.spins == admittedSpin) drum.cover = picture
                            }
                                val landing = drum.strip.landing.toFloat()
                                if (reduceMotion) {
                                    drum.position.snapTo(landing)
                                    return@launch
                                }
                                drum.rolling = true
                                drum.position.animateTo(1f - KICK_ROWS, tween(KICK_MS, easing = FastOutSlowInEasing))
                                // Each row that passes the payline ticks, as a reel strip's edge clicks past the window.
                                var row = 1
                                drum.position.animateTo(landing + OVERSHOOT_ROWS,
                                    tween(REEL_STOPS_MS[reel.ordinal], easing = CubicBezierEasing(0.45f, 0f, 0.2f, 1f))) {
                                    val now = value.toInt()
                                    if (now != row) {
                                        row = now
                                        // Loudness, not pitch, varies: a changed rate loses the low-latency path.
                                        sounds?.play(SlotCue.Tick, volume = 0.28f + Random.nextFloat() * 0.14f)
                                    }
                                }
                                drum.rolling = false
                                sounds?.play(SlotCue.Clunk, volume = 0.9f)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                drum.position.animateTo(landing, spring(dampingRatio = 0.42f, stiffness = 520f))
                            }
                        }
                    }
                }
                if (landed != null) sounds?.play(SlotCue.Chime, volume = 0.7f)
                slot.settle(shown)
            } finally {
                slot.cancelSpin()
            }
        }
    }

    /** An owned failure may change future choices while leaving this game's selection in place. */
    fun said(outcome: LaunchOutcome?, game: ReelGame) {
        if (outcome is LaunchOutcome.Sent) {
            onClose()
            return
        }
        val problem = (outcome as? LaunchOutcome.Refused)?.platformProblem
        if (problem != null) saveExclusion(SearchLibrary.canonicalSystem(game.platformId), problem)
        state.status = when {
            problem == PlatformLaunchProblem.NoRoute ->
                resources.getString(R.string.reels_launch_no_route, ReelLabels.platform(game.platformId))
            outcome is LaunchOutcome.NeedsChoice -> resources.getString(R.string.reels_status_retroarch)
            outcome != null -> launchMessage(resources, outcome, ReelLabels.platform(game.platformId))
            else -> null
        }
        if (state.status != null) recovery = game
    }

    fun play() {
        // While the reels turn, the payline shows a passing value, never the result (INV-43: motion is never the input).
        val landed = state.landed() ?: return
        val game = landed.game
        if (state.playWith != null) return
        // This press owns its launch only while its landing is still the one shown and Goldenage is in front: a newer
        // spin (counted at the press), the Systems panel or the chooser retires it before it is sent, closing the panel
        // cancels it, and a late answer is not shown (INV-888).
        val turnAtPress = state.playTurn
        // Once lost, ownership stays lost (INV-909): closing Systems or coming back does not revive an older press.
        val owns = stickyOwnership {
            state.owns(landed, turnAtPress) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        scope.launch {
            // The emulator the person chose is used (INV-841); with none chosen, the chooser opens over the cabinet.
            val outcome = launcher.launch(LaunchTarget(game.id, game.platformId), RETURN_LIBRARY, null,
                ownsInput = owns)
            if (outcome is LaunchOutcome.Sent) said(outcome, game)
            else if (!owns()) return@launch
            else if (outcome is LaunchOutcome.NeedsChoice && outcome.choices.options.isNotEmpty()) {
                state.showPlayWith(SlotPlayWith(game, outcome.choices))
            } else said(outcome, game)
        }
    }
    fun closePlayWith() = state.closePlayWith()
    fun confirmPlayWith(sheet: SlotPlayWith, rendered: Any) {
        if (state.playWith !== sheet || sheet.job?.isActive == true) return
        val target = LaunchTarget(sheet.game.id, sheet.game.platformId)
        val turnAtPress = state.playTurn
        val owns = stickyOwnership {
            state.playWith === sheet && state.playTurn == turnAtPress &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        sheet.job = scope.launch {
            confirmSlotChoice(sheet, rendered, choose = { launcher.choose(it) },
                send = { option, confirmation ->
                    // The chooser's own launch is owned only while that chooser is the open one and Goldenage is
                    // in front.
                    launcher.launch(target, RETURN_LIBRARY, null, option.routeId, confirmation,
                        ownsInput = owns)
                }) { sent ->
                val accepted = sent is LaunchOutcome.Sent || owns()
                if (!state.finishPlayWith(sheet)) return@confirmSlotChoice
                if (accepted) said(sent, sheet.game)
            }
        }
    }
    val deckBus = LocalThorDeckBus.current
    val landedGame = state.landed()
    val poolSize = state.census?.pool?.size ?: 0
    val enabledSystems = state.census?.systems?.keys?.count { it !in off && it !in state.exclusions } ?: 0
    val totalSystems = state.census?.systems?.size ?: 0
    val systemsSummary = if (totalSystems > 0) "$enabledSystems of $totalSystems systems active" else "Loading systems…"
    val isSpinning = state.machine?.spinning == true
    val winnerMeta = landedGame?.let { pick ->
        listOfNotNull(resources.getString(pick.generation), pick.genre).joinToString(" · ")
    }
    androidx.compose.runtime.SideEffect {
        deckBus?.random = ThorRandomDeckState(
            poolSize = poolSize,
            activeSystemsText = systemsSummary,
            spinning = isSpinning,
            winnerGameId = landedGame?.game?.id,
            winnerPlatformId = landedGame?.game?.platformId,
            winnerTitle = landedGame?.let { ReelLabels.title(it.game.title) },
            winnerSystem = landedGame?.let { ReelLabels.platform(it.game.platformId) },
            winnerMeta = winnerMeta,
            art = art,
            onSpin = { spin() },
            onPlayWinner = if (landedGame != null && !isSpinning) ({ play() }) else null,
            onExit = onClose,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.random = null } }
    @Composable
    fun playWithDialog() {
        val sheet = state.playWith ?: return
        SlotPlayWithDialog(theme, ReelLabels.title(sheet.game.title), sheet,
            onPick = { rendered, option -> sheet.pick(rendered, option)?.let(sheet::show) },
            onConfirm = { rendered -> confirmPlayWith(sheet, rendered) },
            onScope = { rendered, scope -> (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                ?.let { sheet.show(it.copy(scope = scope)) } },
            onAsk = { rendered -> (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                ?.let { sheet.show(it.copy(askEveryTime = !it.askEveryTime)) } },
            // Refresh reads the emulators again from the start, as a fresh Play.
            onRetryRead = { rendered -> if (rendered === sheet.token) { closePlayWith(); play() } },
            // Verifying RetroArch's cores asks Android's folder picker from the game's Play with in the Library.
            onCoreAccess = { rendered -> if (rendered === sheet.token) {
                closePlayWith()
                said(LaunchOutcome.Refused(LaunchOutcome.Reason.CoreUnknown), sheet.game)
            } },
            onClose = { closePlayWith() })
    }

    @Composable
    fun recoveryDialog() {
        val game = recovery ?: return
        val close = { recovery = null }
        CompanionDialog(onDismissRequest = close) {
            LibraryDialogInput()
            val focus = remember { FocusRequester() }
            Column(Modifier.widthIn(max = 600.dp).themedSurface(theme).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Copy(ReelLabels.title(game.title), theme, color = ColorRole.TEXT, weight = 700)
                state.status?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                if (exclusionsWarning) {
                    Copy(stringResource(R.string.reels_exclusions_unreadable), theme, color = ColorRole.ACCENT)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pendingExclusionWrites == 0) {
                        CabinetButton(stringResource(R.string.reels_spin_again), theme, ColorRole.LEVER, ColorRole.REEL) {
                            close()
                            spin()
                        }
                    }
                    game.preview?.let { preview ->
                        CabinetButton(stringResource(R.string.reels_view_game), theme, ColorRole.TRIM, ColorRole.CABINET) {
                            close()
                            viewing = preview
                        }
                    }
                    CabinetButton(stringResource(R.string.help_resources), theme, ColorRole.TRIM, ColorRole.CABINET) {
                        close()
                        onHelp("manual.game_launch")
                    }
                    CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                        Modifier.focusRequester(focus), action = close)
                }
            }
            LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
        }
    }

    @Composable
    fun pickedGameDialog() {
        val game = viewing ?: return
        val close = { viewing = null }
        CompanionDialog(onDismissRequest = close) {
            LibraryDialogInput()
            val focus = remember { FocusRequester() }
            Column(Modifier.widthIn(max = 700.dp).themedSurface(theme).padding(12.dp)) {
                // Details already scrolls its own controls and needs the remaining viewport height.
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    GameDetailsPreview(theme, game, art, showControls = false)
                }
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    Modifier.focusRequester(focus), action = close)
            }
            LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
        }
    }

    val window = LocalWindowInfo.current.containerSize
    val photo = theme.image(ImageRole.CABINET) == "neon" && CabinetArt.fits(window.width, window.height)
    if (photo) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false)) {
            RegisterLocalCompanionInput()
            LibraryDialogInput()
            FullScreen()
            val slot = state.machine
            val notice = state.notice?.let { stringResource(it) } ?: state.status
            val on = state.systemsOn(off)
            PhotoCabinet(theme, drums, slot, state.pool?.size, notice, art, handle, motion = !reduceMotion, spinFocus,
                systems = on to state.census?.systems?.size, onSystems = { state.systemsOpen = true },
                onSpin = { spin() }, onPlay = { play() }, onClose = onClose)
            BackHandler(enabled = state.systemsOpen) { state.systemsOpen = false }
            state.census?.takeIf { state.systemsOpen }?.let { systemsPanel(it, immersive = true) }
            playWithDialog()
            recoveryDialog()
            pickedGameDialog()
        }
        return
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        BoxWithConstraints(Modifier.widthIn(max = 880.dp).padding(6.dp)) {
            val narrow = maxWidth < DECK_WIDTH
            val belly = maxHeight >= BELLY_HEIGHT
            val side = maxWidth >= SIDE_PANEL_WIDTH
            val slot = state.machine
            // The button deck: Spin, then Play once a game has landed, Systems, and Close.
            val deck: @Composable (Modifier) -> Unit = { each ->
                CabinetButton(stringResource(R.string.reel_spin), theme, ColorRole.LEVER, ColorRole.REEL,
                    each.focusRequester(spinFocus), big = true) { spin() }
                LaunchedEffect(spinFocus) { runCatching { spinFocus.requestFocus() } }
                if (slot?.playable() != null) {
                    CabinetButton(stringResource(R.string.reel_play), theme, ColorRole.TRIM, ColorRole.CABINET, each) { play() }
                }
                CabinetButton(stringResource(R.string.reels_systems), theme, ColorRole.REEL, ColorRole.CABINET, each) {
                    state.systemsOpen = true
                }
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET, each,
                    action = onClose)
            }
            Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Cabinet(theme, Modifier.weight(1f)) {
                    Marquee(theme, narrow = narrow)
                    state.notice?.let { Notice(theme, stringResource(it)) }
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (side) {
                            SidePanel(theme, chasing = slot?.spinning == true && !reduceMotion,
                                Modifier.width(92.dp).fillMaxHeight())
                        }
                        ReelBank(theme, drums, narrow, Modifier.weight(1f))
                        if (!narrow) {
                            Column(Modifier.width(132.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                deck(Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (narrow) {
                        // Wraps on a phone held upright: in one row the last button, Close, was cut to "CLOS" and, once
                        // Play joined, squeezed toward nothing (INV-880).
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            deck(Modifier)
                        }
                    }
                    state.status?.let { Notice(theme, it) }
                    if (belly) BellyGlass(theme, art, slot?.playable(), motion = !reduceMotion, narrow = narrow)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Handle(theme, handle, enabled = !state.pool.isNullOrEmpty(), narrow = narrow, onPull = { spin() })
                    if (!narrow) HandlePlate(theme)
                }
            }
            BackHandler(enabled = state.systemsOpen) { state.systemsOpen = false }
            state.census?.takeIf { state.systemsOpen }?.let { systemsPanel(it, immersive = false) }
            playWithDialog()
            recoveryDialog()
            pickedGameDialog()
        }
    }
}

/**
 * Where everything sits on the bundled cabinet picture (Doug's art, October 15, 2026), in the picture's own pixels
 * (1672 x 941): the four painted drums the live reels turn in, the marquee's empty sky, the side glasses, the belly glass
 * for the logo and the buttons, the tray, and the handle's knob, pivot and reach.
 */
internal object CabinetArt {
    const val WIDTH = 1672f
    const val HEIGHT = 941f
    val drums = listOf(Rect(279f, 298f, 442f, 602f), Rect(537f, 298f, 704f, 602f), Rect(809f, 298f, 963f, 602f),
        Rect(1065f, 298f, 1331f, 602f))
    val sky = Rect(600f, 50f, 1490f, 206f)
    val leftGlass = Rect(66f, 278f, 176f, 622f)
    val rightGlass = Rect(1437f, 278f, 1549f, 622f)
    val logo = Rect(150f, 672f, 640f, 816f)
    val deck = Rect(668f, 688f, 1318f, 790f)
    val tray = Rect(1372f, 720f, 1578f, 884f)
    /** The red base bar under the buttons, left of the tray, where the landed game's name is written (Doug's mark). */
    val titleStrip = Rect(351f, 832f, 1168f, 883f)
    val handle = Rect(1556f, 96f, 1672f, 700f)
    val knob = Offset(1619f, 173f)
    val pivot = Offset(1615f, 440f)
    /** The handle swings toward the viewer and down: this far past upright, in degrees, at a full pull. */
    const val SWING = 140f

    /** The knob's centre and size at [pull] (0 up, 1 fully pulled), in picture pixels: lower and nearer as it swings. */
    fun knobAt(pull: Float): Pair<Offset, Float> {
        val angle = Math.toRadians((pull.coerceIn(0f, 1f) * SWING).toDouble())
        val reach = pivot.y - knob.y
        return Offset(knob.x, pivot.y - reach * kotlin.math.cos(angle).toFloat()) to (1f + 0.28f * kotlin.math.sin(angle).toFloat())
    }

    /** Whether the cabinet picture fits a window this shape: landscape enough that its reels read at their size. */
    fun fits(width: Int, height: Int): Boolean = height > 0 && width.toFloat() / height >= 1.45f
}

/**
 * The cabinet as Doug's picture of a real machine (baseline 677): the art fills the screen, and the live parts sit on
 * it where the picture leaves room: the reels in its drums, the title in its marquee sky, the motto words and the
 * library count in its side glasses, the logo and the buttons on its belly glass, the cartridge in its tray, and the
 * handle, lifted out of the picture so it can swing.
 */
@Composable
internal fun PhotoCabinet(theme: Theme, drums: Map<Reel, Drum>, slot: SlotMachine?, poolSize: Int?, notice: String?,
    art: GameArt, handle: Animatable<Float, AnimationVector1D>, motion: Boolean, spinFocus: FocusRequester,
    systems: Pair<Int?, Int?>, onSystems: () -> Unit, onSpin: () -> Unit, onPlay: () -> Unit, onClose: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        // One picture pixel in dp: the picture as large as the screen allows, whole.
        val unit = minOf(maxWidth / CabinetArt.WIDTH, maxHeight / CabinetArt.HEIGHT)
        fun Modifier.at(area: Rect) = offset(unit * area.left, unit * area.top).size(unit * area.width, unit * area.height)
        val density = LocalDensity.current
        fun artSp(pixels: Float) = with(density) { (unit * pixels).toSp() }
        Box(Modifier.size(unit * CabinetArt.WIDTH, unit * CabinetArt.HEIGHT)) {
            Image(painterResource(R.drawable.slot_cabinet), contentDescription = null, Modifier.fillMaxSize())
            Column(Modifier.at(CabinetArt.sky).semantics { heading() }, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = (unit.value * 2.05f).coerceIn(0.5f, 1.4f))
                val motto = theme.typography(TypeRole.TITLE).copy(weight = 700)
                val cyan = theme.ink(ColorRole.FOCUS)
                BasicText((notice ?: stringResource(R.string.reel_motto)).uppercase(), style = TextStyle(color = cyan,
                    fontSize = artSp(24f), fontFamily = fontFamily(motto), fontWeight = FontWeight(motto.weight),
                    letterSpacing = artSp(3f), textAlign = TextAlign.Center, shadow = Shadow(cyan, Offset.Zero, 10f)),
                    maxLines = 2)
            }
            Reel.entries.forEachIndexed { index, reel ->
                val area = CabinetArt.drums[index]
                ReelDrum(theme, drums.getValue(reel), stringResource(reelName(reel)), narrow = false, Modifier.at(area),
                    painted = true, game = reel == Reel.Title)
            }
            SideWords(theme, chasing = slot?.spinning == true && motion, Modifier.at(CabinetArt.leftGlass), artSp(20f))
            SystemsGlass(theme, systems.first, systems.second, Modifier.at(CabinetArt.rightGlass), artSp(20f), artSp(40f),
                onOpen = onSystems)
            Image(painterResource(R.drawable.slot_logo), contentDescription = null, Modifier.at(CabinetArt.logo),
                contentScale = ContentScale.Fit)
            Row(Modifier.at(CabinetArt.deck), horizontalArrangement = Arrangement.spacedBy(unit * 14f),
                verticalAlignment = Alignment.CenterVertically) {
                val cap = Modifier.weight(1f).height(unit * 96f)
                CapButton(stringResource(R.string.reel_spin), theme, R.drawable.slot_cap_red, ColorRole.REEL,
                    cap.focusRequester(spinFocus), textSize = artSp(34f)) { onSpin() }
                LaunchedEffect(spinFocus) { runCatching { spinFocus.requestFocus() } }
                when {
                    slot?.playable() != null -> CapButton(stringResource(R.string.reel_play), theme, R.drawable.slot_cap_gold,
                        ColorRole.NIGHT, cap, textSize = artSp(34f)) { onPlay() }
                    else -> Spacer(cap)
                }
                CapButton(stringResource(R.string.reel_close), theme, R.drawable.slot_cap_chrome, ColorRole.NIGHT, cap,
                    textSize = artSp(34f), action = onClose)
            }
            Box(Modifier.at(CabinetArt.tray), contentAlignment = Alignment.BottomCenter) {
                slot?.playable()?.let { prize ->
                    key(prize.id) { Prize(theme, art, prize, motion) }
                }
            }
            PrizeTitlePlate(theme, slot?.playable()?.let { ReelLabels.title(it.title) }, unit, Modifier.at(CabinetArt.titleStrip))
            PhotoHandle(handle, unit, enabled = poolSize != null && poolSize > 0, onPull = onSpin)
        }
    }
}

/**
 * The landed game's clean title on a night nameplate across the cabinet's base (INV-840; Doug, 2026-11-05: "some of these
 * cartridges tha have busy labels are hard to read so I was thinking maybe we list across the botton the clear title of
 * the game"). The plate keeps the bar's neon tube from crossing the letters; the bulb colour on night is a pair the theme
 * already holds to 4.5:1. One line, shortened only when the name cannot fit; nothing while the reels turn.
 */
@Composable
internal fun PrizeTitlePlate(theme: Theme, title: String?, unit: Dp, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (title.isNullOrBlank()) return@Box
        val face = theme.typography(TypeRole.TITLE).copy(weight = 700)
        // An explicit line, centred: the title face's own line is taller than the bar (found by PrizeTitlePlate1153Test).
        val (size, line) = with(LocalDensity.current) { (unit * 30f).toSp() to (unit * 40f).toSp() }
        val shape = RoundedCornerShape(percent = 50)
        Box(Modifier.fillMaxHeight().background(theme.ink(ColorRole.NIGHT), shape)
            .border(unit * 2f, theme.ink(ColorRole.TRIM), shape).padding(horizontal = unit * 22f),
            contentAlignment = Alignment.Center) {
            BasicText(title, style = TextStyle(color = theme.ink(ColorRole.BULB), fontSize = size, lineHeight = line,
                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                    androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                    androidx.compose.ui.text.style.LineHeightStyle.Trim.None),
                fontFamily = fontFamily(face), fontWeight = FontWeight(face.weight), textAlign = TextAlign.Center),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A button cap from Doug's art (red, gold or chrome) with its word on it, pressing in when touched and ringed in the
 * focus colour for a controller. [touch] can reach past the drawn cap, so it is never smaller than the action height.
 */
@Composable
internal fun CapButton(label: String, theme: Theme, @DrawableRes cap: Int, text: ColorRole, modifier: Modifier,
    textSize: TextUnit, touch: Modifier = modifier, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val presses = remember { MutableInteractionSource() }
    val pressed by presses.collectIsPressedAsState()
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val ink = theme.ink(text)
    Box(touch.onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = presses, indication = null, role = Role.Button, onClick = action),
        contentAlignment = Alignment.BottomCenter) {
        Box(modifier.graphicsLayer { val s = if (pressed) 0.95f else 1f; scaleX = s; scaleY = s }
            .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
                RoundedCornerShape(percent = 50)) else Modifier),
            contentAlignment = Alignment.Center) {
            Image(painterResource(cap), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds,
                colorFilter = if (pressed) ColorFilter.tint(Color.Black.copy(alpha = 0.18f), BlendMode.SrcAtop) else null)
            BasicText(label.uppercase(), style = TextStyle(color = ink, fontSize = textSize, fontFamily = fontFamily(type),
                fontWeight = FontWeight(type.weight), letterSpacing = 1.sp,
                shadow = Shadow(lerp(ink, Color.Black, 0.6f).copy(alpha = 0.6f), Offset(0f, 2f), 3f)), maxLines = 1)
        }
    }
}

/** The left glass's motto in neon, lit word by word while the reels turn and all lit at rest (INV-573). */
@Composable
internal fun SideWords(theme: Theme, chasing: Boolean, modifier: Modifier, size: TextUnit) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(chasing) {
        if (!chasing) return@LaunchedEffect
        while (true) { delay(MarqueeLights.STEP_MS); step++ }
    }
    val neon = theme.ink(ColorRole.NEON)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val words = listOf(R.string.reel_side_spin, R.string.reel_side_discover, R.string.reel_side_play, R.string.reel_side_repeat)
    Column(modifier.clearAndSetSemantics { }, verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally) {
        words.forEachIndexed { index, word ->
            val lit = MarqueeLights.lit(index, step, chasing)
            BasicText(stringResource(word).uppercase(), style = TextStyle(color = neon.copy(alpha = if (lit) 1f else 0.3f),
                fontSize = size, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                shadow = if (lit) Shadow(neon, Offset.Zero, 12f) else null), maxLines = 1)
        }
    }
}
