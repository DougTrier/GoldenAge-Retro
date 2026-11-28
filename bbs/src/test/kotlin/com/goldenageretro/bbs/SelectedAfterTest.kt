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
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.RelayWriter
import com.goldenageretro.peer.relay.Sealed
import java.net.URI
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Selected marker/queue foundation, using real approved identities/Sealed/Session but no transport or sockets. */
class SelectedAfterTest {
    private val origin = RelayPool.Origin(URI("wss://owned.invalid/selected"), 7)
    private val owner = Any()

    private class Fixture(approveNow: Boolean = true) : AutoCloseable {
        val sysop = SoftwareIdentity()
        val friend = SoftwareIdentity()
        val keys = P256Dh.generateKeyPair()
        val now = 1_700_000_000_000L
        val number = BbsNumber.of(PeerIdentity.fingerprintOf(sysop.publicKey))
        val topic = Announcement.topicOf(number)
        val desk = BbsDesk(sysop, keys, TrustStore({ now }), { now })
        val fingerprint = PeerIdentity.fingerprintOf(friend.publicKey)
        val announced = Announcement.check(Announcement.create(sysop, keys.public, now / 1000, 600,
            Bip340.newSecretKey()), number, now / 1000, null) as Announcement.Check.Valid
        val call = BbsCall(friend, announced, topic, "Fixture friend", { now })
        var admission: BbsDesk.Admission? = null
        var callerSession: Session? = null
        val host: BbsDesk.Admission get() = checkNotNull(admission)
        val caller: Session get() = checkNotNull(callerSession)
        init {
            var outgoing = listOf(call.start())
            while (outgoing.isNotEmpty()) outgoing = outgoing.flatMap { desk.receive(it.sealed) }.mapNotNull { call.receive(it.sealed) }
            assertEquals(BbsCall.State.WAITING, call.state)
            if (approveNow) approve()
        }
        fun approve() {
            desk.approve(fingerprint, TrustStore.Length.DAY).forEach { call.receive(it.sealed) }
            assertEquals(BbsCall.State.APPROVED, call.state)
            admission = desk.takeAdmitted().single()
            callerSession = checkNotNull(call.takeSession())
        }
        override fun close() {
            if (call.state == BbsCall.State.WAITING) desk.decline(fingerprint).forEach { call.receive(it.sealed) }
            call.releaseAfter()
            callerSession?.close()
            admission?.session?.close()
            desk.turnOff()
        }
    }
    private fun opaque(value: Int) = ByteArray(Session.MIN_PACKET).also { it[0] = value.toByte() }
    private fun illegal(block: () -> Unit) {
        try { block(); throw AssertionError("invalid selected value accepted") } catch (_: IllegalArgumentException) { }
    }
    private fun inactive(block: () -> Unit) {
        try { block(); throw AssertionError("inactive selected sender accepted") } catch (_: IllegalStateException) { }
    }

    @Test fun selectedCodecUsesExactDerivedBoundsAndRejectsTrailingOrTruncatedData() {
        val id = ByteArray(CallFrame.ID_LEN) { it.toByte() }
        for (size in listOf(Session.MIN_PACKET, Session.MAX_PACKET)) {
            val encoded = CallFrame.encode(CallFrame.SelectedAfter(id, ByteArray(size) { 5 }))
            assertEquals(CallFrame.SELECTED_AFTER, encoded[0])
            assertArrayEquals(encoded, CallFrame.encode(CallFrame.decode(encoded) as CallFrame.SelectedAfter))
            assertNull(CallFrame.decode(encoded + 0))
            assertNull(CallFrame.decode(encoded.copyOf(encoded.size - 1)))
        }
        illegal { CallFrame.SelectedAfter(id, ByteArray(Session.MIN_PACKET - 1)) }
        illegal { CallFrame.SelectedAfter(id, ByteArray(Session.MAX_PACKET + 1)) }
        illegal { CallFrame.SelectedAfter(ByteArray(CallFrame.ID_LEN - 1), opaque(0)) }
        fun raw(size: Int) = byteArrayOf(CallFrame.SELECTED_AFTER) + id +
            ByteBuffer.allocate(2).putShort(size.toShort()).array() + ByteArray(size)
        assertNull(CallFrame.decode(raw(Session.MIN_PACKET - 1)))
        assertNull(CallFrame.decode(raw(Session.MAX_PACKET + 1)))
        assertNull(CallFrame.decode(raw(0)))
    }

    @Test fun selectedFrameOwnsArraysAndTagsHaveASeparateStableNamespace() {
        val id = ByteArray(CallFrame.ID_LEN) { 1 }
        val packet = opaque(3)
        val frame = CallFrame.SelectedAfter(id, packet)
        id[0] = 9; packet[0] = 9
        frame.callId[0] = 8; frame.packet[0] = 8
        assertEquals(1.toByte(), frame.callId[0])
        assertEquals(3.toByte(), frame.packet[0])
        val sealed = byteArrayOf(4, 5)
        val outgoing = BbsDesk.SelectedOutgoing("selected-tag", sealed)
        sealed[0] = 9; outgoing.sealed[1] = 9
        assertArrayEquals(byteArrayOf(4, 5), outgoing.sealed)
        val base = "a".repeat(64)
        val selected = CallFrame.selectedTag(base)
        assertEquals(64, selected.length)
        assertTrue(selected.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(selected, CallFrame.selectedTag(base))
        assertFalse(selected == base)
        assertFalse(selected == CallFrame.selectedTag("b".repeat(64)))
    }

    @Test fun actualMaximumSessionSelectedEnvelopeFitsTheExistingWriterCap() {
        Fixture().use { f ->
            val packet = f.caller.seal(ByteArray(Session.MAX_PLAINTEXT) { 7 })
            assertEquals(Session.MAX_PACKET, packet.size)
            val outgoing = f.call.sendSelectedAfter(packet)
            assertEquals(2130, outgoing.sealed.size)
            val event = Envelope.event(outgoing.tag, outgoing.sealed, Bip340.newSecretKey(), Long.MAX_VALUE)
            assertEquals(2840, event.content.length)
            val bytes = Json.write(listOf("EVENT", event.toMap())).toByteArray(Charsets.UTF_8)
            assertEquals(3277, bytes.size)
            assertTrue(bytes.size <= RelayWriter.MAX_FRAME_BYTES)
            assertEquals(CallFrame.selectedTag(f.topic), outgoing.tag)
            val unsealed = checkNotNull(Sealed.open(f.keys, outgoing.sealed, CallFrame.TO_BBS))
            assertArrayEquals(packet, (CallFrame.decode(unsealed) as CallFrame.SelectedAfter).packet)
        }
    }

    @Test fun selectedInputRequiresApprovalAndPreservesOriginAndOwnerInBothDirections() {
        Fixture(false).use { f ->
            val early = Sealed.seal(f.keys.public,
                CallFrame.encode(CallFrame.SelectedAfter(f.call.callId, opaque(0))), CallFrame.TO_BBS)
            assertFalse(f.desk.receiveSelected(early, origin, owner))
            val earlyReply = Sealed.seal(f.call.replyPublicKey,
                CallFrame.encode(CallFrame.SelectedAfter(f.call.callId, opaque(0))), CallFrame.TO_CALLER)
            assertFalse(f.call.receiveSelected(earlyReply, origin, owner))
            inactive { f.call.sendSelectedAfter(opaque(0)) }
            f.approve()
            val request = f.caller.seal(byteArrayOf(3, 1))
            assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(request).sealed, origin, owner))
            assertNull("legacy poll cannot strip origin", f.host.poll())
            val signal = checkNotNull(f.host.pollSignal())
            assertEquals(origin, signal.origin)
            assertSame(owner, signal.poolOwner)
            assertArrayEquals(byteArrayOf(3, 1), f.host.session.open(signal.packet))
            val reply = f.host.session.seal(byteArrayOf(3, 2))
            val outgoing = f.desk.sendSelectedAfter(f.host, reply)
            assertEquals(CallFrame.selectedTag(f.call.replyTag), outgoing.tag)
            assertTrue(f.call.receiveSelected(outgoing.sealed, origin, owner))
            assertNull(f.call.pollAfter())
            val received = checkNotNull(f.call.pollSignal())
            assertEquals(origin, received.origin)
            assertSame(owner, received.poolOwner)
            assertArrayEquals(byteArrayOf(3, 2), f.caller.open(received.packet))
        }
    }

    @Test fun aValidOrdinaryRelayRewrapCannotConsumeSelectedReplayAtTheDesk() {
        Fixture().use { f ->
            val payload = byteArrayOf(3, 1, 9)
            val packet = f.caller.seal(payload)
            val selected = f.call.sendSelectedAfter(packet)
            val rewrapped = Envelope.event(f.topic, selected.sealed, Bip340.newSecretKey(), f.now / 1000)
            assertTrue(rewrapped.signatureValid())
            f.desk.receive(checkNotNull(Envelope.sealedOf(rewrapped)))
            assertNull(f.host.pollSignal())
            assertTrue(f.desk.receiveSelected(selected.sealed, origin, owner))
            assertArrayEquals("ordinary marker rejection did not consume nonce", payload,
                f.host.session.open(f.host.pollSignal()!!.packet))
        }
    }

    @Test fun aValidOrdinaryRelayRewrapCannotConsumeSelectedReplayAtTheCaller() {
        Fixture().use { f ->
            val payload = byteArrayOf(3, 2, 9)
            val selected = f.desk.sendSelectedAfter(f.host, f.host.session.seal(payload))
            val rewrapped = Envelope.event(f.call.replyTag, selected.sealed, Bip340.newSecretKey(), f.now / 1000)
            assertTrue(rewrapped.signatureValid())
            f.call.receive(checkNotNull(Envelope.sealedOf(rewrapped)))
            assertNull(f.call.pollSignal())
            assertTrue(f.call.receiveSelected(selected.sealed, origin, owner))
            assertArrayEquals(payload, f.caller.open(f.call.pollSignal()!!.packet))
        }
    }

    @Test fun selectedRouteRejectsLegacyAndWrongCallWithoutPoisoningTheCorrectPacket() {
        Fixture().use { f ->
            val legacyPayload = byteArrayOf(1, 2)
            val packet = f.caller.seal(legacyPayload)
            val legacy = f.call.sendAfter(packet)
            assertFalse(f.desk.receiveSelected(legacy.sealed, origin, owner))
            f.desk.receive(legacy.sealed)
            assertArrayEquals(legacyPayload, f.host.session.open(f.host.poll()!!))
            val payload = byteArrayOf(3, 4)
            val selectedPacket = f.caller.seal(payload)
            val wrong = Sealed.seal(f.keys.public,
                CallFrame.encode(CallFrame.SelectedAfter(ByteArray(CallFrame.ID_LEN), selectedPacket)), CallFrame.TO_BBS)
            assertFalse(f.desk.receiveSelected(wrong, origin, owner))
            assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(selectedPacket).sealed, origin, owner))
            assertArrayEquals(payload, f.host.session.open(f.host.pollSignal()!!.packet))
            val wrongCaller = Sealed.seal(f.call.replyPublicKey,
                CallFrame.encode(CallFrame.SelectedAfter(ByteArray(CallFrame.ID_LEN), opaque(0))), CallFrame.TO_CALLER)
            assertFalse(f.call.receiveSelected(wrongCaller, origin, owner))
        }
    }

    @Test fun selectedDirectionAndTamperingRefusalsLeaveTheGenuineInnerPacketUnopened() {
        Fixture().use { f ->
            val payload = byteArrayOf(3, 8)
            val packet = f.caller.seal(payload)
            val frame = CallFrame.encode(CallFrame.SelectedAfter(f.call.callId, packet))
            val wrongDirection = Sealed.seal(f.keys.public, frame, CallFrame.TO_CALLER)
            assertFalse(f.desk.receiveSelected(wrongDirection, origin, owner))
            val genuine = f.call.sendSelectedAfter(packet)
            val tampered = genuine.sealed.also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            assertFalse(f.desk.receiveSelected(tampered, origin, owner))
            assertNull(f.host.pollSignal())
            assertTrue(f.desk.receiveSelected(genuine.sealed, origin, owner))
            assertArrayEquals(payload, f.host.session.open(f.host.pollSignal()!!.packet))
            val replyPayload = byteArrayOf(3, 9)
            val replyPacket = f.host.session.seal(replyPayload)
            val wrongReply = Sealed.seal(f.call.replyPublicKey,
                CallFrame.encode(CallFrame.SelectedAfter(f.call.callId, replyPacket)), CallFrame.TO_BBS)
            assertFalse(f.call.receiveSelected(wrongReply, origin, owner))
            assertNull(f.call.pollSignal())
            assertTrue(f.call.receiveSelected(f.desk.sendSelectedAfter(f.host, replyPacket).sealed, origin, owner))
            assertArrayEquals(replyPayload, f.caller.open(f.call.pollSignal()!!.packet))
        }
    }

    @Test fun releaseRetiresQueuedAdmissionAndPermanentlyRefusesItsSelectedSender() {
        Fixture().use { f ->
            val outgoing = f.call.sendSelectedAfter(opaque(1))
            assertTrue(f.desk.receiveSelected(outgoing.sealed, origin, owner))
            f.desk.release(f.host); f.desk.release(f.host)
            assertNull(f.host.pollSignal())
            assertFalse(f.desk.receiveSelected(outgoing.sealed, origin, owner))
            inactive { f.desk.sendSelectedAfter(f.host, opaque(1)) }
            assertFalse("release does not steal actor Session ownership", f.host.session.closed)
        }
    }

    @Test fun aStaleAdmissionWithTheSameIdCannotReleaseOrPublishForCurrentOwner() {
        Fixture().use { f ->
            val stale = BbsDesk.Admission(f.host.callId.copyOf(), f.fingerprint, "stale", f.host.session, f.host.replyKey)
            f.desk.release(stale)
            inactive { f.desk.sendSelectedAfter(stale, opaque(1)) }
            assertNotNull(f.desk.sendSelectedAfter(f.host, opaque(2)))
            assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(opaque(3)).sealed, origin, owner))
            assertNotNull(f.host.pollSignal())
        }
    }

    @Test fun callerReleaseClearsItsQueueWithoutInventingStateOrOwningSessionClose() {
        Fixture().use { f ->
            val incoming = f.desk.sendSelectedAfter(f.host, opaque(1))
            assertTrue(f.call.receiveSelected(incoming.sealed, origin, owner))
            f.call.releaseAfter(); f.call.releaseAfter()
            assertNull(f.call.pollSignal())
            assertFalse(f.call.receiveSelected(incoming.sealed, origin, owner))
            inactive { f.call.sendSelectedAfter(opaque(2)) }
            assertEquals(BbsCall.State.APPROVED, f.call.state)
            assertFalse(f.caller.closed)
        }
    }

    @Test fun turnOffRetiresEveryPreviouslyAdmittedSelectedInbox() {
        Fixture().use { f ->
            val incoming = f.call.sendSelectedAfter(opaque(1))
            assertTrue(f.desk.receiveSelected(incoming.sealed, origin, owner))
            f.desk.turnOff()
            assertNull(f.host.pollSignal())
            assertFalse(f.desk.receiveSelected(incoming.sealed, origin, owner))
            inactive { f.desk.sendSelectedAfter(f.host, opaque(2)) }
            assertTrue(f.desk.takeAdmitted().isEmpty())
        }
    }

    @Test fun deskAndCallerUseTheSameCombinedBudgetAndCompatibilityPolicy() {
        Fixture().use { f ->
            repeat(32) { i ->
                assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(opaque(i)).sealed, origin, owner))
                f.desk.receive(f.call.sendAfter(byteArrayOf((i + 32).toByte())).sealed)
                assertTrue(f.call.receiveSelected(f.desk.sendSelectedAfter(f.host, opaque(i)).sealed, origin, owner))
                f.call.receive(f.desk.sendAfter(f.host, byteArrayOf((i + 32).toByte())).sealed)
            }
            assertFalse(f.desk.receiveSelected(f.call.sendSelectedAfter(opaque(99)).sealed, origin, owner))
            assertFalse(f.call.receiveSelected(f.desk.sendSelectedAfter(f.host, opaque(99)).sealed, origin, owner))
            repeat(32) { i ->
                assertArrayEquals(byteArrayOf((i + 32).toByte()), f.host.poll())
                assertArrayEquals(byteArrayOf((i + 32).toByte()), f.call.pollAfter())
            }
            assertNull(f.host.poll()); assertNull(f.call.pollAfter())
            repeat(32) { i ->
                assertArrayEquals(opaque(i), f.host.pollSignal()!!.packet)
                assertArrayEquals(opaque(i), f.call.pollSignal()!!.packet)
            }
            assertNull(f.host.pollSignal()); assertNull(f.call.pollSignal())
        }
    }

    @Test fun anEvictedUnopenedSelectedPacketCanStillBeAdmittedAndOpened() {
        Fixture().use { f ->
            val payload = byteArrayOf(3, 9)
            val genuine = f.caller.seal(payload)
            assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(genuine).sealed, origin, owner))
            repeat(63) { assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(opaque(it)).sealed, origin, owner)) }
            f.desk.receive(f.call.sendAfter(byteArrayOf(99)).sealed)
            assertArrayEquals(byteArrayOf(99), f.host.poll())
            repeat(63) { assertNotNull(f.host.pollSignal()) }
            assertNull(f.host.pollSignal())
            assertTrue(f.desk.receiveSelected(f.call.sendSelectedAfter(genuine).sealed, origin, owner))
            assertArrayEquals("eviction never opened or acknowledged inner packet", payload,
                f.host.session.open(f.host.pollSignal()!!.packet))
        }
    }
}
