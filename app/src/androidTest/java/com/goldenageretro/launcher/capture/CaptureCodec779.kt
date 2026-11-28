/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.nio.ByteBuffer

/** Actual synthetic codec input, not a screen/audio capture or a fabricated MediaCodec callback. */
internal object CaptureCodec779 {
    data class Packet(val bytes: ByteArray, val pts: Long, val flags: Int)
    data class Encoded(val format: MediaFormat, val packets: List<Packet>, val codecName: String)
    private const val SIDE = 320
    private const val FRAME_BYTES = SIDE * SIDE * 3 / 2
    private const val TIMEOUT = 10_000L
    private const val DEADLINE = 15_000L
    private const val BASE_US = 10_000_000L
    private var video: Encoded? = null
    private var audio: Encoded? = null

    fun video(): Encoded = video ?: encode(false).also { video = it }
    fun audio(): Encoded = audio ?: encode(true).also { audio = it }

    fun summary(): String = "video=" + video?.codecName + "\naudio=" + audio?.codecName + "\nside=" + SIDE + "\n"

    private fun encode(audio: Boolean): Encoded {
        val mime = if (audio) MediaFormat.MIMETYPE_AUDIO_AAC else MediaFormat.MIMETYPE_VIDEO_AVC
        val format = if (audio) MediaFormat.createAudioFormat(mime, 44_100, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        } else MediaFormat.createVideoFormat(mime, SIDE, SIDE).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(mime)
        val packets = mutableListOf<Packet>()
        var outputFormat: MediaFormat? = null
        var frames = 0
        var inputDone = false
        var outputDone = false
        val frameCount = if (audio) 8 else 4
        val deadline = SystemClock.elapsedRealtime() + DEADLINE
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            while (!outputDone && SystemClock.elapsedRealtime() < deadline) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT)
                    if (index >= 0) {
                        val pts = BASE_US + if (audio) frames * 1024L * 1_000_000 / 44_100 else frames * 100_000L
                        if (frames == frameCount) {
                            codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            if (audio) {
                                val buffer = checkNotNull(codec.getInputBuffer(index))
                                check(buffer.capacity() >= 4096)
                                buffer.clear()
                                repeat(4096) { buffer.put(0) }
                            } else fillVideo(codec, index, frames)
                            codec.queueInputBuffer(index, 0, if (audio) 4096 else FRAME_BYTES, pts, 0)
                            frames++
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, TIMEOUT)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outputFormat = codec.outputFormat
                if (output >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(info.size <= 512 * 1024 && packets.size < 32)
                        val bytes = ByteArray(info.size)
                        checkNotNull(codec.getOutputBuffer(output)).duplicate().apply {
                            position(info.offset)
                            limit(info.offset + info.size)
                        }.get(bytes)
                        packets.add(Packet(bytes, info.presentationTimeUs, info.flags))
                    }
                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(output, false)
                }
            }
            check(outputDone && packets.isNotEmpty())
            return Encoded(CaptureJournalFormat.snapshot(listOfNotNull(outputFormat)).single(), packets, codec.name)
        } finally { codec.release() }
    }

    private fun fillVideo(codec: MediaCodec, index: Int, frame: Int) {
        val image = checkNotNull(codec.getInputImage(index))
        image.planes.forEachIndexed { planeIndex, plane ->
            val side = if (planeIndex == 0) SIDE else SIDE / 2
            val value = if (planeIndex == 0) (32 + frame * 48).toByte() else 128.toByte()
            val buffer = plane.buffer
            val start = buffer.position()
            for (row in 0..<side) for (column in 0..<side) {
                buffer.put(start + row * plane.rowStride + column * plane.pixelStride, value)
            }
        }
    }

    /** Full native decode to buffers, without rendering or sleeping according to the packet timestamps. */
    fun decodeVideo(context: Context, uri: Uri): Int {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0..<extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC
            }
            extractor.selectTrack(track)
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = decoder
            decoder.configure(extractor.getTrackFormat(track), null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var frames = 0
            val deadline = SystemClock.elapsedRealtime() + DEADLINE
            while (!outputDone && SystemClock.elapsedRealtime() < deadline) {
                if (!inputDone) {
                    val input = decoder.dequeueInputBuffer(TIMEOUT)
                    if (input >= 0) {
                        val size = extractor.readSampleData(checkNotNull(decoder.getInputBuffer(input)), 0)
                        inputDone = size < 0
                        decoder.queueInputBuffer(input, 0, size.coerceAtLeast(0),
                            if (inputDone) 0 else extractor.sampleTime,
                            if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputDone) extractor.advance()
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, TIMEOUT)
                if (output >= 0) {
                    if (info.size > 0) frames++
                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(output, false)
                }
            }
            check(outputDone)
            return frames
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
