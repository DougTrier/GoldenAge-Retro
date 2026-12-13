/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import com.goldenageretro.launcher.transfer.ConnectionSlotPool
import com.goldenageretro.launcher.transfer.Request
import com.goldenageretro.launcher.transfer.TimedInput
import com.goldenageretro.launcher.transfer.connection
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The nearby page (IMP-32.17, baseline 1063, INV-664 to INV-666): Goldenage's own app file for a browser on the same
 * Wi-Fi, while the person keeps it open. Plain HTTP by decision (OFFLINE-FEATURE-PARITY.md): a certificate warning on
 * someone else's phone is a wall, and Chrome asks nothing for a local address (October 2026).
 *
 * - **Only one file:** the page and this app's installed file; nothing else is ever read or listed (CVE-2019-6447: ES
 *   File Explorer's always-open port served any file to its LAN).
 * - **Only while open:** bound to the Wi-Fi's own address, never all interfaces; closed on Stop, expiry or a network
 *   change, so the port is refused, not merely denied.
 * - **A code:** six digits shown on this device, typed once or carried by its QR code, open a session whose secret is in
 *   its address (no cookie, so a browser that hands the download to Android's own downloader still has it). Five wrong
 *   codes replace it; ten close the page.
 * - **Bounds:** four connections, a head within ten seconds, 8 KiB of headers, no request bodies, and one range only
 *   (CVE-2011-3192: many overlapping ranges exhausted Apache), resumed only against the same file (its SHA-256 ETag).
 */
internal class NearbyServer(private val address: InetAddress, private val facts: AppPackageFacts,
    private val fileSha256: String, private val packageName: String = "com.goldenageretro.launcher",
    private val onActivity: () -> Unit) {
    private val random = SecureRandom()
    private val pool = Executors.newFixedThreadPool(MAX_CONNECTIONS)
    private val clients = mutableSetOf<Socket>()
    private val slotPool = ConnectionSlotPool<Socket>(MAX_CONNECTIONS)
    private var server: ServerSocket? = null
    @Volatile private var stopped = false
    private val lock = Any()
    private var wrong = 0
    private var wrongTotal = 0
    /** The six digits shown on this device; replaced after five wrong tries. */
    @Volatile var code: String = newCode()
        private set
    /** Ten wrong codes this session: the page closes and says so. */
    @Volatile var locked = false
        private set
    private val sessions = LinkedHashSet<String>()
    /** Downloads that reached the file's last byte; a browser's probes and broken-off tries are not counted. */
    @Volatile var downloads = 0
        private set
    /** Each browser session's last report from the new copy: true when it installed the very file sent (baseline 1069). */
    private val reports = mutableMapOf<String, Boolean>()
    /** Sessions whose new copy reported this exact file: only these are "installed" (INV-675). */
    val installed: Int get() = synchronized(lock) { reports.count { it.value } }
    /** Sessions whose new copy reported a different file. */
    val different: Int get() = synchronized(lock) { reports.count { !it.value } }

    val port: Int get() = server?.localPort ?: 0
    val origin: String get() = "http://${address.hostAddress}:$port"
    /** What the QR code carries: the page's address with the code, so a camera opens it with nothing typed. */
    val link: String get() = "$origin/c/$code"

    fun start() {
        val socket = ServerSocket(0, BACKLOG, address)
        server = socket
        Thread({ accept(socket) }, "goldenage-nearby").apply { isDaemon = true; start() }
    }

    fun stop() {
        val open = synchronized(clients) {
            stopped = true
            slotPool.stopAll()
            clients.toList().also { clients.clear() }
        }
        runCatching { server?.close() }
        open.forEach { runCatching { it.close() } }
        pool.shutdownNow()
        synchronized(lock) { sessions.clear(); reports.clear() }
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: IOException) { return }
            val (admitted, evicted) = synchronized(clients) {
                if (stopped) false to null
                else when (val res = slotPool.admit(client)) {
                    ConnectionSlotPool.Admission.Full -> false to null
                    is ConnectionSlotPool.Admission.Admitted -> {
                        if (res.evicted != null) clients.remove(res.evicted)
                        clients.add(client)
                        true to res.evicted
                    }
                }
            }
            if (evicted != null) runCatching { evicted.close() }
            if (!admitted) { runCatching { client.close() }; continue }
            // As File Transfer's: whatever one connection meets ends that connection only (INV-715).
            try { pool.execute { connection({ serve(client) }) { retire(client) } } }
            catch (_: RejectedExecutionException) { retire(client) }
        }
    }

    private fun retire(client: Socket) {
        synchronized(clients) {
            slotPool.retire(client)
            clients.remove(client)
        }
        runCatching { client.close() }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = HEAD_MS
            // A head must arrive whole within HEAD_MS of its first byte, so a trickle never holds a slot (INV-593).
            val timed = TimedInput(client.getInputStream(), { System.nanoTime() / 1_000_000 }) { client.soTimeout = it }
            val input = BufferedInputStream(timed)
            val output = client.getOutputStream()
            var served = 0
            while (!stopped && served < MAX_REQUESTS) {
                timed.unlimited()
                client.soTimeout = HEAD_MS
                val request = Request.read(input, started = { timed.limit(HEAD_MS.toLong()) }, bodyLimit = { 0 }) ?: break
                served++
                if (request.path.startsWith("/s/")) {
                    val token = request.path.removePrefix("/s/").substringBefore('/')
                    if (synchronized(lock) { token in sessions }) {
                        synchronized(clients) { slotPool.markAuthenticated(client) }
                    }
                }
                val keep = respond(request, output)
                if (!keep || request.header("connection")?.equals("close", ignoreCase = true) == true) break
            }
        } catch (_: SocketTimeoutException) { } catch (_: IOException) { }
    }

    /** One answer; false when the connection should close. */
    internal fun respond(request: Request, out: OutputStream): Boolean {
        // DNS rebinding: only this address and port is answered.
        if (request.header("host") != "${address.hostAddress}:$port") return text(out, 421, "Wrong host")
        if (request.method != "GET" && request.method != "HEAD") return text(out, 405, "Not allowed")
        val path = request.path
        return when {
            path == "/" -> page(out, NearbyPage.codeForm(wrongTried = false))
            path == "/c" -> pair(out, request.query("code").orEmpty())
            path.startsWith("/c/") -> pair(out, path.removePrefix("/c/"))
            path.startsWith("/s/") -> session(request, out, path.removePrefix("/s/"))
            else -> text(out, 404, "Not found")
        }
    }

    private sealed interface PairDecision {
        data object Locked : PairDecision
        data object Rejected : PairDecision
        data class Paired(val token: String) : PairDecision
    }

    private fun pair(out: OutputStream, typed: String): Boolean {
        val decision = synchronized(lock) {
            when {
                locked -> PairDecision.Locked
                typed.length == CODE_LENGTH && typed.all { it in '0'..'9' } && constantTimeEquals(typed, code) -> {
                    wrong = 0
                    val issued = token()
                    if (sessions.size >= MAX_SESSIONS) {
                        val oldest = sessions.iterator().run { next().also { remove() } }
                        reports.remove(oldest)
                    }
                    sessions += issued
                    PairDecision.Paired(issued)
                }
                else -> {
                    wrong++; wrongTotal++
                    if (wrongTotal >= MAX_WRONG_TOTAL) locked = true
                    else if (wrong >= MAX_WRONG) { code = newCode(); wrong = 0 }
                    PairDecision.Rejected
                }
            }
        }
        return when (decision) {
            PairDecision.Locked -> page(out, NearbyPage.closed(), 423)
            PairDecision.Rejected -> page(out, NearbyPage.codeForm(wrongTried = true), 403)
            is PairDecision.Paired -> {
                onActivity()
                redirect(out, "/s/${decision.token}/")
            }
        }
    }

    private fun session(request: Request, out: OutputStream, rest: String): Boolean {
        val token = rest.substringBefore('/')
        val known = synchronized(lock) { token in sessions }
        if (!known) return page(out, NearbyPage.codeForm(wrongTried = false), 401)
        onActivity()
        val name = AppPackage.fileName(facts.versionName)
        val hostPort = "${address.hostAddress}:$port"
        val after = rest.substringAfter('/', "")
        return when {
            after == "" -> page(out, NearbyPage.download(request.header("user-agent"), facts, fileSha256, name,
                ShareReport.link(hostPort, token, packageName, "http://$hostPort/s/$token/")))
            after == name -> file(request, out)
            after.startsWith(INSTALLED) -> installed(out, token, after.removePrefix(INSTALLED))
            else -> text(out, 404, "Not found")
        }
    }

    /**
     * The new copy's report (ShareReport): the SHA-256 of the file it was installed from. Only a well-formed SHA-256
     * counts; one per session, the last kept, so a report sent twice is counted once (INV-675).
     */
    private fun installed(out: OutputStream, token: String, reported: String): Boolean {
        if (reported.length != SHA_LENGTH || !reported.all { it in '0'..'9' || it in 'a'..'f' }) return text(out, 404, "Not found")
        val same = constantTimeEquals(reported, fileSha256)
        synchronized(lock) { if (token in sessions) reports[token] = same else return text(out, 401, "Unknown session") }
        return if (same) text(out, 200, "Installed") else text(out, 409, "A different file")
    }

    /** The app file, streamed; one range at most, and only when it names this exact file (If-Range: its ETag). */
    private fun file(request: Request, out: OutputStream): Boolean {
        val total = facts.file.length()
        val etag = "\"$fileSha256\""
        val range = Ranges.single(request.header("range"), total)
            ?.takeIf { request.header("if-range").let { it == null || it == etag } }
        val start = range?.first ?: 0L
        val end = range?.last ?: (total - 1)
        val head = StringBuilder()
            .append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            .append("Content-Type: ").append(AppPackage.MIME).append("\r\n")
            .append("Content-Length: ").append(end - start + 1).append("\r\n")
            .append("Content-Disposition: attachment; filename=\"").append(AppPackage.fileName(facts.versionName)).append("\"\r\n")
            .append("Accept-Ranges: bytes\r\nETag: ").append(etag).append("\r\n")
        if (range != null) head.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
        head.append(SAFE_HEADERS).append("\r\n")
        out.write(head.toString().toByteArray(Charsets.US_ASCII))
        if (request.method == "HEAD") { out.flush(); return true }
        var left = end - start + 1
        FileInputStream(facts.file).use { input ->
            input.channel.position(start)
            val buffer = ByteArray(BUFFER)
            while (left > 0 && !stopped) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) break
                out.write(buffer, 0, read)
                left -= read
                onActivity()
            }
        }
        out.flush()
        // Chrome on the Odin made three requests for one download (October 30): only one that ends the file counts.
        if (left == 0L && end == total - 1) synchronized(lock) { downloads++ }
        return true
    }

    private fun page(out: OutputStream, html: String, status: Int = 200): Boolean {
        val body = html.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 $status ${reason(status)}\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n$SAFE_HEADERS\r\n").toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
        return true
    }

    private fun redirect(out: OutputStream, to: String): Boolean {
        out.write(("HTTP/1.1 303 See Other\r\nLocation: $to\r\nContent-Length: 0\r\n$SAFE_HEADERS\r\n")
            .toByteArray(Charsets.US_ASCII))
        out.flush()
        return true
    }

    private fun text(out: OutputStream, status: Int, text: String): Boolean {
        val body = text.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 $status ${reason(status)}\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n$SAFE_HEADERS\r\n").toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
        return false
    }

    private fun newCode(): String = (random.nextInt(900_000) + 100_000).toString()
    private fun token(): String = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    internal companion object {
        const val MAX_CONNECTIONS = 4
        const val BACKLOG = 8
        const val HEAD_MS = 10_000
        const val MAX_REQUESTS = 64
        const val CODE_LENGTH = 6
        const val MAX_WRONG = 5
        const val MAX_WRONG_TOTAL = 10
        const val TOKEN_BYTES = 16
        const val BUFFER = 64 * 1024
        const val INSTALLED = "installed/"
        const val SHA_LENGTH = 64
        /** No caching, sniffing, framing, referrer or script from elsewhere. */
        const val SAFE_HEADERS = "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; img-src data:; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n"

        private const val MAX_SESSIONS = 64

        fun constantTimeEquals(a: String, b: String): Boolean =
            java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

        fun reason(status: Int) = when (status) {
            200 -> "OK"; 206 -> "Partial Content"; 303 -> "See Other"; 401 -> "Unauthorized"; 403 -> "Forbidden"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"; 421 -> "Misdirected Request"; 423 -> "Locked"
            else -> "Error"
        }
    }
}

/** One byte range, or null for the whole file: "bytes=a-b", "bytes=a-" or "bytes=-n"; several ranges are refused. */
internal object Ranges {
    fun single(header: String?, total: Long): LongRange? {
        val spec = header?.trim()?.takeIf { it.startsWith("bytes=") }?.removePrefix("bytes=") ?: return null
        if (',' in spec || total <= 0) return null
        val first = spec.substringBefore('-', "").trim()
        val last = spec.substringAfter('-', "").trim()
        if (first.length > 19 || last.length > 19) return null
        return when {
            first.isEmpty() -> last.toLongOrNull()?.takeIf { it > 0 }?.let { maxOf(0, total - it) until total }
            else -> {
                val a = first.toLongOrNull() ?: return null
                val b = if (last.isEmpty()) total - 1 else (last.toLongOrNull() ?: return null).coerceAtMost(total - 1)
                if (a < 0 || a > b || a >= total) null else a..b
            }
        }
    }
}
