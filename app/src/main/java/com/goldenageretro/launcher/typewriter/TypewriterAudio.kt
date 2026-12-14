/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/** Mechanical typewriter audio event types mapped to bundled 48 kHz Ogg Vorbis samples. */
internal enum class TypewriterSoundEvent {
    CHAR_IMPACT,
    KEY_RELEASE,
    SPACEBAR,
    BACKSPACE,
    SHIFT,
    CAPS_LOCK,
    CARRIAGE_RETURN,
    BELL,
    OPEN,
    CLOSE,
}

/**
 * Low-latency SoundPool engine for vintage mechanical typewriter audio.
 *
 * Follows GoldenAge Retro's SlotSounds invariants:
 * - Never calls play() before OnLoadCompleteListener confirms status == 0 (INV-922).
 * - Bounded MAX_STREAMS = 6 with rapid-typing rate limiting so fast typing never creates
 *   audio backlog or starves Android audio tracks (INV-577).
 * - Uses USAGE_GAME + CONTENT_TYPE_SONIFICATION without stealing audio focus from music.
 * - All samples are original 48 kHz mono Ogg Vorbis assets under `assets/typewriter/audio/`.
 */
internal class TypewriterAudioEngine(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val readyIds = HashSet<Int>(16)
    private val lock = Any()
    private val impactRoundRobin = AtomicInteger(0)

    private var pool: SoundPool? = null
    private var loadingStarted = false
    private var released = false
    private var lastImpactAtMs = -IMPACT_MIN_INTERVAL_MS

    @Volatile private var impactIds = IntArray(0)
    @Volatile private var releaseId = 0
    @Volatile private var spaceId = 0
    @Volatile private var backspaceId = 0
    @Volatile private var shiftId = 0
    @Volatile private var capsId = 0
    @Volatile private var carriageReturnId = 0
    @Volatile private var bellId = 0
    @Volatile private var openId = 0
    @Volatile private var closeId = 0

    /** Lazily creates SoundPool and opens asset FDs off the main thread only when sound is enabled (ASTRA-IN-08). */
    private fun ensureLoadedAsync() {
        synchronized(lock) {
            if (released || loadingStarted) return
            loadingStarted = true
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val sp = SoundPool.Builder()
                .setMaxStreams(MAX_STREAMS)
                .setAudioAttributes(attrs)
                .build()
            sp.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    synchronized(lock) { readyIds.add(sampleId) }
                }
            }
            pool = sp
            Thread(
                {
                    if (synchronized(lock) { released }) return@Thread
                    impactIds = IntArray(IMPACT_FILES.size) { idx ->
                        if (synchronized(lock) { released }) 0 else loadAsset(sp, IMPACT_FILES[idx])
                    }
                    if (synchronized(lock) { released }) return@Thread
                    releaseId = loadAsset(sp, "typewriter/audio/key_release.ogg")
                    spaceId = loadAsset(sp, "typewriter/audio/spacebar.ogg")
                    backspaceId = loadAsset(sp, "typewriter/audio/backspace.ogg")
                    shiftId = loadAsset(sp, "typewriter/audio/shift.ogg")
                    capsId = loadAsset(sp, "typewriter/audio/caps_lock.ogg")
                    carriageReturnId = loadAsset(sp, "typewriter/audio/carriage_return.ogg")
                    bellId = loadAsset(sp, "typewriter/audio/bell.ogg")
                    openId = loadAsset(sp, "typewriter/audio/open.ogg")
                    closeId = loadAsset(sp, "typewriter/audio/close.ogg")
                },
                "goldenage-typewriter-audio-load",
            ).apply { isDaemon = true; start() }
        }
    }

    private fun loadAsset(sp: SoundPool, assetPath: String): Int = runCatching {
        appContext.assets.openFd(assetPath).use { afd -> sp.load(afd, 1) }
    }.getOrDefault(0)

    fun play(event: TypewriterSoundEvent, config: TypewriterConfig) {
        if (!config.soundEnabled || config.soundVolume <= 0.01f) return
        if (event == TypewriterSoundEvent.BELL && !config.bellEnabled) return
        ensureLoadedAsync()
        val sp = synchronized(lock) { if (released) null else pool } ?: return
        val now = SystemClock.uptimeMillis()
        if (event == TypewriterSoundEvent.CHAR_IMPACT) {
            synchronized(lock) {
                if (now - lastImpactAtMs < IMPACT_MIN_INTERVAL_MS) return
                lastImpactAtMs = now
            }
        }
        val (sampleId, gain, rate) = when (event) {
            TypewriterSoundEvent.CHAR_IMPACT -> {
                val idx = Math.floorMod(impactRoundRobin.getAndIncrement(), impactIds.size.coerceAtLeast(1))
                val id = impactIds.getOrElse(idx) { 0 }
                val jitter = IMPACT_RATES[idx % IMPACT_RATES.size]
                Triple(id, 1.0f, jitter)
            }
            TypewriterSoundEvent.KEY_RELEASE -> Triple(releaseId, 0.42f, 1.0f)
            TypewriterSoundEvent.SPACEBAR -> Triple(spaceId, 0.96f, 1.0f)
            TypewriterSoundEvent.BACKSPACE -> Triple(backspaceId, 0.86f, 1.0f)
            TypewriterSoundEvent.SHIFT -> Triple(shiftId, 0.72f, 1.0f)
            TypewriterSoundEvent.CAPS_LOCK -> Triple(capsId, 0.78f, 1.0f)
            TypewriterSoundEvent.CARRIAGE_RETURN -> Triple(carriageReturnId, 0.94f, 1.0f)
            TypewriterSoundEvent.BELL -> Triple(bellId, 0.84f, 1.0f)
            TypewriterSoundEvent.OPEN -> Triple(openId, 0.55f, 1.0f)
            TypewriterSoundEvent.CLOSE -> Triple(closeId, 0.50f, 1.0f)
        }
        if (sampleId == 0) return
        val ready = synchronized(lock) { !released && sampleId in readyIds }
        if (!ready) return
        val vol = (config.soundVolume * gain).coerceIn(0f, 1f)
        runCatching { sp.play(sampleId, vol, vol, 1, 0, rate) }
    }

    override fun close() {
        val sp = synchronized(lock) {
            if (released) return
            released = true
            readyIds.clear()
            pool.also { pool = null }
        }
        runCatching { sp?.release() }
    }

    companion object {
        private const val MAX_STREAMS = 6
        private const val IMPACT_MIN_INTERVAL_MS = 18L
        private val IMPACT_RATES = floatArrayOf(0.97f, 1.00f, 1.03f, 0.985f, 1.02f)
        private val IMPACT_FILES = arrayOf(
            "typewriter/audio/key_impact_1.ogg",
            "typewriter/audio/key_impact_2.ogg",
            "typewriter/audio/key_impact_3.ogg",
            "typewriter/audio/key_impact_4.ogg",
            "typewriter/audio/key_impact_5.ogg",
        )
    }
}
