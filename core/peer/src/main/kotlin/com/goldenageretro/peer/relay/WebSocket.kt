/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A relay broke the WebSocket rules; [code] is the RFC 6455 close code we answer with. [httpStatus] is the relay's HTTP
 * status when it refused the opening handshake.
 */
class WebSocketException(val code: Int, message: String, val httpStatus: Int? = null) :
    IOException(if (httpStatus != null) "$message (HTTP $httpStatus)" else message)

/**
 * A WebSocket client (RFC 6455) for talking to relays, text messages only (IMPLEMENTATION-BASELINE-61; INV-218, INV-225).
 *
 * - **TLS** from the platform with **hostname verification switched on explicitly** — a plain `SSLSocket` does not check
 *   the name, the classic Android man-in-the-middle mistake — and TLS 1.2 or later. `ws://` only to this device itself.
 * - **Everything bounded** (the 2026 undici, Bandit, hackney and websocket-driver failures): response headers,
 *   every frame's declared length before anything is allocated, fragments per message; lengths must use the shortest
 *   encoding; server frames must be unmasked with no reserved bits; control frames at most 125 bytes and never
 *   fragmented; text must be strict UTF-8. Any breach ends the connection with a [WebSocketException].
 * - A message over [MAX_MESSAGE] but within [MAX_SKIP] is read past in small pieces and counted in [skipped], never
 *   kept: one oversized event must not cost the whole relay connection.
 * - No extensions, subprotocols or redirects are accepted.
 *
 * [receive] runs on one thread; [sendText] and [close] may be called from any thread.
 */
class WebSocket private constructor(
    input: InputStream,
    private val output: OutputStream,
    private val closeable: Closeable,
    private val abortCloseable: Closeable,
) {
    sealed interface Message {
        data class Text(val text: String) : Message
        data class Closed(val code: Int, val reason: String) : Message
    }

    internal class OutboundFrame private constructor(val kind: Kind, val text: String?, private val bytes: ByteArray) {
        enum class Kind { TEXT, PING, PONG, CLOSE }
        val size: Int get() = bytes.size
        fun payload(): ByteArray = bytes.copyOf()
        val opcode: Int get() = when (kind) { Kind.TEXT -> 1; Kind.PING -> 9; Kind.PONG -> 10; Kind.CLOSE -> 8 }
        companion object {
            /** Bytes are supplied only by the writer's strict encoder; enforce the payload bound again at this seam. */
            fun text(value: String, bytes: ByteArray): OutboundFrame {
                require(bytes.size <= RelayWriter.MAX_FRAME_BYTES) { "owned text payload too large" }
                return OutboundFrame(Kind.TEXT, value, bytes.copyOf())
            }
            fun ping(bytes: ByteArray = ByteArray(0)) = control(Kind.PING, bytes)
            fun pong(bytes: ByteArray) = control(Kind.PONG, bytes)
            fun close(code: Int) = control(Kind.CLOSE, ByteBuffer.allocate(2).putShort(code.toShort()).array())
            private fun control(kind: Kind, bytes: ByteArray): OutboundFrame {
                require(bytes.size <= 125) { "control payload exceeds125bytes" }
                return OutboundFrame(kind, null, bytes.copyOf())
            }
        }
    }

    internal interface OwnedOutput {
        fun sendText(text: String)
        fun ping()
        fun pong(payload: ByteArray)
        fun requestClose(code: Int)
        fun abort()
    }

    /** Selected-only factory outcome; an opaque exception is never proof of transport cleanup. */
    sealed class SelectedConnectResult {
        class Ready(val socket: WebSocket) : SelectedConnectResult()
        class Failure(
            val original: Throwable,
            val rawCleanupKnown: Boolean,
            val wrapperCleanupKnown: Boolean,
            val rawCleanupFailure: Throwable? = null,
            val wrapperCleanupFailure: Throwable? = null,
            private val retainedRaw: Closeable? = null,
            private val retainedWrapper: Closeable? = null,
        ) : SelectedConnectResult() {
            val cleanupKnown: Boolean get() = rawCleanupKnown && wrapperCleanupKnown &&
                rawCleanupFailure == null && wrapperCleanupFailure == null && retainedResourceCount == 0
            val retainedResourceCount: Int get() = (if (retainedRaw == null) 0 else 1) + (if (retainedWrapper == null) 0 else 1)
        }
    }

    private val ownershipLock = Any()
    private var legacyUsed = false
    private var outputOwner: OwnedOutput? = null
    private var outputToken: Any? = null
    private var activeReads = 0
    private var activeWrites = 0
    private var disposing = false
    private var disposed = false
    private var rawAborted = false

    /** Claim once, before any post-handshake I/O; an owner is never detached back to legacy output. */
    internal fun claimOutput(owner: OwnedOutput): Any = synchronized(ownershipLock) {
        check(!legacyUsed && outputOwner == null && !disposing) { "WebSocket output already used or owned" }
        Any().also { outputToken = it; outputOwner = owner }
    }

    private fun beginIo(reader: Boolean = false): OwnedOutput? = synchronized(ownershipLock) {
        if (disposing) throw IOException("WebSocket transport disposed")
        if (outputOwner == null) legacyUsed = true
        if (reader) activeReads++
        outputOwner
    }

    private fun endRead() { synchronized(ownershipLock) { activeReads-- } }

    /** Only this socket's claimed writer may bypass the installed sink. */
    internal fun emitOwned(token: Any, frame: OutboundFrame) {
        synchronized(ownershipLock) {
            check(outputToken === token && !disposing) { "stale WebSocket output owner" }
            activeWrites++
        }
        try { writeFrame(frame.opcode, frame.payload()) }
        finally { synchronized(ownershipLock) { activeWrites-- } }
    }

    internal fun abortOwned(token: Any) {
        synchronized(ownershipLock) { check(outputToken === token) { "stale WebSocket output owner" } }
        closing = true
        abortCloseable.close()
        synchronized(ownershipLock) { rawAborted = true }
    }

    /** Called by the external connection owner only after raw abort and writer retirement. May block in TLS cleanup. */
    internal fun disposeOwned(token: Any): Boolean {
        synchronized(ownershipLock) {
            check(outputToken === token) { "stale WebSocket output owner" }
            if (disposed) return true
            if (!rawAborted || disposing || activeReads != 0 || activeWrites != 0) return false
            disposing = true // Seals every future read/emission before the wrapper callback begins.
        }
        closeable.close() // No frame, output monitor or queue recursion; exceptions retain their identity.
        synchronized(ownershipLock) { disposed = true }
        return true
    }

    private val input = BufferedInputStream(input, 16 * 1024)
    private val random = SecureRandom()
    @Volatile private var closing = false

    /** The next text message, or [Message.Closed] when the relay ends the connection. Pings are answered here. */
    fun receive(): Message {
        val owner = beginIo(reader = true)
        try {
            return receiveFrames(owner)
        } finally { endRead() }
    }

    private fun receiveFrames(owner: OwnedOutput?): Message {
        var parts: java.io.ByteArrayOutputStream? = null
        var fragments = 0
        var total = 0L
        var skipping = false
        while (true) {
            val b0 = read()
            val b1 = read()
            val fin = (b0 and 0x80) != 0
            if ((b0 and 0x70) != 0) fail(1002, "reserved bits set")
            if ((b1 and 0x80) != 0) fail(1002, "a server frame was masked")
            val opcode = b0 and 0x0f
            val length = when (val short = b1 and 0x7f) {
                126 -> ((read() shl 8) or read()).toLong().also { if (it < 126) fail(1002, "length not in its shortest form") }
                127 -> readLong().also {
                    if (it < 0) fail(1002, "length's top bit set")
                    if (it <= 0xffff) fail(1002, "length not in its shortest form")
                }
                else -> short.toLong()
            }
            if (opcode >= 8) {
                if (!fin || length > 125) fail(1002, "control frame fragmented or longer than 125 bytes")
                val payload = readFully(length.toInt())
                when (opcode) {
                    8 -> return closed(payload)
                    9 -> if (owner == null) writeFrame(10, payload) else owner.pong(payload)
                    10 -> { }
                    else -> fail(1002, "unknown control opcode $opcode")
                }
                continue
            }
            when (opcode) {
                0 -> if (parts == null) fail(1002, "continuation without a message")
                1 -> if (parts != null) fail(1002, "new message inside a fragmented one") else parts = java.io.ByteArrayOutputStream()
                2 -> fail(1003, "binary messages are not used")
                else -> fail(1002, "unknown opcode $opcode")
            }
            if (++fragments > MAX_FRAGMENTS) fail(1009, "more than $MAX_FRAGMENTS fragments")
            // Checked before reading: nothing is allocated for a declared length.
            if (length > MAX_SKIP - total) fail(1009, "message longer than $MAX_SKIP bytes")
            total += length
            // Too big to keep but small enough to pass over: read and discard in small pieces, keep the connection. A
            // relay may carry someone's huge event, and anyone who knows a topic can post one (found on the Flip 2).
            if (!skipping && total > MAX_MESSAGE) { skipping = true; parts.reset() }
            if (skipping) discard(length) else parts.write(readFully(length.toInt()))
            if (fin) {
                if (!skipping) return Message.Text(utf8(parts.toByteArray()))
                skipped++
                parts = null; fragments = 0; total = 0; skipping = false
            }
        }
    }

    /** Messages passed over because they were larger than [MAX_MESSAGE] (at most [MAX_SKIP]). */
    @Volatile var skipped = 0L
        private set

    private fun discard(n: Long) {
        val chunk = ByteArray(8 * 1024)
        var left = n
        while (left > 0) {
            val got = input.read(chunk, 0, minOf(chunk.size.toLong(), left).toInt())
            if (got < 0) throw EOFException("relay closed the connection")
            left -= got
        }
    }

    /** A ping; the relay's pong is read by [receive] like any frame, which keeps an idle but healthy connection alive. */
    fun ping() {
        val owner = beginIo()
        if (owner == null) writeFrame(9, ByteArray(0)) else owner.ping()
    }

    fun sendText(text: String) {
        val owner = beginIo()
        if (owner != null) { owner.sendText(text); return }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_MESSAGE) { "message of ${bytes.size} bytes" }
        writeFrame(1, bytes)
    }

    /** Sends a close frame (once) and closes the connection. */
    fun close(code: Int = 1000) {
        val owner = beginIo()
        if (owner != null) { owner.requestClose(code); return }
        if (!closing) {
            closing = true
            runCatching { writeFrame(8, ByteBuffer.allocate(2).putShort(code.toShort()).array()) }
        }
        runCatching { closeable.close() }
    }

    /** Abrupt retirement through the supplied raw owner; no graceful frame or acquisition of the output monitor. */
    fun abort() {
        val owner = beginIo()
        if (owner != null) { owner.abort(); return }
        closing = true
        abortCloseable.close()
    }

    private fun closed(payload: ByteArray): Message.Closed {
        if (payload.size == 1) fail(1002, "close frame of one byte")
        val code = if (payload.size >= 2) ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff) else 1005
        val reason = if (payload.size > 2) utf8(payload.copyOfRange(2, payload.size)) else ""
        close(if (payload.size >= 2) code else 1000)
        return Message.Closed(code, reason)
    }

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4).also(random::nextBytes)
        val header = ByteBuffer.allocate(14).put((0x80 or opcode).toByte())
        when {
            payload.size < 126 -> header.put((0x80 or payload.size).toByte())
            payload.size <= 0xffff -> header.put((0x80 or 126).toByte()).putShort(payload.size.toShort())
            else -> header.put((0x80 or 127).toByte()).putLong(payload.size.toLong())
        }
        header.put(mask)
        val masked = ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() }
        synchronized(output) {
            output.write(header.array(), 0, header.position())
            output.write(masked)
            output.flush()
        }
    }

    private fun read(): Int = input.read().also { if (it < 0) throw EOFException("relay closed the connection") }
    private fun readLong(): Long = ByteBuffer.wrap(readFully(8)).long
    private fun readFully(n: Int): ByteArray {
        val bytes = ByteArray(n)
        var done = 0
        while (done < n) {
            val got = input.read(bytes, done, n - done)
            if (got < 0) throw EOFException("relay closed the connection")
            done += got
        }
        return bytes
    }

    private fun fail(code: Int, why: String): Nothing {
        val owner = synchronized(ownershipLock) { outputOwner }
        if (owner == null) close(code) else owner.abort()
        throw WebSocketException(code, why)
    }

    private fun utf8(bytes: ByteArray): String = try {
        strictUtf8(bytes)
    } catch (_: CharacterCodingException) {
        fail(1007, "text is not valid UTF-8")
    }

    companion object {
        const val MAX_MESSAGE = 128 * 1024
        const val MAX_SKIP = 1024L * 1024
        const val MAX_FRAGMENTS = 64
        const val MAX_HEADERS = 8 * 1024
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** The Sec-WebSocket-Accept value a server must return for [key] (RFC 6455 §4.2.2). */
        fun accept(key: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.US_ASCII)))

        /** Decodes UTF-8 refusing anything malformed, including encoded lone surrogates. */
        fun strictUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()

        /** Literal loopback only for unencrypted `ws://`, avoiding DNS resolution/rebinding (GA-IND-003). */
        internal fun literalLoopbackAddress(host: String): InetAddress? = when (host.trim().lowercase()) {
            "127.0.0.1" -> InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            "::1", "[::1]" -> InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })
            else -> null
        }

        /** True when [address] is globally routable (rejects loopback, private, link-local, CGNAT, reserved). */
        fun isPublicRelayAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress) return false
            if (address is Inet4Address) {
                val b = address.address
                val first = b[0].toInt() and 0xff
                val second = b[1].toInt() and 0xff
                val third = b[2].toInt() and 0xff
                val fourth = b[3].toInt() and 0xff
                if (first == 0 || first == 127 || first >= 240) return false
                if (first == 100 && second in 64..127) return false // RFC 6598 CGNAT
                if (first == 168 && second == 63 && third == 129 && fourth == 16) return false // Azure WireServer
                if (first == 192 && second == 0 && (third == 0 || third == 2)) return false // RFC 6890 / TEST-NET-1
                if (first == 192 && second == 88 && third == 99) return false // RFC 7526 6to4 anycast
                if (first == 198 && (second == 18 || second == 19)) return false // RFC 2544 benchmark
                if (first == 198 && second == 51 && third == 100) return false // TEST-NET-2
                if (first == 203 && second == 0 && third == 113) return false // TEST-NET-3
            } else if (address is Inet6Address) {
                val b = address.address
                val first = b[0].toInt() and 0xff
                val second = b[1].toInt() and 0xff
                val third = b[2].toInt() and 0xff
                val fourth = b[3].toInt() and 0xff
                // IPv4-mapped (::ffff:0:0/96) and IPv4-compatible (::/96) IPv6: validate embedded IPv4 address.
                val mappedV4 = (0..9).all { b[it] == 0.toByte() } &&
                    (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff
                val compatV4 = (0..11).all { b[it] == 0.toByte() }
                if (mappedV4 || compatV4) {
                    val v4 = InetAddress.getByAddress(b.copyOfRange(12, 16))
                    return isPublicRelayAddress(v4)
                }
                // NAT64 well-known prefix (64:ff9b::/96) and 6to4 (2002::/16): refuse or validate embedded IPv4.
                if (first == 0x00 && second == 0x64 && third == 0xff && fourth == 0x9b &&
                    (4..11).all { b[it] == 0.toByte() }) return false
                if (first == 0x20 && second == 0x02) return false // 2002::/16 6to4
                // Restrict IPv6 strictly to IANA global unicast 2000::/3 (blocks fc00::/7, 100::/64, etc.).
                if ((first and 0xe0) != 0x20) return false
                if (first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8) return false // 2001:db8::/32
                if (first == 0x20 && second == 0x01 && (third and 0xfe) == 0x00) return false // 2001::/23 IETF special
                if (first == 0x3f && second == 0xff && (third and 0xf0) == 0x00) return false // 3fff::/20 doc
            }
            return true
        }

        internal fun isLiteralIpHost(host: String): Boolean {
            val bare = host.removePrefix("[").removeSuffix("]")
            if (bare.contains(':')) return true
            val parts = bare.split('.')
            return parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }
        }

        /** Resolves once and returns a validated pinned [InetAddress] so TCP connect cannot re-resolve (GA-IND-003). */
        internal fun resolveValidatedAddress(host: String, secure: Boolean, allowLocalLoopbackTls: Boolean = false): InetAddress {
            if (!secure) {
                return literalLoopbackAddress(host) ?: throw IOException("unencrypted relay refused")
            }
            val resolved = InetAddress.getAllByName(host)
            if (resolved.isEmpty()) throw IOException("no address for $host")
            val explicitLoopbackHost = allowLocalLoopbackTls &&
                (host.equals("localhost", ignoreCase = true) || literalLoopbackAddress(host) != null)
            val admitted = resolved.filter { isPublicRelayAddress(it) || (explicitLoopbackHost && it.isLoopbackAddress) }
            if (admitted.isEmpty()) throw IOException("non-public relay address refused")
            return admitted.firstOrNull { it is Inet4Address } ?: admitted.first()
        }

        /** Enforces TLS 1.2/1.3, HTTPS hostname verification, explicit SNI for DNS names, and post-handshake protocol check. */
        internal fun configureAndVerifyTls(tls: SSLSocket, host: String) {
            val allowed = tls.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            if (allowed.isEmpty()) throw SSLHandshakeException("TLS 1.2 or 1.3 required")
            tls.enabledProtocols = allowed
            // A plain SSLSocket checks the certificate chain but not that it names this host: ask for it, plus explicit SNI.
            tls.sslParameters = tls.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                if (!isLiteralIpHost(host)) {
                    serverNames = try {
                        listOf(SNIHostName(host))
                    } catch (bad: IllegalArgumentException) {
                        throw SSLHandshakeException("invalid SNI host").apply { initCause(bad) }
                    }
                }
            }
            tls.startHandshake()
            val negotiated = tls.session?.protocol
            if (negotiated != "TLSv1.2" && negotiated != "TLSv1.3") {
                throw SSLHandshakeException("negotiated TLS protocol refused: $negotiated")
            }
        }

        /**
         * Opens `wss://` (or `ws://` to literal loopback only) and completes the opening handshake within [timeoutMs].
         * After it, [receive] fails once nothing at all has arrived for [idleTimeoutMs], so a connection cut silently
         * along the way is noticed instead of waiting forever (the owner pings more often than that).
         */
        fun connect(uri: URI, timeoutMs: Int = 10_000, idleTimeoutMs: Int = 60_000): WebSocket {
            val host = uri.host ?: throw IOException("no host in $uri")
            val secure = when (uri.scheme) {
                "wss" -> true
                "ws" -> false
                else -> throw IOException("not a WebSocket address")
            }
            val pinned = resolveValidatedAddress(host, secure, allowLocalLoopbackTls = false)
            val port = if (uri.port == -1) (if (secure) 443 else 80) else uri.port
            val raw = Socket()
            try {
                raw.connect(InetSocketAddress(pinned, port), timeoutMs)
                raw.soTimeout = timeoutMs
                val socket = if (secure) {
                    val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
                    configureAndVerifyTls(tls, host)
                    tls
                } else raw
                val hostHeader = if (uri.port == -1) host else "$host:$port"
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                val ws = over(socket.getInputStream(), socket.getOutputStream(), hostHeader, path, socket, abortCloseable = raw)
                socket.soTimeout = idleTimeoutMs
                return ws
            } catch (e: Throwable) {
                // Every failed attempt closes its socket, whatever failed: nostr-tools leaked one per timed-out connect (#550).
                runCatching { raw.close() }
                throw e
            }
        }

        /**
         * Selected-only owned failed-connect cleanup. DNS/provider calls may still block: callers must observe
         * their connection thread, never infer cancellation/retirement from interruption or a raw-close attempt.
         * Uses pinned address resolution and strict TLS verification (GA-IND-003).
         */
        internal fun connectSelected(
            uri: URI,
            timeoutMs: Int = 10_000,
            idleTimeoutMs: Int = 60_000,
            allowLocalLoopbackTls: Boolean = false,
        ): SelectedConnectResult {
            var raw: Socket? = null
            var wrapper: SSLSocket? = null
            try {
                val host = uri.host ?: throw IOException("no host in selected endpoint")
                val secure = when (uri.scheme) {
                    "wss" -> true
                    "ws" -> false
                    else -> throw IOException("not a WebSocket address")
                }
                val pinned = resolveValidatedAddress(host, secure, allowLocalLoopbackTls = allowLocalLoopbackTls)
                val port = if (uri.port == -1) (if (secure) 443 else 80) else uri.port
                val transport = Socket()
                raw = transport
                transport.connect(InetSocketAddress(pinned, port), timeoutMs)
                transport.soTimeout = timeoutMs
                val socket = if (secure) {
                    val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(transport, host, port, true) as SSLSocket
                    wrapper = tls // Retain before any protocol/verification/handshake operation may fail.
                    configureAndVerifyTls(tls, host)
                    tls
                } else transport
                val hostHeader = if (uri.port == -1) host else "$host:$port"
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                val ws = over(socket.getInputStream(), socket.getOutputStream(), hostHeader, path, socket, abortCloseable = transport)
                socket.soTimeout = idleTimeoutMs
                return SelectedConnectResult.Ready(ws)
            } catch (original: Throwable) {
                return failedSelectedConnect(original, raw, wrapper)
            }
        }

        /** One failed selected attempt's owned cleanup, also exercised with controlled Closeables in unit tests. */
        internal fun failedSelectedConnect(original: Throwable, raw: Closeable?, wrapper: Closeable?): SelectedConnectResult.Failure {
            var rawFailure: Throwable? = null
            var wrapperFailure: Throwable? = null
            // Independent attempts, raw first. Never called by a UI/Stop callback or under a pool/queue monitor.
            try { raw?.close() } catch (problem: Throwable) { rawFailure = problem }
            try { wrapper?.close() } catch (problem: Throwable) { wrapperFailure = problem }
            return SelectedConnectResult.Failure(original, rawFailure == null, wrapperFailure == null,
                rawFailure, wrapperFailure, raw.takeIf { rawFailure != null }, wrapper.takeIf { wrapperFailure != null })
        }

        /** The opening handshake over already-connected streams (RFC 6455 §4.1). [key] is random except in tests. */
        fun over(input: InputStream, output: OutputStream, host: String, path: String, closeable: Closeable,
                 key: String = Base64.getEncoder().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))): WebSocket =
            over(input, output, host, path, closeable, key, closeable)

        /**
         * Layered transports supply their raw socket as [abortCloseable], independently of graceful [closeable].
         * The original overload keeps its signature and defaults abort ownership to [closeable].
         */
        fun over(input: InputStream, output: OutputStream, host: String, path: String, closeable: Closeable,
                 key: String = Base64.getEncoder().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes)),
                 abortCloseable: Closeable): WebSocket {
            fun safeToken(value: String, name: String) {
                if (value.isEmpty() || value.any { it.code <= 0x20 || it.code >= 0x7f }) {
                    throw WebSocketException(1002, "invalid $name")
                }
            }
            safeToken(host, "host")
            safeToken(path, "path")
            safeToken(key, "key")
            val request = "GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
            output.write(request.toByteArray(Charsets.US_ASCII))
            output.flush()
            val buffered = BufferedInputStream(input, 16 * 1024)
            val head = readHead(buffered)
            val lines = head.split("\r\n")
            val status = lines.first().split(" ")
            if (status.size < 2 || !status[0].startsWith("HTTP/1.1") || status[1] != "101") {
                // The status tells a busy relay (429, 503: try later) from a refusing one; the pool backs off on it.
                throw WebSocketException(1002, "relay did not switch protocols", httpStatus = status.getOrNull(1)?.toIntOrNull())
            }
            val headers = lines.drop(1).filter { it.isNotEmpty() }.map {
                val colon = it.indexOf(':')
                if (colon <= 0) throw WebSocketException(1002, "malformed header")
                it.substring(0, colon).trim().lowercase() to it.substring(colon + 1).trim()
            }
            fun one(name: String) = headers.filter { it.first == name }.map { it.second }.singleOrNull()
            if (!one("upgrade").equals("websocket", ignoreCase = true)) throw WebSocketException(1002, "no WebSocket upgrade")
            if (headers.none { it.first == "connection" && it.second.split(",").any { t -> t.trim().equals("upgrade", true) } })
                throw WebSocketException(1002, "no Connection: Upgrade")
            if (one("sec-websocket-accept") != accept(key)) throw WebSocketException(1002, "wrong Sec-WebSocket-Accept")
            if (headers.any { it.first == "sec-websocket-extensions" || it.first == "sec-websocket-protocol" })
                throw WebSocketException(1002, "extension or subprotocol not offered")
            return WebSocket(buffered, output, closeable, abortCloseable)
        }

        private fun readHead(input: InputStream): String {
            val bytes = java.io.ByteArrayOutputStream()
            var tail = 0
            while (true) {
                val b = input.read()
                if (b < 0) throw EOFException("relay closed during the handshake")
                if (bytes.size() >= MAX_HEADERS) throw WebSocketException(1009, "response headers too long")
                bytes.write(b)
                tail = (tail shl 8) or b
                if (tail == 0x0d0a0d0a) break
            }
            return try {
                Charsets.US_ASCII.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                throw WebSocketException(1002, "response headers are not ASCII")
            }
        }

    }
}
