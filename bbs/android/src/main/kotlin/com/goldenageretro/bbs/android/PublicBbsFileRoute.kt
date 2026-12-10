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

package com.goldenageretro.bbs.android

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.goldenageretro.peer.meet.PublicFileRoute
import com.goldenageretro.peer.meet.SyncthingRelayWire as Wire
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.WebSocket
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.math.BigInteger
import java.util.Date
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/** One optional file route, activated only by an explicit operation in its already approved BBS call (725). */
internal class PublicBbsFileRoute(private val host: Boolean) : PublicFileRoute {
    private val started = AtomicBoolean()
    private val stopped = AtomicBoolean()
    private val signalInput = ArrayBlockingQueue<Map<String, Any?>>(1)
    private val incoming = ArrayBlockingQueue<PublicFileRoute.Frame>(3)
    private val outgoing = ArrayBlockingQueue<PublicFileRoute.Frame>(3)
    private val sockets = java.util.concurrent.CopyOnWriteArrayList<Socket>()
    private val alias = ALIAS_PREFIX + UUID.randomUUID()
    private var worker: Thread? = null
    private var writer: Thread? = null
    private var certificate: X509Certificate? = null
    private var privateKey: PrivateKey? = null
    @Volatile private var setupDeadline = Long.MAX_VALUE
    @Volatile private var writeStarted = 0L
    @Volatile private var lastReceived = 0L
    @Volatile private var outgoingSignal: ByteArray? = null
    private var signalAt = Long.MIN_VALUE / 2
    private var signalCount = 0
    private var acceptedSignal: String? = null
    @Volatile private var phase = "IDLE"
    @Volatile override var failureReason: String? = null
        private set
    @Volatile override var ready = false
        private set
    @Volatile override var failed = false
        private set
    @Volatile private var cleanupRetired = true
    @Volatile private var controlWorker: Thread? = null
    @Volatile private var controlRoundStarted = 0L
    @Volatile private var lease: RouteCleanupLease? = null
    override val retired: Boolean get() = cleanupRetired && worker?.isAlive != true && writer?.isAlive != true && controlWorker?.isAlive != true

    override fun request() {
        if (!host && !stopped.get() && started.compareAndSet(false, true)) launch(null)
    }

    override fun receiveSignal(bytes: ByteArray) {
        if (stopped.get() || bytes.size !in 1..PublicFileRoute.MAX_SIGNAL_BYTES) return
        try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val map = Json.parse(text, 3) as? Map<*, *> ?: error("public route signal")
            val kind = if (host) "request" else "offer"
            val keys = if (host) setOf("v", "kind", "nonce", "peer") else setOf("v", "kind", "nonce", "peer", "host", "port", "pin")
            require(map.keys == keys && map["v"] == 1L && map["kind"] == kind)
            Wire.unhex(map["nonce"] as? String ?: error("route nonce"))
            Wire.unhex(map["peer"] as? String ?: error("route peer"))
            val signal = keys.associateWith { map[it] }
            val previous = acceptedSignal
            if (previous != null) { require(previous == text); return }
            acceptedSignal = text
            if (host) {
                if (started.compareAndSet(false, true)) launch(signal)
            } else {
                require(started.get())
                require(signalInput.offer(signal))
            }
        } catch (problem: Exception) { fail("SIGNAL:" + problem.javaClass.simpleName) }
    }

    override fun pollSignal(): ByteArray? {
        val signal = outgoingSignal ?: return null
        val now = SystemClock.elapsedRealtime()
        if (stopped.get() || ready || signalCount >= 8 || now - signalAt < 2000) return null
        signalAt = now; signalCount++
        return signal.copyOf()
    }
    override fun pollFrame(): PublicFileRoute.Frame? = incoming.poll()
    override fun offer(channel: Int, bytes: ByteArray): Boolean = ready && !stopped.get() &&
        channel in 0..1 && bytes.size in 1..PublicFileRoute.MAX_FRAME_BYTES &&
        outgoing.offer(PublicFileRoute.Frame(channel, bytes.copyOf()))

    override fun close() {
        stopped.set(true); ready = false; outgoingSignal = null
        // Abort only underlying raw sockets on the actor; TLS graceful close and key deletion stay on the worker.
        sockets.forEach { runCatching { it.close() } }
        worker?.takeUnless { it === Thread.currentThread() }?.interrupt(); writer?.interrupt(); controlWorker?.interrupt()
        incoming.clear(); outgoing.clear()
    }
    private fun fail(reason: String = "DEADLINE") {
        if (failureReason == null) failureReason = reason.take(240)
        failed = true; close()
    }
    private fun emit(fields: Map<String, Any?>) {
        val bytes = Json.write(fields).toByteArray(Charsets.UTF_8)
        require(bytes.size <= PublicFileRoute.MAX_SIGNAL_BYTES)
        outgoingSignal = bytes
    }
    private fun launch(request: Map<String, Any?>?) {
        cleanupRetired = false
        val thread = Thread({ run(request) }, "goldenage-bbs-public-files")
        try {
            thread.start()
            worker = thread
        } catch (t: Throwable) {
            cleanupRetired = true
            throw t
        }
    }
    private fun run(request: Map<String, Any?>?) {
        val watchdog = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "goldenage-bbs-public-deadline") }
        val routeLease = RouteCleanupLease(
            deleteAlias = {
                val deleted = runCatching {
                    KeyStore.getInstance("AndroidKeyStore").apply {
                        load(null)
                        if (containsAlias(alias)) deleteEntry(alias)
                    }
                    true
                }.getOrDefault(false)
                if (deleted) liveAliases.remove(alias)
                deleted
            },
            releasePermit = { active.release() },
            onRetired = { cleanupRetired = awaitRetired(watchdog) || watchdog.isShutdown },
        )
        lease = routeLease
        try {
            val acquired = active.tryAcquire()
            if (acquired) routeLease.markPermitAcquired()
            check(acquired && !stopped.get()) { "public routes busy or stopped" }
            setupDeadline = SystemClock.elapsedRealtime() + 60_000
            watchdog.scheduleWithFixedDelay({
                val now = SystemClock.elapsedRealtime()
                if ((!ready && now >= setupDeadline) || (writeStarted != 0L && now - writeStarted >= 30_000) ||
                    (controlRoundStarted != 0L && now - controlRoundStarted >= 30_000)) fail()
            }, 1, 1, TimeUnit.SECONDS)
            phase = "KEYSTORE"
            identity()
            val own = Wire.hex(MessageDigest.getInstance("SHA-256").digest(checkNotNull(certificate).encoded))
            val nonce: String
            val peer: String
            val endpoint: Wire.Endpoint
            val control: SSLSocket
            if (host) {
                val accepted = checkNotNull(request)
                nonce = accepted["nonce"] as String; peer = accepted["peer"] as String
                var connected: Pair<Wire.Endpoint, SSLSocket>? = null
                phase = "CATALOG"
                val failures = ArrayList<String>(3)
                for (candidate in catalog().take(3)) {
                    if (stopped.get()) error("route stopped")
                    try {
                        phase = "REGISTER_TLS"
                        val socket = tls(connect(candidate), candidate, Wire.unhex(candidate.pin), false, true)
                        phase = "REGISTER_JOIN"
                        Wire.write(socket.outputStream, 2); Wire.success(Wire.read(socket.inputStream))
                        connected = candidate to socket; break
                    } catch (problem: Exception) {
                        val sslCode = Regex("error:[0-9a-fA-F]{8}").find(problem.message.orEmpty())?.value.orEmpty()
                        failures.add(phase + ":" + problem.javaClass.simpleName + ":" + sslCode)
                        sockets.forEach { runCatching { it.close() } }; sockets.clear()
                    }
                }
                val chosen = checkNotNull(connected) { "no public relay available: ${failures.joinToString(";")}" }
                endpoint = chosen.first; control = chosen.second
                emit(mapOf("v" to 1L, "kind" to "offer", "nonce" to nonce, "peer" to own,
                    "host" to endpoint.host, "port" to endpoint.port.toLong(), "pin" to endpoint.pin))
            } else {
                nonce = Wire.hex(ByteArray(32).also(SecureRandom()::nextBytes))
                emit(mapOf("v" to 1L, "kind" to "request", "nonce" to nonce, "peer" to own))
                phase = "WAIT_OFFER"
                val offered = checkNotNull(signalInput.poll(40, TimeUnit.SECONDS)) { "friend public route unavailable" }
                require(offered["nonce"] == nonce)
                peer = offered["peer"] as String
                val port = offered["port"] as? Long ?: error("route port")
                require(port in 1..65535)
                endpoint = checkNotNull(Wire.endpoint(offered["host"] as String, port.toInt(), offered["pin"] as String))
                phase = "MEMBERSHIP"
                require(catalog(full = true).any { it == endpoint }) { "relay absent from public directory" }
                phase = "CONNECT_INVITE"
                control = tls(connect(endpoint), endpoint, Wire.unhex(endpoint.pin), false, true)
                Wire.write(control.outputStream, 5, Wire.vector(Wire.unhex(peer)))
            }
            phase = "INVITATION"
            var message = Wire.read(control.inputStream)
            var pings = 0
            while (message.type == 0 && pings++ < 3) { Wire.write(control.outputStream, 1); message = Wire.read(control.inputStream) }
            val invite = Wire.invitation(message, Wire.unhex(peer), endpoint)
            // Permanent control remains live after invitation; relay loss drops associated data sessions.
            if (!host) control.close() else {
                control.soTimeout = 15_000
                routeLease.registerThread()
                val thread = Thread({
                    try { keepControl(control) } finally { routeLease.exitThread() }
                }, "goldenage-bbs-public-control")
                try {
                    thread.start()
                    controlWorker = thread
                } catch (t: Throwable) {
                    routeLease.exitThread()
                    throw t
                }
            }
            phase = "JOIN_SESSION"
            val raw = connect(endpoint)
            Wire.write(raw.outputStream, 3, Wire.vector(invite.key)); Wire.success(Wire.read(raw.inputStream))
            phase = "PEER_TLS"
            tls(raw, endpoint, Wire.unhex(peer), invite.server, false).use { encrypted ->
                val output = DataOutputStream(encrypted.outputStream)
                val input = DataInputStream(encrypted.inputStream)
                phase = "HELLO"
                output.writeInt(0x47414631); output.write(Wire.unhex(nonce)); output.writeLong(PublicFileRoute.MAX_FILE_BYTES); output.flush()
                require(input.readInt() == 0x47414631)
                require(MessageDigest.isEqual(ByteArray(32).also(input::readFully), Wire.unhex(nonce)))
                require(input.readLong() == PublicFileRoute.MAX_FILE_BYTES)
                if (stopped.get()) error("route stopped")
                phase = "READ"
                lastReceived = SystemClock.elapsedRealtime(); outgoingSignal = null; ready = true
                encrypted.soTimeout = 5000
                routeLease.registerThread()
                val thread = Thread({
                    try { writeFrames(output) } finally { routeLease.exitThread() }
                }, "goldenage-bbs-public-writer")
                try {
                    thread.start()
                    writer = thread
                } catch (t: Throwable) {
                    routeLease.exitThread()
                    throw t
                }
                while (!stopped.get()) {
                    val first = try { input.readUnsignedByte() } catch (_: SocketTimeoutException) {
                        check(SystemClock.elapsedRealtime() - lastReceived < 30_000) { "public peer silent" }; continue
                    }
                    val size = (first shl 24) or (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                    require(size in 0..PublicFileRoute.MAX_FRAME_BYTES)
                    val channel = input.readUnsignedByte()
                    require(channel in 0..3 && (if (channel >= 2) size == 0 else size > 0))
                    val bytes = ByteArray(size).also(input::readFully)
                    lastReceived = SystemClock.elapsedRealtime()
                    if (channel == 2) outgoing.offer(PublicFileRoute.Frame(3, byteArrayOf()))
                    else if (channel < 2) {
                        check(incoming.offer(PublicFileRoute.Frame(channel, bytes), 30, TimeUnit.SECONDS)) { "file input stalled" }
                    }
                }
            }
        } catch (problem: Exception) {
            if (!stopped.get()) fail(phase + ":" + problem.javaClass.simpleName + ":" + problem.message.orEmpty().take(160))
        }
        finally {
            close(); watchdog.shutdownNow()
            val output = writer
            val permanent = controlWorker
            Thread.interrupted()
            if (output != null && output !== Thread.currentThread()) runCatching { output.join(2000) }
            if (permanent != null && permanent !== Thread.currentThread()) runCatching { permanent.join(2000) }
            // Whichever thread exits last deletes the ephemeral key and releases the Semaphore permit (GA-IND-007).
            routeLease.exitThread()
        }
    }
    /** Owns only the host's permanent relay-control socket; never refreshes peer/session consent. */
    private fun keepControl(control: SSLSocket) {
        try {
            while (!stopped.get()) {
                controlRoundStarted = SystemClock.elapsedRealtime()
                Wire.controlRound(control.inputStream, control.outputStream)
                controlRoundStarted = 0
                Thread.sleep(10_000)
            }
        } catch (problem: Exception) {
            if (!stopped.get()) fail("CONTROL:" + problem.javaClass.simpleName + ":" + problem.message.orEmpty().take(160))
        } finally { controlRoundStarted = 0 }
    }
    private fun writeFrames(output: DataOutputStream) {
        var lastSent = SystemClock.elapsedRealtime()
        try {
            while (!stopped.get()) {
                val queued = outgoing.poll(1, TimeUnit.SECONDS)
                val frame = queued ?: if (SystemClock.elapsedRealtime() - lastSent >= 10_000)
                    PublicFileRoute.Frame(2, byteArrayOf()) else continue
                writeStarted = SystemClock.elapsedRealtime()
                output.writeInt(frame.bytes.size); output.writeByte(frame.channel); output.write(frame.bytes); output.flush()
                lastSent = SystemClock.elapsedRealtime(); writeStarted = 0
            }
        } catch (problem: Exception) { if (!stopped.get()) fail("WRITE:" + problem.javaClass.simpleName) }
        finally { writeStarted = 0 }
    }
    private fun catalog(full: Boolean = false): List<Wire.Endpoint> {
        check(!stopped.get())
        val uri = PublicCatalogPolicy.validatedUri(full)
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        connection.sslSocketFactory = PublicCatalogSocketFactory()
        connection.connectTimeout = 8000; connection.readTimeout = 8000; connection.instanceFollowRedirects = false
        try {
            require(connection.responseCode == 200)
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    check(!stopped.get() && SystemClock.elapsedRealtime() < setupDeadline) { "public directory deadline" }
                    val count = input.read(buffer); if (count < 0) break
                    require(output.size() + count <= 1024 * 1024); output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return Wire.catalog(bytes, full)
        } finally { connection.disconnect() }
    }
    private fun identity() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        // Reclaim any orphaned ephemeral route aliases left behind by prior crashes or transient delete failures (GA-IND-007).
        runCatching {
            val all = store.aliases().toList()
            for (orphan in selectOrphanAliases(all, liveAliases)) {
                runCatching { store.deleteEntry(orphan) }
            }
        }
        check(!store.containsAlias(alias))
        liveAliases.add(alias)
        val now = System.currentTimeMillis()
        KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setCertificateSubject(X500Principal("CN=Goldenage BBS temporary file route"))
                .setCertificateSerialNumber(BigInteger(63, SecureRandom()).add(BigInteger.ONE))
                .setCertificateNotBefore(Date(now - 60000)).setCertificateNotAfter(Date(now + 86400000))
                .setUserAuthenticationRequired(false).build())
        }.generateKeyPair()
        certificate = store.getCertificate(alias) as X509Certificate; privateKey = store.getKey(alias, null) as PrivateKey
    }
    private fun connect(endpoint: Wire.Endpoint): Socket {
        check(!stopped.get())
        val socket = Socket(); sockets.add(socket)
        check(!stopped.get())
        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 8000); socket.soTimeout = 30_000
        return socket
    }
    private fun tls(raw: Socket, endpoint: Wire.Endpoint, pin: ByteArray, server: Boolean, control: Boolean): SSLSocket {
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf<KeyManager>(OwnKey()), arrayOf<TrustManager>(PinnedTrust(pin)), SecureRandom())
        val ssl = context.socketFactory.createSocket(raw, endpoint.host, endpoint.port, true) as SSLSocket
        val allowed = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        if (allowed.isEmpty()) {
            raw.close(); runCatching { ssl.close() }
            throw javax.net.ssl.SSLHandshakeException("TLS 1.2 or 1.3 required")
        }
        ssl.useClientMode = !server; ssl.enabledProtocols = allowed; ssl.soTimeout = 8000
        if (server) ssl.needClientAuth = true
        if (control) ssl.sslParameters = ssl.sslParameters.apply { applicationProtocols = arrayOf("bep-relay") }
        try {
            ssl.startHandshake()
            val negotiated = ssl.session?.protocol
            if (negotiated != "TLSv1.2" && negotiated != "TLSv1.3") {
                throw javax.net.ssl.SSLHandshakeException("negotiated TLS protocol refused: $negotiated")
            }
            if (control) require(ssl.applicationProtocol == "bep-relay")
            require(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(ssl.session.peerCertificates[0].encoded), pin))
            ssl.soTimeout = 30_000
            return ssl
        } catch (problem: Exception) { raw.close(); runCatching { ssl.close() }; throw problem }
    }
    private inner class OwnKey : X509ExtendedKeyManager() {
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = if (type == "RSA") arrayOf(alias) else null
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias.takeIf { types?.contains("RSA") == true }
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = if (type == "RSA") arrayOf(alias) else null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = alias.takeIf { type == "RSA" }
        override fun getCertificateChain(name: String?) = if (name == alias) arrayOf(checkNotNull(certificate)) else null
        override fun getPrivateKey(name: String?) = privateKey.takeIf { name == alias }
    }
    // Public relay and peer certificates are self-signed. Exact SHA-256 pins, approved over
    // the parent Session (peer) or HTTPS catalog (relay), replace CA/name trust on this stream only.
    // HTTPS catalog retrieval retains the platform default CA verifier.
    @android.annotation.SuppressLint("CustomX509TrustManager")
    internal class PinnedTrust(private val pin: ByteArray) : X509TrustManager {
        private fun check(chain: Array<out X509Certificate>?) {
            if (chain.isNullOrEmpty() || !MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(chain[0].encoded), pin))
                throw CertificateException("file route certificate mismatch")
            // No date check (INV-595): the exact pin already names this certificate, and its dates come from the
            // other device's wall clock, so a friend whose clock is a minute behind would otherwise be refused.
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, auth: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, auth: String?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    companion object {
        internal const val ALIAS_PREFIX = "goldenage.bbs.public-file."
        private val active = Semaphore(4)
        private val liveAliases = ConcurrentHashMap.newKeySet<String>()

        /** Returns orphaned ephemeral route aliases that are no longer owned by any live route (GA-IND-007). */
        internal fun selectOrphanAliases(allAliases: Iterable<String>, live: Set<String>): List<String> =
            allAliases.filter { it.startsWith(ALIAS_PREFIX) && it !in live }
    }
}

/**
 * Atomic last-thread cleanup coordinator for [PublicBbsFileRoute] (GA-IND-007). Ensures ephemeral Keystore key
 * deletion and Semaphore(4) permit release execute once all route threads have exited, even if a worker outlives
 * the primary thread's join timeout or Keystore deletion throws.
 */
internal class RouteCleanupLease(
    private val deleteAlias: () -> Boolean,
    private val releasePermit: () -> Unit,
    private val onRetired: () -> Unit,
) {
    private val activeThreads = AtomicInteger(1)
    private val permitAcquired = AtomicBoolean(false)
    private val finalized = AtomicBoolean(false)

    fun markPermitAcquired() {
        permitAcquired.set(true)
    }

    fun registerThread() {
        activeThreads.incrementAndGet()
    }

    fun exitThread() {
        if (activeThreads.decrementAndGet() == 0 && finalized.compareAndSet(false, true)) {
            runCatching { deleteAlias() }
            if (permitAcquired.compareAndSet(true, false)) {
                runCatching { releasePermit() }
            }
            runCatching { onRetired() }
        }
    }
}

/** Validated HTTPS directory endpoints and public-only pinned TLS 1.2/1.3 socket factory for catalog fetches (GA-IND-007). */
internal object PublicCatalogPolicy {
    private const val ALLOWED_HOST = "relays.syncthing.net"

    fun validatedUri(full: Boolean): URI = validate(
        URI(if (full) "https://$ALLOWED_HOST/endpoint/full" else "https://$ALLOWED_HOST/endpoint"),
    )

    fun validate(uri: URI): URI {
        require(uri.scheme == "https") { "catalog requires https" }
        require(uri.host == ALLOWED_HOST) { "catalog host refused" }
        require(uri.port == -1 || uri.port == 443) { "catalog port refused" }
        require(uri.rawUserInfo == null && uri.rawFragment == null) { "catalog uri malformed" }
        return uri
    }

    internal fun isPublicAddress(address: InetAddress): Boolean = WebSocket.isPublicRelayAddress(address)

    internal fun isLiteralIpHost(host: String): Boolean {
        val bare = host.removePrefix("[").removeSuffix("]")
        if (bare.contains(':')) return true
        val parts = bare.split('.')
        return parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }
    }

    internal fun resolvePublicAddress(host: String): InetAddress {
        val admitted = InetAddress.getAllByName(host).filter(::isPublicAddress)
        if (admitted.isEmpty()) throw java.io.IOException("non-public catalog address refused")
        return admitted.firstOrNull { it is Inet4Address } ?: admitted.first()
    }
}

private class PublicCatalogSocketFactory(
    private val delegate: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    private fun harden(raw: Socket, host: String, port: Int): SSLSocket {
        val tls = delegate.createSocket(raw, host, port, true) as SSLSocket
        val allowed = tls.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        if (allowed.isEmpty()) {
            runCatching { tls.close() }
            throw javax.net.ssl.SSLHandshakeException("TLS 1.2 or 1.3 required")
        }
        tls.enabledProtocols = allowed
        tls.sslParameters = tls.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
            if (!PublicCatalogPolicy.isLiteralIpHost(host)) {
                serverNames = try {
                    listOf(javax.net.ssl.SNIHostName(host))
                } catch (bad: IllegalArgumentException) {
                    throw javax.net.ssl.SSLHandshakeException("invalid SNI host").apply { initCause(bad) }
                }
            }
        }
        return tls
    }

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
        if (!PublicCatalogPolicy.isPublicAddress(s.inetAddress)) throw java.io.IOException("non-public catalog address refused")
        return harden(s, host, port)
    }

    override fun createSocket(host: String, port: Int): Socket {
        val pinned = PublicCatalogPolicy.resolvePublicAddress(host)
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(pinned, port), 8000)
            return harden(raw, host, port)
        } catch (e: Throwable) {
            runCatching { raw.close() }
            throw e
        }
    }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket {
        if (!PublicCatalogPolicy.isPublicAddress(host)) throw java.io.IOException("non-public catalog address refused")
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(host, port), 8000)
            return harden(raw, host.hostAddress ?: "", port)
        } catch (e: Throwable) {
            runCatching { raw.close() }
            throw e
        }
    }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket(address, port)
}

/**
 * Whether [executor] ended within [seconds]. The call ending can interrupt the route's worker here, in its last
 * cleanup; an interrupt answers from whether it has already ended, never escapes a thread with no handler and
 * ends the app (baseline 1095).
 */
fun awaitRetired(executor: java.util.concurrent.ExecutorService, seconds: Long = 2): Boolean =
    try { executor.awaitTermination(seconds, TimeUnit.SECONDS) } catch (_: InterruptedException) { executor.isTerminated }
