/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.link.ReliableLink
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opt-in child-link policies only; original ReliableLinkTest remains untouched (baseline701). */
class ControlledReliableLinkTest {
    private class Time(var now: Long = 0) { fun read() = now }
    private fun data(channel: Int, number: Long = 0, message: Long = 0, offset: Int = 0,
                     total: Int = 1, bytes: ByteArray = byteArrayOf(7), cumulative: Long = -1): ByteArray =
        ByteBuffer.allocate(42 + bytes.size).put(1).putLong(number).putLong(cumulative).putLong(0)
            .put(channel.toByte()).putLong(message).putInt(offset).putInt(total).put(bytes).array()
    private fun ack(cumulative: Long) = ByteBuffer.allocate(25).put(2).putLong(-1).putLong(cumulative).putLong(0).array()
    private fun number(packet: ByteArray) = ByteBuffer.wrap(packet).getLong(1)
    private fun channel(packet: ByteArray) = packet[25].toInt()
    private fun offset(packet: ByteArray) = ByteBuffer.wrap(packet).getInt(34)

    @Test fun inheritedConsentKeepsItsExactTimestampAndBoundaryWithoutLocalRefresh() {
        val time = Time(10_000)
        val sent = ArrayList<ByteArray>()
        var deaths = 0
        val link = ReliableLink(time::read, {}, { _, _ -> }, { deaths++ }, keepAlive = false,
            initialAuthenticatedAt = 1_000, controlledOutput = { p, _ -> sent += p; true })
        assertEquals(1_000L, link.lastAuthenticatedAt)
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(1)))
        assertEquals("local send never refreshes", 1_000L, link.lastAuthenticatedAt)
        time.now = 31_000 // Existing >CONSENT_MS comparison: the exact boundary is still eligible.
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(2)))
        assertFalse(link.dead)
        time.now = 31_001
        assertFalse("one millisecond later cannot buy new consent", link.send(ReliableLink.CHAT, byteArrayOf(3)))
        assertTrue(link.dead)
        assertEquals(1, deaths)
        assertEquals(2, sent.size)
        assertEquals(1_000L, link.lastAuthenticatedAt)
    }

    @Test fun aFutureInheritedTimestampIsRefused() {
        try {
            ReliableLink({ 100 }, {}, { _, _ -> }, initialAuthenticatedAt = 101)
            throw AssertionError("future authenticated time accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun aDelayedReceiveCannotReviveExpiredControlledConsent() {
        val time = Time()
        val delivered = ArrayList<ByteArray>()
        val sent = ArrayList<ByteArray>()
        val link = ReliableLink(time::read, {}, { _, p -> delivered += p }, initialAuthenticatedAt = 0,
            controlledOutput = { p, _ -> sent += p; true })
        time.now = 30_001
        link.receive(data(ReliableLink.CHAT))
        assertTrue(link.dead)
        assertTrue(delivered.isEmpty())
        assertTrue(sent.isEmpty())
        assertEquals("late packet does not refresh", 0L, link.lastAuthenticatedAt)
    }

    @Test fun consentIsCheckedAgainBeforeOutputWhenTheOwnerClockAdvances() {
        val time = Time()
        var attempts = 0
        val link = ReliableLink(time::read, {}, { _, _ -> }, bulkMaySend = { time.now = 30_001; true },
            controlledOutput = { _, _ -> attempts++; true })
        assertFalse("pump reports its broken child", link.send(ReliableLink.BULK, byteArrayOf(1)))
        assertTrue(link.dead)
        assertEquals("no expired output callback", 0, attempts)
        assertEquals(0L, link.bufferedSendBytes)
    }

    @Test fun aChannelPolicyCannotAdvancePastConsentAndReviveTheChild() {
        val time = Time()
        var deliveries = 0
        var attempts = 0
        val link = ReliableLink(time::read, {}, { _, _ -> deliveries++ },
            admitChannel = { time.now = 30_001; true }, controlledOutput = { _, _ -> attempts++; true })
        link.receive(data(ReliableLink.CHAT))
        assertTrue(link.dead)
        assertEquals(0L, link.lastAuthenticatedAt)
        assertEquals(0, deliveries)
        assertEquals(0, attempts)
    }

    @Test fun keepaliveOffAddsNoIdlePingButStillExpiresConsent() {
        val time = Time()
        val sent = ArrayList<ByteArray>()
        var deaths = 0
        val link = ReliableLink(time::read, {}, { _, _ -> }, { deaths++ }, keepAlive = false,
            controlledOutput = { p, _ -> sent += p; true })
        time.now = 25_000; link.tick()
        time.now = 30_000; link.tick()
        assertTrue(sent.isEmpty())
        assertFalse(link.dead)
        time.now = 30_001; link.tick()
        assertTrue(link.dead)
        assertEquals(1, deaths)
        assertTrue(sent.isEmpty())
    }

    @Test fun keepaliveOffStillAcknowledgesRetransmitsAndDeliversInOrder() {
        val time = Time()
        val outgoing = ArrayList<ByteArray>()
        val replies = ArrayList<ByteArray>()
        val delivered = ArrayList<Int>()
        val a = ReliableLink(time::read, {}, { _, _ -> }, keepAlive = false,
            controlledOutput = { p, _ -> outgoing += p; true })
        val b = ReliableLink(time::read, {}, { _, p -> delivered += p.single().toInt() }, keepAlive = false,
            controlledOutput = { p, _ -> replies += p; true })
        assertTrue(a.send(ReliableLink.CHAT, byteArrayOf(1)))
        b.receive(outgoing.single())
        time.now = 20; b.tick(); a.receive(replies.last())
        assertTrue(a.chatSettled)
        assertTrue(a.send(ReliableLink.CHAT, byteArrayOf(2)))
        // Drop its first transmission; normal RTO resends under keepalive=false.
        time.now = 1_020; a.tick()
        assertEquals(3, outgoing.size)
        b.receive(outgoing.last())
        time.now = 1_040; b.tick(); a.receive(replies.last())
        assertEquals(listOf(1, 2), delivered)
        assertTrue(a.chatSettled)
        assertFalse(a.dead)
        assertFalse(b.dead)
    }

    @Test fun deniedBulkCannotApplyPiggybackAckRefreshConsentAllocateOrAcknowledge() {
        val time = Time()
        val sent = ArrayList<ByteArray>()
        val delivered = ArrayList<ByteArray>()
        val link = ReliableLink(time::read, {}, { _, p -> delivered += p }, keepAlive = false,
            admitChannel = { it == ReliableLink.CHAT }, controlledOutput = { p, _ -> sent += p; true })
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(1)))
        time.now = 10
        link.receive(data(ReliableLink.BULK, total = ReliableLink.CHUNK + 1,
            bytes = ByteArray(ReliableLink.CHUNK), cumulative = 0))
        assertEquals("denied packet did not refresh", 0L, link.lastAuthenticatedAt)
        assertFalse("piggyback ACK was not applied", link.chatSettled)
        assertEquals("no reassembly", 0L, link.bufferedReceiveBytes)
        assertTrue(delivered.isEmpty())
        time.now = 30; link.tick()
        assertEquals("denied packet causes no ACK", 1, sent.size)
        link.receive(ack(0))
        assertTrue("ordinary ACK still works", link.chatSettled)
        assertEquals(30L, link.lastAuthenticatedAt)
    }

    @Test fun aDeniedCompleteMessageNeverReachesDeliveryAndSendIsAlsoGated() {
        val sent = ArrayList<ByteArray>()
        val delivered = ArrayList<ByteArray>()
        val link = ReliableLink({ 0 }, {}, { _, p -> delivered += p }, admitChannel = { it == ReliableLink.CHAT },
            controlledOutput = { p, _ -> sent += p; true })
        link.receive(data(ReliableLink.BULK))
        assertFalse(link.send(ReliableLink.BULK, byteArrayOf(9)))
        assertTrue(delivered.isEmpty())
        assertTrue(sent.isEmpty())
        assertEquals(0L, link.bufferedSendBytes)
        assertEquals(0L, link.bufferedReceiveBytes)
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(3)))
        assertEquals(1, sent.size)
    }

    @Test fun aClosedBulkGatePreservesTheNewMessageCursorWhileChatPasses() {
        val time = Time()
        val sent = ArrayList<ByteArray>()
        var permit = false
        val payload = ByteArray(ReliableLink.CHUNK + 5) { (it % 127).toByte() }
        val link = ReliableLink(time::read, {}, { _, _ -> }, bulkMaySend = { permit },
            controlledOutput = { p, _ -> sent += p; true })
        assertTrue(link.send(ReliableLink.BULK, payload))
        assertEquals(payload.size.toLong(), link.bufferedSendBytes)
        assertTrue(sent.isEmpty())
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(4)))
        assertEquals(listOf(ReliableLink.CHAT), sent.map(::channel))
        assertEquals(payload.size.toLong(), link.bufferedSendBytes)
        permit = true; link.tick()
        assertEquals(listOf(ReliableLink.CHAT, ReliableLink.BULK, ReliableLink.BULK), sent.map(::channel))
        assertEquals(listOf(0, ReliableLink.CHUNK), sent.drop(1).map(::offset))
        assertArrayEquals(payload, sent.drop(1).flatMap { it.drop(42) }.toByteArray())
    }

    @Test fun aClosedBulkGatePreservesResendsWhileChatAndAckPass() {
        val time = Time()
        val sent = ArrayList<ByteArray>()
        var permit = true
        val link = ReliableLink(time::read, {}, { _, _ -> }, keepAlive = false, bulkMaySend = { permit },
            controlledOutput = { p, _ -> sent += p; true })
        assertTrue(link.send(ReliableLink.BULK, byteArrayOf(8)))
        permit = false; time.now = 1_000; link.tick()
        assertEquals("resend retained while gate closed", 1L, link.bufferedSendBytes)
        assertEquals(1, sent.size)
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(2)))
        link.receive(data(ReliableLink.CHAT))
        time.now = 1_020; link.tick()
        assertEquals("CHAT and ACK bypass blocked bulk", listOf(1, 1, 2), sent.map { it[0].toInt() })
        permit = true; link.tick()
        assertEquals(ReliableLink.BULK, channel(sent.last()))
        assertTrue("resend has new packet number", number(sent.last()) > number(sent.first()))
        assertEquals(8.toByte(), sent.last().last())
    }

    @Test fun controlledRefusalBreaksOnceClearsAllBuffersAndRejectsLaterWork() {
        val time = Time()
        var permitOutput = true
        var deaths = 0
        var attempts = 0
        val delivered = ArrayList<ByteArray>()
        val link = ReliableLink(time::read, {}, { _, p -> delivered += p }, { deaths++ },
            bulkMaySend = { false }, controlledOutput = { _, _ -> attempts++; permitOutput })
        assertTrue(link.send(ReliableLink.CHAT, byteArrayOf(1)))
        link.receive(data(ReliableLink.BULK, total = ReliableLink.CHUNK + 1, bytes = ByteArray(ReliableLink.CHUNK)))
        assertTrue(link.send(ReliableLink.BULK, byteArrayOf(2)))
        assertTrue(link.bufferedReceiveBytes > 0)
        assertTrue(link.bufferedSendBytes > 0)
        permitOutput = false
        assertFalse("false output reports broken send", link.send(ReliableLink.CHAT, byteArrayOf(3)))
        assertTrue(link.dead)
        assertEquals(1, deaths)
        assertEquals(0L, link.bufferedSendBytes)
        assertEquals(0L, link.bufferedReceiveBytes)
        assertEquals("failed output not counted as a sent packet", 1L, link.packetsSent)
        link.abort(); link.tick(); link.receive(data(ReliableLink.CHAT))
        assertFalse(link.send(ReliableLink.CHAT, byteArrayOf(4)))
        assertEquals(2, attempts)
        assertEquals(1, deaths)
        assertTrue(delivered.isEmpty())
    }

    @Test fun aThrowingControlledOutputCleansUpAndRethrowsItsExactCause() {
        for (cleanupThrows in listOf(false, true)) {
            val original = IllegalStateException("controlled write failed")
            val cleanup = IllegalArgumentException("cleanup observer failed")
            var deaths = 0
            val link = ReliableLink({ 0 }, {}, { _, _ -> }, {
                deaths++
                if (cleanupThrows) throw cleanup
            }, bulkMaySend = { false }, controlledOutput = { _, _ -> throw original })
            link.send(ReliableLink.BULK, byteArrayOf(1))
            link.receive(data(ReliableLink.BULK, total = ReliableLink.CHUNK + 1, bytes = ByteArray(ReliableLink.CHUNK)))
            assertTrue(link.bufferedSendBytes > 0 && link.bufferedReceiveBytes > 0)
            try {
                link.send(ReliableLink.CHAT, byteArrayOf(2))
                throw AssertionError("controlled exception was swallowed")
            } catch (caught: IllegalStateException) { assertSame(original, caught) }
            assertTrue(link.dead)
            assertEquals(0L, link.bufferedSendBytes)
            assertEquals(0L, link.bufferedReceiveBytes)
            assertEquals(1, deaths)
            assertEquals(if (cleanupThrows) listOf(cleanup) else emptyList<Throwable>(), original.suppressed.toList())
            link.abort()
            assertEquals(1, deaths)
            assertFalse(link.send(ReliableLink.CHAT, byteArrayOf(3)))
        }
        val original = IllegalStateException("legacy Unit write failed")
        val legacy = ReliableLink({ 0 }, { throw original }, { _, _ -> })
        try {
            legacy.send(ReliableLink.CHAT, byteArrayOf(1))
            throw AssertionError("legacy exception was swallowed")
        } catch (caught: IllegalStateException) { assertSame(original, caught) }
        assertFalse("legacy Unit exception policy is unchanged", legacy.dead)
    }

    @Test fun explicitAbortIsIdempotentAndStopsDeferredAcksAndDelivery() {
        val time = Time()
        var deaths = 0
        var attempts = 0
        val delivered = ArrayList<ByteArray>()
        val link = ReliableLink(time::read, {}, { _, p -> delivered += p }, { deaths++ }, bulkMaySend = { false },
            controlledOutput = { _, _ -> attempts++; true })
        link.send(ReliableLink.BULK, byteArrayOf(1))
        link.receive(data(ReliableLink.BULK, total = ReliableLink.CHUNK + 1, bytes = ByteArray(ReliableLink.CHUNK)))
        link.abort(); link.abort()
        time.now = 20; link.tick()
        link.receive(data(ReliableLink.CHAT))
        assertTrue(link.dead)
        assertEquals(1, deaths)
        assertEquals(0, attempts)
        assertEquals(0L, link.bufferedReceiveBytes)
        assertEquals(0L, link.bufferedSendBytes)
        assertTrue(delivered.isEmpty())
    }

    @Test fun aBrokenFileChildDoesNotBreakTheIndependentChatLink() {
        var childDeaths = 0
        val mainPackets = ArrayList<ByteArray>()
        val delivered = ArrayList<ByteArray>()
        val main = ReliableLink({ 0 }, { mainPackets += it }, { _, _ -> })
        val peer = ReliableLink({ 0 }, {}, { _, p -> delivered += p })
        val child = ReliableLink({ 0 }, {}, { _, _ -> }, { childDeaths++ }, keepAlive = false,
            controlledOutput = { _, _ -> false })
        assertFalse(child.send(ReliableLink.BULK, byteArrayOf(9)))
        assertTrue(child.dead)
        assertEquals(1, childDeaths)
        assertTrue(main.send(ReliableLink.CHAT, byteArrayOf(5)))
        peer.receive(mainPackets.single())
        main.receive(ack(0))
        assertArrayEquals(byteArrayOf(5), delivered.single())
        assertTrue(main.chatSettled)
        assertFalse(main.dead)
        assertFalse(peer.dead)
    }

    @Test fun packetClassificationUsesActualChannelAndAckPingAreControl() {
        val time = Time()
        val classified = ArrayList<Boolean>()
        var fallback = 0
        val link = ReliableLink(time::read, { fallback++ }, { _, _ -> },
            controlledOutput = { _, bulk -> classified += bulk; true })
        time.now = 25_000; link.tick() // PING
        link.receive(data(ReliableLink.CHAT))
        time.now = 25_020; link.tick() // ACK_ONLY
        link.send(ReliableLink.BULK, byteArrayOf(1))
        assertEquals(listOf(false, false, true), classified)
        assertEquals("controlled never falls back", 0, fallback)
    }

    @Test fun optionalPoliciesDoNotAddAThirdWireChannel() {
        var deliveries = 0
        val link = ReliableLink({ 0 }, {}, { _, _ -> deliveries++ }, admitChannel = { true },
            controlledOutput = { _, _ -> true })
        link.receive(data(2))
        assertEquals(1L, link.malformed)
        assertEquals(0, deliveries)
        assertEquals(0L, link.bufferedReceiveBytes)
    }
}
