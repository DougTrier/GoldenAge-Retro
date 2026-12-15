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

package com.goldenageretro.bbs.android

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/** The App Abuse Hotline's number (IMP-25.09): in the 555-01xx range kept for fiction, dialled only inside the app. */
object AbuseHotline {
    const val NUMBER = "8005550199"

    /** Whether [number] is the hotline, however it is written: the dial box hands on "800-555-0199" (INV-754). */
    fun answers(number: String): Boolean = number.filter(Char::isDigit) == NUMBER
}

/**
 * The hotline's voice (IMP-25.09; decided October 13: Android's own on-device speech, so no voice recording is shipped
 * and INV-213's provenance rule has nothing third-party to cover). The message is spoken into a temporary file in the
 * app's cache, passed through a telephone band (300 to 3,400 Hz) with a soft limiter for the 1990s answering-machine
 * sound, played once, and the file deleted. Local only: nothing touches the network. [speak] answers false when the
 * device has no speech voice, and the screen shows the words instead.
 *
 * [androidPicksFirst] is false only in a test, to prove the installed-engine fallback on a device whose engine Android
 * would pick by itself.
 */
class HotlineVoice(context: Context, private val androidPicksFirst: Boolean = true) {
    private val app = context.applicationContext
    private var engine: TextToSpeech? = null
    private var track: AudioTrack? = null
    private val lock = Any()
    @Volatile private var released = false

    suspend fun speak(
        text: String,
        onSpeechActivity: ((Boolean) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val tts = start() ?: return@withContext false
        val file = File(app.cacheDir, "hotline-${UUID.randomUUID()}.wav")
        try {
            if (!synthesize(tts, text, file)) return@withContext false
            val pcm = readWav(file) ?: return@withContext false
            filter(pcm.first, pcm.second)
            play(pcm.first, pcm.second, onSpeechActivity)
        } finally {
            onSpeechActivity?.invoke(false)
            file.delete()
        }
    }

    fun release() = synchronized(lock) {
        released = true
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
        engine?.shutdown()
        engine = null
    }

    /**
     * Android's own choice first (the person's default engine, else a preinstalled one), then each installed engine by
     * name: with no default set, Android picks only a preinstalled engine, so one installed from a store was never used
     * (INV-756; found on the Thor, 2026-11-03: Google's engine came from Play and none was preinstalled).
     */
    private suspend fun start(): TextToSpeech? {
        if (androidPicksFirst) open(null)?.let { return it }
        for (name in installedEngines()) open(name)?.let { return it }
        return null
    }

    /** The installed speech engines' packages, as Android lists them; seen only through the manifest's query (INV-755). */
    private fun installedEngines(): List<String> = app.packageManager
        .queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        .mapNotNull { it.serviceInfo?.packageName }.distinct()

    /** [name]'s engine ready to speak, or Android's own choice when [name] is null; null when it cannot start. */
    private suspend fun open(name: String?): TextToSpeech? = suspendCancellableCoroutine { done ->
        // The engine is known to its own callback through a holder: Android may call back before the constructor returns,
        // and with no engine at all it fails inside the constructor, so that engine is shut down once it exists.
        val holder = arrayOfNulls<TextToSpeech>(1)
        var failed = false
        holder[0] = TextToSpeech(app, { status ->
            val ready = holder[0]
            if (status == TextToSpeech.SUCCESS && ready != null && !released) {
                val us = ready.isLanguageAvailable(Locale.US) >= TextToSpeech.LANG_AVAILABLE
                ready.language = if (us) Locale.US else Locale.getDefault()
                synchronized(lock) { engine = ready }
                done.resume(ready)
            } else {
                failed = true
                ready?.shutdown()
                if (done.isActive) done.resume(null)
            }
        }, name)
        if (failed) holder[0]?.shutdown()
        done.invokeOnCancellation { holder[0]?.shutdown() }
    }

    private suspend fun synthesize(tts: TextToSpeech, text: String, file: File): Boolean =
        suspendCancellableCoroutine { done ->
            val id = UUID.randomUUID().toString()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (utteranceId == id && done.isActive) done.resume(true) }
                @Deprecated("Deprecated in Android", ReplaceWith("onError(utteranceId, errorCode)"))
                override fun onError(utteranceId: String?) { if (utteranceId == id && done.isActive) done.resume(false) }
                override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id && done.isActive) done.resume(false) }
            })
            done.invokeOnCancellation {
                runCatching { tts.stop() }
                runCatching { tts.setOnUtteranceProgressListener(null) }
            }
            if (tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS && done.isActive) done.resume(false)
        }

    /** The 16-bit mono samples and rate of a canonical WAV file, or null when it is anything else. */
    private fun readWav(file: File): Pair<ShortArray, Int>? {
        val maxBytes = MAX_SAMPLES * 2L + 65_536L
        if (file.length() !in HEADER.toLong()..maxBytes) return null
        val bytes = try { file.readBytes() } catch (_: IOException) { return null }
        return parseWavBytes(bytes)
    }

    /** A telephone band and a soft limiter, in place: a 300 Hz high-pass and a 3,400 Hz low-pass (biquads). */
    private fun filter(samples: ShortArray, rate: Int) {
        val high = Biquad.highPass(300.0, rate)
        val low = Biquad.lowPass(3_400.0, rate)
        for (i in samples.indices) {
            val x = samples[i] / 32768.0
            val y = tanh(low.step(high.step(x)) * DRIVE) / tanh(DRIVE)
            samples[i] = (y * 0.85 * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private suspend fun play(
        samples: ShortArray,
        rate: Int,
        onSpeechActivity: ((Boolean) -> Unit)? = null,
    ): Boolean {
        val t = try {
            synchronized(lock) {
                if (released || samples.isEmpty()) return false
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
                    .also { track = it }
            }
        } catch (_: IllegalArgumentException) {
            return false
        } catch (_: IllegalStateException) {
            return false
        }
        return try {
            t.write(samples, 0, samples.size)
            t.play()
            val totalMs = samples.size * 1000L / rate
            if (onSpeechActivity == null) {
                delay(totalMs)
            } else {
                val windowSamples = (rate / 25).coerceAtLeast(1)
                val startedNs = System.nanoTime()
                var steppedMs = 0L
                while (!released) {
                    val monoMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                    val elapsed = maxOf(monoMs, steppedMs)
                    if (elapsed >= totalMs) break
                    val head = runCatching { t.playbackHeadPosition }.getOrDefault(0).coerceAtLeast(0)
                    val pos = if (head > 0) head else ((elapsed * rate) / 1000L).toInt()
                    onSpeechActivity(isSpeechWindowActive(samples, pos, windowSamples))
                    delay(40L)
                    steppedMs += 40L
                }
                onSpeechActivity(false)
            }
            true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        } finally {
            synchronized(lock) {
                if (track === t) track = null
            }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }

    /** One second-order filter section (RBJ cookbook). */
    private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double) {
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

        fun step(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }

        companion object {
            private const val Q = 0.7071

            fun lowPass(cutoff: Double, rate: Int): Biquad {
                val w = 2 * PI * cutoff / rate; val alpha = sin(w) / (2 * Q); val c = cos(w); val a0 = 1 + alpha
                return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
            }

            fun highPass(cutoff: Double, rate: Int): Biquad {
                val w = 2 * PI * cutoff / rate; val alpha = sin(w) / (2 * Q); val c = cos(w); val a0 = 1 + alpha
                return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
            }
        }
    }

    internal companion object {
        const val HEADER = 44
        /** Three minutes at 48 kHz: far above the 90-second message, so a runaway engine cannot fill memory. */
        const val MAX_SAMPLES = 48_000 * 180
        const val DRIVE = 1.6
        const val SPEECH_ACTIVITY_THRESHOLD = 650

        /** Parses 16-bit mono PCM WAV bytes with overflow-safe bounds so malformed chunks fail closed. */
        fun parseWavBytes(bytes: ByteArray): Pair<ShortArray, Int>? {
            if (bytes.size < HEADER || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var at = 12L
            var format = 0; var rate = 0; var channels = 0; var bits = 0
            while (at + 8L <= bytes.size.toLong()) {
                val pos = at.toInt()
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val size = buffer.getInt(pos + 4)
                if (size < 0 || size.toLong() > bytes.size.toLong() - at - 8L) return null
                when (id) {
                    "fmt " -> {
                        if (size < 16) return null
                        format = buffer.getShort(pos + 8).toInt()
                        channels = buffer.getShort(pos + 10).toInt()
                        rate = buffer.getInt(pos + 12)
                        bits = buffer.getShort(pos + 22).toInt()
                    }
                    "data" -> {
                        val sampleCount = size / 2
                        if (format != 1 || channels != 1 || bits != 16 || rate !in 8_000..48_000 ||
                            sampleCount !in 1..MAX_SAMPLES) return null
                        val samples = ShortArray(sampleCount)
                        for (i in samples.indices) samples[i] = buffer.getShort(pos + 8 + i * 2)
                        return samples to rate
                    }
                }
                at += 8L + size.toLong() + (size and 1).toLong()
            }
            return null
        }

        /** Pure PCM speech-envelope check driving Smartmodem RD flicker directly from live voice energy. */
        fun isSpeechWindowActive(samples: ShortArray, startIndex: Int, windowSamples: Int): Boolean {
            if (samples.isEmpty() || startIndex !in samples.indices || windowSamples <= 0) return false
            val end = (startIndex + windowSamples).coerceAtMost(samples.size)
            var sumAbs = 0L
            for (i in startIndex until end) {
                val v = samples[i].toInt()
                sumAbs += if (v < 0) -v else v
            }
            return (sumAbs / (end - startIndex)) >= SPEECH_ACTIVITY_THRESHOLD
        }
    }
}
