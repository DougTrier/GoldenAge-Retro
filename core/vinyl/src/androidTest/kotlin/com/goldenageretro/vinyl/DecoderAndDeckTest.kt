/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Gate 1 and the sliding cache, on the device's own codecs. Every file is written here from generated PCM:
 * WAV and FLAC by hand (both lossless, so compared sample for sample), AAC and Opus by the device's encoders.
 */
class DecoderAndDeckTest {
    private val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "gave-tests").apply { mkdirs() }
    private val closers = mutableListOf<AutoCloseable>()

    @After fun release() {
        closers.forEach { it.close() }
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun decodeAll(decoder: PcmDecoder): ShortArray {
        val out = ShortArray((decoder.durationFrames.toInt() + 96_000) * 2)
        var frames = 0
        while (true) {
            val count = decoder.read(out, frames, out.size / 2 - frames)
            if (count < 0) break
            frames += count
        }
        return out.copyOf(frames * 2)
    }

    @Test fun wavDecodesSampleForSampleAndSeeksToAnExactFrame() {
        val pcm = TestSignals.ramp(150_000)
        val file = File(directory, "ramp.wav").also { TestFiles.wav(it, pcm, 44_100) }
        val decoder = PcmDecoder.open(file.path).also { closers += it }
        assertEquals(44_100, decoder.sampleRate)
        assertEquals(2, decoder.sourceChannels)
        // Some devices state the length rounded down to a millisecond; the decoded length below is exact.
        assertEquals(150_000.0, decoder.durationFrames.toDouble(), 45.0)
        assertTrue(pcm.contentEquals(decodeAll(decoder)))
        for (target in longArrayOf(100_000, 17, 149_990, 65_536)) {
            decoder.seekTo(target)
            assertTrue(decoder.position() <= target)
            assertTrue(decoder.skipTo(target))
            val out = ShortArray(20)
            val count = decoder.read(out, 0, 10)
            assertTrue(count > 0)
            for (i in 0 until count) {
                assertEquals(TestSignals.rampLeft(target + i), out[2 * i])
                assertEquals(TestSignals.rampRight(target + i), out[2 * i + 1])
            }
        }
    }

    @Test fun flacDecodesSampleForSampleAndAgreesAfterSeeking() {
        val pcm = TestSignals.ramp(200_000)
        val file = File(directory, "ramp.flac").also { TestFiles.flac(it, pcm, 48_000) }
        val decoder = PcmDecoder.open(file.path).also { closers += it }
        // The platform either hands FLAC to a codec or decodes it in the extractor; both are the device's own decoder.
        assertTrue(decoder.mime, decoder.mime == "audio/flac" || decoder.mime == "audio/raw")
        assertEquals(48_000, decoder.sampleRate)
        assertEquals(200_000.0, decoder.durationFrames.toDouble(), 49.0)
        assertTrue(pcm.contentEquals(decodeAll(decoder)))
        for (target in longArrayOf(123_456, 5_000, 199_000)) {
            decoder.seekTo(target)
            assertTrue(decoder.skipTo(target))
            val out = ShortArray(2_000)
            val count = decoder.read(out, 0, 1_000)
            for (i in 0 until count) assertEquals("frame ${target + i}", TestSignals.rampRight(target + i), out[2 * i + 1])
        }
    }

    @Test fun monoIsDoubledToBothChannels() {
        val mono = File(directory, "mono.wav")
        // A mono WAV: the stereo writer's header patched to one channel.
        val stereo = TestSignals.sine(24_000, 48_000, 500.0, 500.0)
        TestFiles.wav(mono, stereo, 48_000)
        val bytes = mono.readBytes()
        bytes[22] = 1; bytes[32] = 2
        val byteRate = 48_000 * 2
        for (i in 0..3) bytes[28 + i] = (byteRate shr (8 * i)).toByte()
        mono.writeBytes(bytes)
        val decoder = PcmDecoder.open(mono.path).also { closers += it }
        assertEquals(1, decoder.sourceChannels)
        val out = decodeAll(decoder)
        assertEquals(48_000, out.size / 2)
        for (i in 0 until out.size / 2) assertEquals(out[2 * i], out[2 * i + 1])
    }

    @Test fun aacInM4aDecodesWithBothChannelsWhereTheyBelong() = lossy(MediaFormat.MIMETYPE_AUDIO_AAC, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "tone.m4a", 44_100)

    @Test fun opusInOggDecodesWithBothChannelsWhereTheyBelong() = lossy(MediaFormat.MIMETYPE_AUDIO_OPUS, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG, "tone.opus", 48_000)

    /** Encodes a 440 Hz left / 1 kHz right tone with the device's own encoder, then decodes it with ours. */
    private fun lossy(mime: String, container: Int, name: String, sampleRate: Int) {
        val format = MediaFormat.createAudioFormat(mime, sampleRate, 2).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        }
        val encoderName = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
        assumeTrue("This device has no $mime encoder to make the fixture with", encoderName != null)
        val seconds = 3
        val pcm = TestSignals.sine(sampleRate * seconds, sampleRate, 440.0, 1000.0)
        val file = File(directory, name)
        encode(checkNotNull(encoderName), format, container, pcm, sampleRate, file)
        val decoder = PcmDecoder.open(file.path).also { closers += it }
        assertEquals(sampleRate, decoder.sampleRate)
        assertEquals(2, decoder.sourceChannels)
        val out = decodeAll(decoder)
        val frames = out.size / 2
        assertTrue("About $seconds s decoded ($frames frames)", abs(frames - sampleRate * seconds) < sampleRate / 5)
        assertEquals(440.0, TestSignals.frequency(out, 0, sampleRate / 2, frames - sampleRate / 2, sampleRate), 3.0)
        assertEquals(1000.0, TestSignals.frequency(out, 1, sampleRate / 2, frames - sampleRate / 2, sampleRate), 3.0)
        // Decoding the same region again after a seek lands on the same frames: what the bidirectional cache relies on.
        val target = sampleRate.toLong() + 12_345
        decoder.seekTo(target - sampleRate / 5)
        assertTrue(decoder.skipTo(target))
        val again = ShortArray(4_000)
        var got = 0
        while (got < 2_000) { val count = decoder.read(again, got, 2_000 - got); if (count < 0) break; got += count }
        assertEquals(2_000, got)
        var worst = 0
        for (i in 0 until 2_000) worst = maxOf(worst, abs(again[2 * i] - out[2 * (target.toInt() + i)]))
        assertTrue("A re-decoded region matches the first pass (worst difference $worst)", worst <= 64)
    }

    private fun encode(encoderName: String, format: MediaFormat, container: Int, pcm: ShortArray, sampleRate: Int, file: File) {
        val codec = MediaCodec.createByCodecName(encoderName)
        val muxer = MediaMuxer(file.path, container)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var offset = 0
            var track = -1
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(index)).order(ByteOrder.nativeOrder())
                        val count = minOf(buffer.remaining() / 2, pcm.size - offset) and 1.inv()
                        buffer.asShortBuffer().put(pcm, offset, count)
                        val time = offset / 2 * 1_000_000L / sampleRate
                        offset += count
                        inputDone = offset >= pcm.size
                        codec.queueInputBuffer(index, 0, count * 2, time, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 5_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (index >= 0) {
                    val buffer = checkNotNull(codec.getOutputBuffer(index))
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) muxer.writeSampleData(track, buffer, info)
                    codec.releaseOutputBuffer(index, false)
                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                }
            }
            muxer.stop()
        } finally {
            muxer.release()
            codec.release()
        }
    }

    @Test fun missingCorruptAndNonAudioFilesAreRefusedWithoutACrash() {
        val garbage = File(directory, "broken.mp3").also { file ->
            file.writeBytes(ByteArray(40_000) { (it * 31 + 7).toByte() })
        }
        val empty = File(directory, "empty.flac").also { it.writeBytes(ByteArray(0)) }
        val truncated = File(directory, "cut.wav").also { file ->
            val whole = File(directory, "whole.wav").also { TestFiles.wav(it, TestSignals.ramp(10_000), 44_100) }
            file.writeBytes(whole.readBytes().copyOf(30))
        }
        for (path in listOf(File(directory, "absent.ogg").path, garbage.path, empty.path, truncated.path)) {
            try {
                PcmDecoder.open(path).close()
                fail("Opened $path")
            } catch (_: IOException) {
                // Refused, as it must be.
            }
        }
        val deck = VinylDeck(4 * VinylMath.CHUNK_BYTES).also { closers += it }
        var reported: IOException? = null
        deck.onError = { reported = it }
        deck.load { PcmDecoder.open(garbage.path) }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (reported == null && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue("The deck reports the bad file", reported != null)
        assertFalse(deck.engine.state().hasTrack)
        assertTrue(garbage.readBytes().contentEquals(ByteArray(40_000) { (it * 31 + 7).toByte() }))
    }

    @Test fun wavDeckPlaysForwardThenBackwardThroughASlidingWindowWithoutLosingAFrame() = slidingWindow("marker.wav") { file, pcm -> TestFiles.wav(file, pcm, 48_000) }

    @Test fun flacDeckPlaysForwardThenBackwardThroughASlidingWindowWithoutLosingAFrame() = slidingWindow("marker.flac") { file, pcm -> TestFiles.flac(file, pcm, 48_000, blockFrames = 4_096) }

    /**
     * A 16-chunk cache (1 MiB) under a 60-chunk record: the whole record forward at 1x, then backward to the
     * start, rendered as fast as the device allows so the decoder thread is always behind. Every audible frame
     * must be the next frame of the recording; the cache must stay within its budget throughout.
     */
    private fun slidingWindow(name: String, write: (File, ShortArray) -> Unit) {
        val total = 60 * VinylMath.CHUNK_FRAMES - 5_000
        val pcm = TestSignals.marker(total)
        val file = File(directory, name).also { write(it, pcm) }
        val before = file.readBytes()
        val deck = VinylDeck(16 * VinylMath.CHUNK_BYTES).also { closers += it }
        var error: IOException? = null
        deck.onError = { error = it }
        deck.load { PcmDecoder.open(file.path) }
        val engine = deck.engine
        val opened = System.nanoTime() + 5_000_000_000L
        while (deck.track == null && System.nanoTime() < opened) Thread.sleep(5)
        // The stated length may be a millisecond short; the deck corrects it when the decoder reaches the real end.
        assertEquals(total.toDouble(), checkNotNull(deck.track).totalFrames.toDouble(), 49.0)
        engine.setInertia(0.0, 0.0)
        engine.setMotor(true)
        val out = FloatArray(960)
        var expected = 0L
        var audible = 0L
        fun run(direction: Int, until: (VinylState) -> Boolean) {
            val deadline = System.nanoTime() + 120_000_000_000L
            while (true) {
                assertTrue(engine.renderOffline(out, 480, 48_000))
                for (n in 0 until 480) {
                    val gain = out[2 * n] / (TestSignals.MARKER_LEFT / 32768f)
                    if (gain <= 0f) continue
                    assertEquals("frame $expected", TestSignals.markerRight(expected).toFloat(), out[2 * n + 1] / gain * 32768f, 1f)
                    expected += direction
                    audible++
                }
                val state = engine.state()
                val stats = checkNotNull(deck.cacheStats())
                assertTrue("The cache stays within its 16 slots", stats.cachedChunks <= 16)
                if (until(state)) return
                if (state.starved) Thread.sleep(1)
                assertTrue("Finished in time (at $expected, error $error)", System.nanoTime() < deadline && error == null)
            }
        }
        run(1) { it.atEnd }
        assertEquals(total - 1L, expected)
        assertEquals(total.toLong(), checkNotNull(deck.track).totalFrames)
        assertEquals(total - 1.0, engine.state().position, 0.0)
        engine.setRate(-1.0)
        run(-1) { it.atStart }
        assertEquals(0L, expected)
        assertEquals(2L * (total - 1), audible)
        val stats = checkNotNull(deck.cacheStats())
        assertEquals(0L, engine.state().missFrames)
        assertTrue("Chunks were evicted to stay in budget (${stats.evictedChunks})", stats.evictedChunks >= 80)
        assertTrue("Backward decoding re-seeks the compressed stream (${stats.decoderSeeks})", stats.decoderSeeks >= 10)
        assertTrue("The source file was only read", before.contentEquals(file.readBytes()))
    }

    @Test fun theOutputStreamRunsOnThisDevicesAudioHardware() {
        val pcm = TestSignals.sine(96_000, 48_000, 440.0, 440.0, 0.05)
        val engine = VinylEngine(4 * VinylMath.CHUNK_BYTES).also { closers += it }
        assertTrue(engine.openTrack(48_000, 96_000))
        for (chunk in 0 until 4) {
            val start = chunk * VinylMath.CHUNK_FRAMES
            engine.writeChunk(chunk, pcm.copyOfRange(start * 2, (start + VinylMath.CHUNK_FRAMES) * 2), VinylMath.CHUNK_FRAMES)
        }
        repeat(3) {
            val rate = engine.startStream()
            assertTrue("AAudio opened a stream (result $rate)", rate >= 8_000)
            assertFalse("Offline rendering is refused while the device owns the engine", engine.renderOffline(FloatArray(960), 480, rate))
            engine.setInertia(0.0, 0.0)
            engine.seekTo(0.0)
            engine.setMotor(true)
            Thread.sleep(400)
            val state = engine.state()
            val info = engine.streamInfo()
            assertTrue(info.open && info.framesPerBurst > 0 && info.bufferFrames > 0)
            assertTrue("The callback is running (${state.callbacks})", state.callbacks > 5)
            assertTrue("The cursor is moving at the device's pace (${state.position})", state.position > 4_800)
            assertTrue("A callback finishes far inside one burst (${state.maxCallbackNanos} ns)", state.maxCallbackNanos < 5_000_000)
            engine.setMotor(false)
            engine.stopStream()
            assertFalse(engine.streamInfo().open)
        }
    }
}
