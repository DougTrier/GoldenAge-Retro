/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.CipherState
import com.goldenageretro.peer.noise.NonceLimitException
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Goldenage's handshake and session (INV-215, INV-216, INV-218, INV-229), over P-256 as the product runs it. */
class PeerHandshakeTest {
    private val v1 = VersionRange(1, 1)

    private class Pair(val caller: HandshakeOutcome, val bbs: HandshakeOutcome?)

    private fun connect(callerId: IdentityKey = SoftwareIdentity(), bbsId: IdentityKey = SoftwareIdentity(), expected: ByteArray? = null,
        tamper1: (ByteArray) -> ByteArray = { it }, tamper2: (ByteArray) -> ByteArray = { it }, tamper3: (ByteArray) -> ByteArray = { it }): Pair {
        val caller = PeerHandshake.Initiator(callerId, v1, expected)
        val bbs = PeerHandshake.Responder(bbsId, v1)
        val m2 = bbs.receive(tamper1(caller.start())) ?: return Pair(HandshakeOutcome.Failed(HandshakeFailure.MALFORMED), null)
        val outcome = caller.receive(tamper2(m2))
        val m3 = (outcome as? HandshakeOutcome.Verified)?.finalMessage ?: return Pair(outcome, null)
        return Pair(outcome, bbs.finish(tamper3(m3)))
    }

    private fun flip(at: Int): (ByteArray) -> ByteArray = { it.copyOf().also { c -> c[at] = (c[at].toInt() xor 0x01).toByte() } }

    @Test fun bothSidesProveWhoTheyAreAndTalk() {
        val callerId = SoftwareIdentity()
        val bbsId = SoftwareIdentity()
        val result = connect(callerId, bbsId)
        val caller = result.caller as HandshakeOutcome.Verified
        val bbs = result.bbs as HandshakeOutcome.Verified
        assertArrayEquals("the caller knows the BBS", bbsId.publicKey, caller.peer.publicKey)
        assertArrayEquals("the BBS knows the caller", callerId.publicKey, bbs.peer.publicKey)
        assertEquals(1, caller.version)
        assertArrayEquals("hello".toByteArray(), bbs.session.open(caller.session.seal("hello".toByteArray())))
        assertArrayEquals("welcome".toByteArray(), caller.session.open(bbs.session.seal("welcome".toByteArray())))
    }

    @Test fun aRememberedBbsWithADifferentKeyIsRefused() {
        val remembered = PeerIdentity.fingerprintOf(SoftwareIdentity().publicKey)
        assertEquals(HandshakeOutcome.Failed(HandshakeFailure.IDENTITY_CHANGED), connect(expected = remembered).caller)
        val bbsId = SoftwareIdentity()
        assertTrue(connect(bbsId = bbsId, expected = PeerIdentity.fingerprintOf(bbsId.publicKey)).caller is HandshakeOutcome.Verified)
    }

    @Test fun anyAlteredByteEndsTheHandshake() {
        // Message 1: its last byte is the versions (hashed, so both signatures fail); message 2 and 3: every region.
        for (tampered in listOf(connect(tamper1 = flip(66)), connect(tamper1 = flip(10)))) {
            assertTrue(tampered.caller !is HandshakeOutcome.Verified || tampered.bbs !is HandshakeOutcome.Verified)
            assertTrue("never a session on both sides", !(tampered.caller is HandshakeOutcome.Verified && tampered.bbs is HandshakeOutcome.Verified))
        }
        for (at in listOf(0, 40, 70, 120, 200)) assertTrue("message 2 byte $at", connect(tamper2 = flip(at)).caller is HandshakeOutcome.Failed)
        for (at in listOf(0, 9, 30, 90)) assertTrue("message 3 byte $at", connect(tamper3 = flip(at)).bbs is HandshakeOutcome.Failed)
    }

    @Test fun aManInTheMiddleSwappingMessage2Fails() {
        // An attacker answers the caller with a second BBS's message 2: the signature covers the caller's own ephemeral key.
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        caller.start()
        val other = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        val attackerM2 = PeerHandshake.Responder(SoftwareIdentity(), v1).receive(other.start())!!
        assertTrue(caller.receive(attackerM2) is HandshakeOutcome.Failed)
    }

    @Test fun aSignatureFromAnotherHandshakeIsRefused() {
        // Message 3 replayed into a second handshake with the same BBS: bound to the first handshake's hash.
        val callerId = SoftwareIdentity()
        val bbsId = SoftwareIdentity()
        val first = PeerHandshake.Initiator(callerId, v1)
        val bbs1 = PeerHandshake.Responder(bbsId, v1)
        val m3 = (first.receive(bbs1.receive(first.start())!!) as HandshakeOutcome.Verified).finalMessage!!
        val bbs2 = PeerHandshake.Responder(bbsId, v1)
        bbs2.receive(PeerHandshake.Initiator(callerId, v1).start())
        assertTrue(bbs2.finish(m3) is HandshakeOutcome.Failed)
    }

    /**
     * An impostor BBS completes a clean handshake with the caller but presents the real BBS's key and a signature stolen
     * from another handshake. Found as a gap by the forced red of 2026-09-28: tampering alone never reached this check.
     */
    @Test fun aStolenBbsSignatureIsRefused() {
        val realBbs = SoftwareIdentity()
        // Steal the real BBS's key and signature from a handshake the impostor made as a caller.
        val spyNoise = com.goldenageretro.peer.noise.NnHandshake(com.goldenageretro.peer.noise.P256Dh, true, "goldenage-peer-v1".toByteArray())
        // The impostor calls the real BBS itself and reads the key and signature out of its answer.
        val payload = spyNoise.let {
            val bbs = PeerHandshake.Responder(realBbs, v1)
            val m2 = bbs.receive(it.writeMessage1(byteArrayOf(0, 1, 0, 1)))!!
            it.readMessage2Capturing(m2).second
        }
        // Now answer a real caller with the impostor's own ephemeral key and the stolen payload (key + signature).
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        val impostor = com.goldenageretro.peer.noise.NnHandshake(com.goldenageretro.peer.noise.P256Dh, false, "goldenage-peer-v1".toByteArray())
        impostor.readMessage1(caller.start())
        val forged = impostor.writeMessage2Signed { payload }
        assertEquals(HandshakeOutcome.Failed(HandshakeFailure.BAD_SIGNATURE), caller.receive(forged))
    }

    /** An impostor caller completes a clean handshake with the BBS but presents a victim's key and stolen signature. */
    @Test fun aStolenCallerSignatureIsRefused() {
        val victim = SoftwareIdentity()
        val bbsId = SoftwareIdentity()
        // A genuine handshake between the victim and a BBS the attacker runs: the attacker reads the victim's proof.
        val victimSide = PeerHandshake.Initiator(victim, v1)
        val attackerBbs = PeerHandshake.Responder(SoftwareIdentity(), v1)
        val victimM3 = (victimSide.receive(attackerBbs.receive(victimSide.start())!!) as HandshakeOutcome.Verified).finalMessage!!
        val attackerBbsSession = attackerBbs.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(attackerBbs) as Session
        val stolenProof = attackerBbsSession.open(victimM3)!!
        // The attacker connects to the real BBS as itself, then sends the victim's proof as its own.
        val attacker = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        val realBbs = PeerHandshake.Responder(bbsId, v1)
        val verified = attacker.receive(realBbs.receive(attacker.start())!!) as HandshakeOutcome.Verified
        assertEquals(HandshakeOutcome.Failed(HandshakeFailure.BAD_SIGNATURE), realBbs.finish(verified.session.seal(stolenProof)))
    }

    @Test fun versionsWithNothingInCommonGetNoAnswer() {
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(3, 4))
        assertNull(PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 2)).receive(caller.start()))
        val newer = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 5))
        val bbs = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 3))
        assertEquals("the highest in common", 3, (newer.receive(bbs.receive(newer.start())!!) as HandshakeOutcome.Verified).version)
    }

    @Test fun outOfTurnCallsGetNothing() {
        val bbs = PeerHandshake.Responder(SoftwareIdentity(), v1)
        assertEquals(HandshakeOutcome.Failed(HandshakeFailure.OUT_OF_TURN), bbs.finish(ByteArray(40)))
        assertNull("garbage is not message 1", bbs.receive(ByteArray(10)))
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        caller.start()
        try { caller.start(); throw AssertionError("started twice") } catch (_: com.goldenageretro.peer.noise.NoiseException) { }
    }

    @Test fun packetsSurviveLossAndReorderButNeverReplay() {
        val r = connect()
        val a = (r.caller as HandshakeOutcome.Verified).session
        val b = (r.bbs as HandshakeOutcome.Verified).session
        val packets = (0 until 10).map { a.seal(byteArrayOf(it.toByte())) }
        assertArrayEquals(byteArrayOf(5), b.open(packets[5]))
        assertArrayEquals("out of order", byteArrayOf(2), b.open(packets[2]))
        assertNull("replayed", b.open(packets[5]))
        assertNull("replayed", b.open(packets[2]))
        assertArrayEquals(byteArrayOf(9), b.open(packets[9]))
        assertNull("bit flip", b.open(packets[3].copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }))
        assertNull("counter changed", b.open(packets[4].copyOf().also { it[7] = 99 }))
        assertArrayEquals("the real one still opens", byteArrayOf(3), b.open(packets[3]))
    }

    @Test fun packetsOlderThanTheWindowAreRefused() {
        val r = connect()
        val a = (r.caller as HandshakeOutcome.Verified).session
        val b = (r.bbs as HandshakeOutcome.Verified).session
        val old = a.seal(byteArrayOf(1))
        repeat(Session.WINDOW + 5) { b.open(a.seal(byteArrayOf(2))) }
        assertNull(b.open(old))
    }

    @Test fun theNonceLimitIsNeverPassed() {
        val a = (connect().caller as HandshakeOutcome.Verified).session
        // Test only: move the send counter to the edge by reflection; product code has no way to set it.
        Session::class.java.getDeclaredField("sent").apply { isAccessible = true }.setLong(a, CipherState.NONCE_LIMIT - 1)
        assertNotNull(a.seal(byteArrayOf(1)))
        try { a.seal(byteArrayOf(1)); throw AssertionError("sealed past the limit") } catch (_: NonceLimitException) { }
    }

    /** A stranger's forgeries are counted but can never hang up the call (INV-216, amended 2026-09-28). */
    @Test fun aFloodOfForgeriesNeverClosesTheSession() {
        val pair = connect()
        val a = (pair.caller as HandshakeOutcome.Verified).session
        val b = (pair.bbs as HandshakeOutcome.Verified).session
        repeat(10_000) { b.open(ByteArray(40)) }
        assertEquals(10_000L, b.rejected)
        assertTrue("still open", !b.closed)
        assertArrayEquals(byteArrayOf(7), b.open(a.seal(byteArrayOf(7))))
    }

    @Test fun oversizedFieldsAreRefused() {
        val b = (connect().bbs as HandshakeOutcome.Verified).session
        assertNull(b.open(ByteArray(8 + Session.MAX_PLAINTEXT + 17)))
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), v1)
        caller.start()
        assertTrue(caller.receive(ByteArray(5000)) is HandshakeOutcome.Failed)
    }

    /** INV-229: a Session is constructed only inside PeerHandshake.kt; nowhere else in the product source. */
    @Test fun sessionsAreMadeOnlyByTheHandshake() {
        val source = SourceRule.directory("src/main/kotlin", rule = "only the handshake makes a session")
        org.junit.Assume.assumeTrue("source is on the build machine, not the device", source.isDirectory)
        val makers = source.walk().filter { it.isFile && it.extension == "kt" }
            .filter { f -> Regex("""(?<![A-Za-z.])Session\(""").containsMatchIn(f.readText().replace(Regex("""class Session\b[^\n]*"""), "")) }
            .map { it.name }.toList()
        assertEquals(listOf("PeerHandshake.kt"), makers)
    }
}
