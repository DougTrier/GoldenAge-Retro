/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.net

import com.goldenageretro.peer.Session
import com.goldenageretro.peer.link.ReliableLink
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.SecureRandom

/**
 * A direct connection between two approved devices over one UDP socket (IMPLEMENTATION-BASELINE-60; INV-220, INV-223,
 * INV-227). The handshake has already happened elsewhere (through the relays, before approval); this carries the
 * [Session]'s packets directly once an address has proven itself.
 *
 * - **One socket** for STUN, hole punching and data, so the NAT mapping the peer knows is the one data uses.
 * - **Hole punching:** both sides send authenticated PATH_CHALLENGEs to every candidate address of the other every
 *   [PUNCH_EVERY_MS]; the first candidate that answers with the right PATH_RESPONSE becomes the path (RFC 9000's path
 *   validation). Only challenges and responses are ever sent to an address that has not proven itself.
 * - **Moving networks:** nothing is delivered from or sent to a new address until it answers a challenge; authentic data
 *   from it only triggers that challenge, and the sender's retransmissions arrive once the path has moved (INV-220).
 * - **Bounded:** at most [MAX_CHALLENGES] outstanding challenges (QUIC's path-validation memory attack), at most
 *   [MAX_CANDIDATES] candidates, datagrams at most [MAX_DATAGRAM].
 * - Punching gives up after [PUNCH_LIMIT_MS] with a plain reason (INV-223).
 *
 * Single-threaded: the owner calls [pump] in a loop.
 */
class DirectConnection(
    private val socket: DatagramSocket,
    private val session: Session,
    /** The monotonic clock (milliseconds) that punching, probing and the link's timers run on, never the wall clock (INV-222). */
    private val clock: () -> Long,
    /** How long punching may try before UNREACHABLE (INV-223). */
    private val punchLimitMs: Long = PUNCH_LIMIT_MS,
    deliver: (channel: Int, message: ByteArray) -> Unit,
) {
    enum class State { PUNCHING, CONNECTED, UNREACHABLE, DEAD }

    private val random = SecureRandom()
    private val candidates = LinkedHashSet<InetSocketAddress>()
    private val challenges = LinkedHashMap<Long, InetSocketAddress>()
    private var path: InetSocketAddress? = null
    private val startedAt = clock()
    // "Never" as a time that cannot overflow when subtracted: the first punch and probe go at once.
    private var lastPunch = startedAt - PUNCH_EVERY_MS
    private var lastMigrationProbe = startedAt - PUNCH_EVERY_MS

    init {
        // Room for a burst: Windows' default is 64 KiB, which a single window of data can overrun.
        runCatching { if (socket.receiveBufferSize < RECEIVE_BUFFER) socket.receiveBufferSize = RECEIVE_BUFFER }
    }

    var state = State.PUNCHING
        private set
    /** Datagrams that were not STUN and did not authenticate: dropped unread. */
    var dropped = 0L
        private set
    /** Datagrams from outside the proven path dropped without an authentication check, once this second's budget was spent. */
    var unchecked = 0L
        private set
    private var budgetSecond = Long.MIN_VALUE
    private var checksThisSecond = 0

    /** Path challenges sent, to candidates and to addresses the peer moved to. */
    var challengesSent = 0L
        private set

    val link = ReliableLink(clock, output = { plaintext -> sendSealed(byteArrayOf(KIND_LINK) + plaintext, path) }, deliver = deliver,
        onDead = { state = State.DEAD })

    val remote: InetSocketAddress? get() = path
    /** Challenges waiting for their response; never more than [MAX_CHALLENGES]. */
    val outstandingChallenges: Int get() = challenges.size

    fun addCandidates(addresses: Collection<InetSocketAddress>) {
        for (a in addresses) if (candidates.size < MAX_CANDIDATES) candidates += a
    }

    /**
     * Waits up to [waitMs] for one datagram, handles it, and runs the timers. True when a datagram arrived (whatever became
     * of it), so the owner can take the next at once while more are waiting (IMPLEMENTATION-BASELINE-548).
     */
    fun pump(waitMs: Int): Boolean {
        val arrived = receiveOne(waitMs)
        val now = clock()
        if (state == State.PUNCHING) {
            if (now - startedAt >= punchLimitMs) { state = State.UNREACHABLE; return arrived }
            if (now - lastPunch >= PUNCH_EVERY_MS) { lastPunch = now; candidates.forEach(::challenge) }
        }
        if (state == State.CONNECTED) link.tick()
        return arrived
    }

    private fun receiveOne(waitMs: Int): Boolean {
        val buffer = ByteArray(MAX_DATAGRAM + 1)
        val packet = DatagramPacket(buffer, buffer.size)
        try {
            socket.soTimeout = waitMs.coerceAtLeast(1)
            socket.receive(packet)
        } catch (_: SocketTimeoutException) {
            return false
        } catch (_: java.io.IOException) {
            // An ICMP error reported on the socket (port unreachable, reset) is not the peer's word: keep going.
            if (socket.isClosed) state = State.DEAD
            return false
        }
        if (packet.length > MAX_DATAGRAM || packet.length < 2) { dropped++; return true }
        val data = buffer.copyOf(packet.length)
        val from = packet.socketAddress as InetSocketAddress
        if (data[0] != MARK) { dropped++; return true }
        // The proven path is always checked; everything else shares a per-second budget, so a flood of forgeries costs
        // bounded work and can never crowd out the real peer (INV-216).
        if (from != path) {
            val second = clock() / 1000
            if (second != budgetSecond) { budgetSecond = second; checksThisSecond = 0 }
            if (checksThisSecond >= UNPROVEN_CHECKS_PER_SECOND) { unchecked++; return true }
            checksThisSecond++
        }
        val plain = session.open(data.copyOfRange(1, data.size)) ?: run { dropped++; return true }
        handle(plain, from)
        return true
    }

    private fun handle(plain: ByteArray, from: InetSocketAddress) {
        if (plain.isEmpty()) return
        when (plain[0]) {
            KIND_CHALLENGE -> if (plain.size == 9) {
                // Answer to exactly where it came from, with a packet no larger than the challenge (no amplification).
                sendSealed(byteArrayOf(KIND_RESPONSE) + plain.copyOfRange(1, 9), from)
            }
            KIND_RESPONSE -> if (plain.size == 9) {
                val token = java.nio.ByteBuffer.wrap(plain, 1, 8).long
                val sentTo = challenges.remove(token)
                if (sentTo != null && sentTo == from) {
                    path = from
                    if (state == State.PUNCHING) state = State.CONNECTED
                }
            }
            KIND_LINK -> {
                if (from == path) {
                    link.receive(plain.copyOfRange(1, plain.size))
                } else {
                    // Authentic but from an address not yet proven: nothing is taken from it (INV-220). It is challenged,
                    // and once it answers, the sender's retransmissions arrive on the proven path.
                    dropped++
                    if (clock() - lastMigrationProbe >= PUNCH_EVERY_MS) {
                        lastMigrationProbe = clock()
                        challenge(from)
                    }
                }
            }
        }
    }

    private fun challenge(to: InetSocketAddress) {
        val token = random.nextLong()
        challenges[token] = to
        while (challenges.size > MAX_CHALLENGES) challenges.remove(challenges.keys.first())
        challengesSent++
        sendSealed(byteArrayOf(KIND_CHALLENGE) + java.nio.ByteBuffer.allocate(8).putLong(token).array(), to)
    }

    private fun sendSealed(plaintext: ByteArray, to: InetSocketAddress?) {
        if (to == null || session.closed) return
        val sealed = try {
            byteArrayOf(MARK) + session.seal(plaintext)
        } catch (_: com.goldenageretro.peer.noise.NonceLimitException) {
            // 2^32 packets on one key: this session is spent; the owner renegotiates (INV-216).
            state = State.DEAD
            return
        }
        try { socket.send(DatagramPacket(sealed, sealed.size, to)) } catch (_: java.io.IOException) { }
    }

    companion object {
        /** First byte of every Goldenage datagram; STUN's first byte is 0x00 or 0x01, so the two never mix. */
        const val MARK: Byte = 0x47
        private const val KIND_LINK: Byte = 0
        private const val KIND_CHALLENGE: Byte = 1
        private const val KIND_RESPONSE: Byte = 2
        const val MAX_DATAGRAM = 1 + 8 + 1 + Session.MAX_PLAINTEXT + 16
        const val MAX_CANDIDATES = 8
        const val MAX_CHALLENGES = 32
        const val PUNCH_EVERY_MS = 200L
        const val PUNCH_LIMIT_MS = 15_000L
        const val RECEIVE_BUFFER = 1 shl 20
        const val UNPROVEN_CHECKS_PER_SECOND = 1000

        /** This device's own addresses on its networks (IPv4, not loopback), with the socket's port: the host candidates. */
        fun hostCandidates(socket: DatagramSocket): List<InetSocketAddress> =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { InetSocketAddress(it, socket.localPort) }

        /**
         * Asks a STUN server, over this same socket, for the public address; null when it cannot be learned in time. The
         * deadline is on the monotonic clock [elapsed] (milliseconds; INV-222): a clock set back never makes it wait on.
         */
        fun reflexiveCandidate(socket: DatagramSocket, server: InetSocketAddress, timeoutMs: Int = 3_000,
                               elapsed: () -> Long = { System.nanoTime() / 1_000_000 }): InetSocketAddress? {
            val transaction = Stun.newTransaction()
            val request = Stun.request(transaction)
            val deadline = elapsed() + timeoutMs
            val buffer = ByteArray(Stun.MAX_MESSAGE + 1)
            repeat(3) {
                socket.send(DatagramPacket(request, request.size, server))
                while (elapsed() < deadline) {
                    socket.soTimeout = (deadline - elapsed()).coerceIn(1, 1_000).toInt()
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
                    // Only an answer from the server we asked, for our transaction.
                    if (packet.socketAddress != server) continue
                    Stun.mappedAddress(buffer.copyOf(packet.length), transaction)?.let { return it }
                }
            }
            return null
        }
    }
}
