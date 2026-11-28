/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.RelayFileCapability as Capability
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline codec/policy/session foundation only: no Session authentication, relay, file, socket or integration proof. */
class RelayFileCapabilityTest {
    private var time = 0L
    private val endpoint = checkNotNull(Capability.Endpoint.fromLocalPolicy(URI("wss://relay.example/")))
    private val nonceA = ByteArray(16) { it.toByte() }
    private val nonceB = ByteArray(16) { (it + 16).toByte() }
    private fun side(nonce: ByteArray, size: Long = 65_536) = Capability(endpoint, { time }, Capability.Limits(size), nonce)
    private fun offer(nonce: ByteArray = nonceB, size: Long = 65_536) = Capability.offer(endpoint.hash, Capability.Limits(size), nonce)
    private fun answer(nonce: ByteArray = nonceB, size: Long = 65_536, echo: ByteArray = nonceA) =
        Capability.accept(endpoint.hash, Capability.Limits(size), nonce, echo)

    private fun ready(a: Capability, b: Capability) {
        val aOffer = checkNotNull(a.pollOffer())
        val bOffer = checkNotNull(b.pollOffer())
        val fromA = a.receive(bOffer).single()
        val fromB = b.receive(aOffer).single()
        a.receive(fromB)
        b.receive(fromA)
        assertTrue(a.ready)
        assertTrue(b.ready)
    }

    @Test fun exactWireLayoutIsSixtyOneOrSeventySevenBytes() {
        val expected = ByteBuffer.allocate(61).put(3).put(1).put(1).put(endpoint.hash)
            .putLong(65_536).putShort(1).put(nonceA).array()
        assertArrayEquals(expected, Capability.offer(endpoint.hash, Capability.Limits(), nonceA))
        val accepted = expected.copyOf(77).also { it[2] = 2; nonceB.copyInto(it, 61) }
        assertArrayEquals(accepted, Capability.accept(endpoint.hash, Capability.Limits(), nonceA, nonceB))
        val decoded = checkNotNull(Capability.decode(accepted))
        assertEquals(Capability.ACCEPT, decoded.phase)
        assertEquals(Capability.Limits(), decoded.limits)
        assertArrayEquals(endpoint.hash, decoded.endpointHash)
        assertArrayEquals(nonceA, decoded.nonce)
        assertArrayEquals(nonceB, decoded.echo)
    }

    @Test fun exactLengthsAndEachTagAreCheckedIndependently() {
        val valid = offer()
        assertNotNull(Capability.decode(valid))
        for (length in 0 until 61) assertNull("offer truncated to $length", Capability.decode(valid.copyOf(length)))
        assertNull("offer trailing", Capability.decode(valid + byteArrayOf(0)))
        assertNull("offer extended to accept size", Capability.decode(valid.copyOf(77)))
        val accept = answer()
        for (length in 0 until 77) assertNull("accept truncated to $length", Capability.decode(accept.copyOf(length)))
        assertNull("accept trailing", Capability.decode(accept + byteArrayOf(0)))
        for ((index, wrong) in listOf(0 to 2, 1 to 0, 1 to 2, 2 to 0, 2 to 3)) {
            assertNotNull("valid control for tag $index=$wrong", Capability.decode(valid))
            assertNull("tag $index=$wrong", Capability.decode(valid.copyOf().also { it[index] = wrong.toByte() }))
        }
    }

    @Test fun unsignedSizesAndRatesAreBoundedBeforeConstruction() {
        val valid = offer()
        for (size in listOf(0L, -1L, Long.MIN_VALUE, 65_537L, Long.MAX_VALUE)) {
            assertNotNull(Capability.decode(valid))
            assertNull("size $size", Capability.decode(valid.copyOf().also { ByteBuffer.wrap(it).putLong(35, size) }))
        }
        for (rate in listOf(0, 2, 65_535)) {
            assertNotNull(Capability.decode(valid))
            assertNull("rate $rate", Capability.decode(valid.copyOf().also { ByteBuffer.wrap(it).putShort(43, rate.toShort()) }))
        }
        assertEquals(1L, checkNotNull(Capability.decode(offer(size = 1))).limits.maxFileBytes)
        assertEquals(65_536L, checkNotNull(Capability.decode(valid)).limits.maxFileBytes)
    }

    @Test fun invalidLocalFieldsAreRefusedBeforeEncoding() {
        fun refused(action: () -> Unit) {
            try { action(); throw AssertionError("invalid local field accepted") } catch (_: IllegalArgumentException) { }
        }
        refused { Capability.Limits(0) }
        refused { Capability.Limits(65_537) }
        refused { Capability.Limits(packetsPerSecond = 0) }
        refused { Capability.Limits(packetsPerSecond = 2) }
        refused { Capability.offer(ByteArray(31), Capability.Limits(), nonceA) }
        refused { Capability.offer(endpoint.hash, Capability.Limits(), ByteArray(15)) }
        refused { Capability.accept(endpoint.hash, Capability.Limits(), nonceA, ByteArray(15)) }
        refused { side(ByteArray(15)) }
    }

    @Test fun localEndpointIdentityIsCanonicalWithoutLosingPathOrQuery() {
        val a = checkNotNull(Capability.Endpoint.fromLocalPolicy(URI("WSS://RELAY.EXAMPLE:443/one/../two?x=%2F")))
        val b = checkNotNull(Capability.Endpoint.fromLocalPolicy(URI("wss://relay.example/two?x=%2F")))
        assertEquals(URI("wss://relay.example/two?x=%2F"), a.uri)
        assertArrayEquals(a.hash, b.hash)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(a.uri.toASCIIString().toByteArray(Charsets.UTF_8)), a.hash)
        assertFalse(a.hash.contentEquals(endpoint.hash))
        assertArrayEquals(endpoint.hash, checkNotNull(Capability.Endpoint.fromLocalPolicy(URI("wss://relay.example:443"))).hash)
        assertFalse(endpoint.hash.contentEquals(checkNotNull(Capability.Endpoint.fromLocalPolicy(URI("wss://relay.example:444/"))).hash))
    }

    @Test fun endpointCredentialsFragmentsAndNonSecureNonLoopbackAreRefused() {
        // Synthetic rejected credentials: construct structured URI data, never a usable endpoint configuration.
        val credentialEndpoint = URI("wss", "user:pass", "relay.example", -1, "/", null, null).toASCIIString()
        assertEquals("wss://" + "user:pass" + "@relay.example/", credentialEndpoint)
        for (value in listOf(credentialEndpoint, "wss://relay.example/#x", "wss://relay.example/#",
            "https://relay.example/", "ws://192.0.2.7/", "ws://127.0.0.1/", "wss://relay.example:0/", "wss://relay.example:65536/")) {
            assertNotNull("valid endpoint control for $value", Capability.Endpoint.fromLocalPolicy(URI("wss://relay.example/")))
            assertNull(value, Capability.Endpoint.fromLocalPolicy(URI(value)))
        }
        assertNull(Capability.Endpoint.fromLocalPolicy(URI("ws://192.0.2.7/"), allowLoopbackTest = true))
        assertNull(Capability.Endpoint.fromLocalPolicy(URI("ws://127.0.0.1.evil.example/"), allowLoopbackTest = true))
        assertNull(Capability.Endpoint.fromLocalPolicy(URI("ws://127.1/"), allowLoopbackTest = true))
        assertNotNull(Capability.Endpoint.fromLocalPolicy(URI("ws://127.0.0.1:1234/"), allowLoopbackTest = true))
        assertNotNull(Capability.Endpoint.fromLocalPolicy(URI("ws://127.2.3.4/"), allowLoopbackTest = true))
        assertNotNull(Capability.Endpoint.fromLocalPolicy(URI("ws://[::1]/"), allowLoopbackTest = true))
    }

    @Test fun packetAndPolicyArraysCannotAlterRetainedValues() {
        val hash = endpoint.hash
        hash.fill(0)
        assertFalse(hash.contentEquals(endpoint.hash))
        val packet = offer()
        val decoded = checkNotNull(Capability.decode(packet))
        packet.fill(0)
        decoded.endpointHash.fill(0)
        decoded.nonce.fill(0)
        assertArrayEquals(endpoint.hash, decoded.endpointHash)
        assertArrayEquals(nonceB, decoded.nonce)
        val nonce = nonceA.copyOf()
        val a = side(nonce)
        nonce.fill(0)
        assertArrayEquals(nonceA, checkNotNull(Capability.decode(checkNotNull(a.pollOffer()))).nonce)
        val accepted = checkNotNull(Capability.decode(answer()))
        checkNotNull(accepted.echo).fill(0)
        assertArrayEquals(nonceA, accepted.echo)
    }

    @Test fun noLocalPolicyOrNoPeerNeverGrantsSupport() {
        val off = Capability(null, { time }, nonce = nonceA)
        assertEquals(Capability.Failure.NOT_CONFIGURED, off.failure)
        assertNull(off.pollOffer())
        assertTrue(off.receive(offer()).isEmpty())
        assertFalse(off.ready)
        val legacy = side(nonceA)
        assertNotNull(legacy.pollOffer())
        assertFalse(legacy.ready)
        assertNull(legacy.negotiated)
    }

    @Test fun bothSidesRequireOfferAndMatchingAcceptAndNegotiateMinimum() {
        val a = side(nonceA, 4096)
        val b = side(nonceB, 2048)
        val aOffer = checkNotNull(a.pollOffer())
        val bOffer = checkNotNull(b.pollOffer())
        val fromA = a.receive(bOffer).single()
        assertFalse("a peer offer alone", a.ready)
        val fromB = b.receive(aOffer).single()
        assertFalse("a peer offer alone", b.ready)
        a.receive(fromB)
        b.receive(fromA)
        assertTrue(a.ready)
        assertTrue(b.ready)
        assertEquals(Capability.Limits(2048), a.negotiated)
        assertEquals(a.negotiated, b.negotiated)
    }

    @Test fun acceptBeforeOfferIsBoundedAndDoesNotGrantUntilTheOfferMatches() {
        val a = side(nonceA)
        a.pollOffer()
        assertTrue(a.receive(answer()).isEmpty())
        assertFalse(a.ready)
        assertNull(a.negotiated)
        a.receive(offer())
        assertTrue(a.ready)
        assertEquals(Capability.Limits(), a.negotiated)
    }

    @Test fun identicalOffersAndAcceptsAreIdempotentEvenAfterReady() {
        val a = side(nonceA)
        val b = side(nonceB)
        val peerOffer = offer()
        val first = a.receive(peerOffer).single()
        assertArrayEquals(first, a.receive(peerOffer).single())
        ready(a, b)
        assertArrayEquals(first, a.receive(peerOffer).single())
        a.receive(answer())
        a.receive(answer())
        assertTrue(a.ready)
        assertEquals(Capability.Limits(), a.negotiated)
    }

    @Test fun conflictingOfferDisablesAnAlreadyReadyRouteAndCannotReenableIt() {
        val a = side(nonceA)
        ready(a, side(nonceB))
        assertTrue(a.receive(offer(nonce = ByteArray(16) { 99 })).isEmpty())
        assertEquals(Capability.State.DISABLED, a.state)
        assertEquals(Capability.Failure.CONFLICTING, a.failure)
        assertNull(a.negotiated)
        a.receive(offer())
        a.receive(answer())
        assertFalse(a.ready)
        assertNull(a.pollOffer())
    }

    @Test fun endpointMismatchMalformedAndWrongEchoNeverGrantSupport() {
        fun refused(packet: ByteArray, failure: Capability.Failure) {
            val a = side(nonceA)
            a.pollOffer()
            assertTrue(a.receive(packet).isEmpty())
            assertEquals(failure, a.failure)
            assertFalse(a.ready)
            assertNull(a.negotiated)
        }
        refused(offer().also { it[3] = (it[3].toInt() xor 1).toByte() }, Capability.Failure.ENDPOINT_MISMATCH)
        refused(byteArrayOf(3, 1, 1), Capability.Failure.MALFORMED)
        refused(answer(echo = ByteArray(16) { 77 }), Capability.Failure.CONFLICTING)
    }

    @Test fun acceptedLimitsAndPeerNonceMustMatchTheActualOffer() {
        for (wrong in listOf(answer(size = 2048), answer(nonce = ByteArray(16) { 77 }))) {
            val a = side(nonceA)
            a.pollOffer()
            a.receive(offer())
            assertFalse(a.ready)
            a.receive(wrong)
            assertEquals(Capability.Failure.CONFLICTING, a.failure)
            assertFalse(a.ready)
        }
        val early = side(nonceA)
        early.pollOffer()
        early.receive(answer(size = 2048))
        early.receive(offer())
        assertEquals(Capability.Failure.CONFLICTING, early.failure)
        assertFalse(early.ready)
    }

    @Test fun conflictingEarlyAcceptCannotBeReplacedByALaterValidOne() {
        val a = side(nonceA)
        a.pollOffer()
        a.receive(answer(size = 2048))
        assertFalse(a.ready)
        a.receive(answer())
        assertEquals(Capability.Failure.CONFLICTING, a.failure)
        a.receive(offer())
        assertFalse(a.ready)
        assertNull(a.negotiated)
    }

    @Test fun eightActualOffersAreSpacedWithoutCatchUpBursts() {
        val a = side(nonceA)
        for (index in 0 until 8) {
            time = index * 1000L
            assertNotNull("offer $index", a.pollOffer())
            assertNull("same tick", a.pollOffer())
            time += 999
            assertNull("one millisecond early", a.pollOffer())
        }
        time = 8000
        assertNull(a.pollOffer())
        assertEquals(8, a.offersSent)
        assertEquals(Capability.State.NEGOTIATING, a.state)
        time = 9999
        assertFalse(a.ready)
        time = 10_000
        assertFalse(a.ready)
        assertEquals(Capability.Failure.TIMED_OUT, a.failure)
        a.receive(offer())
        a.receive(answer())
        assertFalse(a.ready)
    }

    @Test fun aDelayedPollSendsOnlyOneRetryAndBackwardsReadingsNeverAdvanceIt() {
        val a = side(nonceA)
        assertNotNull(a.pollOffer())
        time = 5000
        assertNotNull(a.pollOffer())
        assertNull(a.pollOffer())
        time = 1000
        assertNull(a.pollOffer())
        time = 5999
        assertNull(a.pollOffer())
        time = 6000
        assertNotNull(a.pollOffer())
        assertEquals(3, a.offersSent)
    }

    @Test fun anAlreadyReadySessionDoesNotExpireOrRestartNegotiation() {
        val a = side(nonceA)
        ready(a, side(nonceB))
        time = 100_000
        assertTrue(a.ready)
        assertNull(a.pollOffer())
        assertEquals(1, a.offersSent)
    }

    @Test fun confirmationAtTheDeadlineCannotWinButOneMillisecondBeforeCan() {
        val onTime = side(nonceA)
        val late = side(nonceA)
        onTime.pollOffer()
        late.pollOffer()
        onTime.receive(offer())
        late.receive(offer())
        time = 9999
        onTime.receive(answer())
        assertTrue(onTime.ready)
        time = 10_000
        late.receive(answer())
        assertEquals(Capability.Failure.TIMED_OUT, late.failure)
        assertFalse(late.ready)
        assertTrue(onTime.ready)
    }

    @Test fun arbitraryBoundedInputNeverThrowsOrEscapesTheCodecLimits() {
        val random = Random(695)
        repeat(2000) {
            val bytes = ByteArray(random.nextInt(97)).also(random::nextBytes)
            Capability.decode(bytes)?.let { decoded ->
                assertTrue(decoded.phase == Capability.OFFER || decoded.phase == Capability.ACCEPT)
                assertTrue(decoded.limits.maxFileBytes in 1L..65_536L)
                assertEquals(1, decoded.limits.packetsPerSecond)
                assertEquals(32, decoded.endpointHash.size)
                assertEquals(16, decoded.nonce.size)
                assertEquals(if (decoded.phase == Capability.ACCEPT) 16 else null, decoded.echo?.size)
            }
        }
        assertNotNull(Capability.decode(offer()))
    }

    @Test fun endClearsEligibilityAndOldAcceptCannotAuthorizeANewSession() {
        val a = side(nonceA)
        ready(a, side(nonceB))
        a.end()
        a.end()
        assertEquals(Capability.State.ENDED, a.state)
        assertEquals(0, a.offersSent)
        assertNull(a.failure)
        assertNull(a.negotiated)
        assertNull(a.pollOffer())
        assertTrue(a.receive(offer()).isEmpty())
        assertTrue(a.receive(answer()).isEmpty())
        assertFalse(a.ready)
        val next = side(ByteArray(16) { 88 })
        next.pollOffer()
        next.receive(offer())
        next.receive(answer())
        assertEquals(Capability.Failure.CONFLICTING, next.failure)
        assertFalse(next.ready)
    }
}
