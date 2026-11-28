/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * INV-719 to INV-721 (baseline 1096): what an RTMPS server sends is reassembled within fixed bounds and a connect
 * deadline, messages go out whole, and a failed stream is never reported as ended.
 */
class RtmpChunks1096Test {
    /** A type-0 chunk header for chunk stream [cs] announcing a [length]-byte message of [type], then [payload]. */
    private fun chunk(out: ByteArrayOutputStream, cs: Int, length: Int, type: Int, payload: ByteArray) {
        out.write(cs)
        out.write(0); out.write(0); out.write(0)
        out.write(length shr 16); out.write(length shr 8); out.write(length)
        out.write(type)
        out.write(0); out.write(0); out.write(0); out.write(0)
        out.write(payload)
    }

    private fun refused(bytes: ByteArray, reader: RtmpChunkReader = RtmpChunkReader({ })): String {
        val input = ByteArrayInputStream(bytes)
        try {
            while (true) reader.next(input)
        } catch (e: IOException) {
            return e.message.orEmpty()
        }
    }

    @Test fun aServerCannotOpenMoreThanAFewUnfinishedMessages() {
        val stream = ByteArrayOutputStream()
        for (cs in 3 until 3 + 200) chunk(stream, cs, RtmpChunkReader.MAX_MESSAGE, 18, ByteArray(128))
        assertEquals("too many unfinished messages", refused(stream.toByteArray()))
    }

    @Test fun theBytesHeldAcrossUnfinishedMessagesAreBounded() {
        val stream = ByteArrayOutputStream()
        // The server raises its chunk size to one byte under the largest message, then sends one chunk of each of several
        // largest messages, none of them ever finished.
        chunk(stream, 2, 4, 1, java.nio.ByteBuffer.allocate(4).putInt(RtmpChunkReader.MAX_MESSAGE - 1).array())
        for (cs in 3 until 3 + RtmpChunkReader.MAX_OPEN) {
            stream.write(cs)
            stream.write(0); stream.write(0); stream.write(0)
            val length = RtmpChunkReader.MAX_MESSAGE
            stream.write(length shr 16); stream.write(length shr 8); stream.write(length)
            stream.write(18); stream.write(0); stream.write(0); stream.write(0); stream.write(0)
            stream.write(ByteArray(length - 1))
        }
        assertEquals("too much unfinished", refused(stream.toByteArray()))
    }

    @Test fun nothingIsReadAfterTheConnectDeadline() {
        var now = 0L
        val reader = RtmpChunkReader({ }, clock = { now })
        reader.deadline = 10L
        now = 11L
        val stream = ByteArrayOutputStream().also { chunk(it, 3, 4, 20, ByteArray(4)) }
        assertEquals("connecting took too long", refused(stream.toByteArray(), reader))
    }

    @Test fun aWholeMessageGoesOutAndComesBack() {
        val wire = ByteArrayOutputStream()
        val body = ByteArray(1_000) { (it % 251).toByte() }
        RtmpChunkWriter(wire).send(6, 9, 40, 1, body)
        val (type, read) = RtmpChunkReader({ }).next(ByteArrayInputStream(wire.toByteArray()))
        assertEquals(9, type)
        assertArrayEquals(body, read)
    }

    @Test fun twoThreadsSendingAtOnceNeverInterleaveTheirMessages() {
        val wire = ByteArrayOutputStream()
        val writer = RtmpChunkWriter(wire)
        val each = 300
        val threads = listOf(2 to 0x11.toByte(), 6 to 0x66.toByte()).map { (cs, mark) ->
            Thread { repeat(each) { writer.send(cs, 9, 0, 1, ByteArray(1_000) { mark }) } }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(30_000) }
        val reader = RtmpChunkReader({ })
        val input = ByteArrayInputStream(wire.toByteArray())
        repeat(each * 2) {
            val (_, body) = try { reader.next(input) } catch (e: IOException) { fail("message ${it + 1} unreadable: ${e.message}"); return }
            assertTrue("message ${it + 1} is whole", body.size == 1_000 && body.all { b -> b == body[0] })
        }
    }

    @Test fun aFailedStreamStaysFailedWhenItEnds() {
        assertEquals(StreamStatus.Failed, endedStatus(StreamStatus.Failed))
        assertEquals(StreamStatus.Ended, endedStatus(StreamStatus.Live))
        assertEquals(StreamStatus.Ended, endedStatus(StreamStatus.Connecting))
    }

    private fun messages(bytes: ByteArray, count: Int): List<Pair<Int, ByteArray>> {
        val reader = RtmpChunkReader({ })
        val input = ByteArrayInputStream(bytes)
        return List(count) { reader.next(input) }
    }

    /**
     * INV-763: a message that starts with a shorter header reuses the stream's last one. Found on the Thor, 2026-11-03:
     * YouTube's second acknowledgement came as a type-3 chunk, was read as a header, and the stream ended "too large".
     */
    @Test fun aNextMessageWithAType3HeaderReusesTheLastOne() {
        val stream = ByteArrayOutputStream()
        chunk(stream, 2, 4, 3, byteArrayOf(0, 0, 1, 0))
        stream.write(0xC2); stream.write(byteArrayOf(0, 0, 2, 0))
        val got = messages(stream.toByteArray(), 2)
        assertEquals(listOf(3, 3), got.map { it.first })
        assertEquals(listOf(256, 512), got.map { java.nio.ByteBuffer.wrap(it.second).int })
    }

    @Test fun aNextMessageWithAType2HeaderReusesTheLengthAndType() {
        val stream = ByteArrayOutputStream()
        chunk(stream, 2, 4, 3, byteArrayOf(0, 0, 1, 0))
        stream.write(0x82); stream.write(0); stream.write(0); stream.write(10); stream.write(byteArrayOf(0, 0, 3, 0))
        val got = messages(stream.toByteArray(), 2)
        assertEquals(listOf(256, 768), got.map { java.nio.ByteBuffer.wrap(it.second).int })
    }

    @Test fun anExtendedTimestampIsReadOnTheHeaderAndOnItsContinuations() {
        val stream = ByteArrayOutputStream()
        val body = ByteArray(200) { it.toByte() }
        stream.write(3)
        stream.write(0xFF); stream.write(0xFF); stream.write(0xFF)
        stream.write(0); stream.write(0); stream.write(200)
        stream.write(20)
        stream.write(0); stream.write(0); stream.write(0); stream.write(0)
        stream.write(byteArrayOf(1, 0, 0, 0))
        stream.write(body, 0, 128)
        stream.write(0xC3); stream.write(byteArrayOf(1, 0, 0, 0))
        stream.write(body, 128, 72)
        val got = messages(stream.toByteArray(), 1).single()
        assertEquals(20, got.first)
        assertEquals(body.toList(), got.second.toList())
    }

    @Test fun aShorterHeaderWithNothingBeforeItIsRefused() {
        val stream = ByteArrayOutputStream()
        stream.write(0xC2); stream.write(byteArrayOf(0, 0, 1, 0))
        assertEquals("no earlier header", refused(stream.toByteArray()))
    }

    @Test fun validControlMessagesUpdateChunkSizeAndWindow() {
        var acked = 0L
        val reader = RtmpChunkReader({ acked = it })
        val stream = ByteArrayOutputStream()
        // Set Chunk Size = 256 (with reserved top bit set to confirm bit-31 masking).
        chunk(stream, 2, 4, 1, byteArrayOf(0x80.toByte(), 0x00, 0x01, 0x00))
        // Window Acknowledgement Size = 16.
        chunk(stream, 2, 4, 5, byteArrayOf(0x00, 0x00, 0x00, 0x10))
        // Follow-up 200-byte message arrives in a single chunk thanks to chunkSize = 256.
        val payload = ByteArray(200) { (it and 0xFF).toByte() }
        chunk(stream, 3, 200, 20, payload)

        val input = ByteArrayInputStream(stream.toByteArray())
        assertEquals(1, reader.next(input).first)
        assertEquals(5, reader.next(input).first)
        val (type, body) = reader.next(input)
        assertEquals(20, type)
        assertArrayEquals(payload, body)
        assertTrue("window acknowledgement triggered", acked >= 200L)
    }

    @Test fun malformedControlMessageLengthsAndZeroChunkSizeFailWithIoException() {
        for (len in listOf(0, 1, 2, 3, 5)) {
            val badChunk = ByteArrayOutputStream().also { chunk(it, 2, len, 1, ByteArray(len) { 1 }) }
            assertEquals("invalid chunk size", refused(badChunk.toByteArray()))

            val badWindow = ByteArrayOutputStream().also { chunk(it, 2, len, 5, ByteArray(len) { 1 }) }
            assertEquals("invalid window size", refused(badWindow.toByteArray()))
        }
        val zeroChunk = ByteArrayOutputStream().also { chunk(it, 2, 4, 1, byteArrayOf(0, 0, 0, 0)) }
        assertEquals("invalid chunk size", refused(zeroChunk.toByteArray()))
        val highBitZeroChunk = ByteArrayOutputStream().also { chunk(it, 2, 4, 1, byteArrayOf(0x80.toByte(), 0, 0, 0)) }
        assertEquals("invalid chunk size", refused(highBitZeroChunk.toByteArray()))
    }
}
