/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Uncompressed RIFF/WAVE read straight from the file: integer PCM of 8, 16, 24 or 32 bits and 32- or 64-bit
 * float, plain or WAVE_FORMAT_EXTENSIBLE. Every frame has a fixed byte address, so seeking is exact.
 */
internal class WavPcmDecoder private constructor(
    private val channel: FileChannel,
    private val owner: Closeable?,
    private val dataStart: Long,
    private val totalFrames: Long,
    private val layout: Layout,
) : PcmDecoder {
    /** The sample layout a `fmt ` chunk describes. */
    class Layout(val sampleRate: Int, val channels: Int, val sampleBytes: Int, val float: Boolean)

    override val mime: String = "audio/wav"
    override val sampleRate: Int = layout.sampleRate
    override val sourceChannels: Int = layout.channels
    override val durationFrames: Long = totalFrames
    private val frameBytes = layout.sampleBytes * layout.channels
    private val bytes = ByteBuffer.allocate(frameBytes * BLOCK_FRAMES).order(ByteOrder.LITTLE_ENDIAN)
    private var nextFrame = 0L

    override fun seekTo(frame: Long) { nextFrame = frame.coerceIn(0, totalFrames) }

    override fun position(): Long = if (nextFrame >= totalFrames) -1L else nextFrame

    override fun reachedFrame(fallback: Long): Long = totalFrames

    override fun skipTo(frame: Long): Boolean {
        if (frame > nextFrame) nextFrame = minOf(frame, totalFrames)
        return nextFrame < totalFrames
    }

    override fun read(out: ShortArray, offsetFrames: Int, maxFrames: Int): Int {
        if (nextFrame >= totalFrames) return -1
        val count = minOf(maxFrames.toLong(), totalFrames - nextFrame, BLOCK_FRAMES.toLong()).toInt()
        bytes.clear().limit(count * frameBytes)
        var at = dataStart + nextFrame * frameBytes
        while (bytes.hasRemaining()) {
            val got = channel.read(bytes, at)
            if (got < 0) throw IOException("The WAV file ends before its stated length")
            at += got
        }
        val right = if (layout.channels > 1) layout.sampleBytes else 0
        for (frame in 0 until count) {
            val base = frame * frameBytes
            out[(offsetFrames + frame) * 2] = sample(base)
            out[(offsetFrames + frame) * 2 + 1] = sample(base + right)
        }
        nextFrame += count
        return count
    }

    /** One sample at byte [at] as 16-bit: the top 16 bits of an integer sample, a clamped float. */
    private fun sample(at: Int): Short = when {
        layout.float && layout.sampleBytes == 8 -> (bytes.getDouble(at).coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
        layout.float -> (bytes.getFloat(at).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        layout.sampleBytes == 1 -> (((bytes.get(at).toInt() and 0xFF) - 128) shl 8).toShort()
        else -> bytes.getShort(at + layout.sampleBytes - 2)
    }

    override fun close() { owner?.close() }

    companion object {
        private const val BLOCK_FRAMES = 4_096
        private const val MAX_CHUNKS = 256
        private const val RIFF = 0x46464952
        private const val WAVE = 0x45564157
        private const val FMT = 0x20746D66
        private const val DATA = 0x61746164
        private const val TAG_PCM = 1
        private const val TAG_FLOAT = 3
        private const val TAG_EXTENSIBLE = 0xFFFE

        /**
         * A decoder when the region of [channel] at [offset] is a PCM WAV this class reads; null for anything
         * else (another format, compressed WAV, an unreadable header) so the platform decoder can take it.
         * [length] below zero means to the end of the file. [owner] is closed when the returned decoder closes;
         * callers close [owner] if null is returned.
         */
        fun openOrNull(channel: FileChannel, offset: Long, length: Long, owner: Closeable?): WavPcmDecoder? {
            val decoder = try {
                parse(channel, offset, if (length < 0) channel.size() - offset else length, owner)
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null  // A descriptor that is not a readable, seekable file.
            }
            return decoder
        }

        private fun parse(channel: FileChannel, offset: Long, length: Long, owner: Closeable?): WavPcmDecoder? {
            val head = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
            if (!fill(channel, head, offset, 12) || head.getInt(0) != RIFF || head.getInt(8) != WAVE) return null
            var layout: Layout? = null
            var at = 12L
            repeat(MAX_CHUNKS) {
                if (at + 8 > length || !fill(channel, head, offset + at, 8)) return null
                val id = head.getInt(0)
                val size = head.getInt(4).toLong() and 0xFFFFFFFFL
                val body = at + 8
                if (id == FMT) {
                    val wanted = minOf(size, 40L).toInt()
                    if (wanted < 16 || !fill(channel, head, offset + body, wanted)) return null
                    layout = layoutOf(head, wanted) ?: return null
                } else if (id == DATA) {
                    val found = layout ?: return null
                    // A streamed file states no size, or a wrong one; the file's real end is the limit either way.
                    val available = length - body
                    val dataBytes = if (size == 0L || size > available) available else size
                    val frames = dataBytes / (found.sampleBytes * found.channels)
                    return if (frames < 1) null else WavPcmDecoder(channel, owner, offset + body, frames, found)
                }
                at = body + size + (size and 1L)
            }
            return null
        }

        private fun layoutOf(fmt: ByteBuffer, size: Int): Layout? {
            var tag = fmt.getShort(0).toInt() and 0xFFFF
            val channels = fmt.getShort(2).toInt() and 0xFFFF
            val sampleRate = fmt.getInt(4)
            val blockAlign = fmt.getShort(12).toInt() and 0xFFFF
            val bits = fmt.getShort(14).toInt() and 0xFFFF
            if (tag == TAG_EXTENSIBLE) {
                if (size < 26) return null
                tag = fmt.getShort(24).toInt() and 0xFFFF
            }
            val sampleBytes = bits / 8
            val known = (tag == TAG_PCM && bits in intArrayOf(8, 16, 24, 32)) || (tag == TAG_FLOAT && (bits == 32 || bits == 64))
            if (!known || channels !in 1..8 || sampleRate !in 4_000..768_000 || blockAlign != sampleBytes * channels) return null
            return Layout(sampleRate, channels, sampleBytes, tag == TAG_FLOAT)
        }

        private fun fill(channel: FileChannel, into: ByteBuffer, at: Long, count: Int): Boolean {
            into.clear().limit(count)
            var position = at
            while (into.hasRemaining()) {
                val got = channel.read(into, position)
                if (got < 0) return false
                position += got
            }
            return true
        }
    }
}
