/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.link

import com.goldenageretro.peer.Session
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.BitSet
import java.util.TreeMap

/**
 * Reliable, ordered messages over packets that may be lost, repeated, reordered or delayed (IMPLEMENTATION-BASELINE-59;
 * INV-224, INV-230, INV-231). It sits inside an authenticated [com.goldenageretro.peer.Session]: [send] hands it the
 * plaintext of each packet to seal, and [receive] takes the plaintext of each packet the session opened.
 *
 * - Every packet, first send or resend, has a new 64-bit packet number (never wraps), so round-trip samples are never
 *   ambiguous (Karn's problem avoided the way QUIC avoids it) and acknowledgements name packets exactly.
 * - Loss: a packet is lost when three later packets are acknowledged, or when its retransmission timeout expires
 *   (RFC 6298 estimator, 200 ms to 10 s, doubling on repeated timeouts). Lost chunks are resent in new packets.
 * - Congestion: a window in packets that grows on acknowledgements and halves once per loss event, so a lossy network
 *   never meets a retransmission storm.
 * - Two channels: [CHAT] (chat and control) is always sent before [BULK] (files), so chat never waits behind a file.
 * - Everything is bounded: messages ≤ [MAX_MESSAGE], each channel's send buffer, each channel's reassembly buffer, and the
 *   receive window. Data the receiver cannot hold is not acknowledged, so the sender resends it later. Acknowledgement-only
 *   packets are never tracked (CVE-2026-63075).
 * - Liveness: a keep-alive after 25 s without sending, retried on loss; nothing authentic received for 30 s ends the
 *   link and it sends no more (consent, RFC 7675's lesson).
 *
 * Single-threaded: the owner calls every method from one thread and [tick] at least every [TICK_MS].
 */
class ReliableLink(
    private val clock: () -> Long,
    private val output: (ByteArray) -> Unit,
    private val deliver: (channel: Int, message: ByteArray) -> Unit,
    private val onDead: () -> Unit = {},
    private val keepAlive: Boolean = true,
    initialAuthenticatedAt: Long? = null,
    private val bulkMaySend: () -> Boolean = { true },
    private val admitChannel: (Int) -> Boolean = { true },
    private val controlledOutput: ((packet: ByteArray, bulk: Boolean) -> Boolean)? = null,
) {
    // ---- sending ------------------------------------------------------------------------------------------------------
    private class Outgoing(val id: Long, val bytes: ByteArray) { var nextOffset = 0 }
    private class Chunk(val channel: Int, val msgId: Long, val offset: Int, val total: Int, val bytes: ByteArray)
    private class Sent(val chunk: Chunk?, val at: Long)

    private val queues = arrayOf(ArrayDeque<Outgoing>(), ArrayDeque<Outgoing>())
    private val resend = arrayOf(ArrayDeque<Chunk>(), ArrayDeque<Chunk>())
    private val queuedBytes = LongArray(2)
    private val nextMessageId = LongArray(2)
    private val inFlight = TreeMap<Long, Sent>()
    private var nextPacket = 0L
    private var largestAcked = -1L

    private var srtt = -1.0
    private var rttvar = 0.0
    private var backoff = 1
    private var cwnd = INITIAL_WINDOW.toDouble()
    private var ssthresh = Double.MAX_VALUE
    private var recoveryUntil = -1L
    private var lastSendEliciting = 0L
    private var retryKeepAlive = false

    // ---- receiving ----------------------------------------------------------------------------------------------------
    // Acknowledgements name the largest packet received and which of the 64 before it arrived (QUIC's way). Resends carry
    // new packet numbers, so the receiver never waits for a missing number: waiting on gaps stalled a lossy link in the
    // simulation (2026-09-28), because a lost number never arrives again.
    private var largestReceived = -1L
    private var recentBits = 0L
    private var elicitingUnacked = 0
    private var ackDueAt = Long.MAX_VALUE
    private var lastReceived = initialAuthenticatedAt?.also {
        require(it <= clock()) { "authenticated timestamp is in the future" }
    } ?: clock()

    private class Assembly(val total: Int) {
        val data = ByteArray(total)
        val have = BitSet(chunks(total))
        fun complete() = have.cardinality() == chunks(total)
    }
    private val assemblies = arrayOf(HashMap<Long, Assembly>(), HashMap<Long, Assembly>())
    private val nextDeliver = LongArray(2)
    private val assemblyBytes = LongArray(2)

    private var receivedPackets = 0L
    private var sentProbes = 0L
    private var receivedProbes = 0L
    private var lostProbes = 0L
    private var endReason: EndReason? = null

    enum class EndReason { CONSENT, ABORTED }
    /** Counts and ages only: no packet bytes, message text, addresses, keys or peer identities. */
    data class Health(val dead: Boolean, val endReason: EndReason?, val receiveAgeMs: Long,
        val elicitingSendAgeMs: Long?, val sent: Long, val received: Long, val probesSent: Long,
        val probesReceived: Long, val probesLost: Long, val inFlight: Int, val rtoMs: Long)

    fun health(): Health {
        val now = clock()
        return Health(dead, endReason, (now - lastReceived).coerceAtLeast(0),
            if (nextPacket == 0L) null else (now - lastSendEliciting).coerceAtLeast(0),
            packetsSent, receivedPackets, sentProbes, receivedProbes, lostProbes, inFlight.size, rto())
    }

    // ---- observable ---------------------------------------------------------------------------------------------------
    var dead = false
        private set
    var packetsSent = 0L
        private set
    /** Acknowledgements naming packets never sent (an "optimistic ACK" attack); ignored and counted. */
    var falseAcks = 0L
        private set
    var malformed = 0L
        private set
    val bufferedSendBytes: Long get() = queuedBytes.sum() + resend.sumOf { q -> q.sumOf { it.bytes.size.toLong() } }
    val bufferedReceiveBytes: Long get() = assemblyBytes.sum()
    val window: Int get() = cwnd.toInt()
    /** The last authenticated receive time; local send never refreshes inherited consent. */
    val lastAuthenticatedAt: Long get() = lastReceived
    /** Construction/local output is not proof that an admitted authenticated peer packet arrived. */
    var hasAuthenticatedReceive: Boolean = false
        private set

    /**
     * Everything queued on [CHAT] has been sent and acknowledged: nothing waiting, nothing to resend, nothing in flight
     * (IMPLEMENTATION-BASELINE-548). An owner closing the link after a last word (a BBS's goodbye with its reason) waits for
     * this, within its own bound, so the word is not lost with the link.
     */
    val chatSettled: Boolean get() =
        queues[CHAT].isEmpty() && resend[CHAT].isEmpty() && inFlight.values.none { it.chunk?.channel == CHAT }

    /** Queues [message] on [channel]; false when that channel's send buffer is full (the caller waits) or the link is dead. */
    fun send(channel: Int, message: ByteArray): Boolean {
        require(channel == CHAT || channel == BULK)
        require(message.size in 1..MAX_MESSAGE) { "message size ${message.size}" }
        if (dead || controlledExpired() || !admitChannel(channel) || queuedBytes[channel] + message.size > SEND_BUFFER) return false
        queues[channel].add(Outgoing(nextMessageId[channel]++, message))
        queuedBytes[channel] += message.size
        pump()
        return !dead
    }

    /** The plaintext of one authentic packet from the peer's session. */
    fun receive(packet: ByteArray) {
        if (dead || controlledExpired()) return
        val parsed = try { parse(packet) } catch (_: Exception) { null }
        if (parsed == null) { malformed++; return }
        if (parsed.chunk != null && !admitChannel(parsed.chunk.channel)) return
        val receivedAt = clock()
        if (controlledExpired(receivedAt)) return
        lastReceived = receivedAt
        receivedPackets++
        if (parsed.type == PING) receivedProbes++
        hasAuthenticatedReceive = true
        onAck(parsed.cumulative, parsed.sack)
        if (parsed.type != ACK_ONLY) {
            val accepted = parsed.chunk == null || accept(parsed.chunk)
            if (dead) return
            // Data we could not hold is not acknowledged: the sender will send it again later.
            if (accepted && parsed.number >= 0) markReceived(parsed.number)
        }
        pump()
    }

    /** Timers: acknowledgements, loss detection, keep-alive and the 30-second consent check. */
    fun tick() {
        if (dead) return
        val now = clock()
        if (now - lastReceived > CONSENT_MS) { die(EndReason.CONSENT); return }
        detectLoss(now)
        if (now >= ackDueAt) sendAckOnly()
        if (keepAlive && inFlight.isEmpty() && queues.all { it.isEmpty() } &&
            (retryKeepAlive || now - lastSendEliciting >= KEEPALIVE_MS)) {
            retryKeepAlive = false
            sendPacket(PING, null)
        }
        pump()
    }

    // ---- internals ----------------------------------------------------------------------------------------------------

    private fun pump() {
        while (!dead && !controlledExpired() && inFlightEliciting() < cwnd.toInt()) {
            val chunk = nextChunk() ?: break
            sendPacket(DATA, chunk)
        }
    }

    private fun inFlightEliciting() = inFlight.size

    /** Chat first, always; resends before new data within a channel. */
    private fun nextChunk(): Chunk? {
        for (channel in intArrayOf(CHAT, BULK)) {
            // The permission is checked before either resend removal or a new message cursor advances.
            if (channel == BULK && (resend[channel].isNotEmpty() || queues[channel].isNotEmpty()) && !bulkMaySend()) continue
            resend[channel].pollFirst()?.let { return it }
            val q = queues[channel]
            val head = q.peekFirst() ?: continue
            val len = minOf(CHUNK, head.bytes.size - head.nextOffset)
            val chunk = Chunk(channel, head.id, head.nextOffset, head.bytes.size, head.bytes.copyOfRange(head.nextOffset, head.nextOffset + len))
            head.nextOffset += len
            if (head.nextOffset == head.bytes.size) { q.pollFirst(); queuedBytes[channel] -= head.bytes.size }
            return chunk
        }
        return null
    }

    private fun sendPacket(type: Int, chunk: Chunk?) {
        if (dead || controlledExpired()) return
        val now = clock()
        val number = nextPacket++
        val body = ByteBuffer.allocate(HEADER + (if (chunk != null) DATA_HEADER + chunk.bytes.size else 0))
        body.put(type.toByte()).putLong(number).putLong(largestReceived).putLong(recentBits)
        if (chunk != null) body.put(chunk.channel.toByte()).putLong(chunk.msgId).putInt(chunk.offset).putInt(chunk.total).put(chunk.bytes)
        inFlight[number] = Sent(chunk, now)
        lastSendEliciting = now
        if (type == PING) sentProbes++
        ackSent()
        emit(body.array(), chunk?.channel == BULK)
    }

    private fun sendAckOnly() {
        if (dead || controlledExpired()) return
        val body = ByteBuffer.allocate(HEADER).put(ACK_ONLY.toByte()).putLong(-1L).putLong(largestReceived).putLong(recentBits).array()
        ackSent()
        emit(body, false)
    }

    /** A controlled refusal is terminal, so no accepted byte is silently removed to retry a different route. */
    private fun emit(packet: ByteArray, bulk: Boolean) {
        if (dead || controlledExpired()) return
        val controlled = controlledOutput
        if (controlled == null) {
            packetsSent++
            output(packet)
        } else {
            val accepted = try { controlled(packet, bulk) } catch (failure: Throwable) {
                try { abort() } catch (cleanup: Throwable) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
            if (accepted) packetsSent++ else abort()
        }
    }

    private fun controlledExpired(now: Long? = null): Boolean {
        if (controlledOutput != null && !dead && (now ?: clock()) - lastReceived > CONSENT_MS) die(EndReason.CONSENT)
        return dead
    }

    private fun ackSent() { elicitingUnacked = 0; ackDueAt = Long.MAX_VALUE }

    /** [largest]: the largest packet the peer received (−1: none); bit i of [bits]: packet largest−1−i also received. */
    private fun onAck(largest: Long, bits: Long) {
        if (largest < 0) return
        if (largest >= nextPacket) { falseAcks++; return }
        val acked = ArrayList<Long>()
        if (inFlight.containsKey(largest)) acked += largest
        for (i in 0 until 64) if (bits and (1L shl i) != 0L) {
            val n = largest - 1 - i
            if (n >= 0 && inFlight.containsKey(n)) acked += n
        }
        if (acked.isEmpty()) return
        val now = clock()
        val newest = acked.maxOrNull() ?: return
        if (newest > largestAcked) {
            largestAcked = newest
            inFlight[newest]?.let { sample(now - it.at) }
        }
        for (n in acked) {
            inFlight.remove(n)
            if (cwnd < ssthresh) cwnd += 1.0 else cwnd += 1.0 / cwnd
        }
        cwnd = cwnd.coerceAtMost(MAX_WINDOW.toDouble())
        backoff = 1
        detectLoss(now)
    }

    /** RFC 6298: SRTT and RTTVAR, RTO = SRTT + 4·RTTVAR, bounded. */
    private fun sample(rtt: Long) {
        val r = rtt.coerceAtLeast(1).toDouble()
        if (srtt < 0) { srtt = r; rttvar = r / 2 } else {
            rttvar = 0.75 * rttvar + 0.25 * kotlin.math.abs(srtt - r)
            srtt = 0.875 * srtt + 0.125 * r
        }
    }

    private fun rto(): Long {
        val base = if (srtt < 0) INITIAL_RTO_MS.toDouble() else srtt + 4 * rttvar
        // Backoff included, never above MAX_RTO_MS: a sender still waiting must resend (and so be heard) well inside the
        // 30-second consent limit, or a lossy but working link is taken for dead (found by the simulation, 2026-09-28).
        return (base.toLong().coerceIn(MIN_RTO_MS, MAX_RTO_MS) * backoff).coerceAtMost(MAX_RTO_MS)
    }

    private fun detectLoss(now: Long) {
        val lost = ArrayList<Long>()
        var timedOut = false
        for ((number, sent) in inFlight) {
            if (number >= largestAcked && now - sent.at < rto()) break
            if (largestAcked - number >= PACKET_THRESHOLD) lost += number
            else if (now - sent.at >= rto()) { lost += number; timedOut = true }
        }
        if (lost.isEmpty()) return
        for (n in lost) {
            val sent = inFlight.remove(n) ?: continue
            sent.chunk?.let { resend[it.channel].add(it) }
            // A lost idle probe still needs an answer before consent expires. Retry on the existing RTO,
            // with a fresh packet number; waiting another 25 seconds would end a briefly interrupted link.
            if (sent.chunk == null && keepAlive) { retryKeepAlive = true; lostProbes++ }
        }
        // One window reduction per loss event; repeated timeouts also back the timer off.
        if (lost.first() > recoveryUntil) {
            ssthresh = maxOf(cwnd / 2, MIN_WINDOW.toDouble())
            cwnd = ssthresh
            recoveryUntil = nextPacket - 1
        }
        if (timedOut) backoff = (backoff * 2).coerceAtMost(64)
    }

    private fun markReceived(n: Long) {
        when {
            n > largestReceived -> {
                val shift = n - largestReceived
                recentBits = if (largestReceived < 0 || shift > 64) 0L
                    else (if (shift == 64L) 0L else recentBits shl shift.toInt()) or (1L shl (shift - 1).toInt())
                largestReceived = n
            }
            n < largestReceived && largestReceived - n <= 64 -> recentBits = recentBits or (1L shl (largestReceived - n - 1).toInt())
        }
        scheduleAck()
    }

    private fun scheduleAck() {
        elicitingUnacked++
        if (elicitingUnacked >= 2) sendAckOnly() else ackDueAt = minOf(ackDueAt, clock() + ACK_DELAY_MS)
    }

    /** Takes a chunk into its message, or refuses it (not acknowledged) when it cannot be held. */
    private fun accept(c: Chunk): Boolean {
        val ch = c.channel
        if (c.msgId < nextDeliver[ch]) return true // already delivered: a repeat
        if (c.msgId >= nextDeliver[ch] + MAX_PENDING_MESSAGES) return false
        val existing = assemblies[ch][c.msgId]
        val assembly = existing ?: run {
            if (assemblyBytes[ch] + c.total > RECEIVE_BUFFER) return false
            Assembly(c.total).also { assemblies[ch][c.msgId] = it; assemblyBytes[ch] += c.total }
        }
        if (assembly.total != c.total) { malformed++; return false }
        val index = c.offset / CHUNK
        if (!assembly.have.get(index)) {
            System.arraycopy(c.bytes, 0, assembly.data, c.offset, c.bytes.size)
            assembly.have.set(index)
        }
        while (true) {
            val next = assemblies[ch][nextDeliver[ch]] ?: break
            if (!next.complete()) break
            assemblies[ch].remove(nextDeliver[ch])
            assemblyBytes[ch] -= next.total
            nextDeliver[ch]++
            deliver(ch, next.data)
        }
        return true
    }

    /** Reports this link broken once and releases its owned buffers. It does not close the owning Session. */
    fun abort() { die(EndReason.ABORTED) }

    private fun die(reason: EndReason) {
        if (dead) return
        endReason = reason
        dead = true
        inFlight.clear()
        queues.forEach { it.clear() }
        resend.forEach { it.clear() }
        queuedBytes.fill(0)
        assemblies.forEach { it.clear() }
        assemblyBytes.fill(0)
        elicitingUnacked = 0
        ackDueAt = Long.MAX_VALUE
        onDead()
    }

    private class Parsed(val type: Int, val number: Long, val cumulative: Long, val sack: Long, val chunk: Chunk?)

    enum class PacketKind { DATA, ACK, PING }

    /** Immutable parser facts only: this does not authenticate a packet, mutate a link or admit application data. */
    class PacketView internal constructor(
        val kind: PacketKind,
        val channel: Int?,
        val message: Long?,
        val offset: Int?,
        val total: Int?,
    )

    companion object {
        fun inspect(packet: ByteArray): PacketView? {
            val parsed = try { parse(packet) } catch (_: Exception) { null } ?: return null
            val kind = when (parsed.type) {
                DATA -> PacketKind.DATA
                ACK_ONLY -> PacketKind.ACK
                PING -> PacketKind.PING
                else -> return null
            }
            return PacketView(kind, parsed.chunk?.channel, parsed.chunk?.msgId, parsed.chunk?.offset, parsed.chunk?.total)
        }

        const val CHAT = 0
        const val BULK = 1
        private const val DATA = 1
        private const val ACK_ONLY = 2
        private const val PING = 3
        private const val HEADER = 1 + 8 + 8 + 8
        private const val DATA_HEADER = 1 + 8 + 4 + 4
        /** Bytes a transport may add in front of each packet (DirectConnection's kind byte) and still fit one Session packet. */
        const val TRANSPORT_FRAMING = 1
        /** The largest packet this link hands to its output. */
        const val MAX_PACKET = Session.MAX_PLAINTEXT - TRANSPORT_FRAMING
        const val CHUNK = MAX_PACKET - HEADER - DATA_HEADER
        const val MAX_MESSAGE = 64 * 1024
        const val SEND_BUFFER = 512L * 1024
        const val RECEIVE_BUFFER = 512L * 1024
        const val MAX_PENDING_MESSAGES = 64
        const val INITIAL_WINDOW = 10
        const val MIN_WINDOW = 2
        const val MAX_WINDOW = 256
        const val PACKET_THRESHOLD = 3
        const val INITIAL_RTO_MS = 1000L
        const val MIN_RTO_MS = 200L
        const val MAX_RTO_MS = 10_000L
        const val ACK_DELAY_MS = 20L
        const val KEEPALIVE_MS = 25_000L
        const val CONSENT_MS = 30_000L
        const val TICK_MS = 10L

        private fun parse(packet: ByteArray): Parsed? {
            if (packet.size < HEADER) return null
            val b = ByteBuffer.wrap(packet)
            val type = b.get().toInt()
            val number = b.long
            val cum = b.long
            val sack = b.long
            return when (type) {
                ACK_ONLY -> if (packet.size == HEADER && number == -1L) Parsed(type, number, cum, sack, null) else null
                PING -> if (packet.size == HEADER && number >= 0) Parsed(type, number, cum, sack, null) else null
                DATA -> {
                    if (number < 0 || packet.size <= HEADER + DATA_HEADER) return null
                    val channel = b.get().toInt()
                    val msgId = b.long
                    val offset = b.int
                    val total = b.int
                    val len = packet.size - HEADER - DATA_HEADER
                    if (channel != CHAT && channel != BULK) return null
                    if (msgId < 0 || total !in 1..MAX_MESSAGE || offset < 0 || offset % CHUNK != 0) return null
                    if (len != minOf(CHUNK, total - offset) || offset + len > total) return null
                    val bytes = ByteArray(len).also { b.get(it) }
                    Parsed(type, number, cum, sack, Chunk(channel, msgId, offset, total, bytes))
                }
                else -> null
            }
        }

        private fun chunks(total: Int) = (total + CHUNK - 1) / CHUNK
    }
}
