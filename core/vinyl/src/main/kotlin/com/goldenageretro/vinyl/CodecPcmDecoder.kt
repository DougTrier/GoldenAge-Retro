/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.IOException
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * A compressed file decoded with the platform's MediaExtractor and MediaCodec.
 *
 * Frames are counted, not timed. Timestamps only say which access unit a seek landed on, and some devices
 * round them to a millisecond, so the decoder remembers the exact frame every timestamp it has decoded
 * stands for: a unit decoded again after a seek lands on the same frames as the first time. A timestamp
 * never seen before (a jump ahead) is placed on the stream's block grid when its blocks are all one size.
 */
internal class CodecPcmDecoder private constructor(
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val format: MediaFormat,
) : PcmDecoder {
    override val mime: String = format.getString(MediaFormat.KEY_MIME).orEmpty()
    override var sampleRate: Int = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private set
    override var sourceChannels: Int = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private set
    private val durationMicros: Long = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
    override val durationFrames: Long get() = if (durationMicros < 0) -1L else (durationMicros * sampleRate.toDouble() / 1e6).roundToLong()

    /** The absolute frame the next [read] returns. Valid once [position] has anchored it. */
    private var nextFrame = 0L
    private var anchored = false
    private var floatOutput = false
    private var formatKnown = false
    private var inputDone = false
    private var outputDone = false
    private var block = ShortArray(0)
    private var blockFrames = 0
    private var blockRead = 0
    private val info = MediaCodec.BufferInfo()

    // Timestamp of each decoded output block and the exact frame it starts on, sorted by timestamp.
    private var stamps = LongArray(256)
    private var starts = LongArray(256)
    private var known = 0
    // The stream's block grid, while every block but the first after a seek and the last has the same size.
    private var unit = 0
    private var gridOffset = 0L
    private var uniform = true
    private var oddBlock = false
    private var fresh = true
    private var wholeMillis = true

    /**
     * Positions the decoder at a sync point at or before [frame]. An extractor without a seek table may land
     * later than asked, or past the end; asking again for an earlier time until it does not is the only cure.
     */
    override fun seekTo(frame: Long) {
        val target = frame.coerceAtLeast(0) * 1_000_000L / sampleRate
        var ask = target
        var step = BACKOFF_MICROS
        while (true) {
            extractor.seekTo(ask, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val landed = extractor.sampleTime
            if (ask == 0L || landed in 0..target + LANDING_TOLERANCE_MICROS) break
            ask = (minOf(ask, target) - (if (landed < 0) 0L else landed - target) - step).coerceAtLeast(0)
            step *= 2
        }
        if (mime == MediaFormat.MIMETYPE_AUDIO_FLAC) {
            // Some platform FLAC decoders produce nothing after a flush. A restart always decodes again, and
            // FLAC has no priming samples for a restarted decoder to trim a second time (Opus and AAC do).
            codec.stop()
            codec.configure(format, null, null, 0)
            codec.start()
        } else {
            codec.flush()
        }
        if (oddBlock) uniform = false
        oddBlock = false
        fresh = true
        inputDone = false
        outputDone = false
        blockFrames = 0
        blockRead = 0
        anchored = false
    }

    override fun position(): Long {
        if (!fill()) return -1L
        return nextFrame
    }

    override fun reachedFrame(fallback: Long): Long = if (anchored) nextFrame else fallback

    override fun read(out: ShortArray, offsetFrames: Int, maxFrames: Int): Int {
        if (!fill()) return -1
        val count = minOf(maxFrames, blockFrames - blockRead)
        System.arraycopy(block, blockRead * 2, out, offsetFrames * 2, count * 2)
        blockRead += count
        nextFrame += count
        return count
    }

    override fun skipTo(frame: Long): Boolean {
        while (true) {
            if (!fill()) return false
            if (nextFrame >= frame) return true
            val count = minOf(frame - nextFrame, (blockFrames - blockRead).toLong()).toInt()
            blockRead += count
            nextFrame += count
        }
    }

    /** Ensures an unread decoded block is available. False at the end of the stream. */
    private fun fill(): Boolean {
        var idle = 0
        while (blockRead >= blockFrames) {
            if (outputDone) return false
            if (!pump()) { if (++idle > STALL_LIMIT) throw IOException("The audio decoder stopped producing output") } else idle = 0
        }
        return true
    }

    /** One step of the synchronous codec loop. True when it made progress. */
    private fun pump(): Boolean {
        var progressed = false
        if (!inputDone) {
            val index = codec.dequeueInputBuffer(TIMEOUT_MICROS)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index) ?: throw IOException("The audio decoder returned no input buffer")
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
                progressed = true
            }
        }
        val index = codec.dequeueOutputBuffer(info, TIMEOUT_MICROS)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            adopt(codec.outputFormat)
            progressed = true
        } else if (index >= 0) {
            if (!formatKnown) adopt(codec.outputFormat)
            if (info.size > 0) take(index)
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                outputDone = true
                oddBlock = false  // The odd-sized block was the stream's last, which every stream may have.
            }
            progressed = true
        }
        return progressed
    }

    private fun adopt(output: MediaFormat) {
        sampleRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        sourceChannels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
            throw IOException("Unsupported decoder PCM encoding $encoding")
        }
        floatOutput = encoding == AudioFormat.ENCODING_PCM_FLOAT
        formatKnown = true
    }

    /** Converts one codec output buffer to the stereo block and settles which frame it starts on. */
    private fun take(index: Int) {
        val buffer = codec.getOutputBuffer(index) ?: throw IOException("The audio decoder returned no output buffer")
        buffer.position(info.offset).limit(info.offset + info.size)
        buffer.order(ByteOrder.nativeOrder())
        val channels = sourceChannels.coerceAtLeast(1)
        val frames = info.size / (channels * if (floatOutput) 4 else 2)
        if (block.size < frames * 2) block = ShortArray(frames * 2)
        if (floatOutput) {
            val samples = buffer.asFloatBuffer()
            for (frame in 0 until frames) {
                val left = samples.get(frame * channels)
                val right = if (channels > 1) samples.get(frame * channels + 1) else left
                block[frame * 2] = (left.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                block[frame * 2 + 1] = (right.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            }
        } else {
            val samples = buffer.asShortBuffer()
            if (channels == 2) samples.get(block, 0, frames * 2)
            else for (frame in 0 until frames) {
                val left = samples.get(frame * channels)
                block[frame * 2] = left
                block[frame * 2 + 1] = if (channels > 1) samples.get(frame * channels + 1) else left
            }
        }
        place(info.presentationTimeUs, frames)
        blockFrames = frames
        blockRead = 0
    }

    /** Settles the frame a block stamped [stamp] starts on, and keeps the block grid up to date. */
    private fun place(stamp: Long, frames: Int) {
        if (stamp % 1_000L != 0L) wholeMillis = false
        val at = Arrays.binarySearch(stamps, 0, known, stamp)
        if (at >= 0) {
            // Seen before: the same frames again. While counting, a remembered start further off than a
            // timestamp's rounding is another block that shares the stamp, and the count stands.
            if (!anchored || abs(starts[at] - nextFrame) <= sampleRate / 500) nextFrame = starts[at]
        } else {
            if (!anchored) nextFrame = estimate(stamp)
            remember(-at - 1, stamp, nextFrame)
        }
        anchored = true
        if (!fresh) {
            if (oddBlock) uniform = false
            if (unit == 0) { unit = frames; gridOffset = nextFrame % frames } else if (frames != unit) oddBlock = true
        }
        fresh = false
    }

    /**
     * The frame for a timestamp never decoded before. A device that rounds timestamps to a millisecond leaves
     * that much doubt, which the block grid removes when the stream has one; otherwise the nearest frame.
     */
    private fun estimate(stamp: Long): Long {
        val frame = stamp.coerceAtLeast(0) * sampleRate.toDouble() / 1e6
        if (wholeMillis && uniform && unit >= sampleRate / 200) {
            val slack = sampleRate / 1_000.0
            val centre = frame + slack / 2
            val onGrid = ((centre - gridOffset) / unit).roundToLong() * unit + gridOffset
            if (abs(onGrid - centre) <= slack + 2 && onGrid >= 0) return onGrid
        }
        return frame.roundToLong()
    }

    private fun remember(at: Int, stamp: Long, start: Long) {
        if (known == stamps.size) {
            stamps = stamps.copyOf(known * 2)
            starts = starts.copyOf(known * 2)
        }
        System.arraycopy(stamps, at, stamps, at + 1, known - at)
        System.arraycopy(starts, at, starts, at + 1, known - at)
        stamps[at] = stamp
        starts[at] = start
        known++
    }

    override fun close() {
        try { codec.stop() } catch (_: IllegalStateException) { /* Already stopped or failed; release still applies. */ }
        codec.release()
        extractor.release()
    }

    companion object {
        private const val TIMEOUT_MICROS = 5_000L
        private const val STALL_LIMIT = 2_000  // Ten seconds of a codec producing nothing.

        private const val BACKOFF_MICROS = 100_000L
        private const val LANDING_TOLERANCE_MICROS = 1_000L

        /** Opens whatever [source] points the extractor at. Throws [IOException] for an unreadable, unsupported or corrupt file. */
        fun open(source: (MediaExtractor) -> Unit): PcmDecoder {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                source(extractor)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
                } ?: throw IOException("The file has no audio track")
                val format = extractor.getTrackFormat(track)
                extractor.selectTrack(track)
                val created = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME).orEmpty())
                codec = created
                created.configure(format, null, null, 0)
                created.start()
                val decoder = CodecPcmDecoder(extractor, created, format)
                // Learn the real output format (HE-AAC doubles the container's rate) before anything counts frames.
                if (decoder.position() < 0 && !decoder.formatKnown) throw IOException("The file has no decodable audio")
                decoder.seekTo(0)
                return decoder
            } catch (error: IOException) {
                release(extractor, codec)
                throw error
            } catch (error: RuntimeException) {
                // MediaCodec and MediaExtractor report bad input as IllegalArgument/IllegalState/CodecException.
                release(extractor, codec)
                throw IOException("The audio file could not be opened for decoding", error)
            }
        }

        private fun release(extractor: MediaExtractor, codec: MediaCodec?) {
            codec?.release()
            extractor.release()
        }
    }
}
