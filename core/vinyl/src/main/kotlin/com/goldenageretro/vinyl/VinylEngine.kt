/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/** One coherent reading of the engine, published by the audio thread once per callback. */
class VinylState internal constructor(values: DoubleArray) {
    /** The authoritative stylus position, in source frames (fractional). */
    val position: Double = values[0]
    /** Signed platter speed; 1.0 is the record's own speed, negative is backward. */
    val rate: Double = values[1]
    /** Revolutions the platter has made since the track was opened (signed); the visual platter angle. */
    val turns: Double = values[2]
    /** Left and right VU level, linear RMS of the actual output with VU ballistics; exactly 0 in silence. */
    val vuLeft: Double = values[3]
    val vuRight: Double = values[4]
    val peakLeft: Double = values[5]
    val peakRight: Double = values[6]
    private val flags: Int = values[7].toInt()
    /** Frames rendered from a region that was not decoded yet (heard as a faded dropout). */
    val missFrames: Long = values[8].toLong()
    val clippedSamples: Long = values[9].toLong()
    val callbacks: Long = values[10].toLong()
    val maxCallbackNanos: Long = values[11].toLong()
    val renderedFrames: Long = values[12].toLong()
    /** CLOCK_MONOTONIC time of this reading, for interpolating the platter between callbacks. */
    val positionNanos: Long = values[13].toLong()

    val motorOn: Boolean get() = flags and 1 != 0
    val touching: Boolean get() = flags and 2 != 0
    val paused: Boolean get() = flags and 4 != 0
    val atStart: Boolean get() = flags and 8 != 0
    val atEnd: Boolean get() = flags and 16 != 0
    /** The motor reached audio that is still being decoded and is waiting for it. */
    val starved: Boolean get() = flags and 32 != 0
    val stylusDown: Boolean get() = flags and 64 != 0
    val hasTrack: Boolean get() = flags and 128 != 0
}

/** The output stream as the device actually granted it. */
class VinylStreamInfo internal constructor(values: IntArray) {
    val sampleRate: Int = values[0]
    val framesPerBurst: Int = values[1]
    val bufferFrames: Int = values[2]
    val bufferCapacityFrames: Int = values[3]
    val underruns: Int = values[4]
    /** The output device went away (headphones, Bluetooth); the stream must be restarted. */
    val disconnected: Boolean = values[5] != 0
    /** Time from a frame being written to it reaching the DAC, from AAudio's own timestamps; -1 when unknown. */
    val outputLatencyMicros: Int = values[6]
    val lowLatency: Boolean = values[7] != 0
    val open: Boolean get() = sampleRate > 0
}

/**
 * The GoldenAge Vinyl Engine: one authoritative fractional PCM cursor driven by a platter.
 *
 * Control methods are cheap, never block on audio and may be called from any thread. Chunk and track
 * methods belong to the single decoder thread ([VinylDeck] is that thread's owner).
 */
class VinylEngine(cacheBytes: Long = DEFAULT_CACHE_BYTES) : AutoCloseable {
    private var handle: Long = VinylNative.create(cacheBytes)
    private val rwLock = ReentrantReadWriteLock()
    private val postLock = Any()
    private val streamLock = Any()

    init { check(handle != 0L) { "The vinyl engine could not allocate its PCM cache" } }

    /** How many 64 KiB chunks the cache holds. */
    val slotCount: Int = VinylNative.slotCount(handle)

    private inline fun <T> live(fallback: T, action: (Long) -> T): T =
        rwLock.readLock().withLock { if (handle == 0L) fallback else action(handle) }

    private fun post(type: Int, a: Double = 0.0, b: Double = 0.0): Boolean =
        live(false) { synchronized(postLock) { VinylNative.post(it, type, a, b) } }

    // ---- Track and cache (decoder thread). ----
    fun openTrack(sampleRate: Int, capacityFrames: Long): Boolean =
        live(false) { synchronized(postLock) { VinylNative.openTrack(it, sampleRate, capacityFrames) } }
    fun setTotalFrames(frames: Long) = live(Unit) { VinylNative.setTotalFrames(it, frames) }
    /** Stores interleaved stereo PCM for [chunk]; [evictChunk] is given up first when the cache is full. */
    fun writeChunk(chunk: Int, stereo: ShortArray, frames: Int, evictChunk: Int = -1): Boolean =
        live(false) { VinylNative.writeChunk(it, chunk, stereo, frames, evictChunk) }
    fun evictChunk(chunk: Int) = live(Unit) { VinylNative.evictChunk(it, chunk) }

    // ---- Output. ----
    /** Opens the low-latency output. Returns the device sample rate, or a negative AAudio error code. */
    fun startStream(): Int = live(-1) { synchronized(streamLock) { VinylNative.startStream(it) } }
    fun stopStream() = live(Unit) { synchronized(streamLock) { VinylNative.stopStream(it) } }
    fun streamInfo(): VinylStreamInfo = VinylStreamInfo(IntArray(8).also { out ->
        live(Unit) { synchronized(streamLock) { VinylNative.streamInfo(it, out) } }
    })
    /** Renders through the exact callback path into [out] (interleaved stereo). Only while no stream is open. */
    fun renderOffline(out: FloatArray, frames: Int, outputRate: Int): Boolean =
        live(false) { synchronized(streamLock) { VinylNative.renderOffline(it, out, frames, outputRate) } }

    fun state(): VinylState = VinylState(DoubleArray(14).also { out -> live(Unit) { VinylNative.snapshot(it, out) } })

    // ---- The deck's controls. ----
    /** Starts or stops the platter motor; the platter spins up and brakes with inertia. */
    fun setMotor(on: Boolean) = post(CMD_MOTOR, if (on) 1.0 else 0.0)
    /** The motor's signed target speed, -4.0..4.0. Direction and speed are one number here. */
    fun setRate(rate: Double) = post(CMD_BASE_RATE, rate)
    fun seekTo(frame: Double) = post(CMD_SEEK, frame)
    /** Freezes the cursor where it is (after a 5 ms fade) or releases it. */
    fun setPaused(paused: Boolean) = post(CMD_PAUSE, if (paused) 1.0 else 0.0)
    fun touchBegin() = post(CMD_TOUCH_BEGIN)
    /** The hand is at [frame], moving at signed [rate]. Send one per display frame while the record is held. */
    fun touchMove(frame: Double, rate: Double) = post(CMD_TOUCH_MOVE, frame, rate)
    fun touchEnd() = post(CMD_TOUCH_END)
    fun setGains(music: Double, effects: Double) = post(CMD_GAINS, music, effects)
    /** Procedural surface noise, 0 (off, bit-transparent music) to 1. */
    fun setCrackle(intensity: Double) = post(CMD_CRACKLE, intensity)
    fun triggerSfx(slot: Int, gain: Double = 1.0) = post(CMD_SFX_TRIGGER, slot.toDouble(), gain)
    /** Seconds from rest to 1.0x and from 1.0x to rest. Zero makes the change immediate (Digital Listening Mode). */
    fun setInertia(spinUpSeconds: Double, spinDownSeconds: Double) = post(CMD_INERTIA, spinUpSeconds, spinDownSeconds)
    fun setRecordRpm(record: Rpm) = post(CMD_RECORD_RPM, record.perMinute)
    fun setStylusDown(down: Boolean) = post(CMD_STYLUS, if (down) 1.0 else 0.0)
    /** Pitch-preserving speed change (Digital Listening Mode). Off is authentic vinyl: speed and pitch move together. */
    fun setKeepPitch(keep: Boolean) = post(CMD_KEEP_PITCH, if (keep) 1.0 else 0.0)

    /** Loads a mechanical effect into [slot] (0..15). A slot is loaded once for the engine's lifetime. */
    fun loadSfx(slot: Int, pcm: ShortArray, channels: Int, sampleRate: Int): Boolean =
        live(false) { VinylNative.loadSfx(it, slot, pcm, channels, sampleRate) }

    override fun close() = rwLock.writeLock().withLock {
        if (handle != 0L) { VinylNative.destroy(handle); handle = 0L }
    }

    companion object {
        /** The standard profile: 32 MiB, about three minutes of 44.1 kHz stereo around the stylus. */
        const val DEFAULT_CACHE_BYTES: Long = 32L * 1024 * 1024
        private const val CMD_MOTOR = 1
        private const val CMD_BASE_RATE = 2
        private const val CMD_SEEK = 3
        private const val CMD_PAUSE = 4
        private const val CMD_TOUCH_BEGIN = 5
        private const val CMD_TOUCH_MOVE = 6
        private const val CMD_TOUCH_END = 7
        private const val CMD_GAINS = 8
        private const val CMD_CRACKLE = 9
        private const val CMD_SFX_TRIGGER = 10
        private const val CMD_INERTIA = 11
        private const val CMD_RECORD_RPM = 12
        private const val CMD_STYLUS = 13
        private const val CMD_KEEP_PITCH = 14
    }
}
