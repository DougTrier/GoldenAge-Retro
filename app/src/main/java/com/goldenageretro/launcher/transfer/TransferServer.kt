/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import com.goldenageretro.launcher.appearance.ThemeColorCommand
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal

/**
 * The File Transfer receiver (IMP-16.01 to IMP-16.03; CONNECTIVITY.md, TRANSFER-DESIGN-REVIEW.md). An HTTPS page served
 * only while the person has receiving open, bound to the local network's own address, never all interfaces.
 *
 * - **Transport (B1, decided October 14 as recommended):** TLS 1.2 or 1.3 with a certificate made on this device in
 *   Android's keystore; the browser warns once, and the handheld shows the certificate's fingerprint to compare.
 * - **Trust:** a 6-digit code shown on the handheld is typed once on the computer; five wrong codes replace it, and ten
 *   in one receiving session lock pairing until receiving is started again ([TransferGate]). A
 *   computer the person chose to remember keeps a token whose hash alone is stored, and is admitted while receiving is
 *   open without the code; a display name or address is never trust. Forgetting one takes effect at once.
 * - **Browser threat model:** the Host header must be this address (DNS rebinding), every write must come from this
 *   origin with the session's CSRF header, the cookie is Secure, HttpOnly and SameSite=Strict, and responses carry a
 *   strict content security policy, nosniff, no-store and no framing.
 * - **Scope:** only the batch's new files; no browsing of files, no downloads of existing files, nothing outside
 *   Download/Goldenage/Received ([TransferStore]). A paired session may also list the library's titles and change a
 *   game's own title, favorite or hidden state ([TransferLibrary], baseline 1089); never a file, path or picture.
 * - **Bounds:** four connections, 8 KiB of headers, 9 MiB of body, and the store's own limits.
 */
internal class TransferServer(context: Context, private val address: InetAddress, private val store: TransferStore,
    private val colorSession: ThemeColorSession? = null, private val onActivity: () -> Unit) {
    constructor(context: Context, address: InetAddress, store: TransferStore, onActivity: () -> Unit) :
        this(context, address, store, null, onActivity)
    private val browserHtml get() = if (colorSession == null) TransferPage.HTML else ThemeColorPage.HTML
    private val browserScript get() = if (colorSession == null) TransferPage.SCRIPT else ThemeColorPage.SCRIPT
    private val editorStyles get() = if (colorSession == null) "" else ThemeColorPage.CSS
    private val pairedBodyLimit = if (colorSession == null) Request.MAX_BODY else ThemePictureStaging.MAX_CHUNK
    private val requestedPort = if (colorSession == null) 0 else themeEditorPort(context.packageName)
    private val random = SecureRandom()
    private val receivingOwner = java.util.UUID.randomUUID().toString().replace("-", "")
    private val intents = TransferIntentRoute1200(store.folderIntents, receivingOwner, onActivity)
    private val planning = TransferPlanning1200(store, onActivity)
    private val pool = Executors.newFixedThreadPool(MAX_CONNECTIONS)
    private val open = AtomicInteger(0)
    private val clients = mutableSetOf<Socket>()
    private val slotPool = ConnectionSlotPool<Socket>(MAX_CONNECTIONS, UNPAIRED_EVICT_GRACE_MS, ::monotonicMs)
    @Volatile private var stopped = false
    private var server: SSLServerSocket? = null
    // Only the remembered computers' file is kept, never a Context.
    private val remembered = if (colorSession == null) RememberedComputers(context) else null
    private val cookieName = if (colorSession == null) "gt" else "gte"
    private val gate = TransferGate(random, remembered ?: ThemeColorTokenMemory, cookieName)
    private val viewWrites = if (colorSession == null) null else ThemeViewWrites()
    // Library management keeps only the application's context, never an activity's (baseline 1089).
    private val library = TransferLibrary(context.applicationContext)
    // Stream keys sent from the computer go to the vault (IMP-24.07, INV-767).
    private val streamKeys = TransferStreamKeys(context.applicationContext)
    private val accounts = TransferAccounts(context.applicationContext)
    private val hopLibraries = TransferHopLibraries(context.applicationContext)
    private val webResources = context.applicationContext.resources

    val code: String get() = gate.code
    /** Too many wrong codes this session: the handheld says to stop and start receiving for a new code. */
    val locked: Boolean get() = gate.locked
    val port: Int get() = server?.localPort ?: 0
    val origin: String get() = "https://${host()}:$port"
    /** The certificate's SHA-256 fingerprint in groups, to compare with the browser's warning. */
    var fingerprint: String = ""
        private set

    fun start() {
        if (stopped) throw IOException("Receiver stopped")
        val keys = keystore()
        val cert = keys.getCertificate(ALIAS)
        fingerprint = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
            .chunked(12).joinToString(" ")
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, null) }
        val context = SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, random) }
        val socket = context.serverSocketFactory.createServerSocket(requestedPort, BACKLOG, address) as SSLServerSocket
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        synchronized(clients) {
            if (stopped) { socket.close(); throw IOException("Receiver stopped") }
            if (colorSession == null) {
                runCatching { store.folderIntents.begin(receivingOwner) }
                    .onFailure { socket.close() }.getOrThrow()
            }
            server = socket
        }
        Thread({ accept(socket) }, "goldenage-transfer").apply { isDaemon = true; start() }
    }

    fun stop() {
        colorSession?.close()
        val accepted = synchronized(clients) {
            stopped = true
            if (colorSession == null) store.folderIntents.end(receivingOwner)
            slotPool.stopAll()
            clients.toList().also { clients.clear(); open.set(0) }
        }
        runCatching { server?.close() }
        accepted.forEach { runCatching { it.close() } }
        pool.shutdownNow()
        viewWrites?.close()
        gate.clear()
    }

    /** Forgets [label]; false when that could not be saved, so the screen says so (Codex release audit 06). */
    fun forget(label: String): Boolean = remembered?.forget(label) ?: false
    fun rememberedComputers(): List<String> = remembered?.labels().orEmpty()

    private fun accept(socket: SSLServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: IOException) { return }
            val (admitted, evicted) = admit(client)
            if (evicted != null) runCatching { evicted.close() }
            if (!admitted) { runCatching { client.close() }; continue }
            try {
                pool.execute { connection({ serve(client) }) { retire(client) } }
            } catch (_: RejectedExecutionException) { retire(client) }
        }
    }

    private fun admit(client: Socket): Pair<Boolean, Socket?> = synchronized(clients) {
        if (stopped) return false to null
        when (val result = slotPool.admit(client)) {
            ConnectionSlotPool.Admission.Full -> false to null
            is ConnectionSlotPool.Admission.Admitted -> {
                if (result.evicted != null && clients.remove(result.evicted)) open.decrementAndGet()
                clients.add(client)
                open.incrementAndGet()
                true to result.evicted
            }
        }
    }

    private fun retire(client: Socket) {
        synchronized(clients) {
            slotPool.retire(client)
            if (clients.remove(client)) open.decrementAndGet()
        }
        runCatching { client.close() }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = READ_TIMEOUT_MS
            // A stranger holds a slot only briefly (audit A-06, INV-593): a head must arrive within HEAD_MS of its first
            // byte, a request without a live session carries at most UNPAIRED_BODY bytes, decided before the body is
            // read, and a connection that never shows a session closes after UNPAIRED_LIFETIME_MS.
            val timed = TimedInput(client.getInputStream(), ::monotonicMs) { client.soTimeout = it }
            val input = BufferedInputStream(timed)
            val output = client.getOutputStream()
            val opened = monotonicMs()
            var paired = false
            var requests = 0
            var keepAlive = true
            while (keepAlive && !stopped && requests < MAX_REQUESTS_PER_CONNECTION) {
                val left = UNPAIRED_LIFETIME_MS - (monotonicMs() - opened)
                if (!paired && left <= 0) break
                timed.unlimited()
                client.soTimeout = if (paired) READ_TIMEOUT_MS else minOf(READ_TIMEOUT_MS.toLong(), left).toInt().coerceAtLeast(1)
                val request = Request.readScoped(input, started = { timed.limit(HEAD_MS) }, bodyLimit = { headers ->
                    if (gate.token(headers["cookie"]) != null) {
                        paired = true
                        synchronized(clients) { slotPool.markAuthenticated(client) }
                        timed.unlimited(); client.soTimeout = READ_TIMEOUT_MS; pairedBodyLimit
                    } else UNPAIRED_BODY
                }, routeLimit = ::editorBodyLimit) ?: break
                if (!stopped) {
                    requests++
                    val response = route(request)
                    if (!paired && request.method == "POST" && request.path == "/pair" && response.isOk) {
                        paired = true
                        synchronized(clients) { slotPool.markAuthenticated(client) }
                    }
                    if (paired) onActivity()
                    writeTransferResponse(viewWrites, request, client, response, output)
                    keepAlive = request.header("connection")?.equals("close", ignoreCase = true) != true
                }
            }
        } catch (_: SocketTimeoutException) { } catch (_: IOException) { }
    }

    private fun editorBodyLimit(method: String, target: String, headers: Map<String, String>): Int =
        if (colorSession == null && method == "POST" && target.substringBefore('?') == "/intent") {
            TransferIntentPreparation1200.PAGE_BODY_BYTES
        } else if (colorSession == null && method == "POST" && target.substringBefore('?') == "/hop-library") {
            TransferHopLibraries.MAX_REQUEST_BYTES
        } else if (gate.token(headers["cookie"]) == null) Request.MAX_BODY else colorSession?.bodyLimit(
            gate.authorized(headers["cookie"], headers["x-goldenage-csrf"]), method, target,
            headers["host"] == "${host()}:$port" && headers["origin"] == origin) ?: Request.MAX_BODY

    private fun host(): String = address.hostAddress ?: ""

    private fun route(request: Request): Response {
        // DNS rebinding: only this address and port is answered.
        if (request.header("host") != "${host()}:$port") return Response.text(421, "Wrong host")
        val writing = request.method != "GET"
        if (writing && request.header("origin") != origin) return Response.text(403, "Wrong origin")
        return when ("${request.method} ${request.path}") {
            "GET /" -> Response(200, "text/html; charset=utf-8", browserHtml.toByteArray())
            "GET /app.js" -> Response(200, "text/javascript; charset=utf-8", browserScript.toByteArray())
            "GET /assets/selawik-regular.ttf", "GET /assets/selawik-semibold.ttf",
            "GET /assets/selawik-bold.ttf", "GET /assets/monoton.ttf", "GET /assets/vt323.ttf",
            "GET /assets/arcade.webp" -> TransferWebTheme.asset(webResources, request.path)?.let {
                Response(200, it.first, it.second)
            } ?: Response.text(404, "Not found")
            "GET /app.css" -> Response(200, "text/css; charset=utf-8",
                (TransferWebTheme.stylesheet() + editorStyles).toByteArray())
            "GET /state" -> gate.token(request.header("cookie")).let { token ->
                Response.json(JSONObject().put("paired", token != null).put("csrf", token?.let(gate::csrf) ?: JSONObject.NULL))
            }
            "POST /pair" -> pair(request)
            else -> authorized(request) ?: Response.text(401, "Not paired")
        }
    }

    private fun authorized(request: Request): Response? {
        val peer = gate.authorized(request.header("cookie"), request.header("x-goldenage-csrf")) ?: return null
        return colorSession?.route(peer, request, fingerprint) ?: when ("${request.method} ${request.path}") {
            "POST /intent" -> intents.receive(request)
            "POST /plan" -> plan(request)
            "PUT /chunk" -> chunk(request)
            "POST /publish" -> publish(request)
            "GET /progress" -> progress()
            // Library management (IMP-32.11, baseline 1089): a paired session only, with its CSRF header (INV-709).
            "GET /library" -> library.list(request.query("offset"), request.query("limit"))
            "POST /game" -> library.edit(request.json())
            // A stream key pasted on the computer (IMP-24.07): a paired session only, with its CSRF header (INV-767).
            "POST /stream-key" -> streamKeys.receive(request.json())
            "POST /account" -> accounts.receive(request.json())
            // The Hop Network Music Libraries (`INV-HOP-NET-008`, `INV-HOP-NET-011`): paired + CSRF only.
            "GET /hop-libraries" -> hopLibraries.list()
            "POST /hop-library" -> hopLibraries.handle(request.json())
            else -> Response.text(404, "Not found")
        }
    }

    @Synchronized private fun pair(request: Request): Response {
        val body = request.json() ?: return Response.text(400, "Bad request")
        val remember = colorSession == null && body.optBoolean("remember")
        return when (val paired = gate.pair(body.optString("code"), remember, body.optString("name"))) {
            TransferGate.Paired.WrongCode -> Response.text(403, "Wrong code")
            is TransferGate.Paired.TooSoon -> Response.text(429, "Too soon")
                .with("Retry-After", ((paired.waitMs + 999) / 1000).toString())
            TransferGate.Paired.Locked -> Response.text(423, "Locked")
            TransferGate.Paired.RememberFailed -> Response.text(500, "Could not remember computer")
            is TransferGate.Paired.Session -> {
                if (colorSession != null) {
                    colorSession.claim(paired.token)
                    gate.retainOnly(paired.token)
                }
                val age = if (remember) "; Max-Age=31536000" else ""
                Response.json(JSONObject().put("csrf", paired.csrf))
                    .with("Set-Cookie", "$cookieName=${paired.token}; Path=/; Secure; HttpOnly; SameSite=Strict$age")
            }
        }
    }

    private fun plan(request: Request): Response = planning.receive(request)

    private fun chunk(request: Request): Response {
        val id = request.query("id") ?: return Response.text(400, "Bad request")
        val offset = request.query("offset")?.toLongOrNull() ?: return Response.text(400, "Bad request")
        val sha = request.header("x-chunk-sha256") ?: return Response.text(400, "Bad request")
        val problem = store.write(id, offset, request.body, request.body.size, sha, onActivity)
        val item = store.get(id)
        return if (problem == null) Response.json(JSONObject().put("offset", item?.offset ?: offset))
        else Response.json(JSONObject().put("error", problem).put("offset", item?.offset ?: 0), if (problem == "offset") 409 else 422)
    }

    private fun publish(request: Request): Response {
        val id = request.json()?.optString("id") ?: return Response.text(400, "Bad request")
        val published = store.publish(id, onActivity)
        return Response.json(JSONObject().put("published", published)
            .put("error", if (published) JSONObject.NULL else store.get(id)?.reason ?: "incomplete")
            .put("missing", JSONArray(store.publication.missing(id, onActivity)))
            .put("completionError", store.publication.problem ?: JSONObject.NULL))
    }

    private fun progress(): Response {
        val items = store.all()
        return Response.json(JSONObject().put("published", items.count { it.state == ItemState.Published })
            .put("unfinished", items.count { it.state != ItemState.Published && it.state != ItemState.Failed })
            .put("failed", items.count { it.state == ItemState.Failed }))
    }

    /** The device's own transfer certificate, made once in Android's keystore; its private key never leaves it. */
    private fun keystore(): KeyStore {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keys.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384)
                    .setCertificateSubject(X500Principal("CN=Goldenage File Transfer"))
                    .setCertificateSerialNumber(BigInteger(64, random))
                    .setCertificateNotBefore(Date(System.currentTimeMillis() - DAY))
                    .setCertificateNotAfter(Date(System.currentTimeMillis() + TEN_YEARS))
                    .build())
            }.generateKeyPair()
        }
        return keys
    }

    private companion object {
        const val ALIAS = "goldenage-transfer"
        const val MAX_CONNECTIONS = 4
        const val BACKLOG = 8
        const val READ_TIMEOUT_MS = 60_000
        /** A request head must arrive within this long of its first byte (INV-593). */
        const val HEAD_MS = 10_000L
        /** The most body a request without a live session may carry (INV-593); pairing needs a few dozen bytes. */
        const val UNPAIRED_BODY = 16 * 1024
        /** A connection that never shows a session closes after this long (INV-593). */
        const val UNPAIRED_LIFETIME_MS = 30_000L
        /** Minimum grace before evicting an unpaired slot when authenticated slots share capacity (GAR-AUDIT-P3-004). */
        const val UNPAIRED_EVICT_GRACE_MS = 2_000L

        fun monotonicMs(): Long = System.nanoTime() / 1_000_000
        const val MAX_REQUESTS_PER_CONNECTION = 100_000
        const val DAY = 24L * 60 * 60 * 1000
        const val TEN_YEARS = 3650L * DAY
    }
}

/** Where remembered computers' token hashes are kept; a test gives its own. */
internal interface TokenMemory {
    fun matches(token: String): Boolean
    /** Persists [token] under [label]; returns false when durable storage failed (GA-IND-013). */
    fun add(token: String, label: String): Boolean
}

/**
 * Who may send (baseline 650; INV-97, INV-111, INV-116, INV-588): a 6-digit code shown on the handheld, typed once; five
 * wrong codes replace it, so a guess has five tries at one code. Replacing the code alone does not slow a guesser, so the
 * receiving session also has a budget (audit A-05): after the first five misses each further miss waits 1, 2, 4, then
 * 8 seconds, a code typed sooner is refused unread, and the tenth miss locks pairing until the person stops and starts
 * receiving, which makes a new gate and code. A right code gives a 64-hex session token and a CSRF value; a remembered
 * computer's token is admitted by its hash alone, without the code, while receiving is open, locked or not. Comparisons
 * are constant-time. Nothing here names, trusts or stores an address or a display name as identity.
 */
internal class TransferGate(private val random: SecureRandom, private val memory: TokenMemory,
    private val cookieName: String = "gt", private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    sealed interface Paired {
        data object WrongCode : Paired
        /** Refused unread: the last wrong code was too recent; another try is answered after [waitMs]. */
        class TooSoon(val waitMs: Long) : Paired
        /** Refused unread: this receiving session had too many wrong codes; only a new session pairs. */
        data object Locked : Paired
        /** Refused: durable storage failed while remembering this computer, so no 1-year cookie is issued (GA-IND-013). */
        data object RememberFailed : Paired
        class Session(val token: String, val csrf: String) : Paired
    }

    private class LiveSession(val csrf: String, val remembered: Boolean)
    private val sessions = HashMap<String, LiveSession>()
    private var attempts = 0
    private var failures = 0
    private var answerFrom: Long? = null

    @Volatile var code: String = newCode()
        private set

    /** True once this receiving session has used its wrong-code budget: no code pairs until receiving starts again. */
    val locked: Boolean get() = synchronized(sessions) { failures >= MAX_FAILURES }

    fun pair(typed: String, remember: Boolean, name: String): Paired = synchronized(sessions) {
        if (failures >= MAX_FAILURES) return Paired.Locked
        val now = clockMs()
        answerFrom?.let { from -> if (now - from < 0) return Paired.TooSoon(from - now) }
        if (!MessageDigest.isEqual(typed.toByteArray(), code.toByteArray())) {
            failures++
            answerFrom = now + waitAfter(failures)
            if (++attempts >= MAX_ATTEMPTS) { code = newCode(); attempts = 0 }
            return if (failures >= MAX_FAILURES) Paired.Locked else Paired.WrongCode
        }
        attempts = 0
        code = newCode()
        val token = hex(32)
        val csrf = hex(16)
        if (remember && !memory.add(token, name.take(40).ifBlank { "Computer" })) return Paired.RememberFailed
        sessions[token] = LiveSession(csrf, remember)
        Paired.Session(token, csrf)
    }

    /** The session token from a Cookie header, when it is a live session or a remembered computer's. */
    fun token(cookie: String?): String? {
        val prefix = "$cookieName="
        val token = cookie?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.takeIf { it.length == 64 } ?: return null
        synchronized(sessions) {
            sessions[token]?.let { live ->
                if (!live.remembered || memory.matches(token)) return token
                sessions.remove(token)
                return null
            }
            if (memory.matches(token)) { sessions[token] = LiveSession(hex(16), true); return token }
        }
        return null
    }

    fun csrf(token: String): String? = synchronized(sessions) { sessions[token]?.csrf }

    /** The session for a write: its cookie's token and the matching CSRF header, or null. */
    fun authorized(cookie: String?, csrfHeader: String?): String? = synchronized(sessions) {
        val token = token(cookie) ?: return null
        val csrf = csrf(token) ?: return null
        token.takeIf { MessageDigest.isEqual(csrf.toByteArray(), (csrfHeader ?: "").toByteArray()) }
    }

    /** The explicit editor permits one active PC; receiving sessions never call this. */
    fun retainOnly(token: String) = synchronized(sessions) { sessions.keys.retainAll(setOf(token)) }

    /** Receiving closed: every live session ends; remembered computers stay remembered. */
    fun clear() = synchronized(sessions) { sessions.clear() }

    private fun newCode(): String = (random.nextInt(900_000) + 100_000).toString()

    private fun hex(bytes: Int): String = ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** A person's mistyping of the first code is answered at once; later misses double the wait from one second. */
    private fun waitAfter(failures: Int): Long = if (failures <= MAX_ATTEMPTS) 0L else FIRST_WAIT_MS shl (failures - MAX_ATTEMPTS - 1)

    companion object {
        private const val MAX_ATTEMPTS = 5
        /** Wrong codes one receiving session allows in all, across every code it shows. */
        const val MAX_FAILURES = 10
        private const val FIRST_WAIT_MS = 1_000L
    }
}

/**
 * In-memory cache + write-through guard for remembered-computer token hashes (GA-IND-013).
 *
 * Avoids synchronous disk reads + JSON parsing on every HTTP request while preserving immediate
 * cross-instance visibility and failing closed when durable persistence fails.
 */
internal class RememberedTokenCache(
    private val backingFile: File,
    /** The file's entries, or null when it cannot be read; a failed read is never kept as the file's (15-06). */
    private val loadFromDisk: () -> Map<String, String>?,
    private val saveToDisk: (Map<String, String>) -> Boolean,
) {
    private data class Stamp(val exists: Boolean, val modified: Long, val length: Long)
    private var cachedStamp: Stamp? = null
    private var cachedEntries: Map<String, String>? = null

    private fun currentStamp(): Stamp =
        if (backingFile.isFile) Stamp(true, backingFile.lastModified(), backingFile.length())
        else Stamp(false, 0L, 0L)

    fun read(): Map<String, String> {
        val stamp = currentStamp()
        val entries = cachedEntries
        if (entries != null && cachedStamp == stamp) return entries
        val loaded = loadFromDisk()?.toMap() ?: return emptyMap()
        cachedEntries = loaded
        cachedStamp = currentStamp()
        return loaded
    }

    fun write(map: Map<String, String>): Boolean {
        val snapshot = map.toMap()
        if (!saveToDisk(snapshot)) {
            cachedEntries = null
            cachedStamp = null
            return false
        }
        cachedEntries = snapshot
        cachedStamp = currentStamp()
        return true
    }

    fun invalidate() {
        cachedEntries = null
        cachedStamp = null
    }
}

/**
 * One remembered computer's stored value: the SHA-256 of its token and when it was remembered (Codex release audit 06,
 * 2026-11-25). The device, not only the browser's one-year cookie, ends the trust after [MAX_AGE_MS]; a value without a
 * time (remembered before this rule) has expired, so that computer pairs again once.
 */
internal object RememberedEntry {
    const val MAX_AGE_MS = 365L * 24 * 60 * 60 * 1000

    fun of(hash: String, issuedMillis: Long) = "$hash|$issuedMillis"

    /** The token hash while [value] is within a year of [now]; null when it has expired or has no time. */
    fun liveHash(value: String, now: Long): String? {
        val hash = value.substringBefore('|', "")
        val issued = value.substringAfter('|', "").toLongOrNull() ?: return null
        return hash.takeIf { it.isNotEmpty() && now >= issued && now - issued < MAX_AGE_MS }
    }
}

/** Computers the person chose to remember: a label and the SHA-256 of their token, never the token itself. */
internal class RememberedComputers(context: Context, private val now: () -> Long = System::currentTimeMillis) :
    TokenMemory {
    private val rawFile = File(context.applicationContext.filesDir, "transfer-remembered.json")
    private val file = KeptAtomicFile(rawFile)

    fun labels(): List<String> = synchronized(fileLock) { live().keys.toList() }

    override fun matches(token: String): Boolean = synchronized(fileLock) {
        val hash = hash(token)
        live().values.any { MessageDigest.isEqual(it.toByteArray(), hash.toByteArray()) }
    }

    override fun add(token: String, label: String): Boolean = synchronized(fileLock) {
        // From the file as it reads now, never a cached or failed read: one that cannot be read is never written over,
        // which would forget every other remembered computer (INV-854; Codex release re-audit 15, finding 15-06).
        val disk = readDisk() ?: return@synchronized false
        // Expired computers are dropped as a new one is remembered; their trust has already ended.
        val all = disk.filterValues { RememberedEntry.liveHash(it, now()) != null }.toMutableMap()
        var name = label; var n = 2
        while (name in all) name = "$label ${n++}"
        all[name] = RememberedEntry.of(hash(token), now())
        write(all)
    }

    /** Label to token hash, for computers still within their year. */
    private fun live(): Map<String, String> {
        val at = now()
        return read().mapNotNull { (label, value) -> RememberedEntry.liveHash(value, at)?.let { label to it } }.toMap()
    }

    fun forget(label: String): Boolean = synchronized(fileLock) { readDisk()?.let { write(it - label) } == true }

    private fun read(): Map<String, String> = cacheFor(rawFile).read()

    private fun write(map: Map<String, String>): Boolean = cacheFor(rawFile).write(map)

    /**
     * The file's entries as it reads now: none when it is not there yet; null when it is there but cannot be read
     * whole, every value text (15-06, 15-07).
     */
    private fun readDisk(): Map<String, String>? = try {
        val o = WholeJson.obj(String(file.readFully(), Charsets.UTF_8))
        if (o.keys().asSequence().any { o.opt(it) !is String }) null
        else o.keys().asSequence().associateWith { o.getString(it) }
    } catch (_: java.io.FileNotFoundException) {
        if (!rawFile.exists() && !File(rawFile.path + ".bak").exists()) emptyMap() else null
    } catch (_: IOException) { null } catch (_: JSONException) { null }

    private fun writeDisk(map: Map<String, String>): Boolean {
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            stream.write(JSONObject(map as Map<*, *>).toString().toByteArray())
            file.finishWrite(stream)
            true
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    private fun cacheFor(path: File): RememberedTokenCache =
        caches.getOrPut(path.absolutePath) { RememberedTokenCache(path, ::readDisk, ::writeDisk) }

    private fun hash(token: String) = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    // AtomicFile does not lock: UI and server instances share the entire read/modify/write operation.
    private companion object {
        private val fileLock = Any()
        private val caches = HashMap<String, RememberedTokenCache>()
    }
}

/**
 * Runs one connection's [work], then [end]. Whatever the work meets ends that connection only, never the launcher
 * (INV-715): an error on a pool thread has no handler, and deep JSON overflowed one before baseline 1095.
 */
internal fun connection(work: () -> Unit, end: () -> Unit) {
    try { work() } catch (_: RuntimeException) { } catch (_: StackOverflowError) { } catch (_: OutOfMemoryError) { }
    finally { end() }
}

/** Keep the browser origin across editor restarts; package namespaces use separate nonprivileged ports. */
internal fun themeEditorPort(packageName: String): Int = EDITOR_PORT_BASE +
    Math.floorMod(packageName.hashCode(), EDITOR_PORT_COUNT)

private const val EDITOR_PORT_BASE = 16_000
private const val EDITOR_PORT_COUNT = 1_024

/** One HTTP/1.1 request, read within strict bounds. */
internal class Request(val method: String, val path: String, private val queryText: String,
    private val headers: Map<String, String>, val body: ByteArray) {
    fun header(name: String): String? = headers[name]
    fun query(name: String): String? = queryText.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
    // Through the depth-checked reader: deep nesting from the network is a bad request, never a stack overflow (INV-714).
    fun json(): JSONObject? = try { ScreenScraperJson.parseObject(String(body, Charsets.UTF_8)) } catch (_: JSONException) { null }

    companion object {
        private const val MAX_HEAD = 8 * 1024
        const val MAX_BODY = 9 * 1024 * 1024

        /**
         * The next request, or null at a clean end; a malformed or oversized one ends the connection. [started] hears
         * the request's first byte; [bodyLimit] decides from the head how much body this request may carry, before a
         * byte of it is read or a buffer is sized from it (INV-593).
         */
        fun read(input: InputStream, started: () -> Unit = {}, bodyLimit: (Map<String, String>) -> Int = { MAX_BODY }): Request? {
            return readScoped(input, started, bodyLimit) { _, _, _ -> MAX_BODY }
        }

        fun readScoped(input: InputStream, started: () -> Unit = {},
            bodyLimit: (Map<String, String>) -> Int = { MAX_BODY },
            routeLimit: (String, String, Map<String, String>) -> Int): Request? {
            val head = ByteArrayOutputStream()
            var matched = 0
            while (matched < 4) {
                val b = input.read()
                if (b < 0) { if (head.size() == 0) return null else throw IOException("truncated") }
                if (head.size() == 0) started()
                head.write(b)
                if (head.size() > MAX_HEAD) throw IOException("head too large")
                matched = when { b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                    b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                    b == '\r'.code -> 1
                    else -> 0 }
            }
            val lines = head.toString("ISO-8859-1").split("\r\n").filter { it.isNotEmpty() }
            val parts = lines.firstOrNull()?.split(' ') ?: throw IOException("no request line")
            if (parts.size != 3 || parts[2] != "HTTP/1.1") throw IOException("bad request line")
            val headers = HashMap<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) throw IOException("bad header")
                val name = line.substring(0, colon).trim().lowercase()
                if (name in headers) throw IOException("repeated header")
                headers[name] = line.substring(colon + 1).trim()
            }
            if (headers["transfer-encoding"] != null) throw IOException("chunked bodies are refused")
            // A length that is not plain digits within Int is invalid framing, never "no body" (INV-615, RFC 9112
            // 6.3): read as 0, the bytes after the head were taken for a second request.
            val declared = headers["content-length"]
            val length = when {
                declared == null -> 0
                declared.isEmpty() || declared.length > 10 || !declared.all { it in '0'..'9' } -> throw IOException("bad length")
                else -> declared.toLong().takeIf { it <= Int.MAX_VALUE }?.toInt() ?: throw IOException("bad length")
            }
            if (length > minOf(MAX_BODY, bodyLimit(headers), routeLimit(parts[0], parts[1], headers))) {
                throw IOException("body too large")
            }
            val body = ByteArray(length)
            var at = 0
            while (at < length) { val n = input.read(body, at, length - at); if (n < 0) throw IOException("truncated"); at += n }
            val target = parts[1]
            return Request(parts[0], target.substringBefore('?'), target.substringAfter('?', ""), headers, body)
        }
    }
}

/**
 * A connection's bytes under one deadline at a time (audit A-06, INV-593): before each read the socket's timeout is
 * lowered to what is left, so neither one slow read nor a trickle of single bytes outlives it.
 */
internal class TimedInput(private val input: InputStream, private val nowMs: () -> Long, private val setTimeout: (Int) -> Unit) :
    InputStream() {
    private var deadline = Long.MAX_VALUE

    fun limit(ms: Long) { deadline = nowMs() + ms }
    fun unlimited() { deadline = Long.MAX_VALUE }

    override fun read(): Int { arm(); return input.read() }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int { arm(); return input.read(bytes, offset, length) }
    override fun close() = input.close()

    private fun arm() {
        if (deadline == Long.MAX_VALUE) return
        val left = deadline - nowMs()
        if (left <= 0) throw java.net.SocketTimeoutException("request deadline")
        setTimeout(left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

/**
 * Fixed-capacity connection admission pool with unpaired eviction fairness (GAR-AUDIT-P3-004, INV-593, INV-665).
 *
 * Keeps the 4-slot cap intact, never evicts an authenticated/paired client, and prevents 4 idle unauthenticated LAN
 * sockets from starving incoming clients by evicting the oldest unpaired connection when capacity is exhausted.
 */
internal class ConnectionSlotPool<T : Any>(
    private val maxConnections: Int,
    private val unpairedGraceMs: Long = 2_000L,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Slot<T>(val client: T, val openedMs: Long, var authenticated: Boolean = false)

    sealed interface Admission<out T> {
        data class Admitted<T>(val evicted: T? = null) : Admission<T>
        data object Full : Admission<Nothing>
    }

    private val slots = LinkedHashMap<T, Slot<T>>()
    private var stopped = false

    fun admit(client: T): Admission<T> {
        if (stopped) return Admission.Full
        val now = nowMs()
        if (slots.size < maxConnections) {
            slots[client] = Slot(client, now)
            return Admission.Admitted(null)
        }
        val unpaired = slots.values.filter { !it.authenticated }
        if (unpaired.isEmpty()) return Admission.Full
        // If all slots are occupied by unauthenticated clients, evict the oldest immediately so strangers cannot starve
        // legitimate clients; otherwise evict the oldest unpaired client past the grace period.
        val victim = if (unpaired.size == slots.size) {
            unpaired.minByOrNull { it.openedMs }
        } else {
            unpaired.filter { now - it.openedMs >= unpairedGraceMs }.minByOrNull { it.openedMs }
        } ?: return Admission.Full
        slots.remove(victim.client)
        slots[client] = Slot(client, now)
        return Admission.Admitted(victim.client)
    }

    fun markAuthenticated(client: T) {
        slots[client]?.authenticated = true
    }

    fun retire(client: T): Boolean = slots.remove(client) != null

    fun stopAll(): List<T> {
        stopped = true
        return slots.keys.toList().also { slots.clear() }
    }
}

/** One response, always with the browser protections. */
internal class Response(private val status: Int, private val type: String, private val body: ByteArray) {
    val isOk: Boolean get() = status in 200..299
    private val extra = ArrayList<Pair<String, String>>()

    fun with(name: String, value: String): Response { extra += name to value; return this }

    fun write(out: OutputStream) {
        val head = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\n")
            .append("Content-Type: $type\r\nContent-Length: ${body.size}\r\n")
            .append("X-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\n")
            .append("Referrer-Policy: no-referrer\r\n")
            .append("Content-Security-Policy: default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'self'; ")
            .append("img-src 'self'; font-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'\r\n")
        extra.forEach { (n, v) -> head.append("$n: $v\r\n") }
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1)); out.write(body); out.flush()
    }

    companion object {
        fun text(status: Int, text: String) = Response(status, "text/plain; charset=utf-8", text.toByteArray())
        fun json(o: JSONObject, status: Int = 200) = Response(status, "application/json", o.toString().toByteArray())
        private fun reason(status: Int) = when (status) {
            200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"
            409 -> "Conflict"; 421 -> "Misdirected Request"; 422 -> "Unprocessable Content"; 423 -> "Locked"
            429 -> "Too Many Requests"; else -> "Error"
        }
    }
}
