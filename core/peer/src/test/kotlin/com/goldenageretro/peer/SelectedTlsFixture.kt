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
import com.goldenageretro.peer.relay.WebSocket
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import org.junit.Assume.assumeTrue

/** Owned, one-connection TLS/WS fixture for baseline706; never installed as default client trust. */
internal class SelectedTlsFixture(material: Material, leaf: String, val mode: Mode = Mode.NORMAL) : Closeable {
    enum class Mode { NORMAL, NON_READING, SILENT_HANDSHAKE }

    class Material private constructor(private val directory: File, private val passwordFile: File) {
        fun serverContext(leaf: String): SSLContext {
            require(leaf in listOf("valid", "wrong-host", "expired", "untrusted"))
            val password = passwordFile.readText(Charsets.UTF_8).trimEnd('\r', '\n').toCharArray()
            try {
                require(password.isNotEmpty()) { "empty private fixture password" }
                val store = KeyStore.getInstance("PKCS12")
                File(directory, "server-$leaf.p12").inputStream().use { store.load(it, password) }
                val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                keys.init(store, password)
                return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            } finally { password.fill('\u0000') }
        }

        companion object {
            fun required(): Material {
                assumeTrue("NOT_RUN: private selected TLS opt-in absent",
                    System.getProperty("goldenage.selectedTls.enabled") == "true")
                val directory = System.getProperty("goldenage.selectedTls.materialDir")?.let(::File)
                val password = System.getProperty("goldenage.selectedTls.passwordFile")?.let(::File)
                assumeTrue("NOT_RUN: private selected TLS material absent",
                    directory?.isDirectory == true && password?.isFile == true)
                val actual = checkNotNull(directory).canonicalFile
                val secret = checkNotNull(password).canonicalFile
                assumeTrue("NOT_RUN: startup IPv4 pin absent", System.getProperty("java.net.preferIPv4Stack") == "true")
                val trust = System.getProperty("javax.net.ssl.trustStore")?.let(::File)?.canonicalFile
                assumeTrue("NOT_RUN: dedicated startup trust store absent",
                    trust != null && trust == File(actual, "client-trust.p12").canonicalFile && trust.isFile &&
                        System.getProperty("javax.net.ssl.trustStoreType") == "PKCS12")
                for (leaf in listOf("valid", "wrong-host", "expired", "untrusted")) {
                    assumeTrue("NOT_RUN: private selected TLS leaf material absent", File(actual, "server-$leaf.p12").isFile)
                }
                return Material(actual, secret)
            }
        }
    }

    private val context = material.serverContext(leaf)
    private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val uri = URI("wss://localhost:${listener.localPort}/")
    val accepted = AtomicInteger()
    val tlsStarted = CountDownLatch(1)
    val tlsComplete = CountDownLatch(1)
    val upgraded = CountDownLatch(1)
    val readsPaused = CountDownLatch(1)
    val clientHello = CountDownLatch(1)
    val releaseServer = CountDownLatch(1)
    val requests = CopyOnWriteArrayList<String>()
    val eventIds = CopyOnWriteArrayList<String>()
    val clientPings = AtomicInteger()
    val clientPongs = AtomicInteger()
    val clientCloses = AtomicInteger()
    val roleProblems = CopyOnWriteArrayList<Throwable>()
    val ioProblems = CopyOnWriteArrayList<Throwable>()
    val cleanupProblems = CopyOnWriteArrayList<Throwable>()
    private val roles = CopyOnWriteArrayList<Thread>()
    @Volatile private var open = true
    @Volatile private var raw: Socket? = null
    @Volatile private var wrapper: SSLSocket? = null
    @Volatile var protocol: String? = null
        private set
    @Volatile var cipher: String? = null
        private set
    @Volatile var receiveBuffer: Int? = null
        private set
    @Volatile var rawClosed = false
        private set
    @Volatile var wrapperClosed = false
        private set
    private val outputLock = Any()

    init {
        check(listener.inetAddress is Inet4Address && listener.inetAddress.isLoopbackAddress)
        try {
            startRole("accept") {
                val socket = try { listener.accept() } catch (problem: IOException) {
                    if (open) throw problem else return@startRole
                }
                raw = socket // Capture BEFORE TLS wrapper creation, including partial setup failures.
                accepted.incrementAndGet()
                startRole("server") { serve(socket) }
            }
        } catch (problem: Throwable) {
            try { listener.close() } catch (cleanup: Throwable) { problem.addSuppressed(cleanup) }
            throw problem
        }
    }

    fun startRole(label: String, body: () -> Unit): Thread =
        Thread({ try { body() } catch (problem: Throwable) { roleProblems += problem } }, "selected-tls706-$label").apply {
            isDaemon = true
            roles += this // Retain even a thread whose start fails.
            start()
        }

    private fun serve(socket: Socket) {
        try {
            socket.receiveBufferSize = 1_024
            receiveBuffer = socket.receiveBufferSize
            socket.soTimeout = 15_000
            if (mode == Mode.SILENT_HANDSHAKE) {
                // Read the record and ClientHello handshake headers, then send no TLS response at all.
                val head = readExact(socket.getInputStream(), 5)
                check(head[0].toInt() and 255 == 22) { "expected actual TLS handshake record" }
                check(head[1].toInt() and 255 == 3) { "expected TLS record version" }
                val recordSize = ((head[3].toInt() and 255) shl 8) or (head[4].toInt() and 255)
                check(recordSize in 4..18_432) { "bounded TLS handshake record" }
                val hello = readExact(socket.getInputStream(), 4)
                check(hello[0].toInt() and 255 == 1) { "expected actual ClientHello handshake" }
                clientHello.countDown()
                check(releaseServer.await(15, TimeUnit.SECONDS)) { "silent server release deadline" }
                return
            }
            val tls = context.socketFactory.createSocket(socket, "localhost", socket.port, true) as SSLSocket
            wrapper = tls // Independently retained before handshake or stream acquisition.
            tls.useClientMode = false
            tls.enabledProtocols = tls.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            tlsStarted.countDown()
            tls.startHandshake()
            protocol = tls.session.protocol
            cipher = tls.session.cipherSuite
            tlsComplete.countDown()
            val input = tls.inputStream
            val header = StringBuilder()
            while (!header.endsWith("\r\n\r\n")) {
                check(header.length < 4_096) { "owned upgrade header bound" }
                val byte = input.read()
                if (byte < 0) throw EOFException("before owned upgrade")
                header.append(byte.toChar())
            }
            check(header.startsWith("GET / HTTP/1.1\r\n")) { "unexpected owned upgrade path" }
            val keys = header.toString().split("\r\n").filter { it.startsWith("Sec-WebSocket-Key:", true) }
            check(keys.size == 1) { "owned upgrade key count" }
            val key = keys.single().substringAfter(':').trim()
            synchronized(outputLock) {
                tls.outputStream.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                    "Connection: Upgrade\r\nSec-WebSocket-Accept: ${WebSocket.accept(key)}\r\n\r\n").toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
            }
            upgraded.countDown()
            if (mode == Mode.NON_READING) {
                readsPaused.countDown() // No application frame read occurred; handshake/upgrade really completed.
                check(releaseServer.await(15, TimeUnit.SECONDS)) { "nonreading server release deadline" }
                return
            }
            while (open) {
                val frame = readFrame(input) ?: return
                when (frame.first) {
                    1 -> {
                        val message = Json.parse(String(frame.second, Charsets.UTF_8)) as? List<*>
                            ?: error("owned client text must be JSON array")
                        when (message.firstOrNull()) {
                            "REQ" -> {
                                check(message.size == 3)
                                val id = message[1] as String
                                requests += id
                                sendText(Json.write(listOf("EOSE", id)))
                            }
                            "EVENT" -> {
                                check(message.size == 2)
                                val event = message[1] as Map<*, *>
                                val id = event["id"] as String
                                eventIds += id
                                sendText(Json.write(listOf("OK", id, true, "")))
                            }
                            "CLOSE" -> check(message.size == 2)
                            else -> error("unexpected owned client message")
                        }
                    }
                    8 -> { clientCloses.incrementAndGet(); return }
                    9 -> { clientPings.incrementAndGet(); sendFrame(10, frame.second) }
                    10 -> clientPongs.incrementAndGet()
                    else -> error("unexpected owned client opcode")
                }
            }
        } catch (problem: IOException) {
            ioProblems += problem // Expected abort/negative TLS paths retained, never silently discarded.
        } finally {
            closeRaw()
            val tls = wrapper
            if (tls != null) try { tls.close(); wrapperClosed = true } catch (problem: Throwable) { cleanupProblems += problem }
        }
    }

    fun sendPing() = sendFrame(9, byteArrayOf(70, 54))
    fun sendClose() = sendFrame(8, byteArrayOf(3, -24))
    private fun sendText(text: String) = sendFrame(1, text.toByteArray(Charsets.UTF_8))
    private fun sendFrame(opcode: Int, payload: ByteArray) {
        check(payload.size <= 16_384)
        synchronized(outputLock) {
            val output = checkNotNull(wrapper).outputStream
            output.write(0x80 or opcode)
            if (payload.size < 126) output.write(payload.size) else {
                output.write(126); output.write(payload.size ushr 8); output.write(payload.size and 255)
            }
            output.write(payload); output.flush()
        }
    }

    private fun readFrame(input: InputStream): Pair<Int, ByteArray>? {
        val first = input.read()
        if (first < 0) return null
        val second = input.read()
        if (second < 0) throw EOFException("owned frame header")
        check(first and 0x70 == 0 && first and 0x80 != 0 && second and 0x80 != 0) { "owned frame flags" }
        var size = second and 0x7f
        check(size != 127) { "owned frame length bound" }
        if (size == 126) {
            val length = readExact(input, 2)
            size = ((length[0].toInt() and 255) shl 8) or (length[1].toInt() and 255)
            check(size >= 126)
        }
        check(size <= 16_384) { "owned frame length bound" }
        val opcode = first and 15
        if (opcode >= 8) check(size <= 125)
        val mask = readExact(input, 4)
        val bytes = readExact(input, size)
        for (index in bytes.indices) bytes[index] = (bytes[index].toInt() xor mask[index and 3].toInt()).toByte()
        return opcode to bytes
    }

    private fun readExact(input: InputStream, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var count = 0
        while (count < size) {
            val got = input.read(bytes, count, size - count)
            if (got < 0) throw EOFException("owned bounded input")
            count += got
        }
        return bytes
    }

    private fun closeRaw() {
        val socket = raw ?: return
        try { socket.close(); rawClosed = true } catch (problem: Throwable) { cleanupProblems += problem }
    }

    fun observation(): Map<String, Any?> = linkedMapOf(
        "accepted" to accepted.get(), "tlsComplete" to (tlsComplete.count == 0L),
        "upgraded" to (upgraded.count == 0L), "protocol" to protocol, "cipher" to cipher,
        "serverProvider" to context.provider.name,
        "receiveBuffer" to receiveBuffer, "rawClosed" to rawClosed, "wrapperClosed" to wrapperClosed,
        "roles" to roles.map { mapOf("name" to it.name, "alive" to it.isAlive, "state" to it.state.name) },
        "ioCauses" to ioProblems.map { it.javaClass.name },
        "roleCauses" to roleProblems.map { it.javaClass.name }, "cleanupCauses" to cleanupProblems.map { it.javaClass.name },
    )

    override fun close() {
        // One fixture deadline, not a fresh join allowance per role. Raw BEFORE TLS wrapper disposal.
        val started = System.nanoTime()
        val budget = TimeUnit.SECONDS.toNanos(4)
        open = false
        releaseServer.countDown()
        try { listener.close() } catch (problem: Throwable) { cleanupProblems += problem }
        closeRaw()
        fun join(role: Thread) {
            while (role.isAlive) {
                val left = budget - (System.nanoTime() - started)
                if (left <= 0) break
                try { role.join(left / 1_000_000, (left % 1_000_000).toInt()) }
                catch (problem: InterruptedException) {
                    Thread.currentThread().interrupt(); cleanupProblems += problem; break
                }
            }
        }
        // First retire accept; only then is the worker registry complete. Accept can win the listener-close race.
        roles.firstOrNull()?.let(::join)
        closeRaw()
        for (role in roles.drop(1)) join(role)
        val alive = roles.filter { it.isAlive }
        if (alive.isNotEmpty()) cleanupProblems += IOException("owned TLS roles not retired: ${alive.map { it.name }}")
        if (raw != null && !rawClosed) cleanupProblems += IOException("owned raw close unconfirmed")
        if (wrapper != null && !wrapperClosed) cleanupProblems += IOException("owned wrapper close unconfirmed")
        val errors = cleanupProblems.toList() + roleProblems.toList()
        if (errors.isNotEmpty()) throw IOException("owned TLS fixture cleanup not established", errors.first()).apply {
            errors.drop(1).forEach(::addSuppressed)
        }
    }
}
