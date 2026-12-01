/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.WebSocket
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small real Nostr relay on this machine for tests (IMPLEMENTATION-BASELINE-63): WebSocket over a loopback socket,
 * NIP-01 REQ / EVENT / CLOSE / OK / EOSE, and ways to misbehave on purpose. Test harness only.
 * Every helper thread catches its own exceptions: on Android an uncaught one kills the test process.
 */
class TestRelay(
    private val mode: Mode = Mode.NORMAL,
    private val answerDelayMs: Long = 0,
    private val dropAfterMs: Long = 100,
    private val ignoreFilters: Boolean = false,
    /** Raw messages sent in answer to a REQ (given its subscription id) before the relay's real answer. */
    private val spamBeforeAnswer: ((String) -> List<String>)? = null,
    /** A fixed port, for a relay that must come up where a client is already trying to connect; 0 picks any. */
    port: Int = 0,
    /** Test-only bounded observation after this REQ has materialized its stored replay. */
    private val afterStoredSnapshot: ((String) -> Unit)? = null,
    /** Test-only barrier after the request arrived but before a successful upgrade. */
    private val beforeUpgrade: (() -> Unit)? = null,
) : Closeable {
    enum class Mode { NORMAL, BUSY, DROP, SILENT, MUTE }

    private val server = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
    val uri: URI get() = URI("ws://127.0.0.1:${server.localPort}/")
    val connections = AtomicInteger()
    val eventAttempts = AtomicInteger()
    @Volatile var eventRefusal: String? = null
    val clientClosedSockets = AtomicInteger()
    val closeRequests = CopyOnWriteArrayList<String>()
    /** REQ ids observed on real sockets, including reconnect replay. */
    val requests = CopyOnWriteArrayList<String>()
    val pongReplies = AtomicInteger()
    val clientPingFrames = AtomicInteger()
    val clientCloseFrames = AtomicInteger()
    private val ownedThreads = CopyOnWriteArrayList<Thread>()
    val stored = CopyOnWriteArrayList<Map<*, *>>()
    private val live = CopyOnWriteArrayList<Conn>()
    @Volatile private var open = true
    val liveConnections: Int get() = live.size

    init {
        Thread {
            while (open) {
                val s = try { server.accept() } catch (_: Exception) { break }
                connections.incrementAndGet()
                Thread { runCatching { serve(s) }; runCatching { s.close() } }.apply { isDaemon = true; ownedThreads += this; start() }
            }
        }.apply { isDaemon = true; ownedThreads += this; start() }
    }

    /** Ends every open connection, as a relay restart would. */
    fun dropAll() = live.forEach { runCatching { it.socket.close() } }

    /** Ends one subscription while leaving its WebSocket healthy and answering pings (NIP-01 CLOSED). */
    fun endSubscription(subscription: String, reason: String = "error: temporary subscription failure") = live.forEach {
        runCatching {
            it.subs.remove(subscription)
            it.send(listOf("CLOSED", subscription, reason))
        }
    }

    /** Deliberately ignores subscription/filter admission, to test an untrusted relay's unsolicited EVENT. */
    fun unsolicited(subscription: String, event: Map<*, *>) = live.forEach {
        runCatching { it.send(listOf("EVENT", subscription, event)) }
    }

    /** Client PONG proves its read loop passed every preceding server frame on that socket. */
    fun pingClients() = live.forEach { runCatching { it.ping() } }

    override fun close() { open = false; runCatching { server.close() }; dropAll() }

    /** Observe this fixture's accept thread first, then all workers; no new worker can appear after accept retires. */
    fun awaitOwnedThreads(timeoutMillis: Long = 2_000): Boolean {
        require(timeoutMillis in 0..2_000)
        val started = System.nanoTime()
        val budget = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun joinOwned(thread: Thread): Boolean {
            if (thread === Thread.currentThread()) return false
            while (thread.isAlive) {
                val left = budget - (System.nanoTime() - started)
                if (left <= 0) return false
                thread.join(left / 1_000_000, (left % 1_000_000).toInt())
            }
            return true
        }
        if (!joinOwned(ownedThreads.first())) return false
        // Snapshot only after accept retired: its final worker is now included.
        return ownedThreads.drop(1).all(::joinOwned)
    }

    /** Valid peer Close for selected-owned response/retirement tests. */
    fun closeClients(code: Int = 1000) = live.forEach { runCatching { it.closeFrame(code) } }

    private class Conn(val socket: Socket) {
        val out: OutputStream = socket.getOutputStream()
        val subs = java.util.concurrent.ConcurrentHashMap<String, Map<String, Any?>>()
        fun send(value: Any?) = synchronized(out) {
            val payload = Json.write(value).toByteArray()
            val b = ByteBuffer.allocate(10 + payload.size).put(0x81.toByte())
            when {
                payload.size < 126 -> b.put(payload.size.toByte())
                payload.size <= 0xffff -> b.put(126.toByte()).putShort(payload.size.toShort())
                else -> b.put(127.toByte()).putLong(payload.size.toLong())
            }
            out.write(b.array(), 0, b.position()); out.write(payload); out.flush()
        }
        fun ping() = synchronized(out) { out.write(byteArrayOf(0x89.toByte(), 0)); out.flush() }
        fun pong() = synchronized(out) { out.write(byteArrayOf(0x8a.toByte(), 0)); out.flush() }
        fun closeFrame(code: Int) = synchronized(out) {
            out.write(byteArrayOf(0x88.toByte(), 2, (code ushr 8).toByte(), code.toByte())); out.flush()
        }

        /** Any text, JSON or not, as one text frame. */
        fun sendRaw(text: String) = synchronized(out) {
            val payload = text.toByteArray()
            val b = ByteBuffer.allocate(10).put(0x81.toByte())
            when {
                payload.size < 126 -> b.put(payload.size.toByte())
                payload.size <= 0xffff -> b.put(126.toByte()).putShort(payload.size.toShort())
                else -> b.put(127.toByte()).putLong(payload.size.toLong())
            }
            out.write(b.array(), 0, b.position()); out.write(payload); out.flush()
        }
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0) { clientClosedSockets.incrementAndGet(); return }
            head.append(c.toChar())
        }
        when (mode) {
            Mode.BUSY -> { s.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
            Mode.SILENT -> {
                // Never answer; count the client closing its socket when it gives up (read ends at -1).
                while (input.read() >= 0) { }
                clientClosedSockets.incrementAndGet()
                return
            }
            else -> {}
        }
        beforeUpgrade?.invoke()
        val key = head.lines().first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(":").trim()
        s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${WebSocket.accept(key)}\r\n\r\n").toByteArray())
        if (mode == Mode.DROP) { Thread.sleep(dropAfterMs); return }
        val conn = Conn(s)
        live += conn
        try {
            while (open) {
                val (opcode, payload) = readFrame(input) ?: return
                if (mode == Mode.MUTE) continue
                when (opcode) {
                    8 -> { clientCloseFrames.incrementAndGet(); return }
                    9 -> { clientPingFrames.incrementAndGet(); conn.pong() }
                    10 -> pongReplies.incrementAndGet()
                    1 -> handle(conn, String(payload))
                }
            }
        } finally { live -= conn }
    }

    private fun handle(conn: Conn, text: String) {
        val m = Json.parse(text) as List<*>
        when (m[0]) {
            "REQ" -> {
                val id = m[1] as String
                requests += id
                // Json.parse gives every JSON object as a map with String keys.
                @Suppress("UNCHECKED_CAST") val filter = m[2] as Map<String, Any?>
                if (answerDelayMs > 0) Thread.sleep(answerDelayMs)
                spamBeforeAnswer?.invoke(id)?.forEach { conn.sendRaw(it) }
                synchronized(conn.out) {
                    conn.subs[id] = filter
                    val replay = stored.filter { ignoreFilters || fits(filter, it) }
                    afterStoredSnapshot?.invoke(id)
                    replay.forEach { conn.send(listOf("EVENT", id, it)) }
                    conn.send(listOf("EOSE", id))
                }
            }
            "CLOSE" -> { closeRequests += m[1] as String; conn.subs.remove(m[1]) }
            "EVENT" -> {
                val e = m[1] as Map<*, *>
                eventAttempts.incrementAndGet()
                eventRefusal?.let { reason -> conn.send(listOf("OK", e["id"], false, reason)); return }
                stored += e
                val recipients = buildList<Pair<Conn, String>> {
                    live.forEach { c -> c.subs.forEach { (id, f) ->
                        if (ignoreFilters || fits(f, e)) add(c to id)
                    } }
                }
                conn.send(listOf("OK", e["id"], true, ""))
                recipients.forEach { (c, id) -> runCatching { c.send(listOf("EVENT", id, e)) } }
            }
        }
    }

    private fun fits(filter: Map<String, Any?>, raw: Map<*, *>) = NostrEvent.parse(raw)?.let { RelayPool.matches(filter, it) } ?: true

    private fun readFrame(input: InputStream): Pair<Int, ByteArray>? {
        val b0 = input.read(); val b1 = input.read()
        if (b0 < 0 || b1 < 0) return null
        var len = (b1 and 0x7f).toLong()
        if (len == 126L) len = ((input.read() shl 8) or input.read()).toLong()
        else if (len == 127L) len = ByteBuffer.wrap(readN(input, 8) ?: return null).long
        val mask = readN(input, 4) ?: return null
        val body = readN(input, len.toInt()) ?: return null
        return (b0 and 0x0f) to ByteArray(body.size) { (body[it].toInt() xor mask[it and 3].toInt()).toByte() }
    }

    private fun readN(input: InputStream, n: Int): ByteArray? {
        val b = ByteArray(n); var done = 0
        while (done < n) { val got = input.read(b, done, n - done); if (got < 0) return null; done += got }
        return b
    }
}
