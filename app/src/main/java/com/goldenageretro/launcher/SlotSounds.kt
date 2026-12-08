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
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** The slot machine's sounds (baseline 677): the handle's ratchet, a reel row ticking past, a reel's stop, the landing. */
internal enum class SlotCue(val key: String, val priority: Int) {
    Ratchet("ratchet", 1), Tick("tick", 0), Clunk("clunk", 2), Chime("chime", 2)
}

/**
 * The sounds, made in the app from simple physics (decaying clicks, a damped thump, bell partials) rather than recorded
 * files, so nothing is downloaded or licensed. Each is a 16-bit mono 48 kHz WAV, its peak held below full scale.
 */
internal object SlotSynth {
    /** 48 kHz, the usual output rate: a sound at another rate is refused the low-latency path (seen on the Thor). */
    const val RATE = 48_000

    fun samples(cue: SlotCue): FloatArray = when (cue) {
        SlotCue.Tick -> click(0.012f, 2_600.0, 0.002, 0.5f, Random(11))
        SlotCue.Ratchet -> ratchet()
        SlotCue.Clunk -> clunk()
        SlotCue.Chime -> chime()
    }.also(::normalise)

    /** A short plastic click: a noise burst and a high ping, both dying away within milliseconds. */
    private fun click(seconds: Float, ping: Double, decay: Double, level: Float, noise: Random): FloatArray {
        val out = FloatArray((seconds * RATE).toInt())
        var last = 0f
        for (i in out.indices) {
            val t = i.toDouble() / RATE
            val white = noise.nextFloat() * 2 - 1
            val bright = white - last
            last = white
            val envelope = exp(-t / decay)
            out[i] = (level * envelope * (0.6 * bright + 0.5 * sin(2 * PI * ping * t))).toFloat()
        }
        return out
    }

    /** The handle going down: a run of ratchet clicks that close up as it gathers speed, then a seat at the bottom. */
    private fun ratchet(): FloatArray {
        val out = FloatArray((0.32 * RATE).toInt())
        val noise = Random(23)
        var at = 0.0
        var gap = 0.034
        while (at < 0.24) {
            mix(out, click(0.02f, 1_500.0, 0.003, 0.55f, noise), at)
            at += gap
            gap *= 0.88
        }
        mix(out, clunk(0.5f), 0.25)
        return out
    }

    /** A reel stopping: a low, damped thump with a short metallic edge. */
    private fun clunk(level: Float = 1f): FloatArray {
        val out = FloatArray((0.18 * RATE).toInt())
        val noise = Random(37)
        var low = 0f
        for (i in out.indices) {
            val t = i.toDouble() / RATE
            val pitch = 72.0 - 22.0 * (t / 0.18)
            low += 0.08f * ((noise.nextFloat() * 2 - 1) - low)
            out[i] = level * (0.8 * exp(-t / 0.045) * sin(2 * PI * pitch * t) + 0.55 * exp(-t / 0.006) * low * 4 +
                0.12 * exp(-t / 0.03) * sin(2 * PI * 430 * t)).toFloat()
        }
        return out
    }

    /** The landing: three bell notes rising (C, E, G), each with the inharmonic partials a struck bell has. */
    private fun chime(): FloatArray {
        val out = FloatArray((1.0 * RATE).toInt())
        listOf(1_046.5 to 0.0, 1_318.5 to 0.11, 1_568.0 to 0.22).forEach { (note, start) ->
            val bell = FloatArray((0.75 * RATE).toInt()) { i ->
                val t = i.toDouble() / RATE
                (exp(-t / 0.22) * (sin(2 * PI * note * t) + 0.35 * sin(2 * PI * note * 2.76 * t) * exp(-t / 0.08) +
                    0.2 * sin(2 * PI * note * 5.4 * t) * exp(-t / 0.04))).toFloat()
            }
            mix(out, bell, start)
        }
        return out
    }

    private fun mix(into: FloatArray, sound: FloatArray, atSeconds: Double) {
        val start = (atSeconds * RATE).toInt()
        for (i in sound.indices) if (start + i < into.size) into[start + i] += sound[i]
    }

    /** Scales [samples] so the loudest is [PEAK] of full scale: no clipping, the same loudness whatever was mixed. */
    private fun normalise(samples: FloatArray) {
        val loudest = samples.maxOf { abs(it) }
        if (loudest > 0f) for (i in samples.indices) samples[i] = samples[i] / loudest * PEAK
    }

    const val PEAK = 0.85f

    /** [samples] as a WAV file: RIFF header, PCM 16-bit mono at [RATE]. */
    fun wav(samples: FloatArray): ByteArray {
        val data = samples.size * 2
        val out = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data).put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
            .putShort(2).putShort(16)
        out.put("data".toByteArray(Charsets.US_ASCII)).putInt(data)
        samples.forEach { out.putShort((it.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()) }
        return out.array()
    }
}

/**
 * Which loaded sounds may play (INV-576). SoundPool loads asynchronously and a play before the load completes plays
 * nothing and only returns 0 (SoundPool's own documentation); a sound is admitted only after its load reported success.
 */
internal class SoundGate {
    private val ready = ConcurrentHashMap.newKeySet<Int>()

    fun loaded(soundId: Int, status: Int) { if (status == 0) ready += soundId }

    fun admits(soundId: Int?): Boolean = soundId != null && soundId in ready
}

/**
 * How often a reel row may tick (INV-577): four reels passing rows can ask for a hundred ticks a second, and rapid plays
 * exhaust the platform's audio tracks (Titanium TIMOB-7506); one tick per [gapMs] keeps the whirr under the stream cap.
 */
internal class TickLimiter(private val gapMs: Long) {
    private var last = Long.MIN_VALUE / 2

    fun admits(nowMs: Long): Boolean = (nowMs - last >= gapMs).also { if (it) last = nowMs }
}

/**
 * The machine's speaker: one bounded SoundPool for the panel's life (INV-577), the game audio stream so the media volume
 * governs it, and the cues written once to the app's cache and loaded from there. [close] releases it with the panel.
 */
internal class SlotSounds(context: Context) : AutoCloseable {
    private val gate = SoundGate()
    private val ticks = TickLimiter(TICK_GAP_MS)
    private val pool = SoundPool.Builder().setMaxStreams(MAX_STREAMS).setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ids = HashMap<SlotCue, Int>()

    init {
        pool.setOnLoadCompleteListener { _, id, status -> gate.loaded(id, status) }
        val folder = File(context.cacheDir, "slot-sounds").apply { mkdirs() }
        SlotCue.entries.forEach { cue ->
            val file = File(folder, "${cue.key}-v$VERSION.wav")
            if (!file.isFile) file.writeBytes(SlotSynth.wav(SlotSynth.samples(cue)))
            ids[cue] = pool.load(file.path, 1)
        }
    }

    /** Plays [cue] when it has loaded; a row's tick is skipped when ticks come faster than the limiter allows. */
    fun play(cue: SlotCue, volume: Float = 1f, rate: Float = 1f) {
        val id = ids[cue] ?: return
        if (!gate.admits(id)) return
        if (cue == SlotCue.Tick && !ticks.admits(android.os.SystemClock.uptimeMillis())) return
        pool.play(id, volume, volume, cue.priority, 0, rate.coerceIn(0.5f, 2f))
    }

    override fun close() = pool.release()

    private companion object {
        const val MAX_STREAMS = 6
        const val TICK_GAP_MS = 28L
        /** Raised when a cue's sound changes, so an older cached file is never played. */
        const val VERSION = 2
    }
}
