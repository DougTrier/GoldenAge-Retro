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
import com.goldenageretro.peer.relay.Sealed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first call, SYSOP and caller, in memory with a virtual clock (IMPLEMENTATION-BASELINE-65; INV-142, INV-217,
 * INV-227, INV-228): every contract promise, and every way a caller could try to get in without the SYSOP.
 */
class BbsFirstCallTest {
    private var now = 1_800_000_000_000L
    private val clock = { now }
    private val sysop = SoftwareIdentity()
    private val sealKeys = P256Dh.generateKeyPair()
    private val number = BbsNumber.of(PeerIdentity.fingerprintOf(sysop.publicKey))
    private val topic = Announcement.topicOf(number)
    private val desk = BbsDesk(sysop, sealKeys, TrustStore(clock), clock)
    private val announced = Announcement.check(Announcement.create(sysop, sealKeys.public, now / 1000, 600, Bip340.newSecretKey()),
        number, now / 1000, null) as Announcement.Check.Valid

    private inner class Friend(val identity: SoftwareIdentity = SoftwareIdentity(), val name: String = "Mike") {
        val fingerprint: ByteArray = PeerIdentity.fingerprintOf(identity.publicKey)
        fun call(through: BbsDesk = desk, bbs: Announcement.Check.Valid = announced): BbsCall {
            val call = BbsCall(identity, bbs, topic, name, clock)
            exchange(call, through, call.start())
            return call
        }
    }

    /** Relays: deliver everything each side publishes to the other, until quiet. */
    private fun exchange(call: BbsCall, desk: BbsDesk, first: BbsDesk.Outgoing) {
        var toBbs: List<BbsDesk.Outgoing> = listOf(first)
        while (toBbs.isNotEmpty()) {
            val replies = toBbs.flatMap { desk.receive(it.sealed) }
            toBbs = replies.mapNotNull { r -> assertEquals("replies go to the call's own tag", call.replyTag, r.tag); call.receive(r.sealed) }
        }
    }

    private fun deliver(call: BbsCall, out: List<BbsDesk.Outgoing>) = out.forEach { call.receive(it.sealed) }

    @Test fun aNewCallerWaitsUntilTheSysopApproves() {
        val mike = Friend()
        val call = mike.call()
        assertEquals(BbsCall.State.WAITING, call.state)
        assertEquals("Mike", desk.waiting().single().name)
        assertEquals("listed as a missed call too", 1, desk.trust.missedCalls().size)
        deliver(call, desk.approve(mike.fingerprint, TrustStore.Length.HOUR))
        assertEquals(BbsCall.State.APPROVED, call.state)
        assertTrue(desk.waiting().isEmpty())
    }

    @Test fun anAlwaysApprovedFriendConnectsWithoutWaiting() {
        val mike = Friend()
        desk.trust.approve(mike.fingerprint, TrustStore.Length.ALWAYS)
        assertEquals(BbsCall.State.APPROVED, mike.call().state)
        now += 400L * 86_400_000
        assertEquals("a year later too", BbsCall.State.APPROVED, mike.call().state)
    }

    /** Approved from Missed calls: the hour starts when the friend calls back, then ends, and they ask again. */
    @Test fun aTimedApprovalStartsAtTheNextCallAndEnds() {
        val mike = Friend()
        mike.call()
        now += 121_000; desk.tick() // the live wait is over: Mike is only a missed call now
        desk.approve(mike.fingerprint, TrustStore.Length.HOUR) // approved from the list, nobody waiting
        now += 3L * 86_400_000 // they call back three days later
        assertEquals(BbsCall.State.APPROVED, mike.call().state)
        now += 59L * 60_000
        assertEquals("still within the hour", BbsCall.State.APPROVED, mike.call().state)
        now += 2L * 60_000
        assertEquals("the hour is over: ask again", BbsCall.State.WAITING, mike.call().state)
    }

    /** INV-286 as amended (baseline 653): a call notice lets a waiting caller in for one hour, never longer. */
    @Test fun aNoticeLetsAWaitingCallerInForAnHourOnly() {
        val mike = Friend()
        val call = mike.call()
        deliver(call, checkNotNull(desk.answerWaiting(mike.fingerprint, letIn = true)))
        assertEquals(BbsCall.State.APPROVED, call.state)
        now += 61L * 60_000
        assertEquals("the hour is over: ask again", BbsCall.State.WAITING, mike.call().state)
    }

    @Test fun aNoticeDeclinesAWaitingCaller() {
        val mike = Friend()
        val call = mike.call()
        deliver(call, checkNotNull(desk.answerWaiting(mike.fingerprint, letIn = false)))
        assertEquals(BbsCall.State.DECLINED, call.state)
    }

    /** A late tap, after the caller left, changes nothing: no approval is kept for their next call (INV-286 as amended). */
    @Test fun aNoticeAnsweredAfterTheCallerLeftChangesNothing() {
        val mike = Friend()
        mike.call()
        now += 121_000; desk.tick() // the live wait is over
        assertEquals("nothing to answer", null, desk.answerWaiting(mike.fingerprint, letIn = true))
        now += 60_000
        assertEquals("their next call still asks", BbsCall.State.WAITING, mike.call().state)
        assertEquals("a stranger's key is nothing too", null, desk.answerWaiting(Friend(name = "Eve").fingerprint, letIn = true))
    }

    @Test fun aDeclinedCallerHearsDeclinedAndMayAskAgainAfterTheCoolDown() {
        val mike = Friend()
        val call = mike.call()
        deliver(call, desk.decline(mike.fingerprint))
        assertEquals(BbsCall.State.DECLINED, call.state)
        now += 5L * 60_000
        assertEquals("inside the cool-down", BbsCall.State.DECLINED, mike.call().state)
        now += 6L * 60_000
        assertEquals("after it, a new request", BbsCall.State.WAITING, mike.call().state)
    }

    /** Blocked, over the limit and off look the same: silence, then UNAVAILABLE on the caller's own clock. */
    @Test fun aBlockedCallerHearsNothingAndIsNeverListed() {
        val troll = Friend(name = "troll")
        val first = troll.call()
        deliver(first, desk.block(troll.fingerprint))
        assertEquals("blocking a waiting call answers nothing", BbsCall.State.WAITING, first.state)
        val again = troll.call()
        assertEquals("a proof with no answer", BbsCall.State.PROVING, again.state)
        now += 21_000; again.tick()
        assertEquals(BbsCall.State.UNAVAILABLE, again.state)
        assertTrue("never listed", desk.trust.missedCalls().none { it.name == "troll" })
    }

    @Test fun anOffBbsLooksExactlyLikeABlockedOne() {
        val mike = Friend()
        val call = BbsCall(mike.identity, announced, topic, "Mike", clock)
        call.start() // nobody is listening
        now += 21_000; call.tick()
        assertEquals(BbsCall.State.UNAVAILABLE, call.state)
    }

    @Test fun atMostThreeWaitAndTheRestAreStillListed() {
        val calls = List(4) { Friend(name = "caller $it").call() }
        assertEquals(List(3) { BbsCall.State.WAITING } + BbsCall.State.PROVING, calls.map { it.state })
        assertEquals(3, desk.waiting().size)
        assertEquals("the fourth is a missed call", 4, desk.trust.missedCalls().size)
    }

    @Test fun anUnansweredWaitEndsAfterTwoMinutesAndStaysListed() {
        val call = Friend().call()
        now += 121_000
        desk.tick()
        assertTrue(desk.waiting().isEmpty())
        assertEquals(1, desk.trust.missedCalls().size)
        call.tick()
        now += 150_000; call.tick()
        assertEquals(BbsCall.State.UNAVAILABLE, call.state)
    }

    /** A different key answering for the announced number is never taken for the BBS (INV-142). */
    @Test fun aDifferentBbsIdentityIsNeverAccepted() {
        val impostorDesk = BbsDesk(SoftwareIdentity(), sealKeys, TrustStore(clock), clock) // even holding the right seal key
        assertEquals(BbsCall.State.IDENTITY_CHANGED, Friend().call(through = impostorDesk).state)
    }

    // ---- INV-228: nothing a caller sends can move the SYSOP's state -------------------------------------------------

    @Test fun noCallerMessageCanApproveOrConnect() {
        val mike = Friend()
        val call = mike.call()
        val id = call.callId
        val forged = listOf(
            CallFrame.Answer(id, byteArrayOf(BbsDesk.Status.APPROVED.code)),
            CallFrame.Welcome(id, ByteArray(80)),
            CallFrame.Proof(id, ByteArray(100), "Mike"),
            CallFrame.Call(id, P256Dh.generateKeyPair().public, ByteArray(70)),
            CallFrame.Proof(ByteArray(16), ByteArray(100), "nobody"),
        )
        val before = desk.dropped
        for (f in forged) {
            assertTrue("$f answered", desk.receive(Sealed.seal(sealKeys.public, CallFrame.encode(f), CallFrame.TO_BBS)).isEmpty())
            assertTrue("sealed for the other direction", desk.receive(Sealed.seal(sealKeys.public, CallFrame.encode(f), CallFrame.TO_CALLER)).isEmpty())
        }
        assertEquals("every one dropped", before + 2L * forged.size, desk.dropped)
        assertEquals("still only waiting", BbsCall.State.WAITING, call.state)
        assertTrue("still not approved", !desk.trust.admit(mike.fingerprint))
        assertEquals(1, desk.waiting().size)
    }

    /** Relays repeat things: a repeated CALL gets the same WELCOME; a repeated PROOF or late CALL changes nothing. */
    @Test fun repeatsAndReplaysChangeNothing() {
        val mike = Friend()
        val call = BbsCall(mike.identity, announced, topic, "Mike", clock)
        val hello = call.start()
        val w1 = desk.receive(hello.sealed)
        val w2 = desk.receive(hello.sealed)
        assertEquals(1, w1.size); assertEquals("the same welcome again", 1, w2.size)
        val proof = call.receive(w1.single().sealed)!!
        call.receive(w2.single().sealed) // a second WELCOME is ignored by the caller
        val answer = desk.receive(proof.sealed)
        assertEquals(1, answer.size)
        val repeat = desk.receive(proof.sealed)
        assertTrue("an exact repeat of the proof gets the same answer, byte for byte", repeat.single().sealed.contentEquals(answer.single().sealed))
        assertTrue("replayed hello after the handshake", desk.receive(hello.sealed).isEmpty())
        deliver(call, answer)
        assertEquals(BbsCall.State.WAITING, call.state)
        assertEquals(1, desk.waiting().size)
    }

    /** Before anyone is authenticated, handshakes (each a Keystore signature) are bounded at once and per minute (INV-217). */
    @Test fun halfOpenHandshakesAreBoundedAtOnce() {
        fun hello() = BbsCall(SoftwareIdentity(), announced, topic, "x", clock).start()
        assertEquals("at most 8 half-open handshakes", 8, (1..12).count { desk.receive(hello().sealed).isNotEmpty() })
        now += 31_000 // they expire unfinished
        assertTrue("room again", desk.receive(hello().sealed).isNotEmpty())
    }

    @Test fun handshakesAreBoundedPerMinute() {
        val roomy = BbsDesk(sysop, sealKeys, TrustStore(clock), clock, limits = BbsDesk.Limits(maxHandshakes = 1_000))
        fun hello() = BbsCall(SoftwareIdentity(), announced, topic, "x", clock).start()
        assertEquals("at most 30 a minute", 30, (1..40).count { roomy.receive(hello().sealed).isNotEmpty() })
        now += 61_000
        assertTrue("the budget renews", roomy.receive(hello().sealed).isNotEmpty())
    }

    @Test fun aCallerIgnoresEverythingOutOfOrderOrForAnotherCall() {
        val mike = Friend()
        val call = BbsCall(mike.identity, announced, topic, "Mike", clock)
        val hello = call.start()
        val otherCall = BbsCall(SoftwareIdentity(), announced, topic, "x", clock)
        val welcomeForOther = desk.receive(otherCall.start().sealed).single()
        assertEquals(null, call.receive(welcomeForOther.sealed))
        assertEquals(BbsCall.State.DIALING, call.state)
        val welcome = desk.receive(hello.sealed).single()
        val proof = call.receive(welcome.sealed)!!
        val answer = desk.receive(proof.sealed).single()
        call.receive(answer.sealed)
        assertEquals(BbsCall.State.WAITING, call.state)
        val approved = desk.approve(mike.fingerprint, TrustStore.Length.DAY).single()
        call.receive(approved.sealed)
        call.receive(answer.sealed) // a stale WAITING replayed by a relay
        assertEquals("final", BbsCall.State.APPROVED, call.state)
    }

    /** A call that ended (here: approved at once) cannot be started again by replaying its HELLO. */
    @Test fun aFinishedCallCannotBeRestarted() {
        val mike = Friend()
        desk.trust.approve(mike.fingerprint, TrustStore.Length.ALWAYS)
        val call = BbsCall(mike.identity, announced, topic, "Mike", clock)
        val hello = call.start()
        val proof = call.receive(desk.receive(hello.sealed).single().sealed)!!
        deliver(call, desk.receive(proof.sealed))
        assertEquals(BbsCall.State.APPROVED, call.state)
        assertTrue("the replayed hello starts nothing", desk.receive(hello.sealed).isEmpty())
    }

    /** Caller input can never crash the desk: a reply key that is not a curve point is dropped (found by forced red). */
    @Test fun aReplyKeyOffTheCurveIsDroppedNotACrash() {
        val genuine = CallFrame.decode(Sealed.open(sealKeys, BbsCall(SoftwareIdentity(), announced, topic, "x", clock).start().sealed, CallFrame.TO_BBS)!!)
            as CallFrame.Call
        val bad = CallFrame.Call(genuine.callId, ByteArray(65).also { it[0] = 4 }, genuine.noise)
        assertTrue(desk.receive(Sealed.seal(sealKeys.public, CallFrame.encode(bad), CallFrame.TO_BBS)).isEmpty())
    }

    /** A reply sealed to this call's own key but naming another call is ignored. */
    @Test fun aReplyForAnotherCallIdIsIgnored() {
        val call = BbsCall(SoftwareIdentity(), announced, topic, "Mike", clock)
        val hello = call.start()
        val realWelcome = CallFrame.decode(Sealed.open(sealKeys, desk.receive(hello.sealed).single().let { it.sealed }, CallFrame.TO_CALLER) ?: ByteArray(0))
        assertEquals("the desk's reply is sealed to the caller, not to the BBS", null, realWelcome)
        val misaddressed = CallFrame.Welcome(ByteArray(16) { 9 }, ByteArray(100) { 1 })
        assertEquals(null, call.receive(Sealed.seal(call.replyPublicKey, CallFrame.encode(misaddressed), CallFrame.TO_CALLER)))
        assertEquals(BbsCall.State.DIALING, call.state)
    }

    /** After the final answer the call's session is closed: nothing, genuine or not, changes it again. */
    @Test fun theFinalAnswerIsFinal() {
        val mike = Friend()
        val call = mike.call()
        deliver(call, desk.approve(mike.fingerprint, TrustStore.Length.DAY))
        assertEquals(BbsCall.State.APPROVED, call.state)
        now += 11L * 60_000
        val second = mike.call() // a new call from the same friend: approved again
        assertEquals(BbsCall.State.APPROVED, second.state)
        deliver(call, desk.decline(mike.fingerprint)) // nothing is waiting, so nothing is sent; and the first call stays final
        assertEquals(BbsCall.State.APPROVED, call.state)
        // INV-221: its keys are gone the moment the answer is final. Test only: product code cannot read the field.
        val session = BbsCall::class.java.getDeclaredField("session").apply { isAccessible = true }.get(call)
        assertEquals("the session ended and its keys were wiped", null, session)
    }

    @Test fun theTrustStoreNeverListsABlockedCaller() {
        val store = TrustStore(clock)
        val fp = ByteArray(32) { 3 }
        store.block(fp)
        store.recordMissed(fp, "troll", "000-000-0000")
        assertTrue(store.missedCalls().isEmpty())
    }

    // ---- relays lose messages (found on the Odin: a throttled answer left a call stuck) ---------------------------

    @Test fun aLostWelcomeIsRecoveredByResendingTheCall() {
        val call = BbsCall(SoftwareIdentity(), announced, topic, "Mike", clock)
        desk.receive(call.start().sealed) // the WELCOME is lost on the way
        assertEquals(null, call.tick())
        now += 3_000
        val again = call.tick()!!
        val proof = call.receive(desk.receive(again.sealed).single().sealed)!!
        deliver(call, desk.receive(proof.sealed))
        assertEquals(BbsCall.State.WAITING, call.state)
    }

    @Test fun aLostAnswerIsRecoveredByResendingTheProof() {
        val call = BbsCall(SoftwareIdentity(), announced, topic, "Mike", clock)
        val proof = call.receive(desk.receive(call.start().sealed).single().sealed)!!
        desk.receive(proof.sealed) // WAITING is lost
        assertEquals(BbsCall.State.PROVING, call.state)
        now += 3_000
        deliver(call, desk.receive(call.tick()!!.sealed))
        assertEquals("the same answer again", BbsCall.State.WAITING, call.state)
        assertEquals("and nothing changed at the desk", 1, desk.waiting().size)
    }

    @Test fun aLostApprovalIsFoundByTheWaitingCallersPoll() {
        val mike = Friend()
        val call = mike.call()
        desk.approve(mike.fingerprint, TrustStore.Length.DAY) // APPROVED is lost
        assertEquals(BbsCall.State.WAITING, call.state)
        now += 3_000
        assertEquals("waiting polls less often", null, call.tick())
        now += 7_000
        deliver(call, desk.receive(call.tick()!!.sealed))
        assertEquals(BbsCall.State.APPROVED, call.state)
    }

    /** Blocked while waiting: the caller's polls must not keep hearing WAITING; it ends as unavailable. */
    @Test fun aCallerBlockedWhileWaitingStopsHearingWaiting() {
        val troll = Friend(name = "troll")
        val call = troll.call()
        assertEquals(BbsCall.State.WAITING, call.state)
        desk.block(troll.fingerprint)
        repeat(20) { now += 10_000; call.tick()?.let { out -> assertTrue("a blocked caller hears nothing, not even a repeat", desk.receive(out.sealed).isEmpty()) } }
        assertEquals(BbsCall.State.UNAVAILABLE, call.state)
    }

    /** After the SYSOP's two minutes run out, polls hear nothing more and the caller ends as unavailable. */
    @Test fun aWaitThatTimedOutStopsAnsweringPolls() {
        val call = Friend().call()
        now += 121_000; desk.tick() // the SYSOP's two minutes are over
        repeat(20) { now += 10_000; call.tick()?.let { out -> assertTrue("nothing after the wait ended", desk.receive(out.sealed).isEmpty()) } }
        assertEquals(BbsCall.State.UNAVAILABLE, call.state)
        assertEquals("still a missed call", 1, desk.trust.missedCalls().size)
    }

    @Test fun aBlockedCallerResendingStillHearsNothing() {
        val troll = Friend(name = "troll")
        desk.trust.block(troll.fingerprint)
        val call = troll.call()
        repeat(8) { now += 3_000; call.tick()?.let { assertTrue(desk.receive(it.sealed).isEmpty()) } }
        assertEquals(BbsCall.State.UNAVAILABLE, call.state)
    }

    // ---- missed calls ----------------------------------------------------------------------------------------------

    @Test fun missedCallsAreOnePerCallerTwentyAtMostSevenDays() {
        val mike = Friend()
        repeat(3) { mike.call(); now += 1_000; desk.tick() }
        assertEquals("one entry", 1, desk.trust.missedCalls().size)
        assertEquals("three attempts", 3, desk.trust.missedCalls().single().attempts)
        repeat(25) { Friend(name = "c$it").call(); now += 130_000; desk.tick() }
        assertEquals(TrustStore.MAX_MISSED, desk.trust.missedCalls().size)
        assertTrue("the oldest went first", desk.trust.missedCalls().none { it.name == "Mike" })
        now += TrustStore.MISSED_KEEP_MS
        assertTrue("a week later, gone", desk.trust.missedCalls().isEmpty())
    }
}
