/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.vinyl

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.ScratchTracker
import com.goldenageretro.vinyl.VinylState
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.log10

/**
 * GoldenAge Vinyl Engine test harness: debug builds only, reached from its own launcher entry or by adb.
 *
 * It exists to qualify the engine on real hardware before any turntable artwork is built: live forward and
 * continuous reverse play, a smooth pass through zero speed, and scratching the actual decoded audio with a finger.
 * Extras for a scripted run: `source` = `tone`, `asset:<path>` or `cache:<file in cache/gave-music>`, and `script` = `qualify` or `survey` (every file in `cache/gave-music`).
 */
class VinylHarnessActivity : ComponentActivity() {
    private var bench: VinylBench? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) { finish(); return }
        val made = VinylBench(this).also { bench = it }
        val source = intent.getStringExtra("source").orEmpty()
        if (source == "tone") made.loadTone() else if (source.startsWith("asset:")) made.loadAsset(source.removePrefix("asset:"))
        else if (source.startsWith("cache:")) made.loadCached(source.removePrefix("cache:"))
        if (intent.getStringExtra("script") == "qualify") made.qualify()
        if (intent.getStringExtra("script") == "survey") made.survey()
        setContent { HarnessScreen(made) }
    }

    override fun onStart() {
        super.onStart()
        bench?.start()
    }

    /** Policy for the harness: leaving it stops the music; nothing plays on in the background. */
    override fun onStop() {
        bench?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        bench?.close()
        bench = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val made = bench ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> made.setMotor(!made.motor)
            KeyEvent.KEYCODE_BUTTON_X -> made.setReverse(!made.reverse)
            KeyEvent.KEYCODE_BUTTON_Y -> made.setPaused(!made.paused)
            KeyEvent.KEYCODE_BUTTON_L1 -> made.setPlatter(Rpm.RPM_33)
            KeyEvent.KEYCODE_BUTTON_R1 -> made.setPlatter(Rpm.RPM_45)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}

private val Felt = Color(0xFF14110F)
private val Panel = Color(0xFF241C16)
private val Amber = Color(0xFFFFB347)
private val Cream = Color(0xFFF2E6D0)
private val Dim = Color(0xFF8C7B66)
private val Mono = TextStyle(color = Cream, fontSize = 12.sp, fontFamily = FontFamily.Monospace)

/** The finger on the record, shared between the pointer handler and the per-frame update. */
private class Hand {
    var tracker: ScratchTracker? = null
    var angle = 0.0
    var steady = true
    var lastEventNanos = 0L
}

@Composable
private fun HarnessScreen(bench: VinylBench) {
    var state by remember { mutableStateOf(bench.engine.state()) }
    var frame by remember { mutableLongStateOf(0L) }
    val hand = remember { Hand() }
    LaunchedEffect(bench) {
        var revived = 0L
        while (true) {
            withFrameNanos { now ->
                // A finger resting on the record sends no events; tell the engine it is still there, and still.
                val tracker = hand.tracker
                val uptime = SystemClock.uptimeMillis() * 1_000_000L
                if (tracker != null && uptime - hand.lastEventNanos > 12_000_000L) {
                    val target = tracker.move(hand.angle, uptime, hand.steady)
                    bench.engine.touchMove(target.frame, target.rate)
                }
                if (now - revived > 500_000_000L) { revived = now; bench.revive() }
                state = bench.engine.state()
                frame = now
            }
        }
    }
    Row(Modifier.fillMaxSize().background(Felt).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Platter(bench, state, hand, Modifier.fillMaxHeight().aspectRatio(1f))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Controls(bench, frame)
            SeekBar(bench, state)
            Meter("L", state.vuLeft, state.peakLeft)
            Meter("R", state.vuRight, state.peakRight)
            Readout(bench, state, frame)
        }
    }
}

@Composable
private fun Platter(bench: VinylBench, state: VinylState, hand: Hand, modifier: Modifier) {
    Canvas(modifier.pointerInput(bench) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val centre = Offset(size.width / 2f, size.height / 2f)
            val radius = size.width / 2f
            fun read(position: Offset) {
                hand.angle = atan2((position.y - centre.y).toDouble(), (position.x - centre.x).toDouble())
                // Too near the spindle a millimetre of finger is a large angle; hold the record instead.
                hand.steady = hypot(position.x - centre.x, position.y - centre.y) > radius * 0.12f
            }
            val tracker = bench.tracker()
            if (tracker == null || hypot(down.position.x - centre.x, down.position.y - centre.y) > radius) return@awaitEachGesture
            read(down.position)
            bench.engine.touchBegin()
            tracker.begin(hand.angle, bench.engine.state().position, down.uptimeMillis * 1_000_000L)
            hand.lastEventNanos = down.uptimeMillis * 1_000_000L
            hand.tracker = tracker
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    // Every sample the touch panel delivered, in order, with its own time.
                    for (past in change.historical) {
                        read(past.position)
                        tracker.move(hand.angle, past.uptimeMillis * 1_000_000L, hand.steady)
                    }
                    read(change.position)
                    val target = tracker.move(hand.angle, change.uptimeMillis * 1_000_000L, hand.steady)
                    hand.lastEventNanos = change.uptimeMillis * 1_000_000L
                    bench.engine.touchMove(target.frame, target.rate)
                    change.consume()
                }
            } finally {
                hand.tracker = null
                bench.engine.touchEnd()
            }
        }
    }) { drawRecord(state) }
}

private fun DrawScope.drawRecord(state: VinylState) {
    val radius = size.minDimension / 2f
    drawCircle(Color(0xFF3A3A3A), radius)
    drawCircle(Color(0xFF0B0B0B), radius * 0.95f)
    for (ring in 1..9) drawCircle(Color(0xFF1C1C1C), radius * (0.38f + ring * 0.06f), style = Stroke(1.5f))
    // The platter angle is the engine's own count of revolutions, so the label can never drift from the audio.
    rotate((state.turns * 360.0 % 360.0).toFloat()) {
        drawCircle(Amber, radius * 0.33f)
        drawLine(Felt, center, Offset(center.x, center.y - radius * 0.33f), strokeWidth = 6f)
        drawLine(Color(0xFF2A2A2A), Offset(center.x, center.y - radius * 0.40f), Offset(center.x, center.y - radius * 0.93f), strokeWidth = 3f)
    }
    drawCircle(Color(0xFFC0C0C0), radius * 0.035f)
    if (state.touching) drawCircle(Amber, radius * 0.97f, style = Stroke(4f))
}

@Composable
private fun Controls(bench: VinylBench, frame: Long) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) bench.load(uri) }
    // `frame` is read so the labels follow the bench's plain fields.
    val tick = frame != -1L
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Key("OPEN FILE", tick) { picker.launch(arrayOf("audio/*", "application/ogg")) }
        Key("TEST TONE", tick) { bench.loadTone() }
        Key("QUALIFY", tick) { bench.qualify() }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Key(if (bench.motor) "STOP" else "START", bench.motor) { bench.setMotor(!bench.motor) }
        Key("REVERSE", bench.reverse) { bench.setReverse(!bench.reverse) }
        Key("PAUSE", bench.paused) { bench.setPaused(!bench.paused) }
        Key("CRACKLE", bench.crackle) { bench.setCrackle(!bench.crackle) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Key("PLATTER 33⅓", bench.platter == Rpm.RPM_33) { bench.setPlatter(Rpm.RPM_33) }
        Key("PLATTER 45", bench.platter == Rpm.RPM_45) { bench.setPlatter(Rpm.RPM_45) }
        Key("RECORD 33⅓", bench.record == Rpm.RPM_33) { bench.setRecord(Rpm.RPM_33) }
        Key("RECORD 45", bench.record == Rpm.RPM_45) { bench.setRecord(Rpm.RPM_45) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Key("AUTHENTIC VINYL", bench.authentic) { bench.setAuthentic(true) }
        Key("DIGITAL (KEEP PITCH)", !bench.authentic) { bench.setAuthentic(false) }
    }
}

@Composable
private fun Key(label: String, lit: Boolean, action: () -> Unit) {
    BasicText(label, Modifier.background(if (lit) Amber else Panel).clickable(onClick = action).padding(horizontal = 10.dp, vertical = 12.dp),
        style = Mono.copy(color = if (lit) Felt else Cream))
}

@Composable
private fun SeekBar(bench: VinylBench, state: VinylState) {
    val total = bench.deck.track?.totalFrames ?: 0L
    val fraction = if (total > 0) (state.position / total).toFloat().coerceIn(0f, 1f) else 0f
    Canvas(Modifier.fillMaxWidth().height(28.dp).pointerInput(total) {
        detectTapGestures { tap -> if (total > 0) bench.engine.seekTo(tap.x / size.width * total.toDouble()) }
    }) {
        drawRect(Panel)
        drawRect(Amber, size = size.copy(width = size.width * fraction))
    }
}

@Composable
private fun Meter(label: String, level: Double, peak: Double) {
    // -40 dB..0 dB across the bar: the level is the engine's measured output, nothing is animated here.
    fun scale(value: Double): Float = if (value <= 0.0) 0f else ((20 * log10(value) + 40) / 40).toFloat().coerceIn(0f, 1f)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(label, style = Mono)
        Canvas(Modifier.fillMaxWidth().height(14.dp)) {
            drawRect(Panel)
            drawRect(if (level > 0.7) Color(0xFFE5484D) else Amber, size = size.copy(width = size.width * scale(level)))
            val x = size.width * scale(peak)
            drawLine(Cream, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3f)
        }
    }
}

@Composable
private fun Readout(bench: VinylBench, state: VinylState, frame: Long) {
    val track = bench.deck.track
    val rate = track?.sampleRate ?: 1
    // Stream and cache figures change slowly; read them a few times a second, not every frame.
    val info = remember(frame / 250_000_000L) { bench.engine.streamInfo() }
    val cache = remember(frame / 250_000_000L) { bench.deck.cacheStats() }
    val flags = listOfNotNull("MOTOR".takeIf { state.motorOn }, "HAND".takeIf { state.touching }, "PAUSED".takeIf { state.paused },
        "START".takeIf { state.atStart }, "END".takeIf { state.atEnd }, "BUFFERING".takeIf { state.starved }).joinToString(" ")
    BasicText(bench.message, style = Mono.copy(color = Amber))
    BasicText(
        "track    ${track?.mime ?: "-"}  ${track?.sampleRate ?: 0} Hz  ${track?.sourceChannels ?: 0} ch\n" +
            "position ${"%8.3f".format(state.position / rate)} s / ${"%.3f".format((track?.totalFrames ?: 0L) / rate.toDouble())} s\n" +
            "rate     ${"%+.4f".format(state.rate)}x   turns ${"%.3f".format(state.turns)}\n" +
            "state    $flags\n" +
            "output   ${info.sampleRate} Hz  burst ${info.framesPerBurst}  buffer ${info.bufferFrames}/${info.bufferCapacityFrames}" +
            "  low-latency ${info.lowLatency}\n" +
            "latency  ${if (info.outputLatencyMicros < 0) "unknown" else "%.1f ms".format(info.outputLatencyMicros / 1000.0)}" +
            "   underruns ${info.underruns}\n" +
            "callback max ${state.maxCallbackNanos / 1000} µs   miss ${state.missFrames}   clipped ${state.clippedSamples}\n" +
            "cache    ${cache?.cachedChunks ?: 0}/${cache?.slotCount ?: 0} chunks of ${cache?.chunkCount ?: 0}" +
            "   decoded ${cache?.decodedChunks ?: 0}  evicted ${cache?.evictedChunks ?: 0}  seeks ${cache?.decoderSeeks ?: 0}",
        style = Mono.copy(color = Dim))
}
