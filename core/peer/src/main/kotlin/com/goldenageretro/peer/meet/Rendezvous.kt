/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

import com.goldenageretro.peer.Session
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.peer.relay.RelayPool
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * What happens after the SYSOP approves (IMPLEMENTATION-BASELINE-66; INV-227, INV-233, INV-256, INV-257).
 *
 * Both sides own the call's authenticated [Session] (handed over at APPROVED). Each sends its addresses to the other
 * through the relays ([signal] carries opaque session packets as AFTER frames), then both punch through with
 * [DirectConnection]. When the direct path cannot be made in time, the two continue on the **slow lane**: the same
 * reliable layer, its packets carried through the relays, for chat, boards and approvals only — files need the
 * direct path by default (INV-233). An explicitly supplied SelectedFiles policy owns a separate optional child. Which lane is in use is [state], for the screens to show.
 *
 * Single-threaded: the owner calls every operation from one thread. An opted owner also drains selected ingress and
 * calls [pumpSelected] before returning for unfinished candidate gathering. READY never publishes metadata.
 */
class Rendezvous(
    private val session: Session,
    private val socket: DatagramSocket,
    private val clock: () -> Long,
    private val deliver: (channel: Int, message: ByteArray) -> Unit,
    /** Sends an opaque session packet to the other side through the relays. */
    private val signal: (ByteArray) -> Unit,
    private val punchLimitMs: Long = DirectConnection.PUNCH_LIMIT_MS,
    private val allowLoopback: Boolean = false,
    private val selectedFiles: SelectedFiles? = null,
    private val publicFiles: PublicFiles? = null,
    private val onHealth: ((Health) -> Unit)? = null,
) {
    enum class State { EXCHANGING, PUNCHING, DIRECT, SLOW_LANE, ENDED }

    /** Process-local ordinal and numeric transport facts only; never a durable identity or user content. */
    data class Health(val ordinal: Long, val state: State, val direct: DirectConnection.State,
        val link: ReliableLink.Health, val sessionClosed: Boolean, val rejected: Long,
        val dropped: Long, val socketClosed: Boolean, val pumpGapMs: Long, val maxPumpGapMs: Long)

    private val healthOrdinal = if (onHealth == null) 0L else healthOrdinals.incrementAndGet()
    private var lastPumpAt = clock()
    private var pumpGap = 0L
    private var maxPumpGap = 0L
    private var lastHealthAt = Long.MIN_VALUE / 2
    private var lastHealthState: Pair<State, DirectConnection.State>? = null

    private fun sampleHealth(force: Boolean = false) {
        val sink = onHealth ?: return
        val time = clock()
        val stages = state to direct.state
        if (!force && stages == lastHealthState && time - lastHealthAt < HEALTH_MS) return
        lastHealthAt = time
        lastHealthState = stages
        val health = Health(healthOrdinal, state, direct.state, (lane ?: direct.link).health(), session.closed,
            session.rejected, direct.dropped, socket.isClosed, pumpGap, maxPumpGap)
        // Observation must never end a working call or interfere with key/socket cleanup.
        try { sink(health) } catch (_: Exception) { }
    }

    /** Local policy for one approved, immutable selected connection. Callbacks belong to the single owner thread. */
    class SelectedFiles(
        val endpoint: RelayFileCapability.Endpoint,
        val handle: RelayPool.SelectedHandle,
        val isCurrent: () -> Boolean,
        val output: (packet: ByteArray, bulk: Boolean) -> Boolean,
        val bulkMaySend: () -> Boolean,
        val maxControlMessageBytes: Int,
        val maxBulkMessageBytes: Int,
        val capabilityLimits: RelayFileCapability.Limits = RelayFileCapability.Limits(),
        val deliver: (channel: Int, message: ByteArray) -> Unit,
        val onEnded: (FileEnd) -> Unit,
    ) {
        init {
            require(endpoint.uri.toASCIIString() == handle.relay.toASCIIString() && handle.generation > 0)
            require(maxControlMessageBytes in 1..ReliableLink.MAX_MESSAGE)
            require(maxBulkMessageBytes in 1..ReliableLink.MAX_MESSAGE)
        }
    }

    /** The Android backend is created only after the approved Session exists. */
    class PublicFiles(val route: PublicFileRoute, val deliver: (Int, ByteArray) -> Unit,
        val onEnded: (FileEnd) -> Unit, val canReceive: () -> Boolean = { true },
        val isCurrent: () -> Boolean = { true })
    init { require(selectedFiles == null || publicFiles == null) }
    val publicFilesReady: Boolean get() = publicFiles?.route?.ready == true && state == State.SLOW_LANE &&
        fileEnd == null && mainWitness() && !session.closed && fileCallback { checkNotNull(publicFiles).isCurrent() }
    val publicFilesRetired: Boolean get() = publicFiles?.route?.retired != false
    val publicFileBinding: Any? get() = publicFiles?.route?.takeIf { publicFilesReady }
    fun requestPublicFiles() {
        if (publicFiles != null && state == State.SLOW_LANE && fileEnd == null && mainWitness() && fileCallback { publicFiles.isCurrent() }) fileCallback { publicFiles.route.request() }
    }
    private fun pumpPublicFiles() {
        val policy = publicFiles ?: return
        if (fileEnd != null || state == State.ENDED) return
        if (policy.route.failed) { endFiles(FileEnd.OUTPUT); return }
        if (state != State.SLOW_LANE) return
        if (!fileCallback { policy.isCurrent() }) { endFiles(FileEnd.OWNER_LOST); return }
        if (!mainWitness()) {
            if (policy.route.ready) endFiles(FileEnd.EXPIRED)
            return
        }
        fileCallback { policy.route.pollSignal() }?.let { bytes ->
            if (bytes.size !in 1..PublicFileRoute.MAX_SIGNAL_BYTES) { endFiles(FileEnd.PROTOCOL); return }
            signal(sealShared(byteArrayOf(PUBLIC_FILES) + bytes))
        }
        if (!publicFilesReady) return
        repeat(8) {
            if (!fileCallback { policy.canReceive() }) return
            val frame = fileCallback { policy.route.pollFrame() } ?: return
            if (frame.channel !in 0..1 || frame.bytes.size !in 1..PublicFileRoute.MAX_FRAME_BYTES) {
                endFiles(FileEnd.PROTOCOL); return
            }
            fileCallback { policy.deliver(frame.channel, frame.bytes) }
        }
    }

    enum class FileEnd { OWNER_LOST, CAPABILITY, PROTOCOL, EXPIRED, OUTPUT, CALL_ENDED }

    private val capabilityStartedAt = if (selectedFiles == null) 0L else clock()
    private var selectedNow = capabilityStartedAt
    private val capability = selectedFiles?.let { RelayFileCapability(it.endpoint, { selectedNow }, it.capabilityLimits) }
    private var pendingAccept: ByteArray? = null
    private var acceptsSent = 0
    private var lastAcceptAt: Long? = null
    private var fileChild: ReliableLink? = null
    internal var fileChildCreated = false
        private set
    var fileEnd: FileEnd? = null
        private set
    var selectedRefused = 0L
        private set

    private val direct = DirectConnection(socket, session, clock, punchLimitMs, deliver)
    private var lane: ReliableLink? = null
    private var candidatesReceived = 0

    var state = State.EXCHANGING
        private set

    /** Signals refused: not from this session, malformed, or beyond the limits. */
    var refused = 0L
        private set

    /** Sends this side's addresses (gathered by the owner: host addresses and the STUN-reflexive one). */
    fun start(own: List<InetSocketAddress>) {
        val usable = own.filter { Candidates.usable(it.address, it.port, allowLoopback) }.take(Candidates.MAX)
        signal(sealShared(byteArrayOf(CANDIDATES) + Candidates.encode(usable)))
        if (state == State.EXCHANGING) state = State.PUNCHING
    }

    /** One packet from the other side, as carried by an AFTER frame. */
    fun onSignal(packet: ByteArray) {
        val plain = openShared(packet)
        if (plain == null || plain.isEmpty()) { refused++; return }
        when (plain[0]) {
            CANDIDATES -> {
                // Address updates are allowed (a phone changing networks) but bounded; each list at most eight.
                if (++candidatesReceived > MAX_CANDIDATE_MESSAGES) { refused++; return }
                val list = Candidates.decode(plain.copyOfRange(1, plain.size), allowLoopback) ?: run { refused++; return }
                direct.addCandidates(list)
            }
            LANE -> lane?.receive(plain.copyOfRange(1, plain.size)) ?: run { refused++ }
            PUBLIC_FILES -> {
                val policy = publicFiles
                if (policy == null || state != State.SLOW_LANE || fileEnd != null || plain.size !in 2..(PublicFileRoute.MAX_SIGNAL_BYTES + 1)) refused++
                else if (mainWitness() && fileCallback { policy.isCurrent() }) fileCallback { policy.route.receiveSignal(plain.copyOfRange(1, plain.size)) }
                else refused++
            }
            else -> refused++
        }
    }

    /**
     * Takes what the socket holds now, up to [max] datagrams: waits at most [firstWaitMs] for the first and 1 ms for each
     * after, and stops at the first wait that brings nothing (IMPLEMENTATION-BASELINE-548). Never a fixed sleep while data is
     * waiting, never a spin on an empty socket, and bounded, so a flood never holds the owner's loop from its other work.
     * How many arrived.
     */
    fun drain(max: Int, firstWaitMs: Int = 1): Int {
        var taken = 0
        var wait = firstWaitMs
        while (taken < max && pump(wait)) { taken++; wait = 1 }
        return taken
    }

    /** Runs the timers and the direct socket; moves to the slow lane when punching gives up. True when a datagram arrived. */
    fun pump(waitMs: Int): Boolean {
        if (state == State.ENDED) return false
        val at = clock()
        pumpGap = (at - lastPumpAt).coerceAtLeast(0)
        maxPumpGap = maxOf(maxPumpGap, pumpGap)
        lastPumpAt = at
        val arrived = direct.pump(waitMs)
        when (direct.state) {
            DirectConnection.State.CONNECTED -> if (state != State.SLOW_LANE) state = State.DIRECT
            DirectConnection.State.UNREACHABLE -> if (lane == null) {
                lane = ReliableLink(clock, output = { p -> signal(sealShared(byteArrayOf(LANE) + p)) }, deliver = deliver,
                    onDead = { state = State.ENDED })
                state = State.SLOW_LANE
            }
            DirectConnection.State.DEAD -> state = State.ENDED
            else -> {}
        }
        lane?.tick()
        pumpPublicFiles()
        sampleHealth()
        return arrived
    }

    /** Sends [message] on [channel]; false when it cannot be sent now — and always false for files on the slow lane. */
    fun send(channel: Int, message: ByteArray): Boolean = when (state) {
        State.DIRECT -> direct.link.send(channel, message)
        State.SLOW_LANE -> if (channel == ReliableLink.BULK) false else lane?.send(channel, message) == true
        else -> false
    }

    /** Every chat message sent has been acknowledged by the other side, on whichever lane is in use ([ReliableLink.chatSettled]). */
    val chatSettled: Boolean get() = when (state) {
        State.DIRECT -> direct.link.chatSettled
        State.SLOW_LANE -> lane?.chatSettled ?: true
        else -> true
    }

    /** Ends the connection and wipes the session's keys (INV-221). */
    fun end() {
        state = State.ENDED
        sampleHealth(force = true)
        try { endFiles(FileEnd.CALL_ENDED) } finally { session.close() }
    }

    /** Optional policy never changes the ordinary send/direct routing contract. */
    val relayFileLimit: Long? get() = if (publicFilesReady) PublicFileRoute.MAX_FILE_BYTES else if (fileReady()) capability?.negotiated?.maxFileBytes else null

    /** Explicit actor operation: call even while candidate gathering has not returned. No UDP work here. */
    fun pumpSelected() {
        pumpPublicFiles()
        if (!selectedLive()) return
        val cap = checkNotNull(capability)
        val offer = cap.pollOffer()
        if (cap.state == RelayFileCapability.State.DISABLED) { endFiles(FileEnd.CAPABILITY); return }
        if (offer != null && !emitSelected(offer, false)) return
        flushAccept()
        if (fileEnd == null) fileChild?.tick()
    }

    /** Outer authenticated origin is checked before spending this Session's replay window. */
    fun onSelectedSignal(packet: ByteArray, origin: RelayPool.Origin) {
        val policy = selectedFiles ?: run { refuseSelected(); return }
        if (fileEnd != null || state == State.ENDED || origin.relay.toASCIIString() != policy.handle.relay.toASCIIString() ||
            origin.generation != policy.handle.generation || packet.size !in Session.MIN_PACKET..Session.MAX_PACKET) {
            refuseSelected(); return
        }
        if (!selectedLive()) { refuseSelected(); return }
        val plain = openShared(packet)
        if (plain == null) { refuseSelected(); return }
        if (plain.isEmpty()) { endFiles(FileEnd.PROTOCOL); return }
        when (plain[0].toInt()) {
            RelayFileCapability.KIND -> {
                val replies = checkNotNull(capability).receive(plain)
                if (capability.state == RelayFileCapability.State.DISABLED) { endFiles(FileEnd.CAPABILITY); return }
                // One retained idempotent ACCEPT; repeated authenticated offers cannot grow an output queue.
                if (pendingAccept == null && replies.isNotEmpty() && replyWindowOpen() && acceptsSent < RelayFileCapability.MAX_OFFERS)
                    pendingAccept = replies.single()
                flushAccept()
            }
            FILE_LANE.toInt() -> receiveFile(plain.copyOfRange(1, plain.size))
            else -> endFiles(FileEnd.PROTOCOL)
        }
    }

    fun sendFileControl(message: ByteArray): Boolean {
        if (publicFiles != null) return publicFilesReady && message.size in 1..PublicFileRoute.MAX_FRAME_BYTES && fileCallback { publicFiles.route.offer(ReliableLink.CHAT, message) }
        val policy = selectedFiles ?: return false
        if (message.isEmpty() || message.size > policy.maxControlMessageBytes) return false
        if (!fileReady()) return false
        val child = fileChild ?: createChild() ?: return false
        return child.send(ReliableLink.CHAT, message.copyOf())
    }

    fun sendFileBulk(message: ByteArray): Boolean {
        if (publicFiles != null) return publicFilesReady && message.size in 1..PublicFileRoute.MAX_FRAME_BYTES && fileCallback { publicFiles.route.offer(ReliableLink.BULK, message) }
        val policy = selectedFiles ?: return false
        if (message.isEmpty() || message.size > policy.maxBulkMessageBytes) return false
        if (!fileReady()) return false
        return fileChild?.send(ReliableLink.BULK, message.copyOf()) ?: false
    }

    private fun receiveFile(packet: ByteArray) {
        val policy = checkNotNull(selectedFiles)
        val view = ReliableLink.inspect(packet) ?: run { endFiles(FileEnd.PROTOCOL); return }
        if (view.kind == ReliableLink.PacketKind.DATA) {
            val limit = if (view.channel == ReliableLink.CHAT) policy.maxControlMessageBytes else policy.maxBulkMessageBytes
            if (checkNotNull(view.total) > limit) { endFiles(FileEnd.PROTOCOL); return }
        }
        if (!fileReady()) { refuseSelected(); return }
        var child = fileChild
        if (child == null) {
            if (view.kind != ReliableLink.PacketKind.DATA || view.channel != ReliableLink.CHAT ||
                view.message != 0L || view.offset != 0) { refuseSelected(); return }
            child = createChild() ?: run { refuseSelected(); return }
        }
        child.receive(packet)
    }

    private fun createChild(): ReliableLink? {
        if (fileChildCreated || !mainWitness()) return null
        val policy = checkNotNull(selectedFiles)
        val child = ReliableLink(clock, output = {},
            deliver = { channel, message -> fileCallback { policy.deliver(channel, message) } },
            onDead = { endFiles(if (childExpired()) FileEnd.EXPIRED else FileEnd.OUTPUT) },
            keepAlive = false, initialAuthenticatedAt = checkNotNull(lane).lastAuthenticatedAt,
            bulkMaySend = { fileCallback { policy.bulkMaySend() } },
            controlledOutput = { packet, bulk -> emitSelected(byteArrayOf(FILE_LANE) + packet, bulk) })
        fileChildCreated = true
        fileChild = child
        return child
    }

    private fun mainWitness(): Boolean {
        val main = lane ?: return false
        return main.hasAuthenticatedReceive && !main.dead && now() - main.lastAuthenticatedAt <= ReliableLink.CONSENT_MS
    }

    private fun fileReady(): Boolean {
        if (!selectedLive() || state != State.SLOW_LANE) return false
        val cap = checkNotNull(capability)
        if (cap.ready) return true
        if (cap.state == RelayFileCapability.State.DISABLED) endFiles(FileEnd.CAPABILITY)
        return false
    }

    private fun selectedLive(): Boolean {
        val policy = selectedFiles ?: return false
        if (fileEnd != null) return false
        if (state == State.ENDED || session.closed) { end(); return false }
        now()
        if (!fileCallback { policy.isCurrent() }) { endFiles(FileEnd.OWNER_LOST); return false }
        if (childExpired()) { endFiles(FileEnd.EXPIRED); return false }
        return true
    }

    private fun childExpired(): Boolean = fileChild?.let { now() - it.lastAuthenticatedAt > ReliableLink.CONSENT_MS } ?: false
    private fun now(): Long { selectedNow = maxOf(selectedNow, clock()); return selectedNow }
    private fun replyWindowOpen(): Boolean = now() - capabilityStartedAt < RelayFileCapability.NEGOTIATION_MS

    private fun flushAccept() {
        val reply = pendingAccept ?: return
        if (!replyWindowOpen() || acceptsSent >= RelayFileCapability.MAX_OFFERS) { pendingAccept = null; return }
        val time = now()
        if (lastAcceptAt?.let { time - it < RelayFileCapability.RETRY_MS } == true) return
        pendingAccept = null
        lastAcceptAt = time
        acceptsSent++
        emitSelected(reply, false)
    }

    private fun emitSelected(plain: ByteArray, bulk: Boolean): Boolean {
        if (!selectedLive()) return false
        val cipher = sealShared(plain)
        val accepted = fileCallback { checkNotNull(selectedFiles).output(cipher, bulk) }
        if (!accepted) endFiles(FileEnd.OUTPUT)
        return accepted
    }

    private inline fun <T> fileCallback(action: () -> T): T = try { action() } catch (failure: Throwable) {
        endFiles(FileEnd.OUTPUT, failure)
        throw failure
    }

    /** Latch before recursive child onDead; attempt every owned cleanup and keep the first cause unchanged. */
    private fun endFiles(reason: FileEnd, original: Throwable? = null) {
        if (fileEnd != null || (selectedFiles == null && publicFiles == null)) return
        if (publicFiles != null) {
            fileEnd = reason
            var failure = original
            try { publicFiles.route.close() } catch (next: Throwable) {
                if (failure == null) failure = next else if (failure !== next) failure.addSuppressed(next)
            }
            try { publicFiles.onEnded(reason) } catch (next: Throwable) {
                if (failure == null) failure = next else if (failure !== next) failure.addSuppressed(next)
            }
            if (original == null) failure?.let { throw it }
            return
        }
        fileEnd = reason
        pendingAccept = null
        var failure = original
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Throwable) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        cleanup { capability?.end() }
        cleanup { fileChild?.abort() }
        cleanup { checkNotNull(selectedFiles).onEnded(reason) }
        if (original == null) failure?.let { throw it }
    }

    private fun refuseSelected() { if (selectedRefused < Long.MAX_VALUE) selectedRefused++ }

    // Only the crypto operation is enclosed: an output callback throwing the same exception stays file-only.
    private fun sealShared(plain: ByteArray): ByteArray = sharedCrypto { session.seal(plain) }
    private fun openShared(packet: ByteArray): ByteArray? = sharedCrypto { session.open(packet) }
    private inline fun <T> sharedCrypto(action: () -> T): T = try { action() } catch (failure: Throwable) {
        if (selectedFiles != null || publicFiles != null) {
            try { end() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
        }
        throw failure
    }

    companion object {
        private val healthOrdinals = java.util.concurrent.atomic.AtomicLong()
        private const val HEALTH_MS = 10_000L
        private const val CANDIDATES: Byte = 1
        private const val LANE: Byte = 2
        private const val FILE_LANE: Byte = 4
        private const val PUBLIC_FILES: Byte = 5
        const val MAX_CANDIDATE_MESSAGES = 8
    }
}
