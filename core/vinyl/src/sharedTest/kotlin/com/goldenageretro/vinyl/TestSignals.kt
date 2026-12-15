/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** Deterministic generated waveforms, interleaved stereo 16-bit. No recorded audio is used anywhere in these tests. */
object TestSignals {
    /** Every frame is identifiable: left counts up through a prime period, right through another. */
    fun ramp(frames: Int): ShortArray = ShortArray(frames * 2).also {
        for (i in 0 until frames) { it[2 * i] = rampLeft(i.toLong()); it[2 * i + 1] = rampRight(i.toLong()) }
    }
    fun rampLeft(frame: Long): Short = ((frame % 20011) - 10005).toInt().toShort()
    fun rampRight(frame: Long): Short = (((frame * 7) % 30011) - 15005).toInt().toShort()

    /** Left is a constant, so any gain the engine applied can be divided out; right is a sawtooth naming its frame. */
    fun marker(frames: Int): ShortArray = ShortArray(frames * 2).also {
        for (i in 0 until frames) { it[2 * i] = MARKER_LEFT; it[2 * i + 1] = markerRight(i.toLong()) }
    }
    const val MARKER_LEFT: Short = 16384
    fun markerRight(frame: Long): Short = ((frame % 30000) - 15000).toInt().toShort()

    fun sine(frames: Int, sampleRate: Int, leftHz: Double, rightHz: Double, amplitude: Double = 0.5): ShortArray =
        ShortArray(frames * 2).also {
            for (i in 0 until frames) {
                it[2 * i] = (amplitude * 32767 * sin(2 * PI * leftHz * i / sampleRate)).toInt().toShort()
                it[2 * i + 1] = if (rightHz <= 0.0) 0 else (amplitude * 32767 * sin(2 * PI * rightHz * i / sampleRate)).toInt().toShort()
            }
        }

    /** A linear sweep from [fromHz] to [toHz] on both channels. */
    fun chirp(frames: Int, sampleRate: Int, fromHz: Double, toHz: Double, amplitude: Double = 0.5): ShortArray =
        ShortArray(frames * 2).also {
            val seconds = frames.toDouble() / sampleRate
            for (i in 0 until frames) {
                val t = i.toDouble() / sampleRate
                val phase = 2 * PI * (fromHz * t + (toHz - fromHz) * t * t / (2 * seconds))
                val value = (amplitude * 32767 * sin(phase)).toInt().toShort()
                it[2 * i] = value; it[2 * i + 1] = value
            }
        }

    /** Silence with one full-scale frame at [at]: positive on the left, negative on the right. */
    fun impulse(frames: Int, at: Int): ShortArray = ShortArray(frames * 2).also { it[2 * at] = 32767; it[2 * at + 1] = -32767 }

    /** Upward zero crossings per second of one channel of interleaved float output: the tone's frequency. */
    fun frequency(output: FloatArray, channel: Int, fromFrame: Int, toFrame: Int, sampleRate: Int): Double {
        var crossings = 0
        for (i in fromFrame + 1 until toFrame) if (output[2 * (i - 1) + channel] < 0f && output[2 * i + channel] >= 0f) crossings++
        return crossings * sampleRate.toDouble() / (toFrame - fromFrame)
    }

    fun frequency(pcm: ShortArray, channel: Int, fromFrame: Int, toFrame: Int, sampleRate: Int): Double {
        var crossings = 0
        for (i in fromFrame + 1 until toFrame) if (pcm[2 * (i - 1) + channel] < 0 && pcm[2 * i + channel] >= 0) crossings++
        return crossings * sampleRate.toDouble() / (toFrame - fromFrame)
    }
}

/** Writes real, standards-conforming audio files from generated PCM, for the decoder to read back. */
object TestFiles {
    fun wav(file: File, stereo: ShortArray, sampleRate: Int) {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) { out.write(v); out.write(v shr 8); out.write(v shr 16); out.write(v shr 24) }
        fun le16(v: Int) { out.write(v); out.write(v shr 8) }
        val bytes = stereo.size * 2
        out.write("RIFF".toByteArray()); le32(36 + bytes); out.write("WAVEfmt ".toByteArray())
        le32(16); le16(1); le16(2); le32(sampleRate); le32(sampleRate * 4); le16(4); le16(16)
        out.write("data".toByteArray()); le32(bytes)
        for (sample in stereo) le16(sample.toInt())
        file.writeBytes(out.toByteArray())
    }

    /** A FLAC stream of VERBATIM subframes: lossless by construction, so the decoder must return every sample exactly. */
    fun flac(file: File, stereo: ShortArray, sampleRate: Int, blockFrames: Int = 4096) {
        val frames = stereo.size / 2
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        val info = Bits()
        info.put(1, 1); info.put(0, 7); info.put(34, 24)                 // Last metadata block, STREAMINFO, 34 bytes.
        info.put(blockFrames, 16); info.put(blockFrames, 16); info.put(0, 24); info.put(0, 24)
        info.put(sampleRate, 20); info.put(1, 3); info.put(15, 5)        // 2 channels, 16 bits.
        info.put((frames.toLong() shr 32).toInt(), 4); info.put(frames, 32)
        repeat(16) { info.put(0, 8) }                                    // MD5 not computed, as the format allows.
        out.write(info.bytes())
        var number = 0
        var start = 0
        while (start < frames) {
            val count = minOf(blockFrames, frames - start)
            val frame = Bits()
            frame.put(0xFFF8, 16)                                        // Sync, fixed block size.
            frame.put(7, 4)                                              // Block size follows as 16 bits.
            frame.put(0, 4)                                              // Sample rate from STREAMINFO.
            frame.put(1, 4); frame.put(4, 3); frame.put(0, 1)            // Independent stereo, 16-bit.
            if (number < 0x80) frame.put(number, 8)
            else { frame.put(0xC0 or (number shr 6), 8); frame.put(0x80 or (number and 0x3F), 8) }
            frame.put(count - 1, 16)
            frame.put(crc8(frame.bytes()), 8)
            for (channel in 0..1) {
                frame.put(0, 1); frame.put(1, 6); frame.put(0, 1)        // VERBATIM subframe, no wasted bits.
                for (i in start until start + count) frame.put(stereo[2 * i + channel].toInt() and 0xFFFF, 16)
            }
            val body = frame.bytes()
            out.write(body)
            val crc = crc16(body)
            out.write(crc shr 8); out.write(crc)
            start += count
            number++
        }
        require(number <= 0x800) { "This writer numbers at most 2048 frames" }
        file.writeBytes(out.toByteArray())
    }

    private class Bits {
        private val out = ByteArrayOutputStream()
        private var current = 0
        private var filled = 0
        fun put(value: Int, bits: Int) {
            for (bit in bits - 1 downTo 0) {
                current = (current shl 1) or ((value ushr bit) and 1)
                if (++filled == 8) { out.write(current); current = 0; filled = 0 }
            }
        }
        fun bytes(): ByteArray { check(filled == 0) { "Not byte aligned" }; return out.toByteArray() }
    }

    private fun crc8(data: ByteArray): Int {
        var crc = 0
        for (byte in data) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF }
        }
        return crc
    }

    private fun crc16(data: ByteArray): Int {
        var crc = 0
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }
}
