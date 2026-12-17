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
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsView
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Loads reel switches, exclusions, audio cues, and census artwork for [RandomGamePanel]. */
@Composable
internal fun RandomGameSetupEffects(
    app: Context,
    resources: Resources,
    scope: CoroutineScope,
    state: RandomGamePanelState,
    vm: RandomGameViewModel,
    ui: RandomGameUiState,
    switches: ReelSwitchesRead<ReelSystemsEditor>,
    off: Set<String>,
    exclusions: ReelExclusions,
    exclusionChanges: Mutex,
    drums: Map<Reel, Drum>,
    launcher: GameLauncher,
    onSoundsChanged: (SlotSounds?) -> Unit,
    getSounds: () -> SlotSounds?,
) {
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
    DisposableEffect(switches.editor) { onDispose { switches.editor?.close() } }
    LaunchedEffect(ui.exclusionsAttempt) {
        exclusionChanges.withLock {
            val read = withContext(Dispatchers.IO) { exclusions.read() }
            if (read != null) state.exclusions = read
            vm.onExclusionsLoaded(readable = read != null)
        }
    }
    LaunchedEffect(off, state.exclusions) { state.machine?.clearExhaustedSelection() }
    DisposableEffect(Unit) {
        val making = scope.launch {
            val made = withContext(NonCancellable + Dispatchers.IO) { runCatching { SlotSounds(app) }.getOrNull() }
            if (isActive) onSoundsChanged(made) else made?.close()
        }
        onDispose { making.cancel(); getSounds()?.close(); onSoundsChanged(null); launcher.close() }
    }
    LaunchedEffect(state.readAttempt) {
        val outcome = withContext(Dispatchers.IO) {
            try { RandomGameEngine.census(app) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { CensusRead.Unavailable }
        }
        val read = (outcome as? CensusRead.Read)?.census ?: return@LaunchedEffect state.readFailed()
        val games = read.pool
        state.ready(read, SlotMachine(games, genreOf = { RandomGameEngine.genreLabel(app, resources, it) }))
        configureRandomGameDrums(resources, games, drums, state)
    }
}

private suspend fun configureRandomGameDrums(
    resources: Resources,
    games: List<ReelGame>,
    drums: Map<Reel, Drum>,
    state: RandomGamePanelState,
) {
    val pictures = withContext(Dispatchers.IO) {
        (ReelSymbols.generationLabels.map(ReelSymbols::generation) +
            GenreLabels.rows.map { ReelSymbols.genre(it.id) } +
            ReelSymbols.genre(null) +
            listOf(R.drawable.slot_badge_red, R.drawable.slot_badge_blue, R.drawable.slot_badge_black) +
            ReelFiller.SPRITES.values.flatten())
            .distinct().associateWith { runCatching { ImageBitmap.imageResource(resources, it) }.getOrNull() }
    }
    val generations = ReelSymbols.generationLabels.associateBy { resources.getString(it) }
    val genreIds = GenreLabels.rows.associate { resources.getString(it.resource) to it.id }
    val unknown = resources.getString(R.string.reel_unknown_genre)
    val systems = games.associate { ReelLabels.platform(it.platformId) to it.platformId }
    drums.getValue(Reel.Generation).look = { text ->
        generations[text]?.let { label ->
            pictures[ReelSymbols.generation(label)]?.let { RowArt(symbol = it, caption = text) }
        }
    }
    drums.getValue(Reel.Genre).centerOnly = { it == unknown }
    drums.getValue(Reel.Genre).look = { text ->
        if (text == unknown || text in genreIds) pictures[ReelSymbols.genre(genreIds[text])]?.let {
            // Keep the unknown label for reel identity and accessibility; the retro question gem needs no caption.
            RowArt(symbol = it, caption = if (text == unknown) "" else text)
        } else null
    }
    drums.getValue(Reel.Platform).look = { text ->
        systems[text]?.let { id ->
            pictures[ReelSymbols.badge(id)]?.let { RowArt(badge = it, caption = ReelLabels.shortPlatform(id)) }
        }
    }
    // Every reel carries Doug's period sprites as filler between its real values (INV-582).
    fun filler(text: String): RowArt? = ReelFiller.sprite(text)?.let { (decade, index) ->
        pictures[ReelFiller.SPRITES.getValue(decade)[index]]?.let { RowArt(symbol = it, caption = "") }
    }
    val canInstallResting = state.spins == 0 && state.machine?.spinning != true
    Reel.entries.forEach { reel ->
        val drum = drums.getValue(reel)
        val own = drum.look
        drum.look = { text -> filler(text) ?: own?.invoke(text) }
        if (canInstallResting) {
            val (under, over) = ReelFiller.around(Decade.entries.random(), Random.Default)
            drum.strip = ReelStrip.resting(under, REST_SYMBOL, over)
        }
    }
}

/** Runs one claimed spin animation sequence across all four drums and settles the slot machine result. */
internal suspend fun executeRandomGameSpin(
    slot: SlotMachine,
    admittedSpin: Int,
    state: RandomGamePanelState,
    resources: Resources,
    scope: CoroutineScope,
    drums: Map<Reel, Drum>,
    art: GameArt,
    handle: Animatable<Float, AnimationVector1D>,
    reduceMotion: Boolean,
    hostView: android.view.View,
    context: Context,
    sounds: () -> SlotSounds?,
) {
    fun shownOn(reel: Reel, landed: SpinResult.Landed): String = when (reel) {
        Reel.Generation -> resources.getString(landed.generation)
        Reel.Platform -> ReelLabels.platform(landed.game.platformId)
        Reel.Genre -> landed.genre ?: resources.getString(R.string.reel_unknown_genre)
        Reel.Title -> ReelLabels.title(landed.game.title)
    }
    sounds()?.play(SlotCue.Ratchet)
    scope.launch {
        if (reduceMotion) return@launch
        handle.animateTo(1f, tween(170, easing = FastOutSlowInEasing))
        handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f))
    }
    try {
        val shown = withContext(Dispatchers.IO) { slot.pull(claimed = true) } ?: return
        val landed = shown as? SpinResult.Landed
        if (landed != null) {
            coroutineScope {
                Reel.entries.forEach { reel ->
                    launch {
                        val drum = drums.getValue(reel)
                        val now = drum.shown
                        val rows = if (reduceMotion) 0 else REEL_STOPS_MS[reel.ordinal] * PASSING_PER_SECOND / 1000
                        drum.strip = ReelFiller.strip(
                            drum.strip.rows.getOrElse(drum.position.value.roundToInt() - 1) { "" },
                            now, shownOn(reel, landed), Decade.of(landed.game.platformId), rows, Random.Default,
                        )
                        drum.position.snapTo(1f)
                        drum.cover = null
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
                        var row = 1
                        drum.position.animateTo(
                            landing + OVERSHOOT_ROWS,
                            tween(REEL_STOPS_MS[reel.ordinal], easing = CubicBezierEasing(0.45f, 0f, 0.2f, 1f)),
                        ) {
                            val pos = value.toInt()
                            if (pos != row) {
                                row = pos
                                sounds()?.play(SlotCue.Tick, volume = 0.28f + Random.nextFloat() * 0.14f)
                                if (reel == Reel.Title) {
                                    HapticFeedbackEngine.emit(hostView, context, HapticCue.SLOT_SPIN_TICK)
                                }
                            }
                        }
                        drum.rolling = false
                        sounds()?.play(SlotCue.Clunk, volume = 0.9f)
                        HapticFeedbackEngine.emit(hostView, context, HapticCue.SLOT_REEL_STOP)
                        drum.position.animateTo(landing, spring(dampingRatio = 0.42f, stiffness = 520f))
                    }
                }
            }
        }
        if (landed != null) {
            sounds()?.play(SlotCue.Chime, volume = 0.7f)
            HapticFeedbackEngine.emit(hostView, context, HapticCue.SLOT_JACKPOT)
        }
        slot.settle(shown)
    } finally {
        slot.cancelSpin()
    }
}

/** Shared overlay dialogs for both photo and standard Random Game cabinets. */
@Composable
internal fun RandomGameModalsHost(
    theme: Theme,
    immersive: Boolean,
    state: RandomGamePanelState,
    ui: RandomGameUiState,
    vm: RandomGameViewModel,
    switches: ReelSwitchesRead<ReelSystemsEditor>,
    reelView: ReelSystemsView?,
    off: Set<String>,
    art: GameArt,
    scope: CoroutineScope,
    onSaveExclusion: (String, PlatformLaunchProblem?) -> Unit,
    onSpin: () -> Unit,
    onPlay: () -> Unit,
    onConfirmPlayWith: (SlotPlayWith, Any) -> Unit,
    onClosePlayWith: () -> Unit,
    onSaid: (LaunchOutcome?, ReelGame) -> Unit,
    onHelp: (String) -> Unit,
) {
    BackHandler(enabled = state.systemsOpen) { state.systemsOpen = false }
    state.census?.takeIf { state.systemsOpen }?.let { read ->
        val done = { state.systemsOpen = false }
        val reelEditor = switches.editor
        SystemsModalWindow(immersive, done) {
            SystemsPanel(
                theme, read, shown(state.statuses, off), off, reelView, unreadable = switches.readable == false,
                exclusionsWarning = ui.exclusionsWarning, recheckExclusions = vm::recheckExclusions,
                onReEnable = { system -> onSaveExclusion(system, null) },
                onSwitch = { system, on -> reelEditor?.let { scope.launch { it.switch(system, on) } } },
                onRetry = {
                    if (switches.retry() == ReelRetry.RetryEditor) reelEditor?.let { scope.launch { it.retry() } }
                },
                onUseSaved = { reelEditor?.let { scope.launch { it.useCurrent() } } }, onClose = done,
            )
        }
    }
    state.playWith?.let { sheet ->
        SlotPlayWithDialog(
            theme, ReelLabels.title(sheet.game.title), sheet,
            onPick = { rendered, option -> sheet.pick(rendered, option)?.let(sheet::show) },
            onConfirm = { rendered -> onConfirmPlayWith(sheet, rendered) },
            onScope = { rendered, chosenScope ->
                (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                    ?.let { sheet.show(it.copy(scope = chosenScope)) }
            },
            onAsk = { rendered ->
                (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                    ?.let { sheet.show(it.copy(askEveryTime = !it.askEveryTime)) }
            },
            onRetryRead = { rendered -> if (rendered === sheet.token) { onClosePlayWith(); onPlay() } },
            onCoreAccess = { rendered ->
                if (rendered === sheet.token) {
                    onClosePlayWith()
                    onSaid(LaunchOutcome.Refused(LaunchOutcome.Reason.CoreUnknown), sheet.game)
                }
            },
            onClose = onClosePlayWith,
        )
    }
    ui.recovery?.let { game ->
        RandomGameRecoveryDialog(
            theme = theme, game = game, status = state.status, exclusionsWarning = ui.exclusionsWarning,
            pendingExclusionWrites = ui.pendingExclusionWrites, onClose = { vm.showRecovery(null) },
            onSpinAgain = { vm.showRecovery(null); onSpin() },
            onViewGame = { preview -> vm.openViewing(preview) },
            onHelp = { vm.showRecovery(null); onHelp("manual.game_launch") },
        )
    }
    ui.viewing?.let { game ->
        RandomGamePickedDialog(theme = theme, game = game, art = art, onClose = vm::closeViewing)
    }
}

@Composable
private fun RandomGameRecoveryDialog(
    theme: Theme,
    game: ReelGame,
    status: String?,
    exclusionsWarning: Boolean,
    pendingExclusionWrites: Int,
    onClose: () -> Unit,
    onSpinAgain: () -> Unit,
    onViewGame: (LibraryGamePreview) -> Unit,
    onHelp: () -> Unit,
) {
    CompanionDialog(onDismissRequest = onClose) {
        LibraryDialogInput()
        val focus = remember { FocusRequester() }
        Column(
            Modifier.widthIn(max = 600.dp).themedSurface(theme).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy(ReelLabels.title(game.title), theme, color = ColorRole.TEXT, weight = 700)
            status?.let { Copy(it, theme, color = ColorRole.ACCENT) }
            if (exclusionsWarning) {
                Copy(stringResource(R.string.reels_exclusions_unreadable), theme, color = ColorRole.ACCENT)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (pendingExclusionWrites == 0) {
                    CabinetButton(
                        stringResource(R.string.reels_spin_again), theme, ColorRole.LEVER, ColorRole.REEL,
                        action = onSpinAgain,
                    )
                }
                game.preview?.let { preview ->
                    CabinetButton(
                        stringResource(R.string.reels_view_game), theme, ColorRole.TRIM, ColorRole.CABINET,
                    ) { onViewGame(preview) }
                }
                CabinetButton(
                    stringResource(R.string.help_resources), theme, ColorRole.TRIM, ColorRole.CABINET,
                    action = onHelp,
                )
                CabinetButton(
                    stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    Modifier.focusRequester(focus), action = onClose,
                )
            }
        }
        LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
    }
}

@Composable
private fun RandomGamePickedDialog(
    theme: Theme,
    game: LibraryGamePreview,
    art: GameArt,
    onClose: () -> Unit,
) {
    CompanionDialog(onDismissRequest = onClose) {
        LibraryDialogInput()
        val focus = remember { FocusRequester() }
        Column(Modifier.widthIn(max = 700.dp).themedSurface(theme).padding(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                GameDetailsPreview(theme, game, art, showControls = false)
            }
            CabinetButton(
                stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                Modifier.focusRequester(focus), action = onClose,
            )
        }
        LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
    }
}

/** Standard chrome slot-machine cabinet dialog when the photo-cabinet asset is not used. */
@Composable
internal fun RandomGameStandardCabinetDialog(
    theme: Theme,
    state: RandomGamePanelState,
    drums: Map<Reel, Drum>,
    art: GameArt,
    handle: Animatable<Float, AnimationVector1D>,
    reduceMotion: Boolean,
    spinFocus: FocusRequester,
    onSpin: () -> Unit,
    onPlay: () -> Unit,
    onOpenSystems: () -> Unit,
    onClose: () -> Unit,
    modals: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        com.goldenageretro.launcher.hop.HopDialogPlayer()
        FullScreen()
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.86f)),
            contentAlignment = Alignment.Center,
        ) {
        BoxWithConstraints(Modifier.widthIn(max = 880.dp).padding(6.dp)) {
            val narrow = maxWidth < DECK_WIDTH
            val belly = maxHeight >= BELLY_HEIGHT
            val side = maxWidth >= SIDE_PANEL_WIDTH
            val slot = state.machine
            val deck: @Composable (Modifier) -> Unit = { each ->
                CabinetButton(
                    stringResource(R.string.reel_spin), theme, ColorRole.LEVER, ColorRole.REEL,
                    each.focusRequester(spinFocus), big = true, action = onSpin,
                )
                LaunchedEffect(spinFocus) { runCatching { spinFocus.requestFocus() } }
                if (slot?.playable() != null) {
                    CabinetButton(
                        stringResource(R.string.reel_play), theme, ColorRole.TRIM, ColorRole.CABINET,
                        each, action = onPlay,
                    )
                }
                CabinetButton(
                    stringResource(R.string.reels_systems), theme, ColorRole.REEL, ColorRole.CABINET,
                    each, action = onOpenSystems,
                )
                CabinetButton(
                    stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    each, action = onClose,
                )
            }
            Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Cabinet(theme, Modifier.weight(1f)) {
                    Marquee(theme, narrow = narrow)
                    state.notice?.let { Notice(theme, stringResource(it)) }
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (side) {
                            SidePanel(
                                theme, chasing = slot?.spinning == true && !reduceMotion,
                                Modifier.width(92.dp).fillMaxHeight(),
                            )
                        }
                        ReelBank(theme, drums, narrow, Modifier.weight(1f))
                        if (!narrow) {
                            Column(Modifier.width(132.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                deck(Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (narrow) {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) { deck(Modifier) }
                    }
                    state.status?.let { Notice(theme, it) }
                    if (belly) BellyGlass(theme, art, slot?.playable(), motion = !reduceMotion, narrow = narrow)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Handle(theme, handle, enabled = !state.pool.isNullOrEmpty(), narrow = narrow, onPull = onSpin)
                    if (!narrow) HandlePlate(theme)
                }
            }
            modals()
        }
        }
    }
}
