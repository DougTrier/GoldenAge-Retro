/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.launcher.launch.GameScreens
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONException
import org.json.JSONObject

/** When the lower-screen control shows (decided September 24, 2026): never, while a capture is live, or always. */
internal enum class ControlMode(val key: String) { HIDDEN("hidden"), WHILE_RECORDING("while"), ALWAYS("always") }

/** The control's setting: when it shows and where, as fractions of the screen's usable area. */
internal data class ControlPlace(val mode: ControlMode, val x: Float, val y: Float)

/**
 * The lower-screen capture control's setting (IMP-24.03, baseline 616), kept at once in one small file and shared live
 * by the control and Settings. One place for the control, not one per screen (the proposal's recommendation).
 */
internal object CaptureControl {
    /**
     * Whether Android can record the screen games open on (INV-748): on the supported versions it records only the
     * default display, so with games arranged on another screen a recording would hold the launcher, never the game,
     * and is not started. [arrangedGames] null (one screen, or none confirmed) is the default display.
     */
    fun recordable(arrangedGames: Int?): Boolean =
        arrangedGames == null || arrangedGames == android.view.Display.DEFAULT_DISPLAY

    /** Advanced when a screen arrangement is remembered, so the control finds its screen again (INV-750). */
    private val arrangements = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val arrangementChanges: kotlinx.coroutines.flow.StateFlow<Long> get() = arrangements
    fun arrangementChanged() { arrangements.value++ }

    private var state: MutableStateFlow<ControlPlace>? = null

    fun place(context: Context): StateFlow<ControlPlace> = flow(context)

    private fun flow(context: Context): MutableStateFlow<ControlPlace> = synchronized(this) {
        state ?: MutableStateFlow(read(context)).also { state = it }
    }

    fun save(context: Context, place: ControlPlace): Boolean {
        val file = file(context)
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            stream.write(JSONObject().put("mode", place.mode.key).put("x", place.x.toDouble()).put("y", place.y.toDouble())
                .toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            flow(context).value = place
            true
        } catch (_: IOException) { file.failWrite(stream); false }
    }

    /** Back to its own place in the corner, keeping when it shows. */
    fun reset(context: Context): Boolean = save(context, place(context).value.copy(x = DEFAULT_X, y = DEFAULT_Y))

    /**
     * Whether [displayId] is the screen that is not the games screen: two usable screens with a saved arrangement, and
     * this one not where games go. Anything unread means no control here; Quick actions and the notification remain.
     */
    suspend fun otherScreen(context: Context, displayId: Int?): Boolean {
        displayId ?: return false
        val games = GameScreens.arranged(context) ?: return false
        return games != displayId
    }

    /** [value] moved by [by], kept inside 0..1 so the control can never be put out of reach. */
    fun clamp(value: Float, by: Float): Float = (value + by).coerceIn(0f, 1f)

    private fun read(context: Context): ControlPlace = try {
        val o = WholeJson.obj(String(file(context).readFully(), Charsets.UTF_8))
        ControlPlace(ControlMode.entries.firstOrNull { it.key == o.optString("mode") } ?: ControlMode.WHILE_RECORDING,
            o.optDouble("x", DEFAULT_X.toDouble()).toFloat().coerceIn(0f, 1f),
            o.optDouble("y", DEFAULT_Y.toDouble()).toFloat().coerceIn(0f, 1f))
    } catch (_: IOException) { ControlPlace(ControlMode.WHILE_RECORDING, DEFAULT_X, DEFAULT_Y) }
        catch (_: JSONException) { ControlPlace(ControlMode.WHILE_RECORDING, DEFAULT_X, DEFAULT_Y) }

    private fun file(context: Context) =
        KeptAtomicFile(File(context.applicationContext.filesDir, "capture-control.json"))

    const val DEFAULT_X = 1f
    const val DEFAULT_Y = 1f
    /** One D-pad press in move mode moves the control this share of the screen. */
    const val STEP = 0.05f
}

/**
 * The lower-screen capture control (IMP-24.03, CAP-08, CAP-14; baseline 616): Record or Stop on the screen that is not
 * the games screen, so it never covers a game or takes its input; it lives in Goldenage's own window there, with no
 * overlay permission. It shows by the person's setting, never by default while idle. It moves by touch on its handle,
 * or by pressing the handle and nudging with the D-pad, then A or B to finish; moving never starts a capture, and its
 * place is kept at once and clamped inside the screen's safe area.
 */
@Composable
internal fun CaptureControlLayer(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val place by CaptureControl.place(context).collectAsState()
    val capture by Capture.now.collectAsState()
    val busy = capture is CaptureState.Starting || capture is CaptureState.Recording || capture is CaptureState.Finishing
    val configuration = LocalConfiguration.current
    val arranged by CaptureControl.arrangementChanges.collectAsState()
    val here by produceState(false, activity, configuration, arranged) {
        value = CaptureControl.otherScreen(context, activity?.display?.displayId)
    }
    val shown = here && when (place.mode) {
        ControlMode.HIDDEN -> false
        ControlMode.WHILE_RECORDING -> busy
        ControlMode.ALWAYS -> true
    }
    if (!shown) return
    var moving by remember { mutableStateOf(false) }
    var spot by remember(place.x, place.y) { mutableStateOf(OverlaySpot(place.x, place.y)) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun keep() { CaptureControl.save(context, place.copy(x = spot.x, y = spot.y)) }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val room = IntSize((constraints.maxWidth - size.width).coerceAtLeast(1), (constraints.maxHeight - size.height).coerceAtLeast(1))
        val corner = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
        Row(Modifier.offset { IntOffset((room.width * spot.x).roundToInt(), (room.height * spot.y).roundToInt()) }
            .onSizeChanged { size = it }
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.94f), corner)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (busy) ColorRole.ACCENT else ColorRole.MUTED), corner)
            .padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(stringResource(if (busy) R.string.capture_control_stop else R.string.capture_control_record), theme,
                compact = true, primary = busy) {
                if (moving) return@Action
                if (busy) Capture.stop(context)
                // On this control's own screen, so Android's consent never opens over the game (INV-749).
                else context.startActivity(Intent(context, CaptureConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    activity?.display?.displayId?.let { android.app.ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() })
            }
            val moveName = stringResource(if (moving) R.string.capture_control_moving else R.string.capture_control_move)
            Box(Modifier.semantics { contentDescription = moveName }
                .pointerInput(room) {
                    detectDragGestures(onDragEnd = { keep() }) { change, drag ->
                        change.consume()
                        spot = OverlaySpot(
                            CaptureControl.clamp(spot.x, drag.x / room.width),
                            CaptureControl.clamp(spot.y, drag.y / room.height),
                        )
                    }
                }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyUp) return@onKeyEvent moving
                    val code = event.nativeKeyEvent.keyCode
                    if (!moving) {
                        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
                            moving = true; return@onKeyEvent true
                        }
                        return@onKeyEvent false
                    }
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_LEFT ->
                            spot = spot.copy(x = CaptureControl.clamp(spot.x, -CaptureControl.STEP))
                        KeyEvent.KEYCODE_DPAD_RIGHT ->
                            spot = spot.copy(x = CaptureControl.clamp(spot.x, CaptureControl.STEP))
                        KeyEvent.KEYCODE_DPAD_UP ->
                            spot = spot.copy(y = CaptureControl.clamp(spot.y, -CaptureControl.STEP))
                        KeyEvent.KEYCODE_DPAD_DOWN ->
                            spot = spot.copy(y = CaptureControl.clamp(spot.y, CaptureControl.STEP))
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A,
                        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> { moving = false; keep() }
                        else -> return@onKeyEvent true
                    }
                    true
                }
                .focusable()
                .padding(horizontal = 10.dp, vertical = 6.dp)) {
                Copy(if (moving) "✥" else "⇄", theme, color = if (moving) ColorRole.ACCENT else ColorRole.TEXT, maxLines = 1)
            }
        }
    }
}

private data class OverlaySpot(val x: Float, val y: Float)

/** Settings, Recordings: when the lower-screen control shows, and returning it to its place. */
@Composable
internal fun rememberCaptureControl874(theme: Theme): RecordingContent874 {
    val context = LocalContext.current.applicationContext
    val place by CaptureControl.place(context).collectAsState()
    var said by remember { mutableStateOf<Int?>(null) }
    return RecordingContent874(said) {
    val choices = listOf(ControlMode.WHILE_RECORDING to R.string.capture_control_while,
        ControlMode.ALWAYS to R.string.capture_control_always, ControlMode.HIDDEN to R.string.capture_control_hidden)
    com.goldenageretro.launcher.appearance.LookDropdown872(theme,
        stringResource(choices.first { it.first == place.mode }.second),
        choices.map { com.goldenageretro.launcher.appearance.LookOption872(it.first.name, stringResource(it.second)) },
        place.mode.name, place) {
        said = if (CaptureControl.save(context, place.copy(mode = ControlMode.valueOf(it)))) null else R.string.capture_control_not_saved
    }
    Action(stringResource(R.string.capture_control_reset), theme, compact = true) {
        said = if (CaptureControl.reset(context)) R.string.capture_control_reset_done else R.string.capture_control_not_saved
    }
    }
}
