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
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.noise.CipherState
import com.goldenageretro.peer.noise.NonceLimitException
import com.goldenageretro.peer.noise.NoiseException
import com.goldenageretro.peer.relay.RelayPool
import java.io.Closeable
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.ArrayDeque
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Optional selected child only; real shared Sessions, virtual timers and exclusively owned loopback sockets. */
class RendezvousSelectedFilesTest {
    private data class Wire(val bytes: ByteArray, val bulk: Boolean)

    private class Fixture(policy: Boolean = true, punchLimit: Long = 1L, val controlLimit: Int = 4096,
                          val bulkLimit: Int = 8192, initiallyCurrent: Boolean = true) : Closeable {
        var now = 0L
        val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(URI("wss://relay.example/selected")))
        val handle = RelayPool.SelectedHandle.create(endpoint.uri, 1)
        val origin = RelayPool.Origin(handle.relay, handle.generation)
        val sockets = listOf(DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)),
            DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)))
        val sessions: List<Session>
        val ordinary = listOf(ArrayDeque<ByteArray>(), ArrayDeque<ByteArray>())
        val selected = listOf(ArrayDeque<Wire>(), ArrayDeque<Wire>())
        val emitted = listOf(mutableListOf<Wire>(), mutableListOf<Wire>())
        val delivered = listOf(mutableListOf<Pair<Int, ByteArray>>(), mutableListOf<Pair<Int, ByteArray>>())
        val chat = listOf(mutableListOf<ByteArray>(), mutableListOf<ByteArray>())
        val ended = listOf(mutableListOf<Rendezvous.FileEnd>(), mutableListOf<Rendezvous.FileEnd>())
        val current = booleanArrayOf(initiallyCurrent, initiallyCurrent)
        val allowBulk = booleanArrayOf(true, true)
        val acceptOutput = booleanArrayOf(true, true)
        var currentFailure: Throwable? = null
        var bulkFailure: Throwable? = null
        var outputFailure: Throwable? = null
        var observerFailure: Throwable? = null
        var deliveryFailure: Throwable? = null
        var livenessCalls = 0
        val meetings: List<Rendezvous>

        init {
            val caller = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 1))
            val receiver = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 1))
            val verified = caller.receive(checkNotNull(receiver.receive(caller.start()))) as HandshakeOutcome.Verified
            val other = receiver.finish(checkNotNull(verified.finalMessage)) as HandshakeOutcome.Verified
            sessions = listOf(verified.session, other.session)
            meetings = (0..1).map { side ->
                val files = if (!policy) null else Rendezvous.SelectedFiles(endpoint, handle,
                    isCurrent = { livenessCalls++; currentFailure?.let { throw it }; current[side] },
                    output = { bytes, bulk ->
                        outputFailure?.let { throw it }
                        val wire = Wire(bytes.copyOf(), bulk)
                        emitted[side].add(wire)
                        if (acceptOutput[side]) selected[side].add(wire)
                        acceptOutput[side]
                    }, bulkMaySend = { bulkFailure?.let { throw it }; allowBulk[side] },
                    maxControlMessageBytes = controlLimit, maxBulkMessageBytes = bulkLimit,
                    deliver = { channel, bytes ->
                        deliveryFailure?.let { throw it }
                        delivered[side].add(channel to bytes.copyOf())
                    }, onEnded = { reason -> ended[side].add(reason); observerFailure?.let { throw it } })
                Rendezvous(sessions[side], sockets[side], { now }, { _, bytes -> chat[side].add(bytes.copyOf()) },
                    { ordinary[side].add(it.copyOf()) }, punchLimitMs = punchLimit,
                    allowLoopback = true, selectedFiles = files)
            }
        }

        fun flush() {
            repeat(32) {
                var moved = false
                for (side in 0..1) {
                    while (ordinary[side].isNotEmpty()) { meetings[1-side].onSignal(ordinary[side].removeFirst()); moved = true }
                    while (selected[side].isNotEmpty()) { meetings[1-side].onSelectedSignal(selected[side].removeFirst().bytes, origin); moved = true }
                }
                if (!moved) return
            }
            error("bounded fixture did not drain")
        }
        fun ready() { meetings.forEach { it.pumpSelected() }; flush() }
        fun slow() {
            meetings.forEach { it.start(emptyList()) }; flush()
            now = maxOf(now, 10L)
            meetings.forEach { it.pump(1) }
            assertTrue(meetings.all { it.state == Rendezvous.State.SLOW_LANE })
        }
        fun proof() {
            for (side in 0..1) assertTrue(meetings[side].send(ReliableLink.CHAT, byteArrayOf((10+side).toByte())))
            flush()
        }
        fun prepared() { ready(); slow(); proof() }
        fun selectedInput(side: Int = 1, body: ByteArray, kind: Byte = 4): ByteArray {
            val cipher = sessions[1-side].seal(byteArrayOf(kind) + body)
            meetings[side].onSelectedSignal(cipher, origin)
            return cipher
        }
        fun mainAck(side: Int) { meetings[side].onSignal(sessions[1-side].seal(byteArrayOf(2) + ack())) }
        fun tickSelected() { meetings.forEach { it.pumpSelected() }; flush() }
        override fun close() {
            var failed: Throwable? = null
            for (meeting in meetings) try { meeting.end() } catch (failure: Throwable) {
                val before = failed
                if (before == null) failed = failure else if (before !== failure) before.addSuppressed(failure)
            }
            try { sessions.forEach { it.close() } } finally { sockets.forEach { it.close() } }
            failed?.let { throw it }
        }
    }

    companion object {
        private fun data(channel: Int = ReliableLink.CHAT, total: Int = 1, offset: Int = 0,
                         message: Long = 0, number: Long = 0, fill: Byte = 7): ByteArray {
            val length = minOf(ReliableLink.CHUNK, total-offset)
            return ByteBuffer.allocate(42+length).put(1).putLong(number).putLong(-1).putLong(0)
                .put(channel.toByte()).putLong(message).putInt(offset).putInt(total).put(ByteArray(length) { fill }).array()
        }
        private fun ack() = ByteBuffer.allocate(25).put(2).putLong(-1).putLong(-1).putLong(0).array()
        private fun ping() = ByteBuffer.allocate(25).put(3).putLong(0).putLong(-1).putLong(0).array()
        private fun failure(action: () -> Unit): Throwable {
            try { action() } catch (caught: Throwable) { return caught }
            throw AssertionError("expected original failure")
        }
    }

    @Test fun defaultPolicyKeepsLegacySlowFilesRefusalAndNoSelectedOutput() {
        Fixture(policy = false).use { f ->
            assertEquals(0, f.livenessCalls)
            f.slow(); f.proof()
            assertFalse(f.meetings[0].send(ReliableLink.BULK, byteArrayOf(1)))
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(1)))
            f.tickSelected()
            assertTrue(f.emitted.all { it.isEmpty() })
            assertTrue(f.meetings.none { it.fileChildCreated })
            assertEquals(2, f.chat.sumOf { it.size })
        }
    }

    @Test fun directWinsAndStillUsesOriginalBulkRoute() {
        Fixture(punchLimit = 20_000).use { f ->
            f.current[0] = false
            f.meetings[0].pumpSelected()
            for (side in 0..1) f.meetings[side].start(listOf(f.sockets[side].localSocketAddress as InetSocketAddress))
            f.flush()
            repeat(20) { f.meetings.forEach { it.pump(1) } }
            assertTrue(f.meetings.all { it.state == Rendezvous.State.DIRECT })
            assertTrue(f.meetings[0].send(ReliableLink.BULK, byteArrayOf(99)))
            repeat(20) { f.meetings.forEach { it.pump(1) } }
            assertArrayEquals(byteArrayOf(99), f.chat[1].single())
            assertEquals(Rendezvous.FileEnd.OWNER_LOST, f.meetings[0].fileEnd)
        }
    }

    @Test fun capabilityStartsAndCompletesBeforeCandidatesStart() {
        Fixture().use { f ->
            assertEquals(0, f.livenessCalls)
            assertTrue(f.emitted.all { it.isEmpty() })
            f.ready()
            assertTrue(f.meetings.all { it.state == Rendezvous.State.EXCHANGING })
            assertTrue(f.emitted.all { it.size == 2 })
            assertTrue(f.emitted.flatten().all { !it.bulk })
            f.slow()
            assertEquals(65_536L, f.meetings[0].relayFileLimit)
            assertEquals(65_536L, f.meetings[1].relayFileLimit)
        }
    }

    @Test fun capabilityRepliesAreCoalescedBoundedAndUseOriginalWindow() {
        Fixture().use { f ->
            // Repeated offers are fresh Session packets but identical capability identities.
            val offer = RelayFileCapability.offer(f.endpoint.hash, RelayFileCapability.Limits(), ByteArray(16) { 8 })
            repeat(30) { f.meetings[1].onSelectedSignal(f.sessions[0].seal(offer), f.origin) }
            assertEquals(1, f.emitted[1].size)
            for (second in 1..12) {
                f.now = second * 1000L
                repeat(3) { f.meetings[1].onSelectedSignal(f.sessions[0].seal(offer), f.origin) }
                // Do not poll own offers here: isolate the response budget.
            }
            assertEquals(8, f.emitted[1].size)
            assertTrue(f.emitted[1].all { it.bytes.size == Session.MIN_PACKET+RelayFileCapability.ACCEPT_BYTES })
            assertTrue(f.emitted[1].all { !it.bulk })
        }
    }

    @Test fun postReadyConflictAfterReplyWindowEndsOnlyFiles() {
        Fixture().use { f ->
            f.prepared(); f.now = 10_001
            val before = f.emitted[1].size
            val conflict = RelayFileCapability.offer(f.endpoint.hash, RelayFileCapability.Limits(), ByteArray(16) { 42 })
            f.meetings[1].onSelectedSignal(f.sessions[0].seal(conflict), f.origin)
            assertEquals(Rendezvous.FileEnd.CAPABILITY, f.meetings[1].fileEnd)
            assertEquals(before, f.emitted[1].size)
            assertFalse(f.sessions[1].closed)
            assertTrue(f.meetings[0].send(ReliableLink.CHAT, byteArrayOf(90))); f.flush()
            assertArrayEquals(byteArrayOf(90), f.chat[1].last())
        }
    }

    @Test fun absentOrLostPinnedOwnerNeverRebindsWithinCall() {
        Fixture(initiallyCurrent = false).use { f ->
            assertTrue(f.ended.all { it.isEmpty() })
            f.tickSelected()
            f.current.fill(true); f.tickSelected()
            assertTrue(f.meetings.all { it.fileEnd == Rendezvous.FileEnd.OWNER_LOST })
            assertTrue(f.emitted.all { it.isEmpty() })
            assertTrue(f.ended.all { it.size == 1 })
        }
    }

    @Test fun wrongOriginRefusesBeforeSessionReplayAndCannotKillCurrentOwner() {
        Fixture().use { f ->
            val offer = RelayFileCapability.offer(f.endpoint.hash, RelayFileCapability.Limits(), ByteArray(16) { 1 })
            val cipher = f.sessions[0].seal(offer)
            f.meetings[1].onSelectedSignal(cipher, RelayPool.Origin(f.endpoint.uri, 2))
            f.meetings[1].onSelectedSignal(cipher, RelayPool.Origin(URI("wss://other.example/"), 1))
            assertNull(f.meetings[1].fileEnd)
            assertTrue(f.emitted[1].isEmpty())
            f.meetings[1].onSelectedSignal(cipher, f.origin)
            assertEquals(1, f.emitted[1].size)
            assertEquals(2L, f.meetings[1].selectedRefused)
        }
    }

    @Test fun ordinaryAndSelectedKindsNeverCrossDispatch() {
        Fixture().use { f ->
            val offer = RelayFileCapability.offer(f.endpoint.hash, RelayFileCapability.Limits(), ByteArray(16))
            f.meetings[1].onSignal(f.sessions[0].seal(offer))
            assertEquals(1L, f.meetings[1].refused)
            assertTrue(f.emitted[1].isEmpty())
            f.selectedInput(body = ack(), kind = 2)
            assertEquals(Rendezvous.FileEnd.PROTOCOL, f.meetings[1].fileEnd)
            assertFalse(f.sessions[1].closed)
        }
    }

    @Test fun readyIsLazyUntilExplicitFileControl() {
        Fixture().use { f ->
            f.prepared(); repeat(5) { f.tickSelected() }
            assertTrue(f.meetings.none { it.fileChildCreated })
            assertTrue(f.delivered.all { it.isEmpty() })
            assertFalse(f.meetings[0].sendFileBulk(byteArrayOf(1)))
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(2)))
            f.flush()
            assertTrue(f.meetings.all { it.fileChildCreated })
            assertArrayEquals(byteArrayOf(2), f.delivered[1].single().second)
        }
    }

    @Test fun constructionCandidatesAndCapabilityDoNotSupplyMainWitness() {
        Fixture().use { f ->
            f.ready(); f.slow()
            assertNotNull(f.meetings[0].relayFileLimit)
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(1)))
            f.selectedInput(body = data())
            assertTrue(f.meetings.none { it.fileChildCreated })
            assertNull(f.meetings[1].fileEnd)
            f.proof()
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1)))
        }
    }

    @Test fun lazyCreationInheritsActualMainReceiveTimestampExactly() {
        Fixture().use { f ->
            f.prepared() // Actual main receive at10, not construction0 or child creation1000.
            f.now = 1000
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1)))
            // Retain selected output, so no child receive can renew the inherited witness.
            f.selected[0].clear()
            f.now = 30_011
            f.meetings[0].pumpSelected()
            assertEquals(Rendezvous.FileEnd.EXPIRED, f.meetings[0].fileEnd)
        }
    }

    @Test fun freshUnusedMainAllowsFirstUseButCannotReviveUsedChild() {
        Fixture().use { f ->
            f.prepared(); f.now = 40_000
            f.mainAck(0) // No tick/death of the unused main lane before this genuine receive.
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1)))
            f.selected[0].clear()
            f.now = 70_001; f.mainAck(0)
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(2)))
            assertEquals(Rendezvous.FileEnd.EXPIRED, f.meetings[0].fileEnd)
            f.now++; f.mainAck(0)
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(3)))
            assertEquals(1, f.ended[0].size)
        }
    }

    @Test fun initialDataControlZeroOffsetZeroAdmitsFragmentedRequest() {
        Fixture().use { f ->
            f.prepared()
            val total = ReliableLink.CHUNK+5
            f.selectedInput(body = data(total = total))
            assertTrue(f.meetings[1].fileChildCreated)
            assertTrue(f.delivered[1].isEmpty())
            f.selectedInput(body = data(total = total, offset = ReliableLink.CHUNK, number = 1))
            assertArrayEquals(ByteArray(total) { 7 }, f.delivered[1].single().second)
        }
    }

    @Test fun validNonBootstrapConsumesOnlySessionNonceWithoutChildOrAck() {
        val packets = listOf(ack(), ping(), data(ReliableLink.BULK), data(message = 1),
            data(total = ReliableLink.CHUNK+1, offset = ReliableLink.CHUNK))
        for (packet in packets) Fixture().use { f ->
            f.prepared()
            val before = f.emitted[1].size
            val cipher = f.selectedInput(body = packet)
            assertFalse(f.meetings[1].fileChildCreated)
            assertNull(f.meetings[1].fileEnd)
            assertEquals(before, f.emitted[1].size)
            assertNull("ignored authenticated nonbootstrap spent Session nonce", f.sessions[1].open(cipher))
            assertTrue(f.delivered[1].isEmpty())
        }
    }

    @Test fun missingMainProofRefusesUntilFreshReliableResend() {
        Fixture().use { f ->
            f.ready(); f.slow()
            val cipher = f.selectedInput(body = data())
            assertFalse(f.meetings[1].fileChildCreated)
            assertNull(f.sessions[1].open(cipher))
            f.proof()
            f.selectedInput(body = data(number = 1))
            assertTrue(f.meetings[1].fileChildCreated)
            assertArrayEquals(byteArrayOf(7), f.delivered[1].single().second)
        }
    }

    @Test fun everyControlTotalIsCheckedBeforeReceiveAllocationAndAck() {
        for (existing in listOf(false, true)) Fixture(controlLimit = 16).use { f ->
            f.prepared()
            if (existing) f.selectedInput(body = data(total = 16))
            assertEquals(if (existing) 1 else 0, f.delivered[1].size)
            val before = f.emitted[1].size
            f.selectedInput(body = data(total = 17, message = if (existing) 1 else 0, number = 1))
            assertEquals(Rendezvous.FileEnd.PROTOCOL, f.meetings[1].fileEnd)
            assertEquals(before, f.emitted[1].size)
            assertEquals(if (existing) 1 else 0, f.delivered[1].size)
        }
    }

    @Test fun everyBulkTotalIsCheckedIncludingInitialAndSubsequentPackets() {
        for (existing in listOf(false, true)) Fixture(bulkLimit = 16).use { f ->
            f.prepared()
            if (existing) {
                f.selectedInput(body = data())
                f.selectedInput(body = data(ReliableLink.BULK, total = 16, number = 1))
                assertEquals(2, f.delivered[1].size)
            }
            val before = f.emitted[1].size
            f.selectedInput(body = data(ReliableLink.BULK, total = 17, message = if (existing) 1 else 0, number = 2))
            assertEquals(Rendezvous.FileEnd.PROTOCOL, f.meetings[1].fileEnd)
            assertEquals(before, f.emitted[1].size)
            assertEquals(existing, f.meetings[1].fileChildCreated)
        }
    }

    @Test fun authenticatedMalformedEndsFilesButForgeryIsCountedNonfatal() {
        Fixture().use { f ->
            f.prepared()
            val cipher = f.sessions[0].seal(byteArrayOf(4)+data())
            val forged = cipher.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            f.meetings[1].onSelectedSignal(forged, f.origin)
            assertNull(f.meetings[1].fileEnd)
            assertEquals(1L, f.meetings[1].selectedRefused)
            f.selectedInput(body = byteArrayOf(1))
            assertEquals(Rendezvous.FileEnd.PROTOCOL, f.meetings[1].fileEnd)
            assertFalse(f.sessions[1].closed)
        }
    }

    @Test fun localBoundsRefuseBeforeChildQueueOrSessionSeal() {
        Fixture(controlLimit = 16, bulkLimit = 32).use { f ->
            f.prepared()
            val before = ByteBuffer.wrap(f.sessions[0].seal(byteArrayOf(42))).long
            f.current[0] = false // Invalid local input cannot even consult/revoke the route.
            val callbacks = f.livenessCalls
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf()))
            assertFalse(f.meetings[0].sendFileControl(ByteArray(17)))
            assertFalse(f.meetings[0].sendFileBulk(byteArrayOf()))
            assertFalse(f.meetings[0].sendFileBulk(ByteArray(33)))
            assertEquals(callbacks, f.livenessCalls)
            assertEquals(before+1, ByteBuffer.wrap(f.sessions[0].seal(byteArrayOf(42))).long)
            assertFalse(f.meetings[0].fileChildCreated)
            assertNull(f.meetings[0].fileEnd)
        }
    }

    @Test fun bulkClassificationResendGateAndControlPriorityPreserveMainChat() {
        Fixture().use { f ->
            f.prepared()
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1))); f.flush()
            f.allowBulk[0] = false
            val before = f.emitted[0].size
            assertTrue(f.meetings[0].sendFileBulk(ByteArray(100) { 2 }))
            assertEquals(before, f.emitted[0].size)
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(3)))
            assertFalse(f.emitted[0].last().bulk)
            assertTrue(f.meetings[0].send(ReliableLink.CHAT, byteArrayOf(55))); f.flush()
            assertArrayEquals(byteArrayOf(55), f.chat[1].last())
            f.now += 21; f.tickSelected() // Retire actual control in-flight receipts before isolating bulk loss.
            f.allowBulk[0] = true; f.meetings[0].pumpSelected()
            assertTrue(f.emitted[0].last().bulk)
            f.selected[0].clear() // Lose first BULK; force a real retransmission with the same classification.
            f.now += 1001; f.allowBulk[0] = false
            val held = f.emitted[0].count { it.bulk }; f.meetings[0].pumpSelected()
            assertEquals(held, f.emitted[0].count { it.bulk })
            f.allowBulk[0] = true; f.meetings[0].pumpSelected()
            assertEquals(held+1, f.emitted[0].count { it.bulk })
        }
    }

    @Test fun selectedFalseOrThrowEndsOnlyExactChildAndRetainsCause() {
        for (throwing in listOf(false, true)) Fixture().use { f ->
            f.prepared()
            val original = IllegalStateException("owned output")
            val cleanup = IllegalArgumentException("owned observer")
            if (throwing) { f.outputFailure = original; f.observerFailure = cleanup }
            else f.acceptOutput[0] = false
            if (throwing) {
                assertSame(original, failure { f.meetings[0].sendFileControl(byteArrayOf(1)) })
                assertTrue(original.suppressed.any { it === cleanup })
                f.outputFailure = null; f.observerFailure = null
            } else assertFalse(f.meetings[0].sendFileControl(byteArrayOf(1)))
            assertEquals(Rendezvous.FileEnd.OUTPUT, f.meetings[0].fileEnd)
            assertEquals(1, f.ended[0].size)
            assertFalse(f.sessions[0].closed)
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(2)))
            assertTrue(f.meetings[0].send(ReliableLink.CHAT, byteArrayOf(88))); f.flush()
            assertArrayEquals(byteArrayOf(88), f.chat[1].last())
        }
        // The same error type thrown by an external callback is not a failure of shared Session crypto.
        Fixture().use { f ->
            f.prepared()
            val original = NoiseException("external callback, not cipher")
            f.outputFailure = original
            assertSame(original, failure { f.meetings[0].sendFileControl(byteArrayOf(1)) })
            f.outputFailure = null
            assertFalse(f.sessions[0].closed)
            assertEquals(Rendezvous.State.SLOW_LANE, f.meetings[0].state)
            assertEquals(Rendezvous.FileEnd.OUTPUT, f.meetings[0].fileEnd)
        }
        for (callback in listOf("current", "bulk", "deliver")) Fixture().use { f ->
            f.prepared()
            val original = IllegalStateException(callback)
            when (callback) {
                "current" -> f.currentFailure = original
                "bulk" -> {
                    assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1))); f.flush()
                    f.bulkFailure = original
                }
                else -> f.deliveryFailure = original
            }
            val caught = failure {
                when (callback) {
                    "current" -> f.meetings[0].sendFileControl(byteArrayOf(1))
                    "bulk" -> f.meetings[0].sendFileBulk(byteArrayOf(1))
                    else -> f.selectedInput(body = data())
                }
            }
            assertSame(original, caught)
            val side = if (callback == "deliver") 1 else 0
            assertEquals(listOf(Rendezvous.FileEnd.OUTPUT), f.ended[side])
            assertFalse(f.sessions[side].closed)
            f.currentFailure = null; f.bulkFailure = null; f.deliveryFailure = null
        }
    }

    @Test fun ownerLossAndCapabilityConflictEndOnceWithoutRecreation() {
        Fixture().use { f ->
            f.prepared(); assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1))); f.flush()
            f.current[0] = false; f.meetings[0].pumpSelected()
            f.current[0] = true
            repeat(3) { assertFalse(f.meetings[0].sendFileControl(byteArrayOf(2))); f.meetings[0].pumpSelected() }
            assertEquals(listOf(Rendezvous.FileEnd.OWNER_LOST), f.ended[0])
            val conflict = RelayFileCapability.offer(f.endpoint.hash, RelayFileCapability.Limits(), ByteArray(16) { 9 })
            f.meetings[1].onSelectedSignal(f.sessions[0].seal(conflict), f.origin)
            repeat(3) { f.meetings[1].onSelectedSignal(f.sessions[0].seal(conflict), f.origin) }
            assertEquals(listOf(Rendezvous.FileEnd.CAPABILITY), f.ended[1])
            assertTrue(f.meetings.all { it.fileChildCreated })
        }
    }

    @Test fun childConsentBoundaryIsThirtySecondsAndMainCannotRefreshIt() {
        for (lateOperation in 0..2) Fixture().use { f ->
            f.prepared(); assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1)))
            f.selected[0].clear()
            f.now = 30_010
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(2)))
            assertNull(f.meetings[0].fileEnd)
            f.now = 30_011; f.mainAck(0)
            when (lateOperation) {
                0 -> assertFalse(f.meetings[0].sendFileControl(byteArrayOf(3)))
                1 -> f.meetings[0].pumpSelected()
                else -> f.selectedInput(side = 0, body = ack())
            }
            assertEquals(Rendezvous.FileEnd.EXPIRED, f.meetings[0].fileEnd)
            assertEquals(1, f.ended[0].size)
            assertFalse(f.meetings[0].sendFileControl(byteArrayOf(4)))
        }
    }

    @Test fun childHasNoIdlePingOrAutomaticMetadata() {
        Fixture().use { f ->
            f.prepared()
            assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1))); f.flush()
            f.now += 21; f.tickSelected() // Actual ACK, not an invented settled flag.
            val before = f.emitted.map { it.size }
            f.now = 25_011; f.tickSelected()
            assertEquals(before, f.emitted.map { it.size })
            assertEquals(1, f.delivered[1].size)
            assertTrue(f.delivered[0].isEmpty())
        }
    }

    @Test fun fullEndWipesSharedSessionEvenWhenFileObserverThrows() {
        Fixture().use { f ->
            f.prepared(); assertTrue(f.meetings[0].sendFileControl(byteArrayOf(1)))
            val original = IllegalStateException("observer")
            f.observerFailure = original
            assertSame(original, failure { f.meetings[0].end() })
            f.observerFailure = null
            assertTrue(f.sessions[0].closed)
            assertEquals(Rendezvous.State.ENDED, f.meetings[0].state)
            f.meetings[0].end()
            assertEquals(1, f.ended[0].size)
        }
    }

    @Test fun sharedNonceExhaustionEndsWholeCallRatherThanOnlyFiles() {
        Fixture().use { f ->
            f.prepared()
            val sent = Session::class.java.getDeclaredField("sent").also { it.isAccessible = true }
            sent.setLong(f.sessions[0], CipherState.NONCE_LIMIT)
            val original = failure { f.meetings[0].sendFileControl(byteArrayOf(1)) }
            assertTrue(original is NonceLimitException)
            assertTrue(f.sessions[0].closed)
            assertEquals(Rendezvous.State.ENDED, f.meetings[0].state)
            assertEquals(Rendezvous.FileEnd.CALL_ENDED, f.meetings[0].fileEnd)
            assertEquals(1, f.ended[0].size)
        }
    }

    @Test fun optionalTimeoutDoesNotBlockLaterDirectSuccess() {
        Fixture(punchLimit = 20_000).use { f ->
            f.now = 10_000; f.meetings.forEach { it.pumpSelected() }
            assertTrue(f.meetings.all { it.fileEnd == Rendezvous.FileEnd.CAPABILITY })
            for (side in 0..1) f.meetings[side].start(listOf(f.sockets[side].localSocketAddress as InetSocketAddress))
            f.flush(); repeat(20) { f.meetings.forEach { it.pump(1) } }
            assertTrue(f.meetings.all { it.state == Rendezvous.State.DIRECT })
            assertTrue(f.meetings[0].send(ReliableLink.BULK, byteArrayOf(6)))
            repeat(20) { f.meetings.forEach { it.pump(1) } }
            assertArrayEquals(byteArrayOf(6), f.chat[1].single())
        }
    }

    @Test fun selectedCiphertextBoundsAndKindsUseExistingEncoder() {
        Fixture().use { f ->
            f.meetings[0].pumpSelected()
            val offer = f.selected[0].removeFirst()
            val decoded = checkNotNull(f.sessions[1].open(offer.bytes))
            assertEquals(RelayFileCapability.OFFER_BYTES, decoded.size)
            assertNotNull(RelayFileCapability.decode(decoded))
            assertEquals(RelayFileCapability.KIND.toByte(), decoded[0])
        }
        Fixture().use { f ->
            f.prepared()
            assertTrue(f.meetings[0].sendFileControl(ByteArray(ReliableLink.CHUNK)))
            val wire = f.selected[0].removeFirst()
            val plain = checkNotNull(f.sessions[1].open(wire.bytes))
            assertEquals(4.toByte(), plain[0])
            assertEquals(ReliableLink.MAX_PACKET+1, plain.size)
            assertEquals(Session.MAX_PACKET, wire.bytes.size)
            assertEquals(ReliableLink.PacketKind.DATA, ReliableLink.inspect(plain.copyOfRange(1, plain.size))!!.kind)
            assertFalse(wire.bulk)
        }
    }
}
