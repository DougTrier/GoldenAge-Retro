/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** The server broke HTTP/1.1 framing or a header bound. Its message is fixed text, never received bytes. */
class HttpProtocolException internal constructor(message: String) : IOException(message)

/** A response body larger than its cap: refused whole, never truncated into an answer (INV-48). */
class BodyTooLargeException internal constructor() : IOException("Response is larger than its limit")

/** The request's total deadline passed, however slowly the bytes were trickling in. */
class DeadlineException internal constructor() : IOException("Request deadline passed")

/** A total deadline on [clock] (nanoseconds), checked before every read. */
internal class Deadline(private val clock: () -> Long, private val endNanos: Long) {
    /** Milliseconds left, at least 1; throws [DeadlineException] once none are. */
    fun remainingMillis(): Int {
        val left = (endNanos - clock()) / NANOS_PER_MILLI
        if (left <= 0) throw DeadlineException()
        return left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * Buffered reading of one response under a [deadline]: before every read of [source] the socket's read timeout is
 * lowered to what is left ([timeout]), so neither one slow read nor a trickle of single bytes outlives the request.
 * A source that answers a bulk read with no bytes is asked for one byte, so it makes progress or ends.
 */
internal class WireInput(private val source: InputStream, private val deadline: Deadline, private val readTimeoutMs: Int,
    private val timeout: (Int) -> Unit) {
    private val buffer = ByteArray(BUFFER)
    private val piece = ByteArray(BUFFER)
    private var position = 0
    private var limit = 0

    /** One byte, or -1 at the end of the stream. */
    fun read(): Int = if (position < limit || fill()) buffer[position++].toInt() and 0xff else -1

    /**
     * Hands up to [length] bytes to [sink] as one piece starting at index 0; -1 at the end of the stream. The piece is
     * a copy that is reused once [sink] returns, so a sink can neither keep nor see the reader's own buffer.
     */
    fun read(length: Int, sink: (ByteArray, Int) -> Unit): Int {
        if (position == limit && !fill()) return -1
        val count = minOf(length, limit - position)
        buffer.copyInto(piece, 0, position, position + count)
        position += count
        sink(piece, count)
        return count
    }

    private fun fill(): Boolean {
        timeout(minOf(readTimeoutMs, deadline.remainingMillis()))
        var count = source.read(buffer, 0, buffer.size)
        if (count == 0) {
            val one = source.read()
            if (one >= 0) buffer[0] = one.toByte()
            count = if (one < 0) -1 else 1
        }
        if (count < 0) return false
        position = 0
        limit = count
        return true
    }

    private companion object {
        const val BUFFER = 16 * 1024
    }
}

/** A response's status and header fields (names lower-cased, values with surrounding blanks removed). */
internal class Head(val status: Int, val headers: List<Pair<String, String>>) {
    /** Every value of the field [name] (lower case). */
    fun values(name: String): List<String> = headers.filter { it.first == name }.map { it.second }
}

/**
 * HTTP/1.1 as this client speaks it (RFC 9112; IMPLEMENTATION-BASELINE-492): one GET per connection, `Connection:
 * close`, identity coding only, and a strict, bounded reader. Lines end in CRLF only; at most [MAX_HEADERS] fields and
 * [MAX_HEAD_BYTES] bytes of head; no folded lines, blank-before-colon names or control characters; a Content-Length is
 * digits only and checked against the cap before any body byte is read; Transfer-Encoding is `chunked` alone and never
 * together with a length; chunk sizes are at most eight significant hex digits on a bounded line (no silent truncation,
 * hyper's CVE-2021-32714), and their running total is held to the cap.
 *
 * A body has one reader, [streamBody], whether it is held in memory ([readBody]) or passed on in pieces as it arrives
 * (IMPLEMENTATION-BASELINE-495): the same framing, the same running total and the same cap, checked before any byte
 * reaches the caller, so a streamed body is never more than its cap either.
 */
internal object HttpWire {
    const val MAX_HEADERS = 100
    const val MAX_HEAD_BYTES = 32 * 1024
    const val MAX_CHUNK_LINE = 1_024

    /** The longest Location value kept; GitHub's signed asset addresses measured 926 characters (baseline 495). */
    const val MAX_LOCATION = 2_048
    private const val MAX_AGENT = 256
    private const val MAX_INTERIM = 4
    private const val MAX_CHUNK_DIGITS = 8
    private const val MAX_LENGTH_DIGITS = 18
    private const val INITIAL_BODY = 64 * 1024
    private const val HEX = 16
    private const val CR = '\r'.code
    private const val LF = '\n'.code
    private const val STATUS_START = 9
    private const val STATUS_END = 12
    private const val INTERIM = 100
    private const val SWITCHING = 101
    private const val FINAL = 200
    private const val NO_CONTENT = 204
    private const val NOT_MODIFIED = 304
    private const val LAST_STATUS = 599

    /**
     * The request bytes. [credentialLine] is a complete header line or null. With [body] it is a POST carrying the
     * body's type and exact length, and [header] is one more checked line (baseline 1087); without either, the GET is
     * byte for byte as before. The caller clears the result after use.
     */
    fun request(target: HttpsTarget, userAgent: String, credentialLine: ByteArray?,
        header: Pair<String, String>? = null, body: HttpsBody? = null): ByteArray {
        val method = if (body == null) "GET" else "POST"
        val extra = header?.let { (name, value) -> "$name: $value\r\n" }.orEmpty()
        val framing = body?.let { "Content-Type: ${it.contentType}\r\nContent-Length: ${it.bytes.size}\r\n" }.orEmpty()
        val head = ("$method ${target.requestTarget} HTTP/1.1\r\nHost: ${target.authority}\r\nUser-Agent: $userAgent\r\n" +
            "Accept: */*\r\nAccept-Encoding: identity\r\nConnection: close\r\n$extra$framing").toByteArray(Charsets.US_ASCII)
        val credential = credentialLine ?: ByteArray(0)
        val content = body?.bytes ?: ByteArray(0)
        val out = ByteArray(head.size + credential.size + 2 + content.size)
        head.copyInto(out)
        credential.copyInto(out, head.size)
        out[head.size + credential.size] = CR.toByte()
        out[head.size + credential.size + 1] = LF.toByte()
        content.copyInto(out, head.size + credential.size + 2)
        return out
    }

    /**
     * An extra header is a token name, never one this client writes itself, with one printable line of value; a body
     * is at most [MAX_BODY] bytes with a plain media type. Anything else is refused before a connection (baseline 1087).
     */
    fun validExtras(header: Pair<String, String>?, body: HttpsBody?): Boolean {
        if (header != null) {
            val (name, value) = header
            if (!HEADER_NAME.matches(name) || name.lowercase() in OWN_HEADERS) return false
            if (value.isEmpty() || value.length > MAX_AGENT || value.any { it.code !in 0x20..0x7e }) return false
        }
        if (body != null && (body.bytes.size > MAX_BODY || !MEDIA_TYPE.matches(body.contentType))) return false
        return true
    }

    /** The largest request body: a form or a short query, never an upload. */
    const val MAX_BODY = 16 * 1024
    private val HEADER_NAME = Regex("[A-Za-z][A-Za-z0-9-]{0,63}")
    private val MEDIA_TYPE = Regex("[a-z]+/[a-z0-9.+-]+(; ?charset=utf-8)?")
    private val OWN_HEADERS = setOf("host", "user-agent", "accept", "accept-encoding", "connection", "content-type",
        "content-length", "transfer-encoding", "authorization", "cookie", "proxy-authorization")

    /** A user agent is printable ASCII on one line. */
    fun validAgent(agent: String): Boolean = agent.length in 1..MAX_AGENT && agent.all { it.code in 0x20..0x7e }

    /** The final status and fields. Interim 1xx answers are skipped within the same head budget; 101 is refused. */
    fun readHead(input: WireInput): Head {
        val budget = intArrayOf(MAX_HEAD_BYTES)
        repeat(MAX_INTERIM + 1) {
            val status = status(line(input, budget, "no status line"))
            val headers = fields(input, budget)
            if (status == SWITCHING) throw HttpProtocolException("unexpected protocol switch")
            if (status >= FINAL) return Head(status, headers)
        }
        throw HttpProtocolException("too many interim responses")
    }

    /** The whole body framed as [head] says, refused if it is longer than [cap] bytes. */
    fun readBody(input: WireInput, head: Head, cap: Int): ByteArray {
        require(cap > 0) { "A body cap is positive" }
        val out = ByteArrayOutputStream(minOf(cap, INITIAL_BODY))
        streamBody(input, head, cap.toLong()) { bytes, count -> out.write(bytes, 0, count) }
        return out.toByteArray()
    }

    /**
     * The body framed as [head] says, handed to [sink] in pieces as it arrives, and its length. A body longer than [cap]
     * bytes is refused with [BodyTooLargeException]: a declared length before any byte is read, a chunk before its bytes
     * are, and anything else before the piece that would pass the cap reaches [sink]. Whatever [sink] received before a
     * failure is not a body, and an [IOException] [sink] throws ends the reading as itself.
     */
    fun streamBody(input: WireInput, head: Head, cap: Long, sink: (ByteArray, Int) -> Unit): Long {
        require(cap > 0) { "A body cap is positive" }
        if (head.status == NO_CONTENT || head.status == NOT_MODIFIED) return 0
        if (head.values("content-encoding").any { !it.equals("identity", ignoreCase = true) }) {
            throw HttpProtocolException("content coding that was not asked for")
        }
        val codings = head.values("transfer-encoding")
        val lengths = head.values("content-length")
        if (codings.isNotEmpty() && lengths.isNotEmpty()) throw HttpProtocolException("both a length and a transfer coding")
        val body = Body(input, cap, sink)
        when {
            codings.isNotEmpty() -> chunked(input, codings, body)
            lengths.isNotEmpty() -> {
                val length = contentLength(lengths)
                // Checked before a single body byte is read or a buffer is sized from it.
                if (length > cap) throw BodyTooLargeException()
                body.copy(length, allowEnd = false)
            }
            else -> body.copy(cap + 1, allowEnd = true)
        }
        return body.total
    }

    /**
     * The Location field when it is exactly one value of visible ASCII (no space or control) and at most
     * [MAX_LOCATION] characters, or null. Only its bounds are judged here; where it points is the caller's to judge.
     */
    fun location(head: Head): String? {
        val value = head.values("location").singleOrNull() ?: return null
        return value.takeIf { text -> text.length in 1..MAX_LOCATION && text.all { it.code in 0x21..0x7e } }
    }

    private fun contentLength(values: List<String>): Long {
        val text = values.singleOrNull() ?: throw HttpProtocolException("more than one Content-Length")
        if (text.isEmpty() || text.length > MAX_LENGTH_DIGITS || text.any { it !in '0'..'9' }) {
            throw HttpProtocolException("malformed Content-Length")
        }
        return text.toLong()
    }

    private fun chunked(input: WireInput, codings: List<String>, body: Body) {
        if (codings.size != 1 || !codings[0].equals("chunked", ignoreCase = true)) {
            throw HttpProtocolException("unsupported transfer coding")
        }
        while (true) {
            val size = chunkSize(line(input, intArrayOf(MAX_CHUNK_LINE), "chunk ended early"))
            if (size == 0L) {
                fields(input, intArrayOf(MAX_HEAD_BYTES)) // Trailer fields: read within bounds, never used.
                return
            }
            if (body.total + size > body.cap) throw BodyTooLargeException()
            body.copy(size, allowEnd = false)
            if (line(input, intArrayOf(2), "chunk ended early").isNotEmpty()) throw HttpProtocolException("chunk overran its size")
        }
    }

    private fun chunkSize(text: String): Long {
        val digits = text.substringBefore(';').trim(' ', '\t')
        val significant = digits.trimStart('0')
        if (digits.isEmpty() || significant.length > MAX_CHUNK_DIGITS || digits.any { Character.digit(it, HEX) < 0 }) {
            throw HttpProtocolException("malformed chunk size")
        }
        return if (significant.isEmpty()) 0 else significant.toLong(HEX)
    }

    /** One body's running [total], held to [cap] before any piece reaches [sink]. */
    private class Body(private val input: WireInput, val cap: Long, private val sink: (ByteArray, Int) -> Unit) {
        var total = 0L
            private set

        /** Passes on [count] bytes (or to the end, when [allowEnd]), refusing the piece that would take [total] past [cap]. */
        fun copy(count: Long, allowEnd: Boolean) {
            var left = count
            while (left > 0) {
                // At most one byte past the cap is ever taken from the reader, and the piece holding it is refused whole.
                val want = minOf(left, cap + 1 - total).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val read = input.read(want) { bytes, length ->
                    if (total + length > cap) throw BodyTooLargeException()
                    total += length
                    sink(bytes, length)
                }
                if (read < 0) {
                    if (allowEnd) return
                    throw HttpProtocolException("body ended early")
                }
                left -= read
            }
        }
    }

    private fun status(line: String): Int {
        val digits = line.length >= STATUS_END && line.substring(STATUS_START, STATUS_END).all { it in '0'..'9' }
        val valid = digits && (line.startsWith("HTTP/1.1 ") || line.startsWith("HTTP/1.0 ")) &&
            (line.length == STATUS_END || line[STATUS_END] == ' ')
        val status = if (valid) line.substring(STATUS_START, STATUS_END).toInt() else 0
        if (status !in INTERIM..LAST_STATUS) throw HttpProtocolException("malformed status line")
        return status
    }

    private fun fields(input: WireInput, budget: IntArray): List<Pair<String, String>> {
        val fields = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = line(input, budget, "head ended early")
            if (line.isEmpty()) return fields
            if (fields.size == MAX_HEADERS) throw HttpProtocolException("too many header fields")
            val colon = line.indexOf(':')
            val name = if (colon > 0) line.substring(0, colon) else ""
            // Folded lines and blanks before the colon are how smuggled fields hide (RFC 9112 §5.1-5.2).
            if (name.isEmpty() || name.any { !token(it) }) throw HttpProtocolException("malformed header field")
            val value = line.substring(colon + 1).trim(' ', '\t')
            if (value.any { (it.code < 0x20 && it != '\t') || it.code == 0x7f }) throw HttpProtocolException("control in header value")
            fields += name.lowercase() to value
        }
    }

    private fun token(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "!#$%&'*+-.^_`|~"

    /** One CRLF-terminated line as ISO-8859-1, charged to [budget]; a bare CR or LF, or running out of budget, is refused. */
    private fun line(input: WireInput, budget: IntArray, early: String): String {
        val bytes = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) throw HttpProtocolException(early)
            if (--budget[0] < 0) throw HttpProtocolException("line larger than its limit")
            when (b) {
                LF -> throw HttpProtocolException("bare line feed")
                CR -> {
                    if (input.read() != LF) throw HttpProtocolException("bare carriage return")
                    budget[0]--
                    return bytes.toString()
                }
                else -> bytes.append(b.toChar())
            }
        }
    }
}
