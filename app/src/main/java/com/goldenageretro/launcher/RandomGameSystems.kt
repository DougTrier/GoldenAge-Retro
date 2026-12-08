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

/** One system's games in the library: reachable now, and in folders not reachable now (baseline 681). */
internal data class SystemCount(val reachable: Int, val away: Int)

/** The library as the reels see it: the pool, each system's counts, and how many visible games still need a system. */
internal class LibraryCensus(val pool: List<ReelGame>, val systems: Map<String, SystemCount>, val unsorted: Int) {
    companion object {
        /** Counts [games] (a library page's previews, hidden ones already left out) into a census (INV-584). */
        fun of(games: List<LibraryGamePreview>): LibraryCensus {
            val pool = ArrayList<ReelGame>()
            val reachable = HashMap<String, Int>()
            val away = HashMap<String, Int>()
            var unsorted = 0
            for (game in games) {
                if (game.hidden == true) continue
                val platform = game.platformId
                if (platform == null) {
                    unsorted++
                    continue
                }
                val system = SearchLibrary.canonicalSystem(platform)
                if (game.unavailable) {
                    away.merge(system, 1, Int::plus)
                } else {
                    reachable.merge(system, 1, Int::plus)
                }
                pool += ReelGame(game.gameId.toString(), game.title ?: "", system, game.identityLinkRevision, game)
            }
            val systems = (reachable.keys + away.keys).associateWith { SystemCount(reachable[it] ?: 0, away[it] ?: 0) }
            return LibraryCensus(pool, systems, unsorted)
        }
    }
}

/** Selection status from the library and confirmed Play exclusions, with no route probes. */
internal enum class ReelStatus(@StringRes val label: Int) {
    OnReels(R.string.reels_status_on),
    NoEmulator(R.string.reels_status_no_emulator), CoreMissing(R.string.reels_status_core),
    NoRoute(R.string.reels_status_no_route), SwitchedOff(R.string.reels_status_switched_off);

    val excluded: Boolean get() = this == NoEmulator || this == CoreMissing || this == NoRoute

    companion object {
        fun of(problem: PlatformLaunchProblem?): ReelStatus = when (problem) {
            PlatformLaunchProblem.NoEmulator -> NoEmulator
            PlatformLaunchProblem.CoreMissing -> CoreMissing
            PlatformLaunchProblem.NoRoute -> NoRoute
            null -> OnReels
        }
    }
}

/**
 * The statuses as shown: a system that could be on the reels but that the person switched off says so (baseline 682);
 * one that cannot play here keeps its own reason, whatever its switch.
 */
internal fun shown(statuses: Map<String, ReelStatus>, off: Set<String>): Map<String, ReelStatus> =
    statuses.mapValues { (system,
        status) -> if (status == ReelStatus.OnReels && system in off) ReelStatus.SwitchedOff else status }

/**
 * The right glass: how many systems are on the reels of all the library's systems; touched, it opens the Systems
 * panel.
 */
@Composable
internal fun SystemsGlass(theme: Theme, on: Int?, total: Int?, modifier: Modifier, label: TextUnit, digits: TextUnit,
    onOpen: () -> Unit) {
    val gold = theme.ink(ColorRole.BULB)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val terminal = theme.typography(TypeRole.TERMINAL)
    val name = stringResource(R.string.reels_systems)
    var focused by remember { mutableStateOf(false) }
    Column(modifier.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
            RoundedCornerShape(8.dp)) else Modifier)
        .clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = name,
            onClick = onOpen),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(name.uppercase(), style = TextStyle(color = theme.ink(ColorRole.TRIM), fontSize = label,
            fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight)), maxLines = 1)
        BasicText(if (on == null || total == null) "—" else "$on/$total", style = TextStyle(color = gold,
            fontSize = digits,
            fontFamily = fontFamily(terminal), shadow = Shadow(gold, Offset.Zero, 10f)), maxLines = 1)
    }
}

/**
 * The Systems panel (INV-584): every system in the library with its games and why it is or is not on the reels, those
 * on
 * the reels first; and how many games still need a system. Each known system's row is its switch (baseline 682,
 * INV-585): A or a tap switches it off or on the reels, kept without a Save step; the panel says while a switch is
 * being
 * kept, when one is not kept (Try again, or Use saved), and when the switches cannot be read (every system stays on).
 * Back or Close returns to the machine.
 */
@Composable
internal fun SystemsPanel(theme: Theme, census: LibraryCensus, statuses: Map<String, ReelStatus>, off: Set<String>,
    view: ReelSystemsView?, unreadable: Boolean, exclusionsWarning: Boolean, recheckExclusions: () -> Unit,
    onReEnable: (String) -> Unit, onSwitch: (String, Boolean) -> Unit, onRetry: () -> Unit,
    onUseSaved: () -> Unit, onClose: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
    val night = theme.ink(ColorRole.NIGHT)
    val title = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val number = java.text.NumberFormat.getIntegerInstance()
    // The order is fixed when the panel opens, so a row never jumps away from the focus as it is switched.
    val rows = remember(census) {
        census.systems.entries.sortedWith(compareBy<Map.Entry<String, SystemCount>>(
            { statuses[it.key] != ReelStatus.OnReels }, { -(it.value.reachable + it.value.away) }, { it.key }))
    }
    val onWord = stringResource(R.string.reels_switch_on)
    val offWord = stringResource(R.string.reels_switch_off)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = maxWidth < 600.dp || LocalDensity.current.fontScale >= 1.5f
        Column(Modifier.fillMaxWidth(if (compact) 0.94f else 0.72f).fillMaxHeight(0.88f)
            .background(chrome(theme), RoundedCornerShape(14.dp))
            .padding(4.dp).background(night, RoundedCornerShape(11.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(stringResource(R.string.reels_title), Modifier.semantics { heading() }, style = TextStyle(
                color = theme.ink(ColorRole.TRIM), fontSize = theme.metric(MetricRole.HEAD).sp,
                    fontFamily = fontFamily(title),
                fontWeight = FontWeight(title.weight)))
            SwitchesNotice(theme, view, unreadable, onRetry, onUseSaved)
            if (exclusionsWarning) {
                Copy(stringResource(R.string.reels_exclusions_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET,
                    compact = true, action = recheckExclusions)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { (system, count) ->
                    val status = statuses[system] ?: ReelStatus.OnReels
                    val games = resources.getQuantityString(R.plurals.reels_games, count.reachable + count.away,
                        number.format(count.reachable + count.away))
                    val away = if (count.away > 0) " · " + resources.getQuantityString(
                        R.plurals.reels_away, count.away, number.format(count.away)) else ""
                    val switchable = view != null && ReelSystemsEditor.switchable(system)
                    val on = system !in off
                    var focused by remember { mutableStateOf(false) }
                    val row = Modifier.fillMaxWidth().background(lerp(night, Color.White, 0.06f),
                        RoundedCornerShape(8.dp))
                        .onFocusChanged { focused = it.isFocused }
                        .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp,
                            theme.ink(ColorRole.FOCUS),
                            RoundedCornerShape(8.dp)) else Modifier)
                    Row((if (switchable) row.semantics { stateDescription = if (on) onWord else offWord }
                        .toggleable(value = on, interactionSource = null, indication = null, role = Role.Switch) {
                            onSwitch(system, it)
                        } else row.focusable())
                        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val statusColor = if (status == ReelStatus.OnReels) ColorRole.FOCUS else ColorRole.ACCENT
                        Column(Modifier.weight(1f)) {
                            Copy(ReelLabels.platform(system), theme, MetricRole.BODY, ColorRole.TEXT, weight = 700,
                                maxLines = if (compact) Int.MAX_VALUE else 1)
                            Copy(games + away, theme, MetricRole.CAPTION, ColorRole.MUTED,
                                maxLines = if (compact) Int.MAX_VALUE else 1)
                            if (compact) Copy(stringResource(status.label), theme, MetricRole.CAPTION, statusColor)
                        }
                        if (!compact) Box(Modifier.weight(1.3f), contentAlignment = Alignment.CenterEnd) {
                            Copy(stringResource(status.label), theme, MetricRole.CAPTION, statusColor, maxLines = 2)
                        }
                        if (switchable) SwitchLamp(theme, on, if (on) onWord else offWord)
                    }
                    if (status.excluded) {
                        CabinetButton(
                            stringResource(if (on) R.string.reels_reenable else R.string.reels_clear_exclusion),
                            theme, ColorRole.TRIM, ColorRole.CABINET,
                            compact = true, action = { onReEnable(system) })
                    }
                }
            }
            if (census.unsorted > 0) {
                Copy(resources.getQuantityString(R.plurals.reels_unsorted, census.unsorted,
                    number.format(census.unsorted)),
                    theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    Modifier.focusRequester(close), action = onClose)
            }
        }
    }
}

/** A real modal input boundary; the existing scrim handles blank taps without becoming a keyboard target. */
@Composable
internal fun SystemsModalWindow(immersive: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = false, decorFitsSystemWindows = !immersive)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        if (immersive) FullScreen()
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            val previous = window?.attributes?.dimAmount
            window?.setDimAmount(0f)
            onDispose { if (window != null && previous != null) window.setDimAmount(previous) }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) { content() }
    }
}

/** A row's switch as a lit or dark cabinet lamp with its word; the row itself is the control. */
@Composable
internal fun SwitchLamp(theme: Theme, on: Boolean, word: String) {
    val lamp = if (on) theme.ink(ColorRole.BULB) else lerp(theme.ink(ColorRole.NIGHT), Color.White, 0.18f)
    Row(Modifier.width(72.dp).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        Box(Modifier.size(14.dp).drawBehind {
            if (on) drawCircle(lamp.copy(alpha = 0.35f), radius = size.minDimension * 0.9f)
            drawCircle(lamp)
        })
        Copy(word.uppercase(), theme, MetricRole.CAPTION, if (on) ColorRole.TEXT else ColorRole.MUTED, weight = 700,
            maxLines = 1)
    }
}

/**
 * Whether the switches are kept (INV-585): nothing while they are; "Keeping your switch" while one is pending; when
 * one is
 * not kept, why, with Try again and Use saved; and when they cannot be read, that every system stays on, with Try
 * again.
 */
@Composable
internal fun SwitchesNotice(theme: Theme, view: ReelSystemsView?, unreadable: Boolean, onRetry: () -> Unit,
    onUseSaved: () -> Unit) {
    // The message has the panel's whole width and its buttons go under it: beside them, on a narrow panel, it was
    // squeezed to a letter a line and pushed every switch out of sight (SystemsConflict816Test, INV-880).
    @Composable
    fun Notice(message: Int,
        buttons: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(stringResource(message), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) { buttons() }
    }
    when {
        unreadable -> Notice(R.string.reels_switches_unreadable) {
            CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET,
                compact = true,
                action = onRetry)
        }
        view == null -> Unit
        view.status == ReelSystemsStatus.Pending ->
            Copy(stringResource(R.string.reels_keeping), theme, MetricRole.CAPTION, ColorRole.MUTED)
        view.status == ReelSystemsStatus.Failed -> Notice(switchFailure(view.failure)) {
            CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET,
                compact = true,
                action = onRetry)
            CabinetButton(stringResource(R.string.reels_use_saved), theme, ColorRole.CHROME, ColorRole.CABINET,
                compact = true,
                action = onUseSaved)
        }
    }
}

/** Why a switch was not kept, in the person's words; never a technical key or stored value. */
@StringRes
internal fun switchFailure(failure: ReelSystemsFailure?): Int = when (failure) {
    ReelSystemsFailure.Conflict -> R.string.reels_failed_conflict
    ReelSystemsFailure.Busy -> R.string.reels_failed_busy
    ReelSystemsFailure.Unknown, null -> R.string.reels_failed_unknown
    ReelSystemsFailure.Unavailable, ReelSystemsFailure.Closed, ReelSystemsFailure.Invalid -> R.string.reels_failed
}

/**
 * The handle, drawn from the picture's own knob and shaft: tapped, or dragged down past [HANDLE_PULLS_AT] of its swing,
 * it pulls; it swings toward the viewer and down, the knob growing as it nears, and springs back. A screen reader hears
 * it as the Spin button.
 */
@Composable
internal fun PhotoHandle(pull: Animatable<Float, AnimationVector1D>, unit: Dp, enabled: Boolean, onPull: () -> Unit) {
    val scope = rememberCoroutineScope()
    val spin = stringResource(R.string.reel_spin)
    val knob = ImageBitmap.imageResource(R.drawable.slot_knob)
    val shaft = ImageBitmap.imageResource(R.drawable.slot_shaft)
    Canvas(Modifier.fillMaxSize()) {
        val scale = unit.toPx()
        val (centre, near) = CabinetArt.knobAt(pull.value)
        val pivot = CabinetArt.pivot
        // The shaft runs from the hub to the knob: up from its top while upright, down across its face once past level.
        val from = if (centre.y < pivot.y) pivot.y - 36f else pivot.y
        val top = minOf(from, centre.y)
        val length = kotlin.math.abs(from - centre.y)
        if (length > 4f) {
            val width = shaft.width * near
            drawImage(shaft, dstOffset = IntOffset(((pivot.x - width / 2) * scale).roundToInt(),
                (top * scale).roundToInt()),
                dstSize = IntSize((width * scale).roundToInt().coerceAtLeast(1), (length * scale).roundToInt()))
        }
        val w = knob.width * near
        val h = knob.height * near
        drawImage(knob, dstOffset = IntOffset(((centre.x - w / 2) * scale).roundToInt(),
            ((centre.y - h / 2) * scale).roundToInt()),
            dstSize = IntSize((w * scale).roundToInt(), (h * scale).roundToInt()))
    }
    val area = CabinetArt.handle
    val travel = with(LocalDensity.current) { (unit * (CabinetArt.pivot.y - CabinetArt.knob.y) * 1.8f).toPx() }
    Box(Modifier.offset(unit * area.left, unit * area.top).size(unit * area.width, unit * area.height)
        .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button,
            onClickLabel = spin,
            onClick = onPull)
        .semantics { contentDescription = spin }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectVerticalDragGestures(
                onDragEnd = { if (pull.value >= HANDLE_PULLS_AT) onPull() else scope.launch { pull.animateTo(0f,
                    spring()) } },
                onDragCancel = { scope.launch { pull.animateTo(0f, spring()) } },
            ) { change, dragged ->
                change.consume()
                scope.launch { pull.snapTo((pull.value + dragged / travel).coerceIn(0f, 1f)) }
            }
        })
}

/** Makes the dialog's window the whole screen, the system bars hidden until a swipe brings them back. */
@Composable
internal fun FullScreen() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.let { shown ->
            WindowCompat.getInsetsController(shown, shown.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }
}
