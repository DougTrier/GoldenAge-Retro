/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.VersionRange
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.net.DirectConnection
import java.net.DatagramSocket
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** INV-328: real encrypted direct UDP through the emulator's LAN gateway. Host fixture bridges ports 18997/18998. */
@RunWith(AndroidJUnit4::class)
class LocalNetworkConnectionTest {
    @Test fun grantedLocalAccessCarriesEncryptedTrafficBothWays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(android.os.Build.MODEL.contains("sdk_gphone"))
        assertTrue("planned prerequisite: actual local-network grant", LocalNetworkAccess.allowed(context))
        val gatewayA = InetSocketAddress("10.0.2.2", 18997)
        val gatewayB = InetSocketAddress("10.0.2.2", 18998)
        DatagramSocket().use { aSocket -> DatagramSocket().use { bSocket ->
            val caller = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 1))
            val host = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 1))
            val c = caller.receive(host.receive(caller.start())!!) as HandshakeOutcome.Verified
            val h = host.finish(c.finalMessage!!) as HandshakeOutcome.Verified
            val receivedA = mutableListOf<String>()
            val receivedB = mutableListOf<String>()
            val a = DirectConnection(aSocket, c.session, System::currentTimeMillis) { _, bytes -> receivedA += bytes.toString(Charsets.UTF_8) }
            val b = DirectConnection(bSocket, h.session, System::currentTimeMillis) { _, bytes -> receivedB += bytes.toString(Charsets.UTF_8) }
            a.addCandidates(listOf(gatewayA)); b.addCandidates(listOf(gatewayB))
            fun pumpUntil(condition: () -> Boolean) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
                while (!condition()) {
                    assertTrue("direct connection timed out", android.os.SystemClock.elapsedRealtime() < deadline)
                    a.pump(5); b.pump(5)
                }
            }
            pumpUntil { a.state == DirectConnection.State.CONNECTED && b.state == DirectConnection.State.CONNECTED }
            assertEquals(gatewayA, a.remote); assertEquals(gatewayB, b.remote)
            a.link.send(ReliableLink.CHAT, "caller encrypted".toByteArray())
            b.link.send(ReliableLink.CHAT, "host encrypted".toByteArray())
            pumpUntil { receivedA.isNotEmpty() && receivedB.isNotEmpty() }
            assertEquals(listOf("host encrypted"), receivedA)
            assertEquals(listOf("caller encrypted"), receivedB)
        } }
    }
}
