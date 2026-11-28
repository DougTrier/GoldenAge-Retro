/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import com.goldenageretro.security.http.AddressKind
import com.goldenageretro.security.http.Channel
import com.goldenageretro.security.http.Connector
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ProviderDestination
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * The reviewed connector for a GameStream host (INV-394 as amended, IMP-30.04, baseline 644;
 * docs/plans/SUNSHINE-PAIRING-DESIGN.md). It goes only to a private-network address (RFC 1918 or unique-local, checked
 * again here after [ProviderDestination]) and only to two ports, and the port decides the transport:
 *
 * - **47989, plain HTTP:** the host's public `serverinfo`, the four pairing phases (protected by the PIN-derived key)
 *   and `unpair`. Nothing secret travels in the clear: the phases carry certificates, random challenges and encrypted
 *   hashes.
 * - **47984, TLS 1.2 or 1.3:** after pairing, only to the exact certificate pinned at pairing ([pinned], DER), with this
 *   device's certificate from [clientKeys]. A GameStream host's certificate names no host, so the exact pin replaces
 *   name checking; a changed certificate fails and the person pairs again (the lesson of CVE-2026-32253: an exact match,
 *   never a lenient callback).
 *
 * Any other port, address or missing pin is an [IOException] before a byte is sent.
 */
class GameStreamConnector(
    private val pinned: ByteArray? = null,
    private val clientKeys: Array<KeyManager>? = null,
) : Connector {
    override fun open(address: InetAddress, target: HttpsTarget, connectTimeoutMs: Int, readTimeoutMs: Int): Channel {
        if (ProviderDestination.classify(address.address) !in PRIVATE) throw IOException("not a private address")
        val tls = when (target.port) {
            HTTP_PORT -> false
            HTTPS_PORT -> true
            else -> throw IOException("not a GameStream port")
        }
        if (tls && (pinned == null || clientKeys == null)) throw IOException("not paired")
        val raw = Socket()
        var channel: Channel? = null
        try {
            raw.connect(InetSocketAddress(address, target.port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            channel = if (!tls) SocketChannel(raw) else SocketChannel(handshake(raw, address, target.port))
            return channel
        } finally {
            if (channel == null) try { raw.close() } catch (_: IOException) { }
        }
    }

    private fun handshake(raw: Socket, address: InetAddress, port: Int): SSLSocket {
        val context = SSLContext.getInstance("TLS").apply {
            init(clientKeys, arrayOf(PinnedTrust(checkNotNull(pinned))), SecureRandom())
        }
        val socket = context.socketFactory.createSocket(raw, address.hostAddress, port, true) as SSLSocket
        val protocols = socket.supportedProtocols.filter { it in ALLOWED }.toTypedArray()
        if (protocols.isEmpty()) throw SSLHandshakeException("TLS 1.2 or later is unavailable")
        socket.enabledProtocols = protocols
        socket.startHandshake()
        if (socket.session.protocol !in ALLOWED) throw SSLHandshakeException("negotiated a protocol older than TLS 1.2")
        return socket
    }

    /** Accepts exactly one certificate, compared in constant time; trusts no issuer and checks no clients. */
    // Lint warns on every custom trust manager because most disable checking. This one only narrows it: it accepts the
    // exact certificate kept at pairing and refuses everything else, the approved GameStream exception (INV-242, INV-549).
    @android.annotation.SuppressLint("CustomX509TrustManager")
    private class PinnedTrust(private val pinned: ByteArray) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            if (!MessageDigest.isEqual(leaf.encoded, pinned)) throw CertificateException("not the paired host")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("this side is never a server")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class SocketChannel(private val socket: Socket) : Channel {
        override val input: InputStream = socket.inputStream
        override val output: OutputStream = socket.outputStream
        override fun readTimeout(millis: Int) { socket.soTimeout = millis }
        override fun close() = socket.close()
    }

    companion object {
        const val HTTP_PORT = 47989
        const val HTTPS_PORT = 47984
        private val ALLOWED = setOf("TLSv1.3", "TLSv1.2")
        private val PRIVATE = setOf(AddressKind.Private, AddressKind.UniqueLocal)
    }
}
