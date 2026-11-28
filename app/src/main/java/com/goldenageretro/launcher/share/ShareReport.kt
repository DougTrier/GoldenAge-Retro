/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder

/** Where the new copy tells the sharing device it is installed: that device's nearby page and the browser's session. */
internal data class ReportTarget(val host: String, val port: Int, val session: String)

/** What the sharing device answered. */
internal enum class ReportResult {
    /** The sharing device sent exactly this file: it now says Installed. */
    Confirmed,
    /** The sharing device sent a different file than the one installed here. */
    Different,
    /** No answer: the page was closed, or this device is on another network. */
    NoAnswer,
    /** Anything else, such as a session the page no longer knows. */
    Refused,
}

/**
 * The report-back that proves "installed" (IMP-32.17, baseline 1069, INV-674 to INV-676): the nearby page's last step
 * opens the new copy, which, once the person says so, tells the sharing device the SHA-256 of its own installed file.
 * The sharing device says Installed only when that is the very file it sent.
 *
 * A link from a web page is untrusted (Android's "Unsafe use of deep links"; TikTok, 2022: a deep link's query
 * parameter made the app load any address). So:
 * - **Only a local device:** the address is an IPv4 literal on a private network (10/8, 172.16/12, 192.168/16), never
 *   a name to look up, so no DNS and nothing on the internet is ever contacted.
 * - **Only the person's yes:** nothing is sent until they press Tell it; the screen names the address first.
 * - **Only one fixed request:** a GET of `/s/<session>/installed/<sha256>`. Nothing else is read from the link, and
 *   nothing from the answer is shown except its status.
 * - **Only this app opens it:** the page's link names this app's package, so Chrome hands it to no other app.
 */
internal object ShareReport {
    const val SCHEME = "goldenage-share"
    const val HOST = "report"
    const val TIMEOUT_MS = 10_000
    private const val SESSION_LENGTH = 22 // 16 random bytes, base64url without padding (NearbyServer.TOKEN_BYTES)
    private const val STATUS_LIMIT = 64

    /** The intent link the download page offers once the file is installed: this app only, the page as fallback. */
    fun link(hostPort: String, session: String, packageName: String, fallback: String): String =
        "intent://$HOST?to=$hostPort&s=$session#Intent;scheme=$SCHEME;package=$packageName;" +
            "S.browser_fallback_url=${URLEncoder.encode(fallback, "UTF-8")};end"

    /** A report target, or null for anything but this exact shape. */
    fun parse(scheme: String?, host: String?, to: String?, session: String?): ReportTarget? {
        if (scheme != SCHEME || host != HOST || to == null || session == null) return null
        if (session.length != SESSION_LENGTH || !session.all { (it in 'A'..'Z') || (it in 'a'..'z') || (it in '0'..'9') || it == '-' || it == '_' }) return null
        val address = to.substringBeforeLast(':', "")
        val port = to.substringAfterLast(':', "").takeIf { it.length in 4..5 && it.all { c -> c in '0'..'9' } }?.toInt()
            ?: return null
        if (port !in 1024..65535 || octets(address)?.let(::private) != true) return null
        return ReportTarget(address, port, session)
    }

    /** Four decimal parts, 0 to 255, no leading zeros or signs: an IPv4 literal and nothing else. */
    fun octets(text: String): IntArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        return IntArray(4) { i ->
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' } || (part.length > 1 && part[0] == '0')) return null
            part.toInt().takeIf { it <= 255 } ?: return null
        }
    }

    /** RFC 1918 private networks: what a home Wi-Fi or an Android hotspot gives a device. */
    fun private(o: IntArray): Boolean =
        o[0] == 10 || (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168)

    /** The one request, as bytes: nothing from the link but the checked address, port and session. */
    fun request(target: ReportTarget, sha256: String): String =
        "GET /s/${target.session}/installed/$sha256 HTTP/1.1\r\nHost: ${target.host}:${target.port}\r\n" +
            "Connection: close\r\n\r\n"

    /** Sends the report and reads only the status. Blocking; plain sockets, so nothing else is fetched or followed. */
    fun send(target: ReportTarget, sha256: String, timeoutMs: Int = TIMEOUT_MS): ReportResult {
        val octets = octets(target.host) ?: return ReportResult.Refused
        val address = InetAddress.getByAddress(ByteArray(4) { octets[it].toByte() })
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, target.port), timeoutMs)
                socket.soTimeout = timeoutMs
                socket.getOutputStream().apply { write(request(target, sha256).toByteArray(Charsets.US_ASCII)); flush() }
                result(statusLine(socket.getInputStream()))
            }
        } catch (_: IOException) { ReportResult.NoAnswer }
    }

    fun result(statusLine: String?): ReportResult = if (statusLine == null) ReportResult.NoAnswer else when (statusLine.split(' ').getOrNull(1)) {
        "200" -> ReportResult.Confirmed
        "409" -> ReportResult.Different
        else -> ReportResult.Refused
    }

    private fun statusLine(input: java.io.InputStream): String? {
        val line = StringBuilder()
        while (line.length < STATUS_LIMIT) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            line.append(c.toChar())
        }
        return line.toString()
    }
}
