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
import androidx.compose.ui.platform.LocalResources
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
    val hostView = LocalView.current
    val app = context.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = remember { RandomGamePanelState() }
    val vm = rememberScreenViewModel(
        modelClass = RandomGameViewModel::class.java,
        factory = { RandomGameViewModel.factory },
        attachKey = state,
        onAttach = { it.onReattachHostState() },
        resetOnExit = RandomGameViewModel::resetForExit,
    )
    val ui by vm.state.collectAsState()
    DisposableEffect(Unit) {
        onDispose { HapticFeedbackEngine.cancelPending() }
    }
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) state.retirePlay()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val switches = remember { ReelSwitchesRead<ReelSystemsEditor>() }
    val reelsRead by switches::readable
    val reelView: ReelSystemsView? = switches.editor?.state?.collectAsState()?.value
    val off = reelView?.off.orEmpty()
    val exclusions = remember { ReelExclusions(app) }
    val exclusionChanges = remember { Mutex() }
    val drums = remember { Reel.entries.associateWith { Drum() } }
    val launcher = remember { GameLauncher.open(context) }
    val art = remember(app) { GameArt.shared(app) }
    var sounds by remember { mutableStateOf<SlotSounds?>(null) }
    val handle = remember { Animatable(0f) }
    val spinFocus = remember { FocusRequester() }
    val reduceMotion = LocalReducedMotion.current

    RandomGameSetupEffects(
        app = app, resources = resources, scope = scope, state = state, vm = vm, ui = ui,
        switches = switches, off = off, exclusions = exclusions, exclusionChanges = exclusionChanges,
        drums = drums, launcher = launcher, onSoundsChanged = { sounds = it }, getSounds = { sounds },
    )

    fun saveExclusion(system: String, problem: PlatformLaunchProblem?) {
        vm.beginExclusionWrite()
        scope.launch {
            var saved = false
            try {
                exclusionChanges.withLock {
                    val updated = withContext(Dispatchers.IO) { exclusions.change(system, problem) }
                    if (updated != null) { state.exclusions = updated; saved = true }
                }
            } finally {
                vm.finishExclusionWrite(saved)
            }
        }
    }

    fun spin() {
        if (!vm.current.canSpinExclusions) return
        val slot = when (val gate = state.spinGate(reelsRead)) {
            SpinGate.NotReady -> return
            SpinGate.ReadAgain -> { state.readAgain(); return }
            SpinGate.Bounce -> {
                scope.launch { handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f)) }
                return
            }
            is SpinGate.Go -> gate.slot
        }
        if (!slot.claim()) return
        slot.off = off
        slot.excluded = state.exclusions.keys.toSet()
        state.spinBegun()
        val admittedSpin = state.spins
        state.status = null
        vm.onSpinBegun()
        scope.launch {
            executeRandomGameSpin(
                slot = slot, admittedSpin = admittedSpin, state = state, resources = resources, scope = scope,
                drums = drums, art = art, handle = handle, reduceMotion = reduceMotion,
                hostView = hostView, context = context,
                sounds = { sounds },
            )
        }
    }

    fun said(outcome: LaunchOutcome?, game: ReelGame) {
        if (outcome is LaunchOutcome.Sent) { onClose(); return }
        val problem = (outcome as? LaunchOutcome.Refused)?.platformProblem
        if (problem != null) saveExclusion(SearchLibrary.canonicalSystem(game.platformId), problem)
        state.status = when {
            problem == PlatformLaunchProblem.NoRoute ->
                resources.getString(R.string.reels_launch_no_route, ReelLabels.platform(game.platformId))
            outcome is LaunchOutcome.NeedsChoice -> resources.getString(R.string.reels_status_retroarch)
            outcome != null -> launchMessage(resources, outcome, ReelLabels.platform(game.platformId))
            else -> null
        }
        if (state.status != null) vm.showRecovery(game)
    }

    fun play() {
        val landed = state.landed() ?: return
        val game = landed.game
        if (state.playWith != null) return
        HapticFeedbackEngine.emit(hostView, context, HapticCue.LAUNCH_GAME)
        val turnAtPress = state.playTurn
        val owns = stickyOwnership {
            state.owns(landed, turnAtPress) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        scope.launch {
            val outcome = launcher.launch(
                LaunchTarget(game.id, game.platformId), RETURN_LIBRARY, null, ownsInput = owns,
            )
            if (outcome is LaunchOutcome.Sent) said(outcome, game)
            else if (!owns()) return@launch
            else if (outcome is LaunchOutcome.NeedsChoice && outcome.choices.options.isNotEmpty()) {
                state.showPlayWith(SlotPlayWith(game, outcome.choices, originSpins = state.spins))
            } else said(outcome, game)
        }
    }

    fun confirmPlayWith(sheet: SlotPlayWith, rendered: Any) {
        if (state.playWith !== sheet || sheet.job?.isActive == true) return
        if (state.spins != sheet.originSpins) {
            state.closePlayWith()
            return
        }
        val target = LaunchTarget(sheet.game.id, sheet.game.platformId)
        val turnAtPress = state.playTurn
        val owns = stickyOwnership {
            state.playWith === sheet && state.playTurn == turnAtPress && state.spins == sheet.originSpins &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        sheet.job = scope.launch {
            confirmSlotChoice(
                sheet, rendered, choose = { launcher.choose(it) },
                send = { option, confirmation ->
                    launcher.launch(target, RETURN_LIBRARY, null, option.routeId, confirmation, ownsInput = owns)
                },
            ) { sent ->
                val accepted = sent is LaunchOutcome.Sent || owns()
                if (!state.finishPlayWith(sheet)) return@confirmSlotChoice
                if (accepted) said(sent, sheet.game)
            }
        }
    }

    PublishRandomGameDeckState(
        state = state, off = off, resources = resources, art = art,
        onSpin = ::spin, onPlay = ::play, onClose = onClose,
    )
    val modals: @Composable (Boolean) -> Unit = { immersive ->
        RandomGameModalsHost(
            theme = theme, immersive = immersive, state = state, ui = ui, vm = vm, switches = switches,
            reelView = reelView, off = off, art = art, scope = scope, onSaveExclusion = ::saveExclusion,
            onSpin = ::spin, onPlay = ::play, onConfirmPlayWith = ::confirmPlayWith,
            onClosePlayWith = state::closePlayWith, onSaid = ::said, onHelp = onHelp,
        )
    }
    val window = LocalWindowInfo.current.containerSize
    val photo = theme.image(ImageRole.CABINET) == "neon" && CabinetArt.fits(window.width, window.height)
    if (photo) {
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            RegisterLocalCompanionInput()
            LibraryDialogInput()
            com.goldenageretro.launcher.hop.HopDialogPlayer()
            FullScreen()
            val notice = state.notice?.let { stringResource(it) } ?: state.status
            PhotoCabinet(
                theme, drums, state.machine, state.pool?.size, notice, art, handle, motion = !reduceMotion, spinFocus,
                systems = state.systemsOn(off) to state.census?.systems?.size,
                onSystems = { state.systemsOpen = true }, onSpin = ::spin, onPlay = ::play, onClose = onClose,
            )
            modals(true)
        }
        return
    }
    RandomGameStandardCabinetDialog(
        theme = theme, state = state, drums = drums, art = art, handle = handle, reduceMotion = reduceMotion,
        spinFocus = spinFocus, onSpin = ::spin, onPlay = ::play, onOpenSystems = { state.systemsOpen = true },
        onClose = onClose, modals = { modals(false) },
    )
}

@Composable
private fun PublishRandomGameDeckState(
    state: RandomGamePanelState,
    off: Set<String>,
    resources: Resources,
    art: GameArt,
    onSpin: () -> Unit,
    onPlay: () -> Unit,
    onClose: () -> Unit,
) {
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
            poolSize = poolSize, activeSystemsText = systemsSummary, spinning = isSpinning,
            winnerGameId = landedGame?.game?.id, winnerPlatformId = landedGame?.game?.platformId,
            winnerTitle = landedGame?.let { ReelLabels.title(it.game.title) },
            winnerSystem = landedGame?.let { ReelLabels.platform(it.game.platformId) },
            winnerMeta = winnerMeta, art = art, onSpin = onSpin,
            onPlayWinner = if (landedGame != null && !isSpinning) onPlay else null, onExit = onClose,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.random = null } }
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
    val view = LocalView.current
    val context = LocalContext.current
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val ink = theme.ink(text)
    Box(touch.onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = presses, indication = null, role = Role.Button) {
            HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            action()
        },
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
