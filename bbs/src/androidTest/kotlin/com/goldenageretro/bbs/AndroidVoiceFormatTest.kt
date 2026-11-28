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

package com.goldenageretro.bbs

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The phone's own Opus encoder and Ogg writer (API 29+, the ones voice mail records with), then Goldenage's repack,
 * give files the strict check accepts with the right length (INV-270; IMPLEMENTATION-BASELINE-71). Found here on
 * API 30: Android's writer puts each packet on its own page and never marks the end, so the raw file is refused as it
 * stands. No microphone: a synthesized tone goes through the encoder and muxer; nothing around the device is recorded.
 */
@RunWith(AndroidJUnit4::class)
class AndroidVoiceFormatTest {
    private val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    /** [ms] of a 440 Hz mono tone at 48 kHz, encoded as Opus at about 12 kbit/s and written as Ogg by Android. */
    private fun encode(ms: Int): ByteArray {
        val file = File(cache, "voice-format-test.ogg").apply { delete() }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 12_000)
            setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val total = 48 * ms
            var fed = 0
            var track = -1
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        val samples = minOf(buffer.remaining() / 2, total - fed)
                        for (i in 0 until samples) {
                            val v = (sin(2 * PI * 440 * (fed + i) / 48_000.0) * 8_000).toInt().toShort()
                            buffer.put((v.toInt() and 0xFF).toByte()); buffer.put((v.toInt() shr 8).toByte())
                        }
                        val timeUs = fed * 1_000_000L / 48_000
                        fed += samples
                        inputDone = fed >= total
                        codec.queueInputBuffer(index, 0, samples * 2, timeUs, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                    out >= 0 -> {
                        val data = codec.getOutputBuffer(out)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) muxer.writeSampleData(track, data, info)
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            muxer.stop()
        } finally {
            codec.release()
            muxer.release()
        }
        return file.readBytes().also { file.delete() }
    }

    @Test fun thePhonesOwnOpusFilesPassTheCheckOnceRepacked() {
        val raw = encode(2_000)
        assertTrue("the raw file is refused as it stands: ${VoiceCheck.check(raw)}", VoiceCheck.check(raw) is VoiceCheck.Result.Refused)
        val done = VoiceCheck.repack(raw)
        assertTrue("repacked: $done (${raw.size} bytes raw)", done is VoiceCheck.Repack.Done)
        done as VoiceCheck.Repack.Done
        val checked = VoiceCheck.check(done.bytes) as VoiceCheck.Result.Accepted
        assertTrue("about two seconds: ${checked.durationMs}", abs(checked.durationMs - 2_000) <= 40)
        assertTrue("about 12 kbit/s once repacked: ${done.bytes.size} bytes from ${raw.size}", done.bytes.size in 2_000..4_500)
    }

    @Test fun thirtySecondsFitsUnderSixtyFourKilobytesAndThirtyOneDoesNot() {
        val thirty = VoiceCheck.repack(encode(30_000))
        assertTrue("30 s: $thirty", thirty is VoiceCheck.Repack.Done)
        val size = (thirty as VoiceCheck.Repack.Done).bytes.size
        assertTrue("under 64 KB at about 12 kbit/s: $size", size < VoiceCheck.MAX_BYTES)
        assertEquals(VoiceCheck.Repack.Refused(VoiceCheck.Reason.TooLong), VoiceCheck.repack(encode(31_000)))
    }
}
