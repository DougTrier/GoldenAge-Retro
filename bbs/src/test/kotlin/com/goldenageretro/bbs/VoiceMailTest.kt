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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Voice mail end to end between a real desk and real calls, on a virtual clock (INV-212, INV-270, INV-265;
 * IMPLEMENTATION-BASELINE-71). "Relays" here deliver what each side publishes, or lose chosen messages.
 */
class VoiceMailTest {
    private var now = 1_800_000_000_000L
    private val clock = { now }
    private val sysop = SoftwareIdentity()
    private val sealKeys = P256Dh.generateKeyPair()
    private val number = BbsNumber.of(PeerIdentity.fingerprintOf(sysop.publicKey))
    private val topic = Announcement.topicOf(number)
    private val desk = BbsDesk(sysop, sealKeys, TrustStore(clock), clock, limits = BbsDesk.Limits(maxWaiting = 30, handshakesPerMinute = 1_000))
    private val announced = Announcement.check(Announcement.create(sysop, sealKeys.public, now / 1000, 600, Bip340.newSecretKey()),
        number, now / 1000, null) as Announcement.Check.Valid
    private val files = VoiceCheckTest()
    /** About 13 KB, so the greeting travels in two pieces. */
    private val greeting = files.voice(1_500)
    private val message = files.voice(250)

    private inner class Friend(val identity: SoftwareIdentity = SoftwareIdentity(), val name: String = "Mike") {
        val fingerprint: ByteArray = PeerIdentity.fingerprintOf(identity.publicKey)
        /** Dials and exchanges until quiet; replies whose index is in [lose] are lost on the way (by order of arrival). */
        fun call(lose: Set<Int> = emptySet()): BbsCall {
            val call = BbsCall(identity, announced, topic, name, clock)
            var toBbs = listOf(call.start())
            var reply = 0
            while (toBbs.isNotEmpty()) {
                toBbs = toBbs.flatMap { desk.receive(it.sealed) }.mapNotNull { r -> if (reply++ in lose) null else call.receive(r.sealed) }
            }
            return call
        }
    }

    /** Sends [out] to the desk and hands every reply to [call], dropping replies whose index is in [lose]. */
    private fun send(call: BbsCall, out: List<BbsDesk.Outgoing>, lose: Set<Int> = emptySet()) {
        var reply = 0
        out.flatMap { desk.receive(it.sealed) }.forEach { if (reply++ !in lose) call.receive(it.sealed) }
    }

    private fun greetingOn() {
        assertTrue(desk.voice.setGreeting(greeting) is VoiceCheck.Result.Accepted)
        assertTrue(desk.voice.turnOn())
    }

    @Test fun voiceMailIsOffUntilAGreetingIsRecordedAndTurnedOn() {
        assertFalse("no greeting, no voice mail", desk.voice.turnOn())
        val silent = Friend().call()
        assertEquals(BbsCall.State.WAITING, silent.state)
        assertNull("a waiting caller hears nothing", silent.greeting())
        assertEquals(VoiceMail.Result.OFF, desk.voice.leave(Friend().fingerprint, "A", "1", message))
        assertTrue(desk.voice.setGreeting(greeting) is VoiceCheck.Result.Accepted)
        assertNull("recorded but not on", Friend().call().greeting())
        assertTrue(desk.voice.turnOn())
        assertArrayEquals(greeting, Friend().call().greeting())
        desk.voice.clearGreeting()
        assertFalse("removing the greeting turns voice mail off", desk.voice.on)
    }

    @Test fun aGreetingThatIsNotVoiceIsNeverKept() {
        assertEquals(VoiceCheck.Result.Refused(VoiceCheck.Reason.NotOgg), desk.voice.setGreeting("not audio".toByteArray()))
        assertNull(desk.voice.greeting)
    }

    @Test fun aWaitingCallerLeavesOneMessageAndHearsItWasKept() {
        greetingOn()
        val mike = Friend()
        val call = mike.call()
        send(call, call.leaveMessage(message))
        assertEquals(VoiceMail.Result.KEPT, call.messageResult)
        val kept = desk.voice.messages().single()
        assertEquals("Mike", kept.name)
        assertArrayEquals(message, kept.audio)
        assertEquals((250L * 960 - 312) / 48, kept.durationMs)
        assertTrue("one message per visit", runCatching { call.leaveMessage(message) }.isFailure)
    }

    @Test fun aLostPieceIsSentAgainAndALostResultIsAnsweredAgain() {
        greetingOn()
        val call = Friend().call()
        val pieces = call.leaveMessage(files.voice(1_500))
        assertEquals("a 13 KB message is two pieces", 2, pieces.size)
        send(call, pieces.take(1)) // the second piece is lost
        assertNull(call.messageResult)
        now += 10_000
        send(call, call.voiceTick(), lose = setOf(0)) // both arrive, but the result is lost
        assertNull(call.messageResult)
        assertEquals("kept once", 1, desk.voice.messages().size)
        now += 10_000
        send(call, call.voiceTick())
        assertEquals("the repeat gets the same result", VoiceMail.Result.KEPT, call.messageResult)
        now += 10_000
        assertTrue("nothing more to send", call.voiceTick().isEmpty())
    }

    @Test fun lostGreetingPiecesAreAskedForAndOnlyTheMissingOnesCome() {
        greetingOn()
        // Replies in order: WELCOME, WAITING, greeting piece 0, greeting piece 1. Piece 1 is lost.
        val call = Friend().call(lose = setOf(3))
        assertNull(call.greeting())
        now += 10_000
        val ask = call.voiceTick()
        assertEquals(1, ask.size)
        val sent = ask.flatMap { desk.receive(it.sealed) }
        assertEquals("only the missing piece is sent again", 1, sent.size)
        sent.forEach { call.receive(it.sealed) }
        assertArrayEquals(greeting, call.greeting())
    }

    @Test fun theCallerAsksForTheGreetingOnlyAFewTimes() {
        greetingOn()
        val call = Friend().call(lose = setOf(2, 3))
        var asks = 0
        // Every answer is lost: the caller asks once per poll interval, three times, then stops.
        repeat(6) { now += 10_000; asks += call.voiceTick().size }
        assertEquals(BbsCall.GREETING_ASKS, asks)
        assertNull(call.greeting())
    }

    @Test fun aBlockedCallerCannotLeaveOneAndBlockingDeletesTheirs() {
        greetingOn()
        val mike = Friend()
        val call = mike.call()
        send(call, call.leaveMessage(message))
        assertEquals(1, desk.voice.messages().size)
        desk.block(mike.fingerprint)
        assertTrue("blocking deletes their message", desk.voice.messages().isEmpty())
        val again = mike.call()
        assertTrue("a blocked caller never gets to wait: ${again.state}", again.state != BbsCall.State.WAITING)
        assertTrue(runCatching { again.leaveMessage(message) }.isFailure)
    }

    @Test fun oneMessagePerCallerKeyAndTheTwentyFirstCallerIsRefused() {
        greetingOn()
        val first = Friend()
        repeat(2) { val call = first.call(); send(call, call.leaveMessage(message)) }
        assertEquals("a newer message replaces the caller's own", 1, desk.voice.messages().size)
        repeat(VoiceMailbox.MAX_MESSAGES - 1) { assertEquals(VoiceMail.Result.KEPT, desk.voice.leave(Friend().fingerprint, "F$it", "n", message)) }
        val late = Friend(name = "Late").call()
        send(late, late.leaveMessage(message))
        assertEquals("full: nobody's message is silently removed", VoiceMail.Result.FULL, late.messageResult)
        assertEquals(VoiceMailbox.MAX_MESSAGES, desk.voice.messages().size)
    }

    @Test fun messagesLastExactlySevenDaysOrUntilDeleted() {
        greetingOn()
        val a = Friend()
        desk.voice.leave(a.fingerprint, "A", "1", message)
        now += VoiceMailbox.KEEP_MS - 1
        assertEquals(1, desk.voice.messages().size)
        now += 1
        assertTrue("gone at seven days", desk.voice.messages().isEmpty())
        desk.voice.leave(a.fingerprint, "A", "1", message)
        desk.voice.delete(a.fingerprint)
        assertTrue(desk.voice.messages().isEmpty())
    }

    @Test fun somethingThatIsNotVoiceIsRefusedByTheBbs() {
        greetingOn()
        assertEquals(VoiceMail.Result.REFUSED, desk.voice.leave(Friend().fingerprint, "A", "1", ByteArray(40_000)))
        assertEquals(VoiceMail.Result.REFUSED, desk.voice.leave(Friend().fingerprint, "A", "1", files.voice(1_507)))
        val call = Friend().call()
        assertTrue("the caller never sends one", runCatching { call.leaveMessage(ByteArray(100)) }.isFailure)
    }

    @Test fun voiceFromAnyoneNotWaitingIsDroppedAndAWaitingCallerIsBounded() {
        greetingOn()
        val friend = Friend()
        desk.trust.approve(friend.fingerprint, TrustStore.Length.ALWAYS)
        val approved = friend.call()
        assertEquals(BbsCall.State.APPROVED, approved.state)
        assertTrue("voice mail is only for a waiting caller", runCatching { approved.leaveMessage(message) }.isFailure)
        val call = Friend().call()
        val before = desk.dropped
        // A caller who keeps asking for the greeting: three answers, then silence; everything past the budget is dropped.
        repeat(40) { desk.receive(callVoice(call, VoiceMail.missing(0)).sealed) }
        assertTrue("the flood was dropped", desk.dropped - before >= 40 - BbsDesk.MAX_GREETING_RESENDS)
    }

    @Test fun piecesAreParsedExactlyAndAudioMustMatchItsHash() {
        val two = VoiceMail.pieces(VoiceMail.MESSAGE, ByteArray(VoiceMail.PIECE + 10) { it.toByte() })
        assertTrue(VoiceMail.parse(two[0].header, two[0].data) is VoiceMail.Packet.Piece)
        assertNull("audio that is not what the header vouches for", VoiceMail.parse(two[0].header, two[1].data))
        assertNull("a piece with no audio", VoiceMail.parse(two[0].header, ByteArray(0)))
        val header = two[0].header
        assertNull("seven pieces", VoiceMail.parse(header.copyOf().also { it[2] = 7 }, two[0].data))
        assertNull("index past the count", VoiceMail.parse(header.copyOf().also { it[1] = 2 }, two[0].data))
        assertNull("a trailing byte", VoiceMail.parse(header + 0, two[0].data))
        assertNull(VoiceMail.parse(byteArrayOf(VoiceMail.RESULT, 9), ByteArray(0)))
        assertNull(VoiceMail.parse(byteArrayOf(VoiceMail.MISSING, 64), ByteArray(0)))
        assertNull("a result carries no audio", VoiceMail.parse(byteArrayOf(VoiceMail.RESULT, 1), byteArrayOf(1)))
        val assembly = VoiceMail.Assembly()
        val short = VoiceMail.pieces(VoiceMail.MESSAGE, ByteArray(10)).single()
        val claimed = short.header.copyOf().also { it[2] = 2 }
        assembly.add(VoiceMail.parse(claimed, short.data) as VoiceMail.Packet.Piece)
        assertTrue("a short piece that is not the last breaks it", assembly.broken)
    }

    private fun callVoice(call: BbsCall, packet: VoiceMail.Out): BbsDesk.Outgoing {
        val method = BbsCall::class.java.getDeclaredMethod("voice", VoiceMail.Out::class.java).apply { isAccessible = true }
        return method.invoke(call, packet) as BbsDesk.Outgoing
    }
}
