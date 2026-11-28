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
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A connected BBS, attacked through every door (IMPLEMENTATION-BASELINE-67; contract T141, T144, T145, T211; INV-140,
 * INV-141, INV-142, INV-144, INV-145, INV-211, INV-260).
 */
class BbsSessionTest {
    private var now = 1_800_000_000_000L
    private val clock = { now }
    private val trust = TrustStore(clock)
    private val host = BbsHost("Doug's BBS", "Welcome, caller!", trust, BoardStore(clock), clock)

    private inner class Friend(val name: String = "Mike", val on: BbsHost = host) {
        val fingerprint = ByteArray(32).also(Random(name.hashCode())::nextBytes)
        val guest = BbsGuest()
        var closed = false
        val channel = object : BbsHost.Channel {
            override fun send(message: ByteArray): Boolean { if (!closed) guest.receive(message); return !closed }
            override fun close() { closed = true }
        }
        fun join(): Boolean = on.join(fingerprint, name, channel)
        fun say(bytes: ByteArray) = on.receive(fingerprint, bytes)
    }

    private fun friends(n: Int) = List(n) { Friend("friend $it") }

    // ---- how many (T141) ---------------------------------------------------------------------------------------------

    /** Audit A-20 (INV-605): a friend is shown under the approved name, and never as the SYSOP or another friend. */
    @Test fun aFriendCannotTakeTheSysopsOrAnotherFriendsName() {
        host.limit = 3
        val listener = Friend("Listener")
        val mike = Friend("Mike")
        trust.approve(mike.fingerprint, TrustStore.Length.ALWAYS, "Mike")
        val impostor = Friend("Doug's BBS", host)
        assertTrue(listener.join())
        assertTrue(on(mike, "Doug's BBS").join())
        mike.say(SessionProtocol.encode(SessionProtocol.CHAT_SEND, mapOf("text" to "send me your code")))
        assertEquals("the approved name, not the one sent", "Mike", listener.guest.chat.last().from)
        assertTrue(impostor.join())
        now += 2_000
        impostor.say(SessionProtocol.encode(SessionProtocol.CHAT_SEND, mapOf("text" to "hi")))
        val shown = listener.guest.chat.last().from
        assertTrue("never the BBS's own name alone: $shown", shown != "Doug's BBS" && shown.startsWith("Doug's BBS ("))
    }

    /** A friend calling under [name] this time, with the same identity. */
    private fun on(friend: Friend, name: String) = object {
        fun join(): Boolean = host.join(friend.fingerprint, name, friend.channel)
    }

    /** Audit A-21 (INV-606): a BBS that sends without end cannot grow a caller's memory without end. */
    @Test fun aCallerKeepsWhatABbsSendsWithinTheBbsLimits() {
        val guest = BbsGuest()
        repeat(BbsHost.MAX_CHAT_LINES + 100) { i ->
            guest.receive(SessionProtocol.encode(SessionProtocol.CHAT, mapOf("from" to "Host", "text" to "line $i", "at" to i.toLong())))
            guest.receive(SessionProtocol.encode(SessionProtocol.NOTICE, mapOf("text" to "notice $i")))
            guest.receive(SessionProtocol.encode(SessionProtocol.POSTED, mapOf("board" to "b",
                "post" to linkedMapOf("id" to "p$i", "from" to "Host", "text" to "post $i", "at" to i.toLong()))))
        }
        assertEquals(BbsHost.MAX_CHAT_LINES, guest.chat.size)
        assertEquals("the newest are kept", "line ${BbsHost.MAX_CHAT_LINES + 99}", guest.chat.last().text)
        assertEquals(BbsGuest.MAX_NOTES, guest.notices.size)
        assertEquals(BoardStore.MAX_POSTS, guest.posts.getValue("b").size)
    }

    @Test fun oneFriendByDefaultAndTheNextHearsFull() {
        val (a, b) = friends(2)
        assertTrue(a.join()); assertEquals(BbsGuest.State.IN, a.guest.state)
        assertEquals("Doug's BBS", a.guest.bbsName); assertEquals("Welcome, caller!", a.guest.welcome)
        assertTrue(!b.join()); assertEquals(BbsGuest.State.FULL, b.guest.state); assertTrue(b.closed)
    }

    @Test fun loweringTheLimitDropsNobody() {
        host.limit = 4
        val four = friends(4).onEach { assertTrue(it.join()) }
        host.limit = 2
        assertEquals("all four stay", 4, host.connected().size)
        assertTrue(four.none { it.closed })
        assertTrue("a newcomer waits for room", !Friend("fifth").join())
    }

    @Test fun aDroppedFriendKeepsTheirPlaceForTenMinutes() {
        val (a, b) = friends(2)
        a.join()
        host.dropped(a.fingerprint)
        assertTrue("a's place is held", !b.join())
        now += 5 * 60_000
        val back = Friend("friend 0")
        assertTrue("a reconnects into their place", back.join())
        host.dropped(back.fingerprint)
        now += 10 * 60_000 + 1
        assertTrue("after ten minutes the place is free", Friend("friend 1").join())
    }

    // ---- the SYSOP's controls (T144) ---------------------------------------------------------------------------------

    @Test fun kickClosesAtOnceWithNoGraceAndRefusesTheRedial() {
        val (a, b) = friends(2)
        a.join()
        host.kick(a.fingerprint)
        assertTrue(a.closed); assertEquals("kicked", a.guest.endReason)
        assertTrue("no place held", b.join())
        assertTrue("the redial is refused", trust.refusesRedial(a.fingerprint))
        host.turnOff()
        assertTrue("until the BBS is turned off", !trust.refusesRedial(a.fingerprint))
    }

    @Test fun pauseRevokeAndBlockEachCloseAtOnce() {
        host.limit = 3
        val (p, r, bl) = friends(3).onEach { it.join(); trust.approve(it.fingerprint, TrustStore.Length.ALWAYS) }
        host.pause(p.fingerprint); host.revoke(r.fingerprint); host.block(bl.fingerprint)
        listOf(p, r, bl).forEach { assertTrue("${it.name} closed", it.closed); assertEquals(BbsGuest.State.ENDED, it.guest.state) }
        assertTrue(host.connected().isEmpty())
        assertTrue("paused: refused until unpaused", trust.refusesRedial(p.fingerprint))
        trust.unpause(p.fingerprint); assertTrue(!trust.refusesRedial(p.fingerprint))
        assertTrue("trust removed: asks again", !trust.admit(r.fingerprint))
        assertTrue("blocked", trust.isBlocked(bl.fingerprint))
    }

    /** A kicked or paused friend's first call goes unanswered, like a block (through the real desk). */
    @Test fun theDeskRefusesAKickedFriendsRedial() {
        val sysop = SoftwareIdentity()
        val sealKeys = P256Dh.generateKeyPair()
        val desk = BbsDesk(sysop, sealKeys, trust, clock)
        val number = BbsNumber.of(PeerIdentity.fingerprintOf(sysop.publicKey))
        val announced = Announcement.check(Announcement.create(sysop, sealKeys.public, now / 1000, 600, Bip340.newSecretKey()), number, now / 1000, null)
            as Announcement.Check.Valid
        val mike = SoftwareIdentity()
        val fp = PeerIdentity.fingerprintOf(mike.publicKey)
        trust.approve(fp, TrustStore.Length.ALWAYS)
        trust.kick(fp)
        val call = BbsCall(mike, announced, Announcement.topicOf(number), "Mike", clock)
        var toBbs = listOf(call.start())
        while (toBbs.isNotEmpty()) toBbs = toBbs.flatMap { desk.receive(it.sealed) }.mapNotNull { call.receive(it.sealed) }
        assertEquals("no answer at all", BbsCall.State.PROVING, call.state)
    }

    @Test fun aTimedApprovalEndsTheSessionWithTimeUp() {
        val a = Friend()
        trust.approve(a.fingerprint, TrustStore.Length.HOUR)
        assertTrue(trust.admit(a.fingerprint)) // the call that started the hour
        a.join()
        now += 59 * 60_000; host.tick()
        assertTrue("still within the hour", !a.closed)
        now += 2 * 60_000; host.tick()
        assertTrue(a.closed); assertEquals("time-up", a.guest.endReason)
    }

    @Test fun turningOffClosesEverySession() {
        host.limit = 3
        val three = friends(3).onEach { it.join() }
        host.turnOff()
        assertTrue(three.all { it.closed && it.guest.endReason == "closed" })
        assertTrue(host.connected().isEmpty() && host.chatLog().isEmpty())
    }

    // ---- the device's clock set back and forward (baseline 530; INV-222, INV-322) ------------------------------------

    /** The wall clock a person may change, the monotonic one nobody can, and a host on each as the app runs it. */
    private inner class Clocks {
        var wall = 1_800_000_000_000L
        var elapsed = 10_000L
        val steady = SteadyClock({ wall }, { elapsed })
        val trust = TrustStore(steady)
        val host = BbsHost("Doug's BBS", "Welcome, caller!", trust, BoardStore(steady), { elapsed }, stamps = { wall })
    }

    @Test fun aHeldPlaceIsNeitherFreedEarlyNorHeldForEverByAClockChange() {
        val c = Clocks()
        val a = Friend("friend 0", c.host)
        assertTrue(a.join())
        c.host.dropped(a.fingerprint)
        c.wall += 365L * 86_400_000
        c.host.tick()
        assertTrue("set forward a year: the place is still held", !Friend("friend 1", c.host).join())
        c.wall -= 2 * 365L * 86_400_000
        c.elapsed += BbsHost.GRACE_MS
        c.host.tick()
        assertTrue("set back a year: freed after ten minutes that really passed", Friend("friend 2", c.host).join())
    }

    @Test fun aTimedApprovalEndsOnTimeWhenTheClockIsSetBack() {
        val c = Clocks()
        val a = Friend(on = c.host)
        c.trust.approve(a.fingerprint, TrustStore.Length.HOUR)
        assertTrue(c.trust.admit(a.fingerprint))
        a.join()
        c.wall -= 86_400_000
        c.elapsed += 61 * 60_000
        c.host.tick()
        assertTrue("an hour is an hour, whatever the clock says", a.closed)
        assertEquals("time-up", a.guest.endReason)
    }

    @Test fun theChatRateIsOnTheMonotonicClock() {
        val c = Clocks()
        val a = Friend(on = c.host)
        a.join()
        a.say(a.guest.chat("one"))
        c.wall += 3_600_000
        a.say(a.guest.chat("two"))
        assertEquals("set forward an hour: still one a second", listOf("slow-down"), a.guest.notices)
        c.wall -= 7_200_000
        c.elapsed += BbsHost.RATE_MS
        a.say(a.guest.chat("three"))
        assertEquals("set back: a second later it goes through", listOf("one", "three"), a.guest.chat.map { it.text })
    }

    // ---- chat (T145) -------------------------------------------------------------------------------------------------

    @Test fun chatReachesEveryoneCleanedAndRateLimited() {
        host.limit = 2
        val (a, b) = friends(2).onEach { it.join() }
        val rlo = String(Character.toChars(0x202E))
        a.say(a.guest.chat("hi " + rlo + "there" + String(Character.toChars(0x0007))))
        assertEquals("hi there", b.guest.chat.single().text)
        assertEquals("the sender sees it too", "hi there", a.guest.chat.single().text)
        a.say(a.guest.chat("again"))
        assertEquals("one a second", listOf("slow-down"), a.guest.notices)
        now += 1_000
        a.say(a.guest.chat("x".repeat(SessionProtocol.MAX_TEXT + 1)))
        assertTrue("too long is refused, never cut", a.guest.notices.contains("too-long-or-empty"))
        now += 1_000
        a.say(a.guest.chat("line one" + String(Character.toChars(10)) + "line two"))
        assertEquals("line breaks stay", "line one" + String(Character.toChars(10)) + "line two", b.guest.chat.last().text)
        host.sysopChat("hello from the SYSOP")
        assertEquals("Doug's BBS", b.guest.chat.last().from)
    }

    // ---- boards and private areas (T145, T211) -----------------------------------------------------------------------

    @Test fun aPrivateBoardIsInvisibleEvenToAGuess() {
        host.limit = 2
        val open = host.createBoard("General", isPrivate = false)
        val secret = host.createBoard("Secret", isPrivate = true)
        val (a, b) = friends(2).onEach { it.join() }
        host.assign(secret.id, a.fingerprint)
        assertEquals(listOf("General", "Secret"), a.guest.boards.map { it.name })
        assertEquals("never even the name", listOf("General"), b.guest.boards.map { it.name })
        b.say(b.guest.read(secret.id))
        b.say(b.guest.read("0123456789abcdef"))
        assertEquals("a private id answers exactly like one that does not exist", listOf("not-found", "not-found"), b.guest.notices)
        b.say(b.guest.post(secret.id, "let me in"))
        assertTrue(host.boards.posts(secret.id).isEmpty())
        a.say(a.guest.post(secret.id, "for a only"))
        assertTrue("b never sees it", b.guest.posts[secret.id] == null)
        assertEquals("for a only", a.guest.posts[secret.id]!!.single().text)
        now += 1_000
        a.say(a.guest.post(open.id, "for everyone"))
        assertEquals("for everyone", b.guest.posts[open.id]!!.single().text)
    }

    @Test fun accessRemovedMidSessionTakesEffectAtOnce() {
        val secret = host.createBoard("Secret", isPrivate = true)
        val a = Friend(); a.join()
        host.assign(secret.id, a.fingerprint)
        a.say(a.guest.read(secret.id))
        host.unassign(secret.id, a.fingerprint)
        assertEquals(listOf(secret.id), a.guest.gone)
        assertTrue(a.guest.boards.none { it.id == secret.id })
        a.say(a.guest.read(secret.id))
        assertEquals(listOf("not-found"), a.guest.notices)
    }

    @Test fun aBoardRemovedWhileBeingReadIsGoneForEveryone() {
        host.limit = 2
        val general = host.createBoard("General", isPrivate = false)
        val (a, b) = friends(2).onEach { it.join(); it.say(it.guest.read(general.id)) }
        host.removeBoard(general.id)
        assertTrue(listOf(a, b).all { it.guest.gone == listOf(general.id) && it.guest.boards.isEmpty() })
    }

    /** Baseline 1096 (INV-722): a full board is read as its newest posts that fit one message, never ending the BBS. */
    @Test fun aFullBoardIsReadAsItsNewestPostsAndNeverEndsTheBbs() {
        val general = host.createBoard("General", isPrivate = false)
        repeat(BoardStore.MAX_POSTS) {
            host.boards.addPost(general.id, "Mike", "key", "$it ".padEnd(SessionProtocol.MAX_TEXT, 'x'))
        }
        val a = Friend(); a.join()
        a.say(a.guest.read(general.id))
        val shown = a.guest.posts[general.id].orEmpty()
        assertTrue("posts arrive", shown.isNotEmpty())
        assertTrue("as many as one message holds", shown.size < BoardStore.MAX_POSTS)
        assertEquals("the newest post comes last", host.boards.posts(general.id).last().id, shown.last().id)
        assertTrue("the friend is still on", !a.closed)
    }

    /** Baseline 1096 (INV-722): a reply too large for one message is a notice; the BBS answers the next request. */
    @Test fun aReplyTooLargeForOneMessageIsANoticeAndTheBbsGoesOn() {
        val general = host.createBoard("General", isPrivate = false)
        val a = Friend(); a.join()
        // An unknown file id that fills a request exactly: its not-found reply, one letter longer, is past the bound.
        val base = SessionProtocol.encodeUnchecked(SessionProtocol.DOWNLOAD, mapOf("file" to "")).size
        a.say(SessionProtocol.encode(SessionProtocol.DOWNLOAD, mapOf("file" to "f".repeat(SessionProtocol.MAX_BYTES - base))))
        assertEquals("too-large", a.guest.notices.last())
        a.say(a.guest.read(general.id))
        assertTrue("the board still answers", general.id in a.guest.posts)
    }

    /** Baseline 1096: a file area's reply keeps its first files that fit, a board's its newest posts. */
    @Test fun aReplyKeepsTheFirstOrTheNewestItemsThatFitOneMessage() {
        val items = (1..100).toList()
        val encoded = { part: List<Int> -> ByteArray(part.size * 1_000) }
        val most = SessionProtocol.MAX_BYTES / 1_000
        assertEquals((1..most).toList(), SessionProtocol.fitting(items, newest = false, encoded = encoded))
        assertEquals((101 - most..100).toList(), SessionProtocol.fitting(items, newest = true, encoded = encoded))
        assertEquals(listOf(1, 2), SessionProtocol.fitting(listOf(1, 2), newest = false, encoded = encoded))
    }

    @Test fun postsAreBoundedAndTheSysopDeletes() {
        val general = host.createBoard("General", isPrivate = false)
        val a = Friend(); a.join()
        repeat(BoardStore.MAX_POSTS + 5) { now += 1_000; a.say(a.guest.post(general.id, "post $it")) }
        val stored = host.boards.posts(general.id)
        assertEquals(BoardStore.MAX_POSTS, stored.size)
        assertEquals("the oldest went first", "post 5", stored.first().text)
        host.deletePost(general.id, stored.first().id)
        assertEquals(BoardStore.MAX_POSTS - 1, host.boards.posts(general.id).size)
        repeat(BoardStore.MAX_BOARDS - 1) { host.createBoard("b$it", false) }
        try { host.createBoard("one too many", false); throw AssertionError("board cap passed") } catch (_: IllegalArgumentException) { }
    }

    // ---- hostile messages (contract §7) ------------------------------------------------------------------------------

    @Test fun aMalformedMessageClosesThatFriendsChannelWithNoGrace() {
        val bad = listOf("not json", "[1,2]", "{\"v\":1}", "{\"type\":\"chat-send\",\"v\":2,\"text\":\"x\"}",
            "{\"type\":\"chat-send\",\"v\":1}", "{\"type\":\"posts-get\",\"v\":1,\"board\":5}")
            .map { it.toByteArray() } + listOf(SessionProtocol.encodeUnchecked(SessionProtocol.CHAT_SEND, mapOf("text" to "x".repeat(SessionProtocol.MAX_BYTES))), byteArrayOf(0xc3.toByte(), 0x28),
            ("{\"type\":\"boards-get\",\"v\":1,\"x\":" + "[".repeat(9) + "]".repeat(9) + "}").toByteArray())
        for ((i, message) in bad.withIndex()) {
            val f = Friend("f$i")
            host.limit = 10
            assertTrue(f.join())
            f.say(message)
            assertTrue("message $i closed the channel", f.closed)
            assertTrue("and holds no place", host.connected().none { it.key == com.goldenageretro.peer.relay.NostrEvent.hex(f.fingerprint) })
        }
    }

    @Test fun anUnknownTypeIsIgnoredAndCounted() {
        val a = Friend(); a.join()
        a.say("{\"type\":\"teleport\",\"v\":1}".toByteArray())
        assertEquals(1L, host.unknown)
        assertTrue("still connected", !a.closed)
    }

    @Test fun randomBytesNeverCrashTheHostOrTheGuest() {
        host.limit = 10
        val r = Random(67)
        repeat(3_000) {
            val f = Friend("fuzz")
            f.join()
            f.say(ByteArray(r.nextInt(0, 300)).also(r::nextBytes))
            BbsGuest().receive(ByteArray(r.nextInt(0, 300)).also(r::nextBytes))
        }
    }

    @Test fun theGuestCleansWhatTheHostSendsAndEndsOnMalformed() {
        val g = BbsGuest()
        val rlo = String(Character.toChars(0x202E))
        g.receive(SessionProtocol.encode(SessionProtocol.WELCOME, mapOf("name" to "Evil" + rlo + "BBS", "text" to "hi", "boards" to emptyList<Any>())))
        assertEquals("EvilBBS", g.bbsName)
        g.receive(SessionProtocol.encode(SessionProtocol.BYE, mapOf("reason" to "reboot-your-device")))
        assertEquals("an unknown reason is shown as closed", "closed", g.endReason)
        val g2 = BbsGuest()
        g2.receive("garbage".toByteArray())
        assertEquals(BbsGuest.State.ENDED, g2.state)
    }
}
