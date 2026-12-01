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
import java.util.PriorityQueue
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reliable layer under a simulated network on a virtual clock (INV-224, INV-226, INV-230, INV-231): loss up to 20%,
 * duplication, reordering through jitter, and delay up to 500 ms. Seeded, so every failure can be repeated exactly.
 */
class ReliableLinkTest {
    /** A network between two links. */
    private class Net(seed: Int, val loss: Double = 0.0, val dup: Double = 0.0, val minDelay: Long = 10, val maxDelay: Long = 10) {
        val random = Random(seed)
        var now = 0L
        var cut = false
        private var order = 0L
        private class Event(val at: Long, val order: Long, val action: () -> Unit)
        private val events = PriorityQueue<Event>(compareBy<Event> { it.at }.thenBy { it.order })
        lateinit var a: ReliableLink
        lateinit var b: ReliableLink
        val delivered = arrayOf(mutableListOf<Pair<Int, ByteArray>>(), mutableListOf<Pair<Int, ByteArray>>())
        val deliveredAt = arrayOf(mutableListOf<Long>(), mutableListOf<Long>())
        var sentAfterDeath = 0

        fun build(bKeepAlive: Boolean = true) {
            // delivered[0]: what a received; delivered[1]: what b received.
            a = ReliableLink({ now }, { p -> carry(p) { b.receive(p) } }, { ch, m -> delivered[0] += ch to m; deliveredAt[0] += now })
            b = ReliableLink({ now }, { p -> carry(p) { a.receive(p) } },
                { ch, m -> delivered[1] += ch to m; deliveredAt[1] += now }, keepAlive = bKeepAlive)
        }

        private fun carry(packet: ByteArray, into: () -> Unit) {
            if (cut || random.nextDouble() < loss) return
            val copies = if (random.nextDouble() < dup) 2 else 1
            repeat(copies) { events += Event(now + random.nextLong(minDelay, maxDelay + 1), order++, into) }
        }

        /** Runs until [done] or [limitMs] of virtual time, ticking both links every 10 ms. */
        fun run(limitMs: Long, done: () -> Boolean = { false }) {
            val end = now + limitMs
            var nextTick = now
            while (now < end && !done()) {
                val next = events.peek()
                if (next != null && next.at <= nextTick) {
                    events.poll(); now = next.at; next.action()
                } else {
                    now = nextTick; a.tick(); b.tick(); nextTick += ReliableLink.TICK_MS
                }
            }
        }
    }

    private fun messages(count: Int, size: Int, seed: Int) = Random(seed).let { r -> List(count) { ByteArray(size).also(r::nextBytes) } }

    /** Queues everything, waiting when a channel's buffer is full, as a real sender must. */
    private fun sendAll(net: Net, channel: Int, list: List<ByteArray>, limitMs: Long) {
        var i = 0
        while (i < list.size) {
            while (i < list.size && net.a.send(channel, list[i])) i++
            if (i < list.size) net.run(50)
            check(net.now < limitMs) { "sending did not finish: now=${net.now} sent=$i/${list.size} aDead=${net.a.dead} bDead=${net.b.dead} window=${net.a.window} buffered=${net.a.bufferedSendBytes} packets=${net.a.packetsSent} got=${net.delivered[1].size} falseAcks=${net.a.falseAcks}/${net.b.falseAcks} malformed=${net.a.malformed}/${net.b.malformed}" }
        }
    }

    private fun assertDelivered(expected: List<ByteArray>, got: List<Pair<Int, ByteArray>>, channel: Int) {
        val mine = got.filter { it.first == channel }.map { it.second }
        assertEquals("every message exactly once", expected.size, mine.size)
        expected.indices.forEach { assertArrayEquals("message $it in order and intact", expected[it], mine[it]) }
    }

    @Test fun aCleanNetworkDeliversEverythingInOrder() {
        val net = Net(1).apply { build() }
        val bulk = messages(32, ReliableLink.MAX_MESSAGE, 2)
        val chat = messages(200, 40, 3)
        chat.forEach { net.a.send(ReliableLink.CHAT, it) }
        sendAll(net, ReliableLink.BULK, bulk, 600_000)
        net.run(600_000) { net.delivered[1].size == bulk.size + chat.size }
        assertDelivered(chat, net.delivered[1], ReliableLink.CHAT)
        assertDelivered(bulk, net.delivered[1], ReliableLink.BULK)
    }

    @Test fun aHostileNetworkStillDeliversEverythingExactlyOnce() {
        for (seed in 1..3) {
            val net = Net(seed, loss = 0.20, dup = 0.05, minDelay = 20, maxDelay = 500).apply { build() }
            val bulk = messages(24, ReliableLink.MAX_MESSAGE, seed + 10)
            val chat = messages(100, 60, seed + 20)
            chat.forEach { net.a.send(ReliableLink.CHAT, it) }
            sendAll(net, ReliableLink.BULK, bulk, 1_800_000)
            net.run(1_800_000) { net.delivered[1].size == bulk.size + chat.size }
            assertDelivered(chat, net.delivered[1], ReliableLink.CHAT)
            assertDelivered(bulk, net.delivered[1], ReliableLink.BULK)
            assertTrue("never died on a working network (seed $seed)", !net.a.dead && !net.b.dead)
            // No retransmission storm: at 20% loss each way, far fewer than 3× the packets the data needs.
            val needed = (bulk.sumOf { it.size } + chat.sumOf { it.size }) / ReliableLink.CHUNK
            assertTrue("sent ${net.a.packetsSent} for $needed chunks (seed $seed)", net.a.packetsSent < needed * 3)
        }
    }

    @Test fun chatIsNotHeldBehindAFile() {
        val net = Net(4, minDelay = 40, maxDelay = 60).apply { build() }
        val bulk = messages(64, ReliableLink.MAX_MESSAGE, 5) // 4 MiB
        var sent = 0
        while (sent < bulk.size && net.a.send(ReliableLink.BULK, bulk[sent])) sent++
        net.run(1_000)
        val chatAt = net.now
        net.a.send(ReliableLink.CHAT, "are you there?".toByteArray())
        net.run(5_000) { net.delivered[1].any { it.first == ReliableLink.CHAT } }
        val index = net.delivered[1].indexOfFirst { it.first == ReliableLink.CHAT }
        assertTrue("the chat arrived", index >= 0)
        val latency = net.deliveredAt[1][index] - chatAt
        assertTrue("chat took $latency ms behind a 4 MiB transfer", latency < 1_000)
        assertTrue("the file was still moving when the chat arrived", net.delivered[1].count { it.first == ReliableLink.BULK } < bulk.size)
    }

    @Test fun buffersStayBounded() {
        val net = Net(6, loss = 0.1, minDelay = 50, maxDelay = 300).apply { build() }
        val big = messages(200, ReliableLink.MAX_MESSAGE, 7)
        var accepted = 0
        while (accepted < big.size && net.a.send(ReliableLink.BULK, big[accepted])) accepted++
        assertTrue("the sender stops taking data when its buffer is full", accepted < big.size)
        var peakSend = 0L
        var peakReceive = 0L
        repeat(2_000) {
            net.run(20)
            peakSend = maxOf(peakSend, net.a.bufferedSendBytes)
            peakReceive = maxOf(peakReceive, net.b.bufferedReceiveBytes)
        }
        assertTrue("send buffer $peakSend", peakSend <= ReliableLink.SEND_BUFFER + ReliableLink.MAX_MESSAGE)
        assertTrue("receive buffer $peakReceive", peakReceive <= ReliableLink.RECEIVE_BUFFER * 2)
    }

    @Test fun anIdleLinkStaysAliveOnFewPackets() {
        val net = Net(8, minDelay = 30, maxDelay = 80).apply { build() }
        net.run(3_600_000)
        assertTrue("alive after an idle hour", !net.a.dead && !net.b.dead)
        // One keep-alive per 25 s each way, plus their acknowledgements.
        assertTrue("a sent ${net.a.packetsSent}", net.a.packetsSent in 144..400)
        assertTrue("b sent ${net.b.packetsSent}", net.b.packetsSent in 144..400)
    }

    @Test fun aBriefLossOfIdleProbesDoesNotEndAWorkingLink() {
        val net = Net(80).apply { build() }
        net.run(24_900)
        // Both first keep-alives are lost during a short Wi-Fi interruption.
        net.cut = true
        net.run(1_100)
        net.cut = false
        net.run(35_000)
        assertTrue("a one-second interruption must recover before consent expires", !net.a.dead && !net.b.dead)
        val message = "still here".toByteArray()
        assertTrue(net.a.send(ReliableLink.CHAT, message))
        net.run(2_000)
        assertDelivered(listOf(message), net.delivered[1], ReliableLink.CHAT)
        assertTrue("recovery must not flood probes", net.a.packetsSent < 20 && net.b.packetsSent < 20)
    }

    @Test fun aLostIdleProbeIsRetriedWithoutDependingOnThePeersOwnProbes() {
        val net = Net(81).apply { build(bKeepAlive = false) }
        net.run(24_900)
        net.cut = true
        net.run(1_100)
        net.cut = false
        net.run(35_000)
        assertTrue("the peer only answers probes; it must not need to originate one", !net.a.dead && !net.b.dead)
        assertTrue("acknowledgements and probe retries stay bounded", net.a.packetsSent < 10 && net.b.packetsSent < 10)
    }

    @Test fun aSilentPeerEndsTheLinkWithin30Seconds() {
        val net = Net(9).apply { build() }
        net.a.send(ReliableLink.CHAT, "hello".toByteArray())
        net.run(2_000)
        net.cut = true
        val cutAt = net.now
        net.run(40_000) { net.a.dead }
        assertTrue("dead", net.a.dead)
        assertTrue("within the consent limit: ${net.now - cutAt} ms", net.now - cutAt <= ReliableLink.CONSENT_MS + 100)
        val before = net.a.packetsSent
        net.run(60_000)
        assertEquals("nothing sent after the link died", before, net.a.packetsSent)
        assertTrue("and it refuses new messages", !net.a.send(ReliableLink.CHAT, byteArrayOf(1)))
    }

    /**
     * A peer that sends the first piece of 63 large messages but never message 0 cannot make the receiver hold more than its
     * buffer, and what the receiver refuses it does not acknowledge. Found as a gap by the forced red of 2026-09-28.
     */
    @Test fun aPeerCannotFillTheReceiverBehindAMissingMessage() {
        val acks = mutableListOf<ByteArray>()
        val link = ReliableLink({ 0L }, { acks += it }, { _, _ -> })
        for (id in 1L..63L) {
            val chunk = ByteArray(ReliableLink.CHUNK)
            val packet = java.nio.ByteBuffer.allocate(25 + 17 + chunk.size)
                .put(1).putLong(id).putLong(-1).putLong(0)
                .put(ReliableLink.BULK.toByte()).putLong(id).putInt(0).putInt(ReliableLink.MAX_MESSAGE).put(chunk).array()
            link.receive(packet)
        }
        assertTrue("held ${link.bufferedReceiveBytes}", link.bufferedReceiveBytes <= ReliableLink.RECEIVE_BUFFER)
        val largestAcked = acks.maxOf { java.nio.ByteBuffer.wrap(it).getLong(9) }
        val held = ReliableLink.RECEIVE_BUFFER / ReliableLink.MAX_MESSAGE
        assertTrue("packets refused for lack of room are not acknowledged (largest acked $largestAcked)", largestAcked <= held)
    }

    /**
     * While nothing gets through, the sender still tries at least every 10 s, so it is heard inside the peer's 30-second
     * consent limit the moment the network returns. Found by the simulation 2026-09-28 (the timer backed off past 30 s) and
     * then as a gap by the forced red.
     */
    @Test fun duringAnOutageTheSenderRetriesAtLeastEvery10Seconds() {
        val net = Net(12).apply { build() }
        val sendTimes = mutableListOf<Long>()
        val watched = ReliableLink({ net.now }, { sendTimes += net.now }, { _, _ -> })
        watched.send(ReliableLink.CHAT, "hello".toByteArray())
        var t = 0L
        while (t < 29_000) { t += ReliableLink.TICK_MS; net.now = t; watched.tick() }
        val gaps = sendTimes.zipWithNext { x, y -> y - x }
        assertTrue("retries: $sendTimes", sendTimes.size >= 4)
        assertTrue("largest gap ${gaps.maxOrNull()} ms", gaps.all { it <= ReliableLink.MAX_RTO_MS + ReliableLink.TICK_MS })
        // Including the silence still running when the window ends: never more than 10 s without a try.
        assertTrue("silent for ${t - sendTimes.last()} ms at the end", t - sendTimes.last() <= ReliableLink.MAX_RTO_MS + ReliableLink.TICK_MS)
    }

    @Test fun acknowledgementsOfUnsentPacketsAreIgnored() {
        val out = mutableListOf<ByteArray>()
        var now = 0L
        val link = ReliableLink({ now }, { out += it }, { _, _ -> })
        link.send(ReliableLink.CHAT, "x".toByteArray())
        // An "optimistic ACK" naming packet 500, which was never sent.
        val forged = java.nio.ByteBuffer.allocate(25).put(2).putLong(-1).putLong(500).putLong(0).array()
        link.receive(forged)
        assertEquals(1L, link.falseAcks)
        now = 1_500
        link.tick()
        assertTrue("the real packet was not taken as delivered, so it is sent again", out.size >= 2)
    }

    @Test fun garbageIsDroppedWithoutHarm() {
        val got = mutableListOf<ByteArray>()
        val link = ReliableLink({ 0L }, { }, { _, m -> got += m })
        val random = Random(11)
        repeat(5_000) { link.receive(ByteArray(random.nextInt(0, 1300)).also(random::nextBytes)) }
        assertTrue("nothing delivered", got.isEmpty())
        assertTrue("counted", link.malformed > 4_000)
    }
}
