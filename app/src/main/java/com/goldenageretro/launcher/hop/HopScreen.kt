/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalReducedMotion
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Hop: the GoldenAge Records turntable, full screen.
 *
 * It opens over the launcher like the other signature screens. Back closes it and stops the record.
 */
@Composable
internal fun HopPanel(onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowInsetsControllerCompat(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        BackHandler(onBack = onClose)
        val context = LocalContext.current
        var art by remember { mutableStateOf<HopArt?>(null) }
        var missing by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            art = HopSprites.load(context.applicationContext)
            missing = art == null
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF0C0A08))) {
            val loaded = art
            if (loaded != null) HopStage(loaded, view) else if (missing) HopMissing()
        }
    }
}

@Composable
private fun HopMissing() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(stringResource(R.string.hop_art_missing), style = TextStyle(color = Color(0xFFE3C16F)))
    }
}

/** The listener's crate and which record of it is out. */
private class CrateState {
    var tracks by mutableStateOf<List<HopTrack>>(emptyList())
    var index by mutableIntStateOf(0)
}

/** What a thumbstick is asking for. Written by the view's motion listener, read by the frame loop. */
private class StickState {
    @Volatile var x = 0f
    var jogging = false
    var jogFrame = 0.0
}

@Composable
private fun rememberWords(): HopWords = HopWords(
    brand = stringResource(R.string.hop_brand),
    crate = stringResource(R.string.hop_crate),
    vinyl = stringResource(R.string.hop_vinyl),
    reverse = stringResource(R.string.hop_reverse),
    single = stringResource(R.string.hop_single),
    noRecord = stringResource(R.string.hop_no_record),
    failed = stringResource(R.string.hop_failed),
    refused = stringResource(R.string.hop_output_refused),
    hints = listOf(
        stringResource(R.string.hop_hint_select), stringResource(R.string.hop_hint_cue),
        stringResource(R.string.hop_hint_records), stringResource(R.string.hop_hint_stick),
        stringResource(R.string.hop_hint_touch), stringResource(R.string.hop_hint_close),
    ),
    speed33 = stringResource(R.string.hop_speed_33),
    speed45 = stringResource(R.string.hop_speed_45),
)

@Composable
private fun HopStage(art: HopArt, view: View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val words = rememberWords()
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val table = remember(art) {
        HopTurntable(context, art.manifest) { feel -> HapticFeedbackEngine.emit(view, context, cueFor(feel)) }
    }
    val crate = remember { CrateState() }
    val stick = remember { StickState() }
    var focus by remember { mutableStateOf(HopControl.START) }
    var showFocus by remember { mutableStateOf(false) }
    var tick by remember { mutableLongStateOf(0L) }
    val latest = remember { arrayOfNulls<VinylState>(1) }
    val focusRequester = remember { FocusRequester() }

    fun put(index: Int, play: Boolean) {
        val track = crate.tracks.getOrNull(index) ?: return
        crate.index = index
        table.load(track, play)
        scope.launch { table.describe(track, HopCrate.describe(context, track)) }
    }
    fun open(folder: Uri, play: Boolean) {
        scope.launch {
            crate.tracks = HopCrate.list(context, folder).orEmpty()
            if (crate.tracks.isNotEmpty()) put(0, play)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            HopCrate.remember(context, folder)
            open(folder, play = true)
        }
    }
    fun step(by: Int) {
        if (crate.tracks.isEmpty()) picker.launch(HopCrate.pickerStart(context)) else {
            put(Math.floorMod(crate.index + by, crate.tracks.size), play = true)
        }
    }
    val press: (HopControl) -> Unit = { control ->
        when (control) {
            HopControl.SPEED_33 -> table.choosePlatterRpm(Rpm.RPM_33)
            HopControl.SPEED_45 -> table.choosePlatterRpm(Rpm.RPM_45)
            HopControl.KNOB -> table.choosePlatterRpm(if (table.platterRpm == Rpm.RPM_33) Rpm.RPM_45 else Rpm.RPM_33)
            HopControl.CUE, HopControl.LIFT -> table.cue()
            HopControl.START -> if (table.record == null) picker.launch(HopCrate.pickerStart(context)) else table.playPause()
            HopControl.STOP -> table.stop()
            HopControl.CRATE -> picker.launch(HopCrate.pickerStart(context))
            HopControl.VINYL -> table.chooseAuthentic(!table.authentic)
            HopControl.REVERSE -> table.chooseReverse(!table.reverse)
            HopControl.SINGLE -> table.chooseFormat(if (table.format == HopFormat.LP) HopFormat.SINGLE else HopFormat.LP)
        }
    }
    val currentPress by rememberUpdatedState(press)

    LaunchedEffect(table) {
        table.onSideEnded = { if (crate.index + 1 < crate.tracks.size) put(crate.index + 1, play = true) }
        HopCrate.savedFolder(context)?.let { open(it, play = false) }
        runCatching { focusRequester.requestFocus() }
    }
    HopLifecycle(table, stick, view)
    LaunchedEffect(table, reduced) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val state = table.frame(now, reduced)
                jog(table, stick, state, if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.05f))
                last = now
                latest[0] = state
                tick = now
            }
            // Nothing is moving: look again a few times a second instead of on every frame.
            val state = latest[0]
            val still = !table.motor && state != null && state.rate == 0.0 && !state.touching && table.lift == 0f &&
                table.armMode == ArmMode.REST && table.arrival >= 1f && stick.x == 0f
            if (still) {
                last = 0L
                delay(IDLE_POLL_MILLIS)
            }
        }
    }
    Canvas(
        Modifier.fillMaxSize()
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                val layout = HopLayout(art.manifest, Size(view.width.toFloat(), view.height.toFloat()))
                val handled = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { focus = layout.neighbour(focus, -1, 0); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { focus = layout.neighbour(focus, 1, 0); true }
                    KeyEvent.KEYCODE_DPAD_UP -> { focus = layout.neighbour(focus, 0, -1); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { focus = layout.neighbour(focus, 0, 1); true }
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { press(focus); true }
                    KeyEvent.KEYCODE_BUTTON_X -> { table.cue(); true }
                    KeyEvent.KEYCODE_BUTTON_L1 -> { step(-1); true }
                    KeyEvent.KEYCODE_BUTTON_R1 -> { step(1); true }
                    else -> false
                }
                if (handled) showFocus = true
                handled
            }
            .focusable()
            .pointerInput(art, table) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    showFocus = false
                    val layout = HopLayout(art.manifest, size.toSize())
                    val point = layout.deck(down.position)
                    val control = layout.controlAt(point)
                    when {
                        onArm(table, art.manifest, point) -> dragArm(table, layout, down)
                        control != null -> {
                            focus = control
                            currentPress(control)
                        }
                        else -> scratch(table, layout, down)
                    }
                }
            },
    ) {
        // Reading the frame time first is what redraws this canvas on every frame the loop produces.
        val now = tick
        val state = latest[0] ?: return@Canvas
        val layout = HopLayout(art.manifest, size)
        drawHop(HopScene(art, layout, table, state, now, words, measurer, focus.takeIf { showFocus },
            crate.tracks.size, crate.index))
    }
}

/** Stops the record when the app leaves the screen, listens for the thumbstick, and closes the deck with the screen. */
@Composable
private fun HopLifecycle(table: HopTurntable, stick: StickState, view: View) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(table, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) table.standDown() }
        owner.lifecycle.addObserver(observer)
        view.setOnGenericMotionListener { _, event ->
            val pad = event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
                event.source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD
            if (!pad || event.action != MotionEvent.ACTION_MOVE) return@setOnGenericMotionListener false
            val raw = event.getAxisValue(MotionEvent.AXIS_X)
            stick.x = if (abs(raw) <= STICK_DEADZONE) 0f else raw
            stick.x != 0f
        }
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.setOnGenericMotionListener(null)
            HapticFeedbackEngine.cancelPending()
            table.close()
        }
    }
}

/**
 * The thumbstick: with the arm hovering it carries the arm across the record; with the stylus down it turns the
 * record under the stylus like a hand would, forward or back, and lets go when the stick centres.
 */
private fun jog(table: HopTurntable, stick: StickState, state: VinylState, seconds: Float) {
    val push = stick.x
    val canJog = push != 0f && table.armMode == ArmMode.DOWN && table.sampleRate > 0
    if (canJog) {
        if (!stick.jogging) {
            stick.jogging = true
            stick.jogFrame = state.position
            table.engine.touchBegin()
        }
        val rate = push * JOG_SPEED
        stick.jogFrame = (stick.jogFrame + rate * table.sampleRate * seconds).coerceIn(0.0, (table.totalFrames - 1).toDouble())
        table.engine.touchMove(stick.jogFrame, rate.toDouble())
    } else if (stick.jogging) {
        stick.jogging = false
        table.engine.touchEnd()
    }
    if (push != 0f && table.armMode == ArmMode.CUED) table.nudgeArm(-push * ARM_UNITS_PER_SECOND * seconds)
}

/** True when a touch at [point] takes hold of the tonearm: on the headshell, or along the tube away from the pivot. */
private fun onArm(table: HopTurntable, manifest: HopManifest, point: DeckPoint): Boolean {
    val arm = manifest.arm
    val stylus = arm.stylusAt(table.armRadius)
    if (point.distanceTo(stylus) <= HEADSHELL_REACH) return true
    val alongX = stylus.x - arm.pivot.x
    val alongY = stylus.y - arm.pivot.y
    val t = ((point.x - arm.pivot.x) * alongX + (point.y - arm.pivot.y) * alongY) / (alongX * alongX + alongY * alongY)
    if (t < TUBE_FROM || t > 1f) return false
    return hypot(point.x - (arm.pivot.x + alongX * t), point.y - (arm.pivot.y + alongY * t)) <= TUBE_REACH
}

private suspend fun AwaitPointerEventScope.dragArm(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val arm = layout.manifest.arm
    val offset = arm.bearingAt(table.armRadius) - arm.bearingTo(layout.deck(down.position))
    table.grabArm()
    try {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            table.swingArm(arm.bearingTo(layout.deck(change.position)) + offset)
            change.consume()
        }
    } finally {
        table.releaseArm()
    }
}

/** A finger on the record: the audio follows the hand, by the angle it has turned about the spindle. */
private suspend fun AwaitPointerEventScope.scratch(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val spindle = layout.px(layout.manifest.spindle)
    val radius = table.shape.radius * layout.scale
    fun distance(change: PointerInputChange) = hypot(change.position.x - spindle.x, change.position.y - spindle.y)
    if (distance(down) > radius) return
    val tracker = table.scratchTracker() ?: return
    fun angle(x: Float, y: Float) = atan2((y - spindle.y).toDouble(), (x - spindle.x).toDouble())
    // Too near the spindle a millimetre of finger is a large angle; the record is simply held there.
    fun steady(x: Float, y: Float) = hypot(x - spindle.x, y - spindle.y) > radius * 0.12f
    table.engine.touchBegin()
    tracker.begin(angle(down.position.x, down.position.y), table.engine.state().position, down.uptimeMillis * NANOS_PER_MILLI)
    try {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            // Every sample the touch panel delivered, in order, with its own time.
            for (past in change.historical) {
                tracker.move(angle(past.position.x, past.position.y), past.uptimeMillis * NANOS_PER_MILLI,
                    steady(past.position.x, past.position.y))
            }
            val target = tracker.move(angle(change.position.x, change.position.y), change.uptimeMillis * NANOS_PER_MILLI,
                steady(change.position.x, change.position.y))
            table.engine.touchMove(target.frame, target.rate)
            change.consume()
        }
    } finally {
        table.engine.touchEnd()
    }
}

private fun cueFor(feel: HopFeel): HapticCue = when (feel) {
    HopFeel.SWITCH -> HapticCue.HOP_SWITCH
    HopFeel.NEEDLE_DROP -> HapticCue.HOP_NEEDLE_DROP
    HopFeel.ARM_LIFT -> HapticCue.HOP_ARM_LIFT
    HopFeel.GROOVE -> HapticCue.HOP_GROOVE
    HopFeel.ARM_REST -> HapticCue.HOP_ARM_REST
}

private const val IDLE_POLL_MILLIS = 120L
private const val STICK_DEADZONE = 0.18f
private const val JOG_SPEED = 3f
private const val ARM_UNITS_PER_SECOND = 55f
private const val HEADSHELL_REACH = 30f
private const val TUBE_REACH = 13f
private const val TUBE_FROM = 0.3f
private const val NANOS_PER_MILLI = 1_000_000L
