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
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The WAV reader against files written here, byte by byte, from generated ramps. */
class WavPcmDecoderTest {
    @get:Rule val folder = TemporaryFolder()

    private fun riff(tag: Int, channels: Int, rate: Int, bits: Int, data: ByteArray, extensible: Boolean = false, junk: Int = 0, statedData: Int = data.size): File {
        val body = ByteArrayOutputStream()
        fun put(buffer: ByteBuffer) = body.write(buffer.array(), 0, buffer.position())
        fun chunk(id: String, size: Int) = put(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray(Charsets.US_ASCII)).putInt(size))
        body.write("WAVE".toByteArray(Charsets.US_ASCII))
        if (junk > 0) { chunk("LIST", junk); body.write(ByteArray(junk + (junk and 1)) { 0x55 }) }
        val align = channels * bits / 8
        chunk("fmt ", if (extensible) 40 else 16)
        val fmt = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        fmt.putShort((if (extensible) 0xFFFE else tag).toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * align)
        fmt.putShort(align.toShort()).putShort(bits.toShort())
        if (extensible) { fmt.putShort(22).putShort(bits.toShort()).putInt(3).putShort(tag.toShort()).position(40) }
        put(fmt)
        chunk("data", statedData)
        body.write(data)
        val file = folder.newFile()
        file.outputStream().use {
            it.write("RIFF".toByteArray(Charsets.US_ASCII))
            it.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size()).array())
            body.writeTo(it)
        }
        return file
    }

    private fun open(file: File): WavPcmDecoder? {
        val stream = FileInputStream(file)
        return WavPcmDecoder.openOrNull(stream.channel, 0L, -1L, stream) ?: run { stream.close(); null }
    }

    private fun all(decoder: PcmDecoder): ShortArray {
        val out = ShortArray(decoder.durationFrames.toInt() * 2 + 64)
        var frames = 0
        while (true) {
            val count = decoder.read(out, frames, 1_000)
            if (count < 0) break
            frames += count
        }
        return out.copyOf(frames * 2)
    }

    private fun bytesOf(pcm: ShortArray, write: (ByteBuffer, Short) -> Unit, sampleBytes: Int): ByteArray =
        ByteBuffer.allocate(pcm.size * sampleBytes).order(ByteOrder.LITTLE_ENDIAN).also { buffer -> pcm.forEach { write(buffer, it) } }.array()

    @Test fun `16 bit stereo decodes sample for sample and seeks to any exact frame`() {
        val pcm = TestSignals.ramp(50_000)
        val file = folder.newFile().also { TestFiles.wav(it, pcm, 44_100) }
        val decoder = checkNotNull(open(file))
        decoder.use {
            assertEquals(44_100, it.sampleRate)
            assertEquals(2, it.sourceChannels)
            assertEquals(50_000L, it.durationFrames)
            assertTrue(pcm.contentEquals(all(it)))
            assertEquals(-1L, it.position())
            for (target in longArrayOf(49_999, 0, 17, 32_768, 4_095, 4_097)) {
                it.seekTo(target)
                assertEquals(target, it.position())
                val out = ShortArray(4)
                assertTrue(it.read(out, 0, 2) >= 1)
                assertEquals(TestSignals.rampLeft(target), out[0])
                assertEquals(TestSignals.rampRight(target), out[1])
            }
            it.seekTo(100)
            assertTrue(it.skipTo(40_000))
            assertEquals(40_000L, it.position())
            assertTrue(!it.skipTo(50_000))
            assertEquals(50_000L, it.reachedFrame(-1))
        }
    }

    @Test fun `24 bit, 32 bit, float and 8 bit samples all come out as the same 16 bit audio`() {
        val pcm = TestSignals.ramp(9_000)
        val cases = listOf(
            riff(1, 2, 48_000, 24, bytesOf(pcm, { b, s -> b.put(0x5A).putShort(s) }, 3)),
            riff(1, 2, 48_000, 32, bytesOf(pcm, { b, s -> b.putInt((s.toInt() shl 16) or 0x1234) }, 4)),
            riff(1, 2, 48_000, 24, bytesOf(pcm, { b, s -> b.put(0).putShort(s) }, 3), extensible = true, junk = 37),
        )
        for (file in cases) checkNotNull(open(file)).use { assertTrue(file.name, pcm.contentEquals(all(it))) }
        val float = riff(3, 2, 96_000, 32, bytesOf(pcm, { b, s -> b.putFloat(s / 32767f) }, 4))
        checkNotNull(open(float)).use { decoder ->
            val out = all(decoder)
            assertEquals(pcm.size, out.size)
            for (i in pcm.indices) assertEquals(pcm[i].toFloat(), out[i].toFloat(), 1f)
        }
        val double = riff(3, 2, 96_000, 64, bytesOf(pcm, { b, s -> b.putDouble(if (s > 0) 2.0 else -2.0) }, 8))
        checkNotNull(open(double)).use { decoder -> all(decoder).forEachIndexed { i, s -> assertEquals(if (pcm[i] > 0) 32767 else -32767, s.toInt()) } }
        val eight = riff(1, 1, 8_000, 8, byteArrayOf(0, 128.toByte(), 255.toByte()))
        checkNotNull(open(eight)).use { decoder ->
            assertEquals(1, decoder.sourceChannels)
            assertTrue(shortArrayOf(-32768, -32768, 0, 0, 32512, 32512).contentEquals(all(decoder)))
        }
    }

    @Test fun `a wrong stated size is cut to the bytes the file really holds`() {
        val pcm = TestSignals.ramp(1_000)
        val data = bytesOf(pcm, { b, s -> b.putShort(s) }, 2)
        for (stated in intArrayOf(0, -1, 1_000_000)) {
            checkNotNull(open(riff(1, 2, 44_100, 16, data, statedData = stated))).use {
                assertEquals(1_000L, it.durationFrames)
                assertTrue(pcm.contentEquals(all(it)))
            }
        }
    }

    @Test fun `a region inside a larger file is read from its own offset`() {
        val pcm = TestSignals.ramp(2_000)
        val inner = folder.newFile().also { TestFiles.wav(it, pcm, 44_100) }.readBytes()
        val outer = folder.newFile().also { it.writeBytes(ByteArray(777) { 9 } + inner + ByteArray(555) { 7 }) }
        FileInputStream(outer).use { stream ->
            val decoder = WavPcmDecoder.openOrNull(stream.channel, 777L, inner.size.toLong(), null)
            assertNotNull(decoder)
            assertTrue(pcm.contentEquals(all(checkNotNull(decoder))))
        }
    }

    @Test fun `anything that is not plain PCM is left for the platform decoder`() {
        assertNull(open(folder.newFile().also { it.writeBytes(ByteArray(4_000) { (it * 31 + 7).toByte() }) }))
        assertNull(open(folder.newFile()))
        assertNull(open(riff(2, 2, 44_100, 4, ByteArray(4_096))))       // ADPCM
        assertNull(open(riff(85, 2, 44_100, 16, ByteArray(4_096))))     // MP3 in a WAV wrapper
        assertNull(open(riff(1, 2, 44_100, 16, ByteArray(0))))          // no audio at all
        assertNull(open(riff(1, 0, 44_100, 16, ByteArray(64))))
        val cut = riff(1, 2, 44_100, 16, ByteArray(64)).readBytes().copyOf(30)
        assertNull(open(folder.newFile().also { it.writeBytes(cut) }))
    }
}
