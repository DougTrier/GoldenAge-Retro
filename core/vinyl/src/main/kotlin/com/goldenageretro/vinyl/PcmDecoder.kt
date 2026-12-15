/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Decodes one audio file to interleaved stereo 16-bit PCM with the platform's own MediaExtractor and
 * MediaCodec: MP3, FLAC, WAV, AAC/M4A, Ogg Vorbis and Opus, as far as the device's codecs allow.
 *
 * The source is only ever read. Frames are addressed absolutely: after [seekTo] the decoder re-anchors
 * on the container's presentation time, so a chunk decoded twice lands on the same frame indices.
 * Not thread-safe; one decoder belongs to one thread.
 */
class PcmDecoder private constructor(private val extractor: MediaExtractor, private val codec: MediaCodec, format: MediaFormat) : Closeable {
    val mime: String = format.getString(MediaFormat.KEY_MIME).orEmpty()
    /** The decoder's real output rate, which is what the PCM cursor counts in. */
    var sampleRate: Int = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private set
    /** Channels in the file; the output is always stereo (mono is doubled, surround keeps front left/right). */
    var sourceChannels: Int = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private set
    private val durationMicros: Long = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
    /** The container's stated length in frames, or -1. The true end is only known when decoding reaches it. */
    val durationFrames: Long get() = if (durationMicros < 0) -1L else (durationMicros * sampleRate.toDouble() / 1e6).roundToLong()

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

    /** Positions the decoder at the sync point at or before [frame]; decoding resumes from there. */
    fun seekTo(frame: Long) {
        extractor.seekTo(frame.coerceAtLeast(0) * 1_000_000L / sampleRate, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        inputDone = false
        outputDone = false
        blockFrames = 0
        blockRead = 0
        anchored = false
    }

    /** The absolute frame the next [read] will return, or -1 at the end of the stream. */
    fun position(): Long {
        if (!fill()) return -1L
        return nextFrame
    }

    /** The frame just past the last one decoded since the latest seek, or [fallback] when nothing was. */
    fun reachedFrame(fallback: Long): Long = if (anchored) nextFrame else fallback

    /** Copies up to [maxFrames] stereo frames into [out] at [offsetFrames]. Returns the count, or -1 at the end. */
    fun read(out: ShortArray, offsetFrames: Int, maxFrames: Int): Int {
        if (!fill()) return -1
        val count = minOf(maxFrames, blockFrames - blockRead)
        System.arraycopy(block, blockRead * 2, out, offsetFrames * 2, count * 2)
        blockRead += count
        nextFrame += count
        return count
    }

    /** Discards decoded frames up to [frame]. Returns false when the stream ends first. */
    fun skipTo(frame: Long): Boolean {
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
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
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

    /** Converts one codec output buffer to the stereo block and anchors the frame counter on its timestamp. */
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
        if (!anchored) {
            nextFrame = (info.presentationTimeUs * sampleRate.toDouble() / 1e6).roundToLong().coerceAtLeast(0)
            anchored = true
        }
        blockFrames = frames
        blockRead = 0
    }

    override fun close() {
        try { codec.stop() } catch (_: IllegalStateException) { /* Already stopped or failed; release still applies. */ }
        codec.release()
        extractor.release()
    }

    companion object {
        private const val TIMEOUT_MICROS = 5_000L
        private const val STALL_LIMIT = 2_000  // Ten seconds of a codec producing nothing.

        /** Opens a document the user picked. Throws [IOException] for an unreadable, unsupported or corrupt file. */
        fun open(context: Context, uri: Uri): PcmDecoder = open { it.setDataSource(context, uri, null) }

        fun open(descriptor: FileDescriptor, offset: Long, length: Long): PcmDecoder = open { it.setDataSource(descriptor, offset, length) }

        fun open(path: String): PcmDecoder = open { it.setDataSource(path) }

        private fun open(source: (MediaExtractor) -> Unit): PcmDecoder {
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
                val decoder = PcmDecoder(extractor, created, format)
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
