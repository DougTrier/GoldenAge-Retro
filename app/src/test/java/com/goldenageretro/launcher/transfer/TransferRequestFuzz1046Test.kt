/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Baseline 1046 (stress, no happy path): anything a computer on the network sends File Transfer is either one bounded
 * request or an IOException that ends the connection. Never another exception, never more bytes read than the head
 * bound plus the body that request is allowed, whatever the input.
 */
class TransferRequestFuzz1046Test {
    private class Counted(private val input: InputStream) : InputStream() {
        var count = 0L
        override fun read(): Int = input.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) count += it }
    }

    private val valid = "POST /upload?name=Game.gbc HTTP/1.1\r\nHost: device\r\nContent-Length: 5\r\n\r\nhello".toByteArray(Charsets.ISO_8859_1)
    private val headBound = 8 * 1024L

    /** One input: parsed or refused with IOException; any other outcome fails with the seed to replay it. */
    private fun probe(bytes: ByteArray, seed: Long, bodyLimit: Int = 64) {
        val input = Counted(ByteArrayInputStream(bytes))
        try {
            val request = Request.read(input, bodyLimit = { bodyLimit })
            if (request != null) assertTrue("seed $seed: body within its limit", request.body.size <= bodyLimit)
        } catch (_: IOException) {
        } catch (other: Throwable) {
            fail("seed $seed: ${other.javaClass.simpleName} (${other.message}) for ${bytes.size} bytes")
        }
        assertTrue("seed $seed: read ${input.count} bytes, past head bound plus body", input.count <= headBound + 1 + bodyLimit)
    }

    @Test fun randomBytesAreRefusedOrParsedNeverThrownOtherwise() {
        for (seed in 0L until 3_000L) {
            val random = Random(seed)
            probe(random.nextBytes(random.nextInt(0, 12_000)), seed)
        }
    }

    @Test fun mutatedRequestsAreRefusedOrParsedNeverThrownOtherwise() {
        val pieces = listOf("\r\n", "\r", "\n", ":", " ", "Content-Length: ", "-1", "99999999999", "2147483648", "+5", "0x10",
            "Transfer-Encoding: chunked", "HTTP/1.0", "HTTP/1.1", "\u0000", "ÿ", "?", "&", "=", "../", "%00", "Host: a")
        for (seed in 0L until 5_000L) {
            val random = Random(seed)
            val bytes = valid.toMutableList()
            repeat(random.nextInt(1, 8)) {
                when (random.nextInt(4)) {
                    0 -> if (bytes.isNotEmpty()) bytes.removeAt(random.nextInt(bytes.size))
                    1 -> bytes.add(random.nextInt(bytes.size + 1), random.nextInt(256).toByte())
                    2 -> bytes.addAll(random.nextInt(bytes.size + 1), pieces.random(random).toByteArray(Charsets.ISO_8859_1).toList())
                    else -> if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
                }
            }
            probe(bytes.toByteArray(), seed)
        }
    }

    @Test fun hostileShapesHaveTheirNamedOutcome() {
        fun refused(text: String) = try { Request.read(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)),
            bodyLimit = { 64 }); false } catch (_: IOException) { true }
        assertTrue("a head past its bound", refused("GET /" + "a".repeat(9_000) + " HTTP/1.1\r\n\r\n"))
        assertTrue("an endless head with no blank line", refused("GET / HTTP/1.1\r\n" + "X: y\r\n".repeat(2_000)))
        assertTrue("a negative length", refused("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"))
        assertTrue("a length past this request's limit", refused("POST / HTTP/1.1\r\nContent-Length: 65\r\n\r\n" + "x".repeat(65)))
        assertTrue("a length past Int", refused("POST / HTTP/1.1\r\nContent-Length: 2147483648\r\n\r\nGET / HTTP/1.1\r\n\r\n"))
        assertTrue("a signed length", refused("POST / HTTP/1.1\r\nContent-Length: +5\r\n\r\nhello"))
        assertTrue("an empty length", refused("POST / HTTP/1.1\r\nContent-Length: \r\n\r\n"))
        assertTrue("a list of lengths", refused("POST / HTTP/1.1\r\nContent-Length: 5, 5\r\n\r\nhello"))
        assertTrue("chunked", refused("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n"))
        assertTrue("a repeated header (request smuggling)", refused("POST / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 5\r\n\r\nx"))
        assertTrue("a body shorter than it says", refused("POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nshort"))
        assertTrue("HTTP/1.0", refused("GET / HTTP/1.0\r\n\r\n"))
        assertTrue("a header without a name", refused("GET / HTTP/1.1\r\n: x\r\n\r\n"))
        assertEquals("a clean end is no request", null, Request.read(ByteArrayInputStream(ByteArray(0))))
        assertEquals("hello", String(Request.read(ByteArrayInputStream(valid), bodyLimit = { 64 })!!.body))
    }
}
