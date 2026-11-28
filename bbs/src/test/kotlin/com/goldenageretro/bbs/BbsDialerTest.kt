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
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Calling a friend's BBS end to end (IMPLEMENTATION-BASELINE-79; INV-252, INV-290, INV-291): a real engine, a relay inside
 * the test, real loopback sockets, the shipped dialer. Real time and sockets: only eventual outcomes are checked.
 */
class BbsDialerTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val here = { s: DatagramSocket -> listOf(InetSocketAddress(loopback, s.localPort)) }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun engine(relay: TestRelay, identity: SoftwareIdentity = SoftwareIdentity()) = BbsEngine(identity, P256Dh.generateKeyPair(),
        BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
        "Doug's BBS", "Welcome to my BBS.", System::currentTimeMillis, candidates = here, allowLoopback = true, poolSettings = fast)

    private val bookDir by lazy { temp.newFolder("book") }
    private fun book() = PhoneBook.open(BbsStateStore(bookDir, syncFolder = {}), System::currentTimeMillis)

    private fun dialer(relay: TestRelay, me: SoftwareIdentity, book: PhoneBook = book(), lookMs: Long = 15_000) =
        BbsDialer(me, listOf(relay.uri), "Mike", book, System::currentTimeMillis, here, allowLoopback = true, poolSettings = fast, lookMs = lookMs)

    private fun fp(identity: SoftwareIdentity) = PeerIdentity.fingerprintOf(identity.publicKey)

    @Test fun aCallWaitsIsLetInAndChatsBothWays() {
        TestRelay().use { relay ->
            val doug = SoftwareIdentity()
            engine(relay, doug).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                val book = book()
                dialer(relay, mike, book).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "waiting for the SYSOP") { call.view.status == BbsDialer.Status.WAITING }
                    assertEquals("pinned on the first answer", NostrEvent.hex(fp(doug)), NostrEvent.hex(book.pinned(bbs.number)!!))
                    bbs.approve(fp(mike), TrustStore.Length.HOUR)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    assertEquals("Doug's BBS", call.view.bbsName)
                    assertEquals("Welcome to my BBS.", call.view.welcome)
                    call.chat("hello from Mike")
                    waitUntil(10_000, "Mike's line at the BBS") { bbs.sysop { _, host -> host.chatLog().any { it.text == "hello from Mike" } } }
                    bbs.sysop { _, host -> host.sysopChat("hi Mike") }
                    waitUntil(10_000, "the SYSOP's line at Mike") { call.view.chat.any { it.text == "hi Mike" } }
                    assertEquals("the name the BBS gave is remembered", "Doug's BBS", book().all().single().name)
                    call.hangUp()
                    assertEquals(BbsDialer.Status.ENDED, call.view.status)
                }
            }
        }
    }

    /** INV-212: a waiting caller hears the SYSOP's greeting (only when chosen) and leaves one message, which the BBS keeps. */
    @Test fun aWaitingCallerGetsTheGreetingAndLeavesAMessage() {
        val files = VoiceCheckTest()
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val greeting = files.voice(400)
                bbs.sysop { _, _ -> bbs.state.voice.setGreeting(greeting); bbs.state.voice.turnOn() }
                dialer(relay, SoftwareIdentity()).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "waiting") { call.view.status == BbsDialer.Status.WAITING }
                    waitUntil(20_000, "the greeting") { call.view.greeting != null }
                    assertTrue("the SYSOP's own greeting", call.view.greeting!!.contentEquals(greeting))
                    assertFalse("a file the check refuses never leaves the device", call.leaveMessage(ByteArray(40) { 7 }))
                    assertTrue(call.leaveMessage(files.voice(300)))
                    waitUntil(30_000, "kept") { call.view.messageResult == VoiceMail.Result.KEPT }
                    assertEquals("Mike", bbs.sysop { _, _ -> bbs.state.voice.messages().single().name })
                    assertTrue("one message per call", call.leaveMessage(files.voice(300)))
                    Thread.sleep(2_000)
                    assertEquals(1, bbs.sysop { _, _ -> bbs.state.voice.messages().size })
                    assertEquals("a second try leaves the call waiting, not broken", BbsDialer.Status.WAITING, call.view.status)
                }
            }
        }
    }

    /** Baseline 84: a friend who hangs up frees the place at once; with a limit of one, the next friend gets in, not FULL. */
    @Test fun hangingUpFreesThePlaceForTheNextFriendAtOnce() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                val sarah = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                bbs.approve(fp(sarah), TrustStore.Length.HOUR)
                dialer(relay, mike).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "Mike connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    call.hangUp()
                }
                waitUntil(3_000, "Mike's place freed at once") { bbs.sysop { _, host -> host.connected().isEmpty() } }
                dialer(relay, sarah, book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "Sarah connected, not full") { call.view.status == BbsDialer.Status.CONNECTED }
                }
            }
        }
    }

    /** Baseline 90: a caller sees the areas meant for them, lists one, and downloads a file into their folder, checked. */
    @Test fun aCallerListsAnAreaAndDownloadsAFileIntoTheirFolder() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                val bytes = kotlin.random.Random(9).nextBytes(300_000)
                val source = temp.newFile("Pong.nes").apply { writeBytes(bytes) }
                val area = bbs.sysop { _, host ->
                    host.createArea("Homebrew", isPrivate = false).also { a ->
                        host.share(a.id, "Pong.nes", FileAreas.LocalFile(source), java.security.MessageDigest.getInstance("SHA-256").digest(bytes), source.path)
                    }
                }
                val folder = temp.newFolder("Goldenage BBS")
                BbsDialer(mike, listOf(relay.uri), "Mike", book(), System::currentTimeMillis, here, allowLoopback = true,
                    poolSettings = fast, downloads = FileInbox(folder)).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    waitUntil(10_000, "the area listed") { call.view.areas.map { it.name } == listOf("Homebrew") }
                    call.listFiles(area.id)
                    waitUntil(10_000, "the file listed") { call.view.files[area.id]?.map { it.name } == listOf("Pong.nes") }
                    call.download(call.view.files.getValue(area.id).single().id)
                    waitUntil(30_000, "saved: ${call.view.refusals}") { call.view.saved == listOf("Pong.nes") }
                    org.junit.Assert.assertArrayEquals(bytes, java.io.File(folder, "Pong.nes").readBytes())
                    assertEquals("nothing left half-written", listOf("Pong.nes"), folder.list()!!.toList())
                }
            }
        }
    }

    /** Baseline 91: a caller sends a file into an area the SYSOP opened for uploads; it arrives whole in the SYSOP's folder. */
    @Test fun aCallerSendsAFileIntoAnAreaThatTakesUploads() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(fp(mike), TrustStore.Length.HOUR)
                val drop = temp.newFolder("Uploads from friends")
                val area = bbs.sysop { _, host ->
                    host.files.uploadFolder = { DirectoryFolder(drop) }
                    host.createArea("Saves", isPrivate = false).also { host.setAreaUploads(it.id, true) }
                }
                val bytes = kotlin.random.Random(4).nextBytes(250_000)
                val source = FileAreas.LocalFile(temp.newFile("zelda.srm").apply { writeBytes(bytes) })
                dialer(relay, mike).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    waitUntil(10_000, "the area takes uploads") { call.view.areas.singleOrNull()?.uploads == true }
                    call.upload(area.id, "zelda.srm", source, java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
                    waitUntil(30_000, "sent: ${call.view.refusals}") { call.view.sent == listOf("zelda.srm") }
                    org.junit.Assert.assertArrayEquals(bytes, java.io.File(drop, "zelda.srm").readBytes())
                    assertEquals("nothing left half-written", listOf("zelda.srm"), drop.list()!!.toList())
                }
            }
        }
    }

    @Test fun aNumberNobodyAnswersIsNotFound() {
        TestRelay().use { relay ->
            dialer(relay, SoftwareIdentity(), lookMs = 1_500).use { call ->
                call.dial("555-010-0000")
                waitUntil(10_000, "not found") { call.view.status == BbsDialer.Status.NOT_FOUND }
            }
        }
    }

    /**
     * INV-222 (IMPLEMENTATION-BASELINE-530): looking for a number is timed on the monotonic clock. The wall clock is set back
     * an hour right after the call starts; the call still ends as not found when its look time is up, never an hour later.
     */
    @Test fun aNumberNobodyAnswersIsNotFoundEvenWhenTheClockIsSetBack() {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val wall = { System.currentTimeMillis() - if (reads.getAndIncrement() == 0) 0L else 3_600_000L }
        TestRelay().use { relay ->
            BbsDialer(SoftwareIdentity(), listOf(relay.uri), "Mike", book(), { System.nanoTime() / 1_000_000 }, here,
                allowLoopback = true, poolSettings = fast, lookMs = 1_500, wall = wall).use { call ->
                call.dial("555-010-0000")
                waitUntil(10_000, "not found") { call.view.status == BbsDialer.Status.NOT_FOUND }
            }
        }
    }

    /** INV-290: a remembered number accepts only the key that first answered; only Forget clears it. */
    @Test fun aPinnedNumberRefusesADifferentKeyUntilForgotten() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                val book = book()
                assertTrue(book.answered(bbs.number, fp(SoftwareIdentity()), "An impostor's pin"))
                dialer(relay, SoftwareIdentity(), book).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "refused") { call.view.status == BbsDialer.Status.NOT_THE_SAME_BBS }
                    Thread.sleep(1_000)
                    assertTrue("nothing reached the SYSOP", bbs.sysop { desk, _ -> desk.waiting().isEmpty() })
                }
                assertFalse("the pin is not replaced by answering", book.answered(bbs.number, ByteArray(32) { 1 }, "x"))
                book.forget(bbs.number)
                dialer(relay, SoftwareIdentity(), book).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "waiting after Forget") { call.view.status == BbsDialer.Status.WAITING }
                }
            }
        }
    }

    @Test fun hangUpEndsACallAtOnce() {
        TestRelay().use { relay ->
            engine(relay).also { it.start() }.use { bbs ->
                dialer(relay, SoftwareIdentity()).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "waiting") { call.view.status == BbsDialer.Status.WAITING }
                    val started = System.currentTimeMillis()
                    call.hangUp()
                    assertEquals(BbsDialer.Status.ENDED, call.view.status)
                    assertTrue("at once", System.currentTimeMillis() - started < 2_000)
                }
            }
        }
    }

    /** INV-291: a relay flooding the number's topic is heard only so far. */
    @Test fun aFloodOfAnnouncementsIsConsideredOnlySoFar() {
        TestRelay().use { relay ->
            val number = "555-010-7777"
            val flood = RelayPool(listOf(relay.uri), { _, _ -> }, fast)
            try {
                waitUntil(5_000, "flood connected") {
                    flood.publish(NostrEvent.signed(Bip340.newSecretKey(), System.currentTimeMillis() / 1000, Announcement.KIND,
                        listOf(listOf("d", Announcement.topicOf(number))), "junk")) > 0
                }
                repeat(BbsDialer.MAX_ANNOUNCEMENTS + 20) {
                    flood.publish(NostrEvent.signed(Bip340.newSecretKey(), System.currentTimeMillis() / 1000, Announcement.KIND,
                        listOf(listOf("d", Announcement.topicOf(number))), "junk $it"))
                }
                waitUntil(5_000, "stored") { relay.stored.size >= BbsDialer.MAX_ANNOUNCEMENTS + 21 }
            } finally { flood.close() }
            dialer(relay, SoftwareIdentity(), lookMs = 3_000).use { call ->
                call.dial(number)
                waitUntil(10_000, "not found") { call.view.status == BbsDialer.Status.NOT_FOUND }
                assertEquals(BbsDialer.MAX_ANNOUNCEMENTS, call.considered())
            }
        }
    }

    @Test fun rememberedNumbersSurviveARestartAndADamagedCopyIsKeptAside() {
        val first = book()
        val key = ByteArray(32) { 5 }
        assertTrue(first.answered("555-010-1234", key, "Sarah's BBS"))
        val again = book()
        assertNotNull(again.pinned("555-010-1234"))
        assertEquals("Sarah's BBS", again.all().single().name)
        bookDir.listFiles()!!.filter { it.name.startsWith("state") }.forEach { File(it.path).writeText("{}") }
        val damaged = book()
        assertTrue("nothing half-trusted", damaged.all().isEmpty())
    }
}
