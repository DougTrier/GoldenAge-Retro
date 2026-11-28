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

package com.goldenageretro.bbs

import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Why a call ended, as the caller is told (IMPLEMENTATION-BASELINE-548; BBS-CONNECTION-CONTRACT.md §6): every reason the BBS
 * gives has its own [BbsDialer.Ending], and the BBS's goodbye survives a lost datagram, because the link stays up until the
 * goodbye is acknowledged (bounded) instead of closing with it still in flight.
 */
class CallEndingTest {
    @get:Rule val temp = TemporaryFolder()

    /** Every reason the BBS can give, and this device's own network, names an ending of its own; nothing else is guessed. */
    @Test fun everyReasonTheBbsGivesHasItsOwnEnding() {
        val endings = BbsGuest.REASONS.associateWith { BbsDialer.endingOf(it) }
        assertTrue("each BBS reason has an ending: $endings", endings.values.none { it == null })
        assertEquals(BbsDialer.Ending.TIME_UP, BbsDialer.endingOf(BbsGuest.TIME_UP))
        assertEquals(BbsDialer.Ending.KICKED, BbsDialer.endingOf(BbsGuest.KICKED))
        assertEquals(BbsDialer.Ending.CLOSED, BbsDialer.endingOf(BbsGuest.CLOSED))
        assertEquals(BbsDialer.Ending.NETWORK, BbsDialer.endingOf(BbsDialer.NETWORK))
        assertEquals("each ending is said once, so no two reasons share words",
            BbsDialer.Ending.entries.toSet(), (BbsGuest.REASONS + BbsDialer.NETWORK).map { BbsDialer.endingOf(it) }.toSet())
        assertNull("no reason: the plain status", BbsDialer.endingOf(null))
        assertNull("a reason this version does not know is not guessed", BbsDialer.endingOf("rebooted"))
        assertEquals(BbsDialer.Ending.KICKED, BbsDialer.View("555", BbsDialer.Status.ENDED, endReason = "kicked").ending)
    }

    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val here = { s: DatagramSocket -> listOf(InetSocketAddress(loopback, s.localPort)) }

    /** A caller's socket that loses the next [lose] datagrams it receives, as a busy network does. */
    private class LossySocket : DatagramSocket() {
        val lose = AtomicInteger()
        val lost = AtomicInteger()
        override fun receive(p: DatagramPacket) {
            while (true) {
                super.receive(p)
                if (lose.get() > 0 && lose.getAndDecrement() > 0) { lost.incrementAndGet(); continue }
                return
            }
        }
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    /**
     * The SYSOP kicks a connected friend and the goodbye's first datagram is lost: the BBS sends it again and the caller is told
     * "kicked" within seconds. Closed with its goodbye still in flight, the caller heard only silence for 30 seconds and then a
     * plain "ended".
     */
    @Test fun aKickedCallerIsToldWhyEvenWhenTheGoodbyeIsLostOnce() {
        TestRelay().use { relay ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
                "Doug's BBS", "Welcome to my BBS.", System::currentTimeMillis, candidates = here, allowLoopback = true,
                poolSettings = fast).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                val fingerprint = PeerIdentity.fingerprintOf(mike.publicKey)
                bbs.approve(fingerprint, TrustStore.Length.HOUR)
                val socket = LossySocket()
                val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
                BbsDialer(mike, listOf(relay.uri), "Mike", book, System::currentTimeMillis, here, openSocket = { socket },
                    allowLoopback = true, poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    // Quiet, so the next datagram from the BBS is its goodbye.
                    Thread.sleep(500)
                    socket.lose.set(1)
                    bbs.kick(fingerprint)
                    waitUntil(5_000, "the caller told it was kicked (lost ${socket.lost.get()}, view ${call.view.status} " +
                        "${call.view.endReason})") { call.view.status == BbsDialer.Status.ENDED }
                    assertEquals("the goodbye's first datagram was lost", 1, socket.lost.get())
                    assertEquals(BbsDialer.Ending.KICKED, call.view.ending)
                }
            }
        }
    }
}
