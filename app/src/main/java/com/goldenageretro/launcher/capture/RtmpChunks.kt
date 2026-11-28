/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Sends RTMP messages as chunks of the agreed size: a type-0 header, then type-3 continuations. One whole message at a
 * time (baseline 1096): the reader's ping answers and acknowledgements share this connection with the media, and a
 * message written in the middle of another one corrupts the stream.
 */
internal class RtmpChunkWriter(private val out: OutputStream) {
    @Volatile var chunkSize = 128

    @Synchronized
    fun send(cs: Int, type: Int, ms: Int, stream: Int, body: ByteArray) {
        val stamp = ms.coerceIn(0, 0xFFFFFF)
        out.write(cs and 0x3F)
        out.write(stamp shr 16); out.write(stamp shr 8); out.write(stamp)
        out.write(body.size shr 16); out.write(body.size shr 8); out.write(body.size)
        out.write(type)
        out.write(stream); out.write(stream shr 8); out.write(stream shr 16); out.write(stream shr 24)
        var at = 0
        while (at < body.size) {
            if (at > 0) out.write(0xC0 or (cs and 0x3F))
            val n = minOf(chunkSize, body.size - at)
            out.write(body, at, n)
            at += n
        }
        out.flush()
    }
}

/**
 * Reassembles a server's chunks into whole messages, within bounds the server cannot raise (baseline 1096): at most
 * [MAX_OPEN] messages unfinished at once and [MAX_BUFFERED] bytes held across them, each message at most
 * [MAX_MESSAGE]; and, while [deadline] is set, nothing read after it. Without these, a server opening thousands of chunk
 * streams of never-finished messages ran the launcher out of memory. [acknowledge] hears the bytes received whenever
 * the server's acknowledgement window has passed.
 *
 * Each chunk stream keeps its last header after a message completes, because a server starts its next message there
 * with a shorter header that reuses the length and type (type 2) or everything (type 3); a 3-byte timestamp of
 * 0xFFFFFF is followed by a 4-byte extended one, on that stream's type-3 chunks too (INV-763: on the Thor, 2026-11-03,
 * YouTube's repeated acknowledgements were read as headers and the stream ended "too large").
 */
internal class RtmpChunkReader(private val acknowledge: (Long) -> Unit, private val clock: () -> Long = System::nanoTime) {
    var chunkSize = 128
        private set
    /** While connecting: the [clock] value after which reading refuses; null once publishing. */
    @Volatile var deadline: Long? = null
    private val partial = HashMap<Int, Pair<IntArray, ByteArrayOutputStream>>()
    /** Each chunk stream's last header: length, type, and 1 when its timestamp is extended (INV-763). */
    private val headers = HashMap<Int, IntArray>()
    private var buffered = 0L
    private var acked = 0L
    private var received = 0L
    private var window = 2_500_000L

    /** One whole message: its type and body. */
    fun next(input: InputStream): Pair<Int, ByteArray> {
        while (true) {
            val first = read(input)
            val fmt = first shr 6
            var cs = first and 0x3F
            if (cs == 0) cs = 64 + read(input) else if (cs == 1) cs = 64 + read(input) + read(input) * 256
            val prior = partial[cs]
            if (prior == null && partial.size >= MAX_OPEN) throw IOException("too many unfinished messages")
            val known = headers[cs]
            if (known == null && headers.size >= MAX_STREAMS) throw IOException("too many chunk streams")
            // A shorter header needs one this stream already set: there is nothing to reuse otherwise.
            if (known == null && fmt >= 2) throw IOException("no earlier header")
            val header = known ?: IntArray(3).also { headers[cs] = it }
            var extended = header[2] == 1
            if (fmt <= 2) {
                val stamp = readFully(input, 3)
                extended = stamp.all { it == 0xFF.toByte() }
                header[2] = if (extended) 1 else 0
            }
            if (fmt <= 1) {
                val b = readFully(input, 4)
                header[0] = ((b[0].toInt() and 0xFF) shl 16) or ((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF)
                header[1] = b[3].toInt() and 0xFF
                if (header[0] > MAX_MESSAGE) throw IOException("too large")
            }
            if (fmt == 0) readFully(input, 4)
            if (extended) readFully(input, 4)
            val buffer = prior?.second ?: ByteArrayOutputStream()
            val need = minOf(chunkSize, header[0] - buffer.size()).coerceAtLeast(0)
            if (buffered + need > MAX_BUFFERED) throw IOException("too much unfinished")
            buffer.write(readFully(input, need))
            buffered += need
            received += need + 1
            if (received - acked > window) { acked = received; acknowledge(received) }
            if (buffer.size() >= header[0]) {
                partial.remove(cs)
                buffered -= buffer.size()
                val body = buffer.toByteArray()
                when (header[1]) {
                    1 -> {
                        if (body.size != 4) throw IOException("invalid chunk size")
                        val requested = ByteBuffer.wrap(body).int and 0x7FFF_FFFF
                        if (requested <= 0) throw IOException("invalid chunk size")
                        chunkSize = requested.coerceAtMost(MAX_MESSAGE)
                    }
                    5 -> {
                        if (body.size != 4) throw IOException("invalid window size")
                        window = (ByteBuffer.wrap(body).int.toLong() and 0xFFFFFFFFL).coerceAtLeast(1)
                    }
                }
                return header[1] to body
            }
            partial[cs] = header to buffer
        }
    }

    fun read(input: InputStream): Int {
        inTime()
        return input.read().also { if (it < 0) throw IOException("closed") }
    }

    fun readFully(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var at = 0
        while (at < n) {
            inTime()
            val r = input.read(out, at, n - at)
            if (r < 0) throw IOException("closed")
            at += r
        }
        return out
    }

    private fun inTime() {
        val until = deadline ?: return
        if (clock() - until > 0) throw IOException("connecting took too long")
    }

    companion object {
        const val MAX_MESSAGE = 1 shl 20
        /** Command answers and control messages; a server needs few unfinished at once. */
        const val MAX_OPEN = 8
        /** Chunk streams whose header is remembered; a server uses a handful (INV-763). */
        const val MAX_STREAMS = 64
        const val MAX_BUFFERED = 4L shl 20
    }
}

/** A stream that ended: Failed stays Failed, so a closing stream never reports a failure as an ordinary end (CAP-09). */
internal fun endedStatus(current: StreamStatus): StreamStatus =
    if (current == StreamStatus.Failed) StreamStatus.Failed else StreamStatus.Ended
