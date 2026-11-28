/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Platform TLS over a socket to an already checked address (INV-242, INV-214, INV-225; IMPLEMENTATION-BASELINE-492).
 *
 * The socket connects to the [InetAddress] [ProviderDestination] judged, never to the name, so a second DNS answer
 * cannot move it. TLS is layered over it with the target's name for SNI and certificate checks. Two things a plain
 * `SSLSocket` leaves to platform defaults are set explicitly, because those defaults differ: on the Odin (Android 11)
 * they accepted a certificate for another host and TLS 1.0/1.1 where the PC's Java refused both (found 2026-09-28,
 * OWASP MASTG-TEST-0234). Only TLS 1.3 and 1.2 are enabled, endpoint identification is "HTTPS", and after the handshake
 * the negotiated protocol is checked again, so a platform that ignored the list cannot carry on over an older one.
 */
object TlsConnector : Connector {
    private val allowed = setOf("TLSv1.3", "TLSv1.2")

    override fun open(address: InetAddress, target: HttpsTarget, connectTimeoutMs: Int, readTimeoutMs: Int): Channel {
        val raw = Socket()
        var channel: Channel? = null
        try {
            raw.connect(InetSocketAddress(address, target.port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tls = factory.createSocket(raw, target.bareHost, target.port, true) as SSLSocket
            val protocols = tls.supportedProtocols.filter { it in allowed }.toTypedArray()
            if (protocols.isEmpty()) throw SSLHandshakeException("TLS 1.2 or later is unavailable")
            tls.sslParameters = tls.sslParameters.apply {
                this.protocols = protocols
                // A plain SSLSocket checks the chain but not that it names this host: ask for it.
                endpointIdentificationAlgorithm = "HTTPS"
                if (!target.literalAddress) serverNames = listOf(SNIHostName(target.bareHost))
            }
            tls.startHandshake()
            if (tls.session.protocol !in allowed) throw SSLHandshakeException("negotiated a protocol older than TLS 1.2")
            channel = SocketChannel(tls)
            return channel
        } finally {
            // Every failed attempt closes its socket, whatever failed (the leak nostr-tools #550 had).
            if (channel == null) try { raw.close() } catch (_: IOException) { }
        }
    }

    private class SocketChannel(private val socket: SSLSocket) : Channel {
        override val input: InputStream = socket.inputStream
        override val output: OutputStream = socket.outputStream
        override fun readTimeout(millis: Int) { socket.soTimeout = millis }
        override fun close() = socket.close()
    }
}
