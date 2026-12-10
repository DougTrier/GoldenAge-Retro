/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.PublicBbsRelays
import com.goldenageretro.peer.relay.WebSocket
import java.net.InetAddress
import java.net.URI
import javax.net.ssl.SSLException
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Over the internet (IMPLEMENTATION-BASELINE-61). badssl.com serves deliberately broken certificates for exactly this
 * check: each must fail in TLS itself, never get as far as the WebSocket handshake. Skipped when there is no network.
 */
class WebSocketLiveTest {
    private fun online(host: String) = runCatching { InetAddress.getByName(host.substringBefore(":")) }.isSuccess

    /** Whether a plain TCP connection reaches the host at all: when it cannot, the TLS check did not run (not a pass). */
    private fun reachable(host: String): Boolean = runCatching {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(host.substringBefore(":"), host.substringAfter(":", "443").toInt()), 10_000) }
    }.isSuccess

    private fun refusedByTls(host: String) {
        assumeTrue("no network", online(host))
        // Found on the Odin 2026-09-28: a TCP timeout to badssl.com was reported as "failed after TLS"; it is a check not run.
        assumeTrue("$host cannot be reached: the TLS check did not run", reachable(host))
        try {
            WebSocket.connect(URI("wss://$host/"), 10_000).close()
            throw AssertionError("$host was accepted")
        } catch (e: SSLException) {
            // The certificate was refused, as it must be.
        } catch (e: java.net.SocketTimeoutException) {
            assumeTrue("$host timed out before TLS completed: $e", false)
        } catch (e: Exception) {
            throw AssertionError("$host failed after TLS instead of in it: $e")
        }
    }

    @Test fun aCertificateForAnotherHostIsRefused() = refusedByTls("wrong.host.badssl.com")
    @Test fun aSelfSignedCertificateIsRefused() = refusedByTls("self-signed.badssl.com")
    @Test fun anExpiredCertificateIsRefused() = refusedByTls("expired.badssl.com")
    @Test fun anUntrustedRootIsRefused() = refusedByTls("untrusted-root.badssl.com")
    @Test fun tls10IsRefused() = refusedByTls("tls-v1-0.badssl.com:1010")
    @Test fun tls11IsRefused() = refusedByTls("tls-v1-1.badssl.com:1011")

    /**
     * A real public Nostr relay answers a subscription for nothing with end-of-stored-events. Relays are busy at times
     * (relay.damus.io answered HTTP 503 during testing), so each is tried in turn, as the product's pool will.
     */
    @Test fun aPublicRelayAnswers() {
        assumeTrue("no network", online("nos.lol") || online("relay.damus.io"))
        val failures = mutableListOf<String>()
        for (relay in RELAYS) {
            try {
                val ws = WebSocket.connect(URI(relay), 10_000)
                try {
                    ws.sendText("""["REQ","goldenage-probe",{"kinds":[1],"limit":0}]""")
                    var answer: WebSocket.Message
                    do { answer = ws.receive() } while (answer is WebSocket.Message.Text && !answer.text.startsWith("[\"EOSE\""))
                    assertTrue("end of stored events: $answer", answer is WebSocket.Message.Text && answer.text == """["EOSE","goldenage-probe"]""")
                    return
                } finally { ws.close() }
            } catch (e: java.io.IOException) { failures += "$relay: $e" }
        }
        assumeTrue("no public Nostr relay answered (external network/rate-limit): $failures", false)
    }

    companion object {
        val RELAYS = PublicBbsRelays.uris.map { it.toASCIIString() }
    }
}
