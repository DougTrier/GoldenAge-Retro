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
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.RelayPool
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The engine end to end (BBS-SERVICE.md §2; IMPLEMENTATION-BASELINE-73): a real local relay and real loopback UDP, a
 * caller with its own meeting and guest. Real time and sockets by purpose (INV-265): only eventual outcomes are checked.
 */
class BbsEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val sysop = SoftwareIdentity()
    private val sealKeys = P256Dh.generateKeyPair()

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun engine(relay: TestRelay) = engine(relay.uri)

    private fun engine(relay: java.net.URI) = BbsEngine(sysop, sealKeys,
        BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis), listOf(relay),
        "Doug's BBS", "Welcome!", System::currentTimeMillis,
        candidates = { s -> listOf(InetSocketAddress(loopback, s.localPort)) }, allowLoopback = true, poolSettings = fast)

    /** The caller's side of a meeting, as the app will run it: its session, a socket, a guest. */
    private class CallerSide(val caller: RelayedCaller, loopback: InetAddress) : AutoCloseable {
        val socket = DatagramSocket()
        val guest = BbsGuest()
        private val relayKey = Bip340.newSecretKey()
        val rendezvous = Rendezvous(caller.call!!.takeSession()!!, socket, System::currentTimeMillis,
            deliver = { _, m -> guest.receive(m) },
            signal = { p -> val out = caller.call!!.sendAfter(p); caller.pool.publish(Envelope.event(out.tag, out.sealed, relayKey, System.currentTimeMillis() / 1000)) },
            allowLoopback = true).also { it.start(listOf(InetSocketAddress(loopback, socket.localPort))) }
        fun step() {
            while (true) rendezvous.onSignal(caller.call!!.pollAfter() ?: break)
            repeat(8) { rendezvous.pump(1) }
        }
        override fun close() { rendezvous.end(); socket.close() }
    }

    @Test fun offUntilStartedThenACallerIsApprovedMeetsChatsAndTheBbsTurnsOff() {
        TestRelay().use { relay ->
            val bbs = engine(relay)
            assertFalse(bbs.isOn)
            Thread.sleep(300)
            assertEquals("no relay is joined before the BBS is on", 0, relay.connections.get())
            bbs.start()
            try {
                val mike = SoftwareIdentity()
                RelayedCaller(listOf(relay.uri), mike, "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement") { caller.announcements.isNotEmpty() }
                    assertTrue(caller.dial(bbs.number) is Announcement.Check.Valid)
                    waitUntil(10_000, "waiting") { caller.call?.state == BbsCall.State.WAITING }
                    assertEquals("Mike", bbs.sysop { desk, _ -> desk.waiting().single().name })
                    bbs.approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.HOUR)
                    // Well inside the caller's 10-second poll: the answer must come from the approval itself.
                    waitUntil(3_000, "approved") { caller.call?.state == BbsCall.State.APPROVED }
                    CallerSide(caller, loopback).use { side ->
                        waitUntil(15_000, "direct and welcomed") { side.step(); side.guest.state == BbsGuest.State.IN }
                        assertEquals("Doug's BBS", side.guest.bbsName)
                        assertEquals(Rendezvous.State.DIRECT, side.rendezvous.state)
                        side.rendezvous.send(ReliableLink.CHAT, side.guest.chat("hello BBS"))
                        waitUntil(10_000, "the chat") { side.step(); side.guest.chat.isNotEmpty() }
                        assertEquals("hello BBS", bbs.sysop { _, host -> host.chatLog().single().text })
                        assertEquals(1, bbs.sysop { _, host -> host.connected().size })
                        bbs.close()
                        assertFalse(bbs.isOn)
                        waitUntil(10_000, "the friend told it closed") { side.step(); side.guest.state != BbsGuest.State.IN }
                    }
                }
            } finally {
                bbs.close()
            }
        }
    }

    @Test fun anApprovalOutlivesARestartAndTheFriendWalksStraightIn() {
        TestRelay().use { relay ->
            val mike = SoftwareIdentity()
            engine(relay).also { it.start() }.use { bbs ->
                bbs.approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.ALWAYS)
                // On the disk as soon as the action returns: a process killed now would keep it.
                val onDisk = BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis)
                assertTrue("written when the SYSOP acted, not only at turn-off", onDisk.trust.admit(PeerIdentity.fingerprintOf(mike.publicKey)))
            }
            // A new process: the BBS starts off, is turned on, and remembers the SYSOP's approval.
            engine(relay).also { it.start() }.use { bbs ->
                RelayedCaller(listOf(relay.uri), mike, "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement") { caller.announcements.isNotEmpty() }
                    caller.dial(bbs.number)
                    waitUntil(10_000, "straight in") { caller.call?.state == BbsCall.State.APPROVED }
                }
            }
        }
    }

    /** INV-283: a rename reaches the callers' greeting and the disk at once; a refused one keeps what was there. */
    @Test fun aRenameIsShownAtOnceKeptForNextTimeAndARefusedOneChangesNothing() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                assertEquals("the given default until the SYSOP chooses", "Doug's BBS", bbs.host.name)
                assertTrue(bbs.rename("Mike's Arcade", "Pull up a chair"))
                assertEquals("Mike's Arcade", bbs.host.name)
                assertEquals("Pull up a chair", bbs.host.welcome)
                assertFalse(bbs.rename("Other", "w".repeat(SessionProtocol.MAX_TEXT + 1)))
                assertEquals("Pull up a chair", bbs.host.welcome)
                val onDisk = BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis)
                assertEquals("written when the SYSOP acted", "Mike's Arcade", onDisk.name)
                assertEquals("Pull up a chair", onDisk.welcome)
            }
            engine(relay).use { again -> assertEquals("the SYSOP's own name, not the default", "Mike's Arcade", again.host.name) }
        }
    }

    /** INV-289: the friends-at-once limit set on the page is kept for the next time the BBS is turned on. */
    @Test fun theFriendLimitIsKeptForNextTime() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                assertEquals(1, bbs.host.limit)
                bbs.setLimit(4)
                assertEquals(4, bbs.host.limit)
            }
            engine(relay).use { again -> assertEquals(4, again.host.limit) }
        }
    }

    /**
     * As the app runs it (IMPLEMENTATION-BASELINE-530; INV-222): timers on the monotonic clock, relay event times on a wall
     * clock that the test sets back or forward.
     */
    private fun onClocks(relay: TestRelay, wall: () -> Long, announceMs: Long = 5 * 60_000L) = BbsEngine(sysop, sealKeys,
        BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
        "Doug's BBS", "Welcome!", { System.nanoTime() / 1_000_000 },
        candidates = { s -> listOf(InetSocketAddress(loopback, s.localPort)) }, allowLoopback = true, poolSettings = fast,
        announceMs = announceMs, wall = wall)

    /** INV-222: the clock set back an hour after the first announcement; announcing goes on as often as asked. */
    @Test fun announcingGoesOnWhenTheClockIsSetBack() {
        val back = java.util.concurrent.atomic.AtomicLong(0)
        TestRelay().use { relay ->
            onClocks(relay, { System.currentTimeMillis() - back.get() }, announceMs = 1_000).also { it.start() }.use { bbs ->
                RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the first announcement") { caller.announcements.isNotEmpty() }
                    back.set(3_600_000)
                    val seen = caller.announcements.size
                    waitUntil(10_000, "announcements after the clock went back") { caller.announcements.size >= seen + 2 }
                }
            }
        }
    }

    /** INV-322: a waiting caller is not dropped when the clock is set forward a year; the desk waits on the monotonic clock. */
    @Test fun aWaitingCallerStaysWhenTheClockIsSetForward() {
        val ahead = java.util.concurrent.atomic.AtomicLong(0)
        TestRelay().use { relay ->
            onClocks(relay, { System.currentTimeMillis() + ahead.get() }).also { it.start() }.use { bbs ->
                RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement") { caller.announcements.isNotEmpty() }
                    caller.dial(bbs.number)
                    waitUntil(10_000, "waiting") { bbs.inspect { desk, _ -> desk.waiting().size } == 1 }
                    ahead.set(365L * 86_400_000)
                    Thread.sleep(2_500) // two of the engine's one-second ticks
                    assertEquals("still waiting a year later by the wall clock", 1, bbs.inspect { desk, _ -> desk.waiting().size })
                }
            }
        }
    }

    @Test fun turningOffClosesAWaitingCallersSession() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement") { caller.announcements.isNotEmpty() }
                    caller.dial(bbs.number)
                    waitUntil(10_000, "waiting") { caller.call?.state == BbsCall.State.WAITING }
                    bbs.close()
                    assertTrue("nobody is left waiting at a BBS that is off", bbs.desk.waiting().isEmpty())
                }
            }
        }
    }

    /** The relay is down when the BBS turns on: the announcement is tried each second until a relay takes it. */
    @Test fun anAnnouncementNoRelayTookIsTriedAgainOnceARelayIsUp() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        engine(java.net.URI("ws://127.0.0.1:$port/")).also { it.start() }.use { bbs ->
            Thread.sleep(1_500) // nothing is listening: the first announcements find no relay
            TestRelay(port = port).use { relay ->
                RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement once the relay is up") { caller.announcements.isNotEmpty() }
                }
            }
        }
    }

    /**
     * A slow STUN server delays only its own meeting: while the first friend's addresses are still being gathered, a
     * second caller is answered at once, and then the first friend meets as usual.
     */
    @Test fun aSlowAddressLookupHoldsUpNobodyElse() {
        TestRelay().use { relay ->
            val slow = BbsEngine(sysop, sealKeys, BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis),
                listOf(relay.uri), "Doug's BBS", "Welcome!", System::currentTimeMillis,
                candidates = { s -> Thread.sleep(4_000); listOf(InetSocketAddress(loopback, s.localPort)) }, allowLoopback = true, poolSettings = fast)
            slow.also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                RelayedCaller(listOf(relay.uri), mike, "Mike", fast).use { first ->
                    first.lookUp(bbs.number)
                    waitUntil(10_000, "the announcement") { first.announcements.isNotEmpty() }
                    bbs.approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.ALWAYS)
                    first.dial(bbs.number)
                    waitUntil(3_000, "Mike approved") { first.call?.state == BbsCall.State.APPROVED }
                    RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Ann", fast).use { second ->
                        second.lookUp(bbs.number)
                        waitUntil(3_000, "the announcement for Ann") { second.announcements.isNotEmpty() }
                        second.dial(bbs.number)
                        // Mike's addresses take four seconds; Ann must not wait behind them.
                        waitUntil(3_000, "Ann waiting while Mike's addresses are gathered") { second.call?.state == BbsCall.State.WAITING }
                    }
                    CallerSide(first, loopback).use { side ->
                        waitUntil(15_000, "Mike met and welcomed") { side.step(); side.guest.state == BbsGuest.State.IN }
                    }
                }
            }
        }
    }

    /** A disk that fails (full) never turns the BBS off: the failure is shown and the write tried again (BBS-SERVICE.md §3). */
    @Test fun aFailingDiskIsReportedAndRetriedAndNeverTurnsTheBbsOff() {
        TestRelay().use { relay ->
            val failing = java.util.concurrent.atomic.AtomicBoolean(true)
            val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { if (failing.get()) throw java.io.IOException("disk full") }),
                System::currentTimeMillis)
            BbsEngine(sysop, sealKeys, state, listOf(relay.uri), "Doug's BBS", "Welcome!", System::currentTimeMillis,
                candidates = { emptyList() }, poolSettings = fast).also { it.start() }.use { bbs ->
                val friend = PeerIdentity.fingerprintOf(SoftwareIdentity().publicKey)
                assertTrue("the SYSOP is told this decision was not written", runCatching { bbs.approve(friend, TrustStore.Length.ALWAYS) }.isFailure)
                waitUntil(5_000, "the problem shown") { bbs.writeProblem != null }
                assertTrue("still on", bbs.isOn)
                failing.set(false)
                waitUntil(5_000, "written once the disk works") { bbs.writeProblem == null }
                assertTrue(BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis).trust.admit(friend))
            }
        }
    }

    @Test fun aSysopActionOnABbsThatIsOffIsRefused() {
        TestRelay().use { relay ->
            val bbs = engine(relay)
            fun refusedAtOnce(): Boolean {
                val started = System.currentTimeMillis()
                val failure = runCatching { bbs.sysop { desk, _ -> desk.waiting() } }.exceptionOrNull()
                return failure is IllegalStateException && System.currentTimeMillis() - started < 1_000
            }
            assertTrue("refused at once, never left waiting", refusedAtOnce())
            bbs.start(); bbs.close()
            assertTrue("after turning off too", refusedAtOnce())
        }
    }

    @Test fun recoveryAcknowledgmentUsesTheActorWithoutRewritingOrdinaryStateOrClearingItsFailure() {
        TestRelay().use { relay ->
            BbsStateStore.SLOTS.forEach { java.io.File(temp.root, it).writeText("owned damage") }
            val state = BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis)
            state.name = "Durable name"
            state.persist()
            val saved = java.io.File(temp.root, "state-b").readBytes()
            val blocked = java.io.File(temp.root, "state-a").apply { assertTrue(mkdir()) }
            java.io.File(blocked, "owned").writeText("ordinary state obstruction")
            state.name = "Still pending"
            BbsEngine(sysop, sealKeys, state, listOf(relay.uri), "Doug's BBS", "Welcome!", System::currentTimeMillis,
                candidates = { emptyList() }, poolSettings = fast).also { it.start() }.use { bbs ->
                waitUntil(5_000, "ordinary failure") { state.writeProblem != null }
                val receipt = runCatching { bbs.acknowledgeUnreadable(state.notices) }
                assertTrue("diagnostic receipt succeeds despite the ordinary obstruction", receipt.getOrDefault(false))
                assertTrue("ordinary data remains failed", state.writeProblem != null)
                assertTrue("receipt is durable", state.acknowledgmentProblem == null)
                org.junit.Assert.assertArrayEquals(saved, java.io.File(temp.root, "state-b").readBytes())
                assertFalse(bbs.retryUnreadableAcknowledgment())
                assertTrue("no false ordinary rename", bbs.inspect { _, _ -> state.name == "Still pending" })
            }
            val reopened = BbsState.open(BbsStateStore(temp.root, syncFolder = {}), System::currentTimeMillis)
            assertEquals("Durable name", reopened.name)
            assertTrue(reopened.notices.none { it is BbsState.Notice.Unreadable })
            assertEquals(2, temp.root.listFiles()!!.count { it.name.matches(Regex("unreadable-[0-9]+-state-[ab]")) })
        }
    }
}
