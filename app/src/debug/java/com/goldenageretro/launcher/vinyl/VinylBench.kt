/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.vinyl

import android.content.Context
import android.net.Uri
import android.util.Log
import com.goldenageretro.vinyl.PcmDecoder
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.ScratchTracker
import com.goldenageretro.vinyl.VinylAudioSession
import com.goldenageretro.vinyl.VinylDeck
import com.goldenageretro.vinyl.VinylMath
import com.goldenageretro.vinyl.VinylState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.sin

/**
 * The debug-only bench around one [VinylDeck]: what the harness screen and the scripted qualification run both drive.
 * Present in debug builds only; nothing in the release app refers to it.
 */
internal class VinylBench(private val context: Context) : AutoCloseable {
    val deck = VinylDeck()
    val engine = deck.engine
    private val session = VinylAudioSession(context, engine) { engine.setMotor(false); motor = false }
    @Volatile var message = "Pick an audio file, or load the generated test tone."
        private set
    @Volatile var motor = false
        private set
    @Volatile var reverse = false
        private set
    @Volatile var authentic = true
        private set
    @Volatile var paused = false
        private set
    @Volatile var crackle = false
        private set
    @Volatile var record = Rpm.RPM_33
        private set
    @Volatile var platter = Rpm.RPM_33
        private set

    init {
        deck.onError = { error -> message = "Could not play this file: ${error.message}"; Log.w(TAG, "decode failed", error) }
    }

    fun load(uri: Uri) = load("document") { PcmDecoder.open(context, uri) }

    fun loadAsset(path: String) = load("asset $path") {
        context.assets.openFd(path).use { PcmDecoder.open(it.fileDescriptor, it.startOffset, it.length) }
    }

    /** A file in this app's `cache/gave-music` folder, put there over adb for a listening run. */
    fun loadCached(name: String) = load("file $name") { PcmDecoder.open(File(File(context.cacheDir, "gave-music"), name).path) }

    /** A minute of generated stereo test tone, written as a real WAV file and decoded like any other. */
    fun loadTone() {
        val file = File(context.cacheDir, "gave-test-tone.wav")
        load("generated test tone") {
            if (!file.isFile) writeTone(file)
            PcmDecoder.open(file.path)
        }
    }

    private fun load(label: String, open: () -> PcmDecoder) {
        motor = false
        message = "Loading $label…"
        deck.load {
            val decoder = open()
            message = "Loaded $label"
            decoder
        }
        applyMode()
    }

    fun start(): Boolean {
        val rate = session.start()
        if (rate <= 0) { message = "The audio output was refused ($rate)"; return false }
        return true
    }

    fun stop() {
        engine.setMotor(false)
        motor = false
        session.stop()
    }

    fun revive() { if (session.reviveIfDisconnected()) message = "Audio output changed; stream reopened" }

    fun setMotor(on: Boolean) { motor = on; engine.setMotor(on) }
    fun setReverse(on: Boolean) { reverse = on; applyMode() }
    fun setAuthentic(on: Boolean) { authentic = on; applyMode() }
    fun setPaused(on: Boolean) { paused = on; engine.setPaused(on) }
    fun setCrackle(on: Boolean) { crackle = on; engine.setCrackle(if (on) 0.6 else 0.0) }
    fun setRecord(rpm: Rpm) { record = rpm; applyMode() }
    fun setPlatter(rpm: Rpm) { platter = rpm; applyMode() }

    /** Authentic Vinyl Mode moves speed and pitch together with platter inertia; Digital keeps pitch and starts at once. */
    private fun applyMode() {
        engine.setRecordRpm(record)
        engine.setKeepPitch(!authentic)
        if (authentic) engine.setInertia(0.7, 0.9) else engine.setInertia(0.0, 0.0)
        engine.setRate(VinylMath.authenticRate(record, platter) * if (reverse) -1 else 1)
    }

    fun tracker(): ScratchTracker? = deck.track?.let { ScratchTracker(VinylMath.framesPerTurn(record, it.sampleRate), it.sampleRate) }

    /** One line per measurement, for `adb logcat -s GAVE`. */
    fun report(phase: String, before: VinylState, seconds: Double) {
        val state = engine.state()
        val info = engine.streamInfo()
        val cache = deck.cacheStats()
        val rate = deck.track?.sampleRate ?: 1
        Log.i(TAG, "$phase: moved=${"%.3f".format((state.position - before.position) / rate)}s in ${"%.3f".format(seconds)}s " +
            "rate=${"%.4f".format(state.rate)} pos=${"%.3f".format(state.position / rate)}s " +
            "vu=${"%.3f".format(state.vuLeft)}/${"%.3f".format(state.vuRight)} " +
            "underruns=${info.underruns} miss=${state.missFrames} clipped=${state.clippedSamples} " +
            "maxCallback=${state.maxCallbackNanos / 1000}us burst=${info.framesPerBurst} buffer=${info.bufferFrames} " +
            "rateHz=${info.sampleRate} lowLatency=${info.lowLatency} latency=${info.outputLatencyMicros / 1000.0}ms " +
            "cache=${cache?.cachedChunks}/${cache?.slotCount} decoded=${cache?.decodedChunks} evicted=${cache?.evictedChunks} seeks=${cache?.decoderSeeks}")
    }

    /**
     * The scripted qualification run on this device's real output: forward, continuous reverse, a sweep through
     * zero, a rocking scratch, 45 RPM, seek and pause. Runs on its own thread and logs each phase.
     */
    fun qualify() = Thread({
        try {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (deck.track == null && System.nanoTime() < deadline) Thread.sleep(20)
            val track = deck.track ?: throw IOException("No track loaded: $message")
            Log.i(TAG, "track: ${track.mime} ${track.sampleRate} Hz ${track.sourceChannels} ch ${track.totalFrames} frames")
            if (!start()) throw IOException(message)
            setAuthentic(true)
            engine.seekTo(track.totalFrames * 0.25)
            phase("forward 1.0x", 3.0) { setMotor(true) }
            phase("continuous reverse -1.0x", 3.0) { setReverse(true) }
            setReverse(false)
            phase("sweep +2x through 0 to -2x", 4.0, steps = 400) { step -> engine.setRate(2.0 - 4.0 * step / 400.0) }
            engine.setRate(1.0)
            Thread.sleep(1_500)
            val hand = checkNotNull(tracker())
            engine.touchBegin()
            var now = System.nanoTime()
            hand.begin(0.0, engine.state().position, now)
            phase("scratch: quarter turn each way at 4 Hz", 4.0, steps = 480) { step ->
                now = System.nanoTime()
                val target = hand.move(0.8 * sin(2 * PI * 4.0 * step / 120.0), now)
                engine.touchMove(target.frame, target.rate)
            }
            engine.touchEnd()
            phase("released: back to platter speed", 1.5) {}
            phase("33 record at 45 RPM (1.35x)", 2.0) { setPlatter(Rpm.RPM_45) }
            setPlatter(Rpm.RPM_33)
            phase("paused", 1.0) { setPaused(true) }
            engine.seekTo(track.totalFrames * 0.6)
            phase("seek to 60% and resume", 2.0) { setPaused(false) }
            phase("motor off: brake to rest", 1.5) { setMotor(false) }
            Log.i(TAG, "qualification: COMPLETE")
        } catch (error: IOException) {
            Log.e(TAG, "qualification: FAILED ${error.message}")
        } catch (_: InterruptedException) {
            Log.w(TAG, "qualification: interrupted")
        }
    }, "gave-qualify").start()

    /**
     * Every audio file in this app's `cache/gave-music` folder, one after another: decoded whole, three
     * regions decoded a second time after a seek and compared with the first pass, then played forward and
     * backward on the device's output. The folder is filled by hand for a test run; nothing ships in it.
     */
    fun survey() = Thread({
        val files = File(context.cacheDir, "gave-music").listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        Log.i(TAG, "survey: ${files.size} files")
        var passed = 0
        for ((index, file) in files.withIndex()) {
            try {
                val decode = surveyDecode(file)
                deck.load { PcmDecoder.open(file.path) }
                val deadline = System.nanoTime() + 10_000_000_000L
                while (deck.track == null && System.nanoTime() < deadline) Thread.sleep(20)
                val track = deck.track ?: throw IOException("The deck did not open it: $message")
                if (!start()) throw IOException(message)
                engine.setInertia(0.0, 0.0)
                engine.setRate(1.0)
                engine.seekTo(track.totalFrames * 0.3)
                setMotor(true)
                Thread.sleep(2_000)
                val forward = engine.state()
                engine.setRate(-1.0)
                Thread.sleep(2_000)
                val back = engine.state()
                setMotor(false)
                val moved = (forward.position - track.totalFrames * 0.3) / track.sampleRate
                val returned = (forward.position - back.position) / track.sampleRate
                Log.i(TAG, "survey ${index + 1}/${files.size} ${file.name}: $decode | played +${"%.2f".format(moved)}s " +
                    "-${"%.2f".format(returned)}s miss=${back.missFrames} underruns=${engine.streamInfo().underruns} " +
                    "vu=${"%.3f".format(forward.vuLeft)}/${"%.3f".format(forward.vuRight)} " + deck.cacheStats()?.let {
                        "seeks=${it.decoderSeeks} joined=${it.joinedRuns} slid=${it.slidRuns} unjoined=${it.unjoinedRuns} seams=${it.seamsDropped}"
                    })
                passed++
            } catch (error: IOException) {
                Log.e(TAG, "survey ${index + 1}/${files.size} ${file.name}: FAILED ${error.message}")
            } catch (_: InterruptedException) {
                return@Thread
            }
        }
        deck.unload()
        Log.i(TAG, "survey: COMPLETE $passed/${files.size}")
    }, "gave-survey").start()

    /**
     * Decodes [file] whole, then again at 10%, 50% and 90% after a seek. Per region: how many frames the second
     * decode sits away from the first (0 is sample-aligned), and the worst sample difference once aligned.
     */
    private fun surveyDecode(file: File): String = PcmDecoder.open(file.path).use { decoder ->
        val window = 4_096
        val margin = 2_400
        val span = window + 2 * margin
        val stated = decoder.durationFrames
        val starts = listOf(0.1, 0.5, 0.9).map { (stated * it).toLong() - margin }
        val first = starts.map { ShortArray(span * 2) }
        val scratch = ShortArray(span * 2)
        val began = System.nanoTime()
        var frames = 0L
        while (true) {
            val region = starts.indexOfFirst { frames >= it && frames < it + span }
            val count = if (region >= 0) decoder.read(first[region], (frames - starts[region]).toInt(), (starts[region] + span - frames).toInt())
            else decoder.read(scratch, 0, starts.filter { it > frames }.minOfOrNull { it - frames }?.coerceAtMost(span.toLong())?.toInt() ?: span)
            if (count < 0) break
            frames += count
        }
        val millis = (System.nanoTime() - began) / 1_000_000
        val again = starts.mapIndexed { region, start -> surveyRegion(decoder, start + margin, first[region], window, margin) }
        "${decoder.mime} ${decoder.sampleRate} Hz ${decoder.sourceChannels} ch stated=$stated decoded=$frames in ${millis}ms redecode shift:diff=${again.joinToString(" ")}"
    }

    private fun surveyRegion(decoder: PcmDecoder, start: Long, first: ShortArray, window: Int, margin: Int): String {
        val second = ShortArray(window * 2)
        decoder.seekTo(start - decoder.sampleRate / 5)
        if (!decoder.skipTo(start)) return "end"
        var filled = 0
        while (filled < window) {
            val count = decoder.read(second, filled, window - filled)
            if (count < 0) break
            filled += count
        }
        var bestShift = 0
        var bestSum = Long.MAX_VALUE
        for (shift in -margin..margin) {
            var sum = 0L
            for (frame in 0 until filled step 8) sum += kotlin.math.abs(second[frame * 2] - first[(frame + margin + shift) * 2])
            if (sum < bestSum) { bestSum = sum; bestShift = shift }
        }
        val worst = (0 until filled * 2).maxOfOrNull { kotlin.math.abs(second[it] - first[it + (margin + bestShift) * 2]) } ?: -1
        return "$bestShift:$worst"
    }

    private fun phase(name: String, seconds: Double, steps: Int = 1, action: (Int) -> Unit) {
        val before = engine.state()
        val started = System.nanoTime()
        for (step in 0 until steps) {
            action(step)
            Thread.sleep((seconds * 1000 / steps).toLong())
        }
        revive()
        report(name, before, (System.nanoTime() - started) / 1e9)
    }

    /** Left sweeps 110 Hz to 1760 Hz and back each 10 s; right holds 440 Hz with a tick every 1.8 s (one 33⅓ turn). */
    private fun writeTone(file: File) {
        val rate = 44_100
        val frames = rate * 60
        val out = ByteArrayOutputStream(frames * 4 + 44)
        fun le32(v: Int) { out.write(v); out.write(v shr 8); out.write(v shr 16); out.write(v shr 24) }
        fun le16(v: Int) { out.write(v); out.write(v shr 8) }
        out.write("RIFF".toByteArray()); le32(36 + frames * 4); out.write("WAVEfmt ".toByteArray())
        le32(16); le16(1); le16(2); le32(rate); le32(rate * 4); le16(4); le16(16)
        out.write("data".toByteArray()); le32(frames * 4)
        var phase = 0.0
        val turn = (rate * 1.8).toInt()
        for (i in 0 until frames) {
            val t = (i % (rate * 10)) / (rate * 10.0)
            val octave = 4.0 * (if (t < 0.5) 2 * t else 2 - 2 * t)
            phase += 2 * PI * 110.0 * Math.pow(2.0, octave) / rate
            le16((0.4 * 32767 * sin(phase)).toInt())
            val tick = if (i % turn < 200) 0.5 * sin(2 * PI * 2000.0 * i / rate) else 0.0
            le16((32767 * (0.3 * sin(2 * PI * 440.0 * i / rate) + tick)).toInt())
        }
        val partial = File(file.path + ".part")
        partial.writeBytes(out.toByteArray())
        if (!partial.renameTo(file)) throw IOException("The test tone could not be written")
    }

    override fun close() {
        session.stop()
        deck.close()
    }

    companion object { const val TAG = "GAVE" }
}
