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
import java.io.InterruptedIOException
import java.nio.ByteBuffer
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
 *
 * MP3 needs more. An extractor without an exact seek table estimates where a time is in a variable-bitrate
 * file and then reports the time it was asked for, not the one it reached. So before the first seek into an
 * MP3 its access units are read through once (not decoded) and remembered by content; after a seek the unit
 * the extractor actually stands on is recognised, and the decoder is given that unit's true time.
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
    // How far ahead of the counted frame a block's timestamp runs (a decoder's start-up delay), learned while counting.
    private var stampLead = 0.0
    // MP3 only: every access unit's true time and a hash of its bytes, in stream order.
    private val indexed = mime == MediaFormat.MIMETYPE_AUDIO_MPEG
    private var unitTimes: LongArray? = null
    private var unitPrints = LongArray(0)
    private val unitLookup = HashMap<Long, Int>()
    private var nextUnit = -1
    private val probe: ByteBuffer by lazy {
        val stated = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        ByteBuffer.allocate(stated.coerceIn(MIN_PROBE_BYTES, MAX_PROBE_BYTES))
    }

    /**
     * Positions the decoder at a sync point at or before [frame]. An extractor without a seek table may land
     * later than asked, or past the end; asking again for an earlier time until it does not is the only cure.
     */
    override fun seekTo(frame: Long) {
        if (sampleRate <= 0) throw IOException("Invalid audio sample rate $sampleRate")
        val target = frame.coerceAtLeast(0) * 1_000_000L / sampleRate
        if (indexed && target > 0 && unitTimes == null) indexUnits()
        var ask = target
        var step = BACKOFF_MICROS
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Decoder cancelled")
            extractor.seekTo(ask, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            nextUnit = unitAt(ask)
            val landed = unitTimes?.getOrNull(nextUnit) ?: extractor.sampleTime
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
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Decoder cancelled")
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
                    codec.queueInputBuffer(index, 0, size, unitTimes?.getOrNull(nextUnit) ?: extractor.sampleTime, 0)
                    if (nextUnit >= 0) nextUnit++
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
        val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (rate !in 8_000..384_000 || channels !in 1..8) {
            throw IOException("Unsupported decoder format rate=$rate channels=$channels")
        }
        sampleRate = rate
        sourceChannels = channels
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
            if (!anchored) nextFrame = estimate(stamp) else if (!fresh) stampLead = stamp * sampleRate / 1e6 - nextFrame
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
        val frame = (stamp * sampleRate / 1e6 - stampLead).coerceAtLeast(0.0)
        if (wholeMillis && uniform && unit >= sampleRate / 200) {
            val slack = sampleRate / 1_000.0
            val centre = frame + slack / 2
            val onGrid = ((centre - gridOffset) / unit).roundToLong() * unit + gridOffset
            if (abs(onGrid - centre) <= slack + 2 && onGrid >= 0) return onGrid
        }
        return frame.roundToLong()
    }

    /** Reads every access unit once, without decoding: its time while reading straight through, and its hash. */
    private fun indexUnits() {
        var times = LongArray(4_096)
        var prints = LongArray(4_096)
        var count = 0
        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        while (count < MAX_INDEXED_UNITS) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Decoder cancelled")
            val print = unitPrint() ?: break
            if (count == times.size) {
                times = times.copyOf(count * 2)
                prints = prints.copyOf(count * 2)
            }
            times[count] = extractor.sampleTime
            prints[count] = print
            // A hash seen twice (digital silence repeats) is marked ambiguous and settled by what follows it.
            unitLookup[print] = if (unitLookup.containsKey(print)) AMBIGUOUS else count
            count++
            if (!extractor.advance()) break
        }
        unitTimes = times.copyOf(count)
        unitPrints = prints.copyOf(count)
    }

    /** FNV-1a over the access unit the extractor stands on, or null at the end of the stream. */
    private fun unitPrint(): Long? {
        probe.clear()
        val size = extractor.readSampleData(probe, 0)
        if (size < 0) return null
        var hash = -0x340d631b7bdddcdbL
        for (i in 0 until size) hash = (hash xor (probe.get(i).toLong() and 0xFF)) * 0x100000001b3L
        return hash xor size.toLong()
    }

    /** Which indexed unit the extractor stands on after seeking to [ask], or -1 when unknown. */
    private fun unitAt(ask: Long): Int {
        if (unitTimes == null) return -1
        val first = unitPrint() ?: return -1
        val known = unitLookup[first] ?: return -1
        if (known != AMBIGUOUS) return known
        var candidates = unitPrints.indices.filter { unitPrints[it] == first }
        var ahead = 0
        while (candidates.size > 1 && ahead < MAX_LOOKAHEAD && extractor.advance()) {
            ahead++
            val print = unitPrint() ?: break
            val offset = ahead
            candidates = candidates.filter { it + offset < unitPrints.size && unitPrints[it + offset] == print }
        }
        extractor.seekTo(ask, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // Still several: a stretch of identical units, where any of them holds the same audio.
        val claimed = extractor.sampleTime
        return candidates.minByOrNull { abs((unitTimes?.getOrNull(it) ?: 0L) - claimed) } ?: -1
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
        private const val MIN_PROBE_BYTES = 64 * 1024
        private const val MAX_PROBE_BYTES = 4 * 1024 * 1024
        private const val MAX_INDEXED_UNITS = 500_000
        private const val MAX_LOOKAHEAD = 32
        private const val AMBIGUOUS = -1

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
