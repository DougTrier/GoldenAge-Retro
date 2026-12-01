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
import com.goldenageretro.peer.net.NetworkWatch.Event.AVAILABLE
import com.goldenageretro.peer.net.NetworkWatch.Event.LOST
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A BBS and a call when this device's network is lost, comes back or moves (IMPLEMENTATION-BASELINE-541; QA-09.16, AV-10;
 * INV-223, INV-230). The network watcher is driven by the test (what Android's callback would report); losing the network is
 * a caller's socket that stops carrying anything, and the 30 seconds a silent link is given pass on the caller's own clock.
 * Real engine, relay inside the test, real loopback sockets.
 */
class BbsNetworkTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    /** After a failure the relays wait 30 to 60 s: only a network change can bring them back sooner. */
    private val slow = RelayPool.Settings(baseBackoffMs = 60_000, maxBackoffMs = 300_000, stableMs = 60_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 30_000, pingEveryMs = 10_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val here = { s: DatagramSocket -> listOf(InetSocketAddress(loopback, s.localPort)) }

    /** A caller's socket that can lose its network: while cut it sends nothing and hears nothing. */
    private class CuttableSocket : DatagramSocket() {
        @Volatile var cut = false
        override fun send(p: DatagramPacket) { if (!cut) super.send(p) }
        override fun receive(p: DatagramPacket) { while (true) { super.receive(p); if (!cut) return } }
    }

    /** A shared file read slowly (about 6 MB/s), so a transfer is still under way when the network goes. */
    private class SlowSource(override val size: Long) : FileAreas.Source {
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            if (offset >= size) return -1
            Thread.sleep(10)
            val n = minOf(length.toLong(), size - offset).toInt()
            for (i in 0 until n) into[i] = byteAt(offset + i)
            return n
        }
        fun sha256(): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var offset = 0L
            while (offset < size) {
                val n = minOf(buffer.size.toLong(), size - offset).toInt()
                for (i in 0 until n) buffer[i] = byteAt(offset + i)
                digest.update(buffer, 0, n)
                offset += n
            }
            return digest.digest()
        }
        companion object { fun byteAt(at: Long): Byte = ((at * 31 + at / 4093) % 251).toByte() }
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun engine(relay: TestRelay, settings: RelayPool.Settings = fast) = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
        BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
        "Doug's BBS", "Welcome to my BBS.", System::currentTimeMillis, candidates = here, allowLoopback = true, poolSettings = settings)

    private fun book() = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)

    private fun fp(identity: SoftwareIdentity) = PeerIdentity.fingerprintOf(identity.publicKey)

    private fun leftovers(folder: File) = folder.listFiles()!!.filter { FileInbox.isPartial(it.name) }

    @Test fun aRunningBbsAnnouncesToARelayThatConnectsAfterTheFirstAnnouncement() {
        val release = java.util.concurrent.CountDownLatch(1)
        TestRelay().use { first ->
            TestRelay(beforeUpgrade = { check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) }).use { late ->
                val saved = BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), saved, listOf(first.uri, late.uri),
                    "Test BBS", "Welcome", System::currentTimeMillis, candidates = here, allowLoopback = true,
                    announceMs = 300_000, poolSettings = fast.copy(connectTimeoutMs = 5_000)).use { bbs ->
                    try {
                        bbs.start()
                        waitUntil(5_000, "first relay has the announcement") {
                            first.stored.any { (it["kind"] as? Number)?.toInt() == Announcement.KIND }
                        }
                        assertTrue("second upgrade is still held", late.stored.isEmpty())
                        release.countDown()
                        waitUntil(5_000, "newly connected relay gets the running BBS announcement") {
                            late.stored.any { (it["kind"] as? Number)?.toInt() == Announcement.KIND }
                        }
                    } finally { release.countDown() }
                }
            }
        }
    }

    @Test fun aTemporarilyClosedLookupStillFindsTheRunningBbs() {
        TestRelay().use { relay ->
            engine(relay).use { bbs ->
                val mike = SoftwareIdentity()
                BbsDialer(mike, listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here,
                    allowLoopback = true, poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(5_000, "lookup subscribed") {
                        relay.requests.size == 1 && relay.clientPingFrames.get() > 0
                    }
                    relay.endSubscription(relay.requests.single())
                    bbs.start()
                    bbs.approve(fp(mike), TrustStore.Length.HOUR)
                    waitUntil(20_000, "lookup recovers instead of not found") {
                        call.view.status == BbsDialer.Status.CONNECTED
                    }
                    call.chat("lookup restored")
                    waitUntil(5_000, "chat through the recovered call") {
                        call.view.chat.any { it.text == "lookup restored" }
                    }
                }
            }
        }
    }

    /** Idle probes must recover from loss just as file packets do, without a new call or new approval. */
    @Test fun anIdleCallSurvivesABriefInterruptionAndStillChats() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                val socket = CuttableSocket()
                BbsDialer(mike, listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here,
                    openSocket = { socket }, allowLoopback = true, poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    call.chat("before idle")
                    waitUntil(5_000, "initial round trip") { call.view.chat.any { it.text == "before idle" } }
                    Thread.sleep(23_000)
                    socket.cut = true
                    Thread.sleep(4_500)
                    socket.cut = false
                    // Past the original 30-second deadline: surviving the cut alone is not enough.
                    Thread.sleep(10_000)
                    assertEquals(BbsDialer.Status.CONNECTED, call.view.status)
                    call.chat("after idle")
                    waitUntil(5_000, "chat after recovery") { call.view.chat.any { it.text == "after idle" } }
                    assertEquals(1, bbs.inspect { _, host -> host.connected().size })
                }
            }
        }
    }

    /** INV-223: a call dialled with no network ends within its bound and says the network is why, not "not found". */
    @Test fun aCallDialledWithNoNetworkEndsSayingSo() {
        TestRelay().use { relay ->
            BbsDialer(SoftwareIdentity(), listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here, allowLoopback = true,
                poolSettings = fast, lookMs = 1_500).use { call ->
                call.networkChanged(LOST)
                call.dial("555-010-0000")
                waitUntil(10_000, "the look ends") { call.view.status == BbsDialer.Status.NOT_FOUND }
                assertEquals(BbsDialer.NETWORK, call.view.endReason)
                assertFalse("the call says this device has no network", call.view.network)
            }
        }
    }

    /** The network is blamed only when it is to blame: a number nobody answers on a working network is just not found. */
    @Test fun aNumberNobodyAnswersOnAWorkingNetworkIsJustNotFound() {
        TestRelay().use { relay ->
            BbsDialer(SoftwareIdentity(), listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here, allowLoopback = true,
                poolSettings = fast, lookMs = 1_500).use { call ->
                call.dial("555-010-0000")
                waitUntil(10_000, "the look ends") { call.view.status == BbsDialer.Status.NOT_FOUND }
                assertNull(call.view.endReason)
                assertTrue(call.view.network)
            }
        }
    }

    private class Connected(val bbs: BbsEngine, val call: BbsDialer, val socket: CuttableSocket, val skew: AtomicLong,
        val folder: File, val source: SlowSource)

    /** A BBS sharing one slow 1 MiB file and a caller connected to it with a download under way; [use] runs with them. */
    private fun downloading(use: (Connected) -> Unit) {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                val source = SlowSource(1024L * 1024)
                val area = bbs.sysop { _, host ->
                    host.createArea("Homebrew", isPrivate = false).also { a -> host.share(a.id, "big.bin", source, source.sha256(), "test:big") }
                }
                val folder = temp.newFolder("Goldenage BBS")
                val socket = CuttableSocket()
                val skew = AtomicLong()
                BbsDialer(mike, listOf(relay.uri), "Mike", book(), { System.currentTimeMillis() + skew.get() }, here,
                    openSocket = { socket }, allowLoopback = true, poolSettings = fast, downloads = FileInbox(folder)).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    call.listFiles(area.id)
                    waitUntil(10_000, "the file listed") { call.view.files[area.id]?.size == 1 }
                    call.download(call.view.files.getValue(area.id).single().id)
                    waitUntil(20_000, "the download under way") { (call.view.downloading?.written ?: 0) > 0 }
                    use(Connected(bbs, call, socket, skew, folder, source))
                }
            }
        }
    }

    /**
     * INV-230, INV-223: the network goes mid-download and does not come back. The link ends 30 seconds after it last heard
     * the BBS; the call ends saying the network is why; the half-received file is deleted, never left, and reported.
     */
    @Test fun aDownloadCutShortByALostNetworkEndsSayingSoAndLeavesNoHalfFile(): Unit = downloading { c ->
        c.socket.cut = true
        c.call.networkChanged(LOST)
        waitUntil(5_000, "the call says there is no network") { !c.call.view.network }
        assertEquals("a loss alone ends nothing", BbsDialer.Status.CONNECTED, c.call.view.status)
        c.skew.addAndGet(31_000)
        waitUntil(10_000, "the call ends") { c.call.view.status == BbsDialer.Status.ENDED }
        assertEquals(BbsDialer.NETWORK, c.call.view.endReason)
        assertEquals("reported as not saved", 1, c.call.view.notSaved)
        assertNull("nothing shown as still downloading", c.call.view.downloading)
        assertEquals("nothing half-written left in the folder", emptyList<File>(), leftovers(c.folder))
        assertEquals("and nothing published", 0, c.folder.list()!!.size)
    }

    /** A short spell without a network (a Wi-Fi to mobile switch): the call goes on and the file arrives whole and checked. */
    @Test fun aShortSpellWithoutNetworkKeepsTheCallAndTheFileArrivesWhole(): Unit = downloading { c ->
        c.socket.cut = true
        c.call.networkChanged(LOST)
        Thread.sleep(3_000)
        c.socket.cut = false
        c.call.networkChanged(AVAILABLE)
        waitUntil(90_000, "saved: ${c.call.view.status} ${c.call.view.refusals}") { c.call.view.saved == listOf("big.bin") }
        assertEquals(BbsDialer.Status.CONNECTED, c.call.view.status)
        assertTrue(c.call.view.network)
        assertEquals(0, c.call.view.notSaved)
        val kept = File(c.folder, "big.bin")
        assertEquals(c.source.size, kept.length())
        assertArrayEquals("whole, byte for byte", c.source.sha256(), FileInbox.hash(kept))
        assertEquals(emptyList<File>(), leftovers(c.folder))
    }

    /** An upload the BBS has not confirmed when the call ends is reported as not sent, and the BBS keeps no half of it. */
    @Test fun anUploadCutShortByTheCallEndingIsReportedNotSent() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                val drop = temp.newFolder("Uploads from friends")
                val area = bbs.sysop { _, host ->
                    host.files.uploadFolder = { DirectoryFolder(drop) }
                    host.createArea("Saves", isPrivate = false).also { host.setAreaUploads(it.id, true) }
                }
                val source = SlowSource(1024L * 1024)
                BbsDialer(mike, listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here, allowLoopback = true,
                    poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    waitUntil(10_000, "the area takes uploads") { call.view.areas.singleOrNull()?.uploads == true }
                    call.upload(area.id, "big.srm", source, source.sha256())
                    waitUntil(20_000, "the upload under way") { (call.view.sending?.sent ?: 0) > 0 }
                    call.hangUp()
                    assertEquals(BbsDialer.Status.ENDED, call.view.status)
                    assertEquals("reported as not sent", 1, call.view.notSent)
                    assertNull(call.view.sending)
                    waitUntil(10_000, "the BBS keeps no half of it") { drop.list()!!.isEmpty() }
                }
            }
        }
    }

    /** A running BBS says when it has no network, and on its return retries its relays at once (INV-246, INV-250). */
    @Test fun aRunningBbsSaysWhenItHasNoNetworkAndRetriesItsRelaysWhenItReturns() {
        TestRelay().use { relay ->
            engine(relay, slow).also { it.start() }.use { bbs ->
                waitUntil(5_000, "the relay joined") { relay.connections.get() == 1 }
                assertTrue(bbs.online)
                bbs.networkChanged(LOST)
                assertFalse(bbs.online)
                relay.dropAll()
                Thread.sleep(1_000)
                assertEquals("waiting out its backoff", 1, relay.connections.get())
                bbs.networkChanged(AVAILABLE)
                assertTrue(bbs.online)
                waitUntil(3_000, "the relay rejoined at once") { relay.connections.get() == 2 }
            }
        }
    }

    /** A call waiting for the SYSOP retries its relays at once when the network returns, so the answer can still reach it. */
    @Test fun aCallRetriesItsRelaysAtOnceWhenTheNetworkReturns() {
        TestRelay().use { relay ->
            BbsDialer(SoftwareIdentity(), listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here, allowLoopback = true,
                poolSettings = slow, lookMs = 20_000).use { call ->
                call.dial("555-010-0000")
                waitUntil(5_000, "the relay joined") { relay.connections.get() == 1 }
                call.networkChanged(LOST)
                relay.dropAll()
                Thread.sleep(1_000)
                assertEquals("waiting out its backoff", 1, relay.connections.get())
                call.networkChanged(AVAILABLE)
                waitUntil(3_000, "the relay rejoined at once") { relay.connections.get() == 2 }
            }
        }
    }
}
