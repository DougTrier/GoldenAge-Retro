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

import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.PublicFileRoute
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.net.NetworkWatch
import com.goldenageretro.peer.noise.DhKeyPair
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.RelayPool
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The BBS while it is on (BBS-SERVICE.md §2; INV-140, INV-227, INV-275): one worker thread owns the desk, the host and
 * every meeting, so none of them needs locks. Relay messages and the SYSOP's actions reach it through queues.
 *
 * - Announces on start, after another relay connects, and every [announceMs]. Sealed call messages reach the desk;
 *   its answers are published. The desk's and host's timers run once a second; changed state is written.
 * - Each approved call is met: its addresses are exchanged inside the session, then the direct connection or the relay
 *   slow lane; once connected the friend joins the host; if the connection ends they keep their place for the grace.
 * - [close] turns everything off at once: sessions closed and wiped, meetings ended, relays left, state written.
 *   Nothing here is saved about being on (INV-140).
 * - **Clocks** (baseline 530; INV-222, INV-322): every timer, wait and rate limit (the ticks, announcing, the desk's waits,
 *   the host's grace, every meeting) runs on [clock], the monotonic clock; only the relays' event times use [wall], since
 *   other devices read them; times kept or shown use [stamps] and the state's own clock.
 */
class BbsEngine(
    private val identity: IdentityKey,
    private val sealKeys: DhKeyPair,
    val state: BbsState,
    private val relays: List<URI>,
    name: String,
    welcome: String,
    /** The monotonic clock, in milliseconds (Android's elapsed realtime): never the wall clock. */
    private val clock: () -> Long,
    /** This device's candidate addresses for a meeting's socket: host addresses and the STUN-reflexive one. */
    private val candidates: (DatagramSocket) -> List<InetSocketAddress>,
    private val openSocket: () -> DatagramSocket = { DatagramSocket() },
    private val allowLoopback: Boolean = false,
    private val announceMs: Long = 5 * 60_000L,
    private val poolSettings: RelayPool.Settings = RelayPool.Settings(),
    /** The wall clock, for the times on relay events and announcements that other devices check against their own. */
    private val wall: () -> Long = clock,
    /** Times shown or kept by the host (chat lines, upload partial-file ages): the app's [SteadyClock]. */
    stamps: () -> Long = clock,
    private val selectedEndpoint: RelayFileCapability.Endpoint? = null,
    private val publicFileRoute: (() -> PublicFileRoute)? = null,
    private val onTransportHealth: ((Rendezvous.Health, List<RelayPool.Health>) -> Unit)? = null,
) : AutoCloseable {
    val number: String = BbsNumber.of(PeerIdentity.fingerprintOf(identity.publicKey))
    val topic: String = Announcement.topicOf(number)
    val desk = BbsDesk(identity, sealKeys, state.trust, clock, voice = state.voice)
    private val filePolicy = selectedEndpoint != null || publicFileRoute != null
    private val publicMeetings = java.util.concurrent.CopyOnWriteArrayList<Rendezvous>()
    private val receivingOwner = if (filePolicy) RelayReceiveOwner(RelayReceiveOwner.Role.HOST, clock, publicFileRoute != null) else null
    /** Storage exit and cleanup are independent of the actor/service lifetime. */
    val receivingRetirement: BbsReceivingRetirement get() {
        val storage = receivingOwner?.retirement()?.receivingSnapshot()
            ?: BbsReceivingRetirement(false, true, true, true, false)
        val networkEnded = publicMeetings.all { it.publicFilesRetired }
        return storage.copy(workerThreadEnded = storage.workerThreadEnded && networkEnded)
    }

    /** The saved name, welcome and boards; the given [name] and [welcome] until the SYSOP chooses their own. */
    val host = BbsHost(state.name ?: name, state.welcome ?: welcome, state.trust, state.boards, clock, state.files, stamps)
        .also { host -> host.limit = state.limit; receivingOwner?.let { host.requireAsyncRelayReceiving(it) } }

    private class SelectedBinding(val pool: RelayPool, val owner: Any, val handle: RelayPool.SelectedHandle)
    private class SelectedInbound(bytes: ByteArray, val origin: RelayPool.Origin, val owner: Any) {
        val sealed = bytes.copyOf()
    }
    private class Meeting(val admission: BbsDesk.Admission, val socket: DatagramSocket, val rendezvous: Rendezvous,
                          val selectedAttempted: Boolean, val binding: SelectedBinding?) {
        var approvalCurrent = true
        var slowFileMode = false
        /** Last actual file-layer limit read; UI inspection never drives the lifecycle getter. */
        var observedFileLimit: Long? = null
        var channel: BbsHost.Channel? = null
        var pendingFileEnd: String? = null
        var fileEndReported = false
        var fileFailure: Exception? = null
        var callFailure: Exception? = null
        /** This side's addresses, gathered off the BBS's thread (a STUN query can take seconds); null until ready. */
        @Volatile var own: List<InetSocketAddress>? = null
        var started = false
        var joined = false
        /** When the BBS closed this call ([BbsHost.Channel.close]), on the monotonic clock; null while it is open. */
        var closingAt: Long? = null
    }

    @Volatile private var poolOwner: Any? = null
    private val selectedInbox = ConcurrentLinkedQueue<SelectedInbound>()
    private val selectedCount = AtomicInteger()
    private val selectedDropped = AtomicLong()
    private var selectedRemaining = 0
    private var selectedFailure: Exception? = null
    private val inbox = ConcurrentLinkedQueue<ByteArray>()
    private val actions = ConcurrentLinkedQueue<() -> Unit>()
    private val relaySaveAdmission = Any()
    private var pendingRelaySave: RelaySave? = null
    @Volatile private var relaySettingsFinalized = false
    /** Terminal settings finalization; distinct from actual owned thread exit. */
    val relaySettingsOwnerFinalized: Boolean get() = relaySettingsFinalized
    /** Both real terminal finalization and actual thread exit; close's bounded join is not this evidence. */
    val relaySettingsOwnerEnded: Boolean get() = relaySettingsFinalized && !worker.isAlive
    private val meetings = ArrayList<Meeting>()
    @Volatile private var running = false
    private var lastTick = Long.MIN_VALUE / 2
    private var lastAnnounce = Long.MIN_VALUE / 2
    private var lastAnnounceTry = Long.MIN_VALUE / 2
    private var announcedConnections = emptySet<Pair<URI, Long>>()
    /** The relays are joined only while the BBS is on. */
    private var pool: RelayPool? = null
    private val worker = Thread({ loop() }, "goldenage-bbs")

    fun start() {
        check(!running && !worker.isAlive && pool == null) { "already started" }
        running = true
        val owner = Any()
        poolOwner = owner
        val joined = try {
            RelayPool(relays, { _, event -> Envelope.sealedOf(event)?.let(inbox::add) }, poolSettings,
                selectedEndpoint = selectedEndpoint)
        } catch (failure: Exception) { poolOwner = null; running = false; detachReceiving(failure); throw failure }
        pool = joined
        try {
            joined.subscribe(SUBSCRIPTION, Envelope.filter(topic))
            selectedEndpoint?.let { endpoint ->
                joined.subscribeFrom(SELECTED_SUBSCRIPTION, Envelope.filter(CallFrame.selectedTag(topic)), endpoint.uri) { origin, event ->
                    if (running && poolOwner === owner && event.content.length <= SELECTED_CONTENT_MAX) {
                        val bytes = Envelope.sealedOf(event)
                        if (bytes != null && bytes.size <= SELECTED_SEALED_MAX) offerSelected(SelectedInbound(bytes, origin, owner))
                        else droppedSelected()
                    } else droppedSelected()
                }
            }
        } catch (failure: Exception) {
            poolOwner = null
            running = false
            try { joined.close() } catch (cleanup: Exception) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            pool = null
            clearSelected()
            detachReceiving(failure)
            throw failure
        }
        try { worker.isDaemon = true; worker.start() }
        catch (failure: Throwable) { detachReceiving(failure); throw failure }
    }

    /**
     * Runs a SYSOP action on the BBS's own thread (approve, decline, block, kick, a greeting…) and waits for it; the
     * state is written right after if the action changed it.
     */
    fun <T> sysop(action: (BbsDesk, BbsHost) -> T): T = submit(write = true, action)

    /** Pure fixed-target preparation on this exact host actor; never submits an action or performs folder IO. */
    fun prepareRelayReceivingTarget(folder: InboxFolder, label: String): FileAreas.RelayUploadTarget? {
        check(Thread.currentThread() === worker) { "receiving target preparation requires the BBS actor" }
        if (!running || !filePolicy) return null
        return host.prepareRelayReceivingTarget(folder, label)
    }

    /** Read-only inspection on the same actor; a screen must remain readable while a durable write fails (INV-275). */
    fun <T> inspect(read: (BbsDesk, BbsHost) -> T): T = submit(write = false, read)

    /** Read-only future: callers cannot cancel/complete a receipt while the actor still owns its write. */
    class RelaySaveReceipt internal constructor(private val completion: CompletableFuture<Boolean>) {
        val isDone: Boolean get() = completion.isDone
        fun result(): Boolean {
            check(isDone) { "relay settings write is pending" }
            return completion.get()
        }
    }

    /** Endpoint-specific admission/finalizer rejection, never an arbitrary state/storage fault. */
    class RelaySaveRejected internal constructor(message: String) : IllegalStateException(message)

    private class RelaySave {
        val completion = CompletableFuture<Boolean>()
        val receipt = RelaySaveReceipt(completion)
    }

    /** At most one endpoint-specific actor write; existing sysop submission/timeout behavior is unchanged. */
    fun saveRelayEdit(edit: BbsState.RelayEdit): RelaySaveReceipt = synchronized(relaySaveAdmission) {
        val owned = RelaySave()
        val receipt = owned.receipt
        if (relaySettingsFinalized || !running || !worker.isAlive || pendingRelaySave != null) {
            owned.completion.completeExceptionally(RelaySaveRejected("BBS cannot accept relay settings now"))
            return@synchronized receipt
        }
        pendingRelaySave = owned
        actions += {
            var applied = false
            var failure: Throwable? = null
            try {
                applied = state.applyRelayEdit(edit)
                if (applied) state.persist()
            } catch (problem: Throwable) {
                failure = problem
            } finally {
                synchronized(relaySaveAdmission) {
                    if (pendingRelaySave === owned) pendingRelaySave = null
                    val problem = failure
                    if (problem == null) owned.completion.complete(applied)
                    else owned.completion.completeExceptionally(problem)
                }
            }
            // Programming/VM errors retain their original failure and the worker's normal terminal path.
            val problem = failure
            if (problem != null && problem !is Exception) throw problem
        }
        receipt
    }

    private fun finishRelaySettings() = synchronized(relaySaveAdmission) {
        relaySettingsFinalized = true
        pendingRelaySave?.completion?.completeExceptionally(RelaySaveRejected("BBS ended before relay settings were saved"))
        pendingRelaySave = null
    }

    /** Ordinary status only: no endpoint text or live authority escapes this immutable view. */
    class RelayStatus(val configured: Boolean, val matchesNext: Boolean, val peers: List<PeerFileRoute>)
    class PeerFileRoute(val key: String, val name: String, val lane: Rendezvous.State,
        val limit: Long?, val refused: Boolean)

    /** One actor cut for ordinary state and routes; snapshots never invoke the lifecycle-bearing limit getter. */
    fun <T> inspectRelay(read: (BbsDesk, BbsHost, RelayStatus) -> T): T = submit(write = false) { desk, host ->
        val current = host.connected().associateBy { it.key }
        val peers = meetings.mapNotNull { m ->
            val key = com.goldenageretro.peer.relay.NostrEvent.hex(m.admission.fingerprint)
            val friend = current[key]
            if (!m.joined || friend == null || friend.channel !== m.channel) null else {
                val ended = m.pendingFileEnd != null || m.rendezvous.fileEnd != null || m.closingAt != null
                val limit = m.observedFileLimit.takeIf { !ended && m.rendezvous.state == Rendezvous.State.SLOW_LANE && currentFileRoute(m) }
                PeerFileRoute(key, friend.name, m.rendezvous.state, limit, ended)
            }
        }
        val next = state.relayEndpointForNewActor()
        read(desk, host, RelayStatus(selectedEndpoint != null,
            selectedEndpoint?.uri?.toASCIIString() == next?.uri?.toASCIIString(), peers))
    }

    /** Commit only the recovery receipt on the actor; diagnostic actions never save a recovered main state. */
    fun acknowledgeUnreadable(shown: List<BbsState.Notice>): Boolean =
        submit(write = false) { _, _ -> state.acknowledgeUnreadable(shown) }

    /** Foreground retry of an already accepted recovery receipt, independently of ordinary data writes. */
    fun retryUnreadableAcknowledgment(): Boolean =
        submit(write = false) { _, _ -> state.retryUnreadableAcknowledgment() }

    private fun <T> submit(write: Boolean, action: (BbsDesk, BbsHost) -> T): T {
        val call = Pending(CompletableFuture<T>())
        val job: () -> Unit = {
            // Run only if its caller has not withdrawn it and the BBS has not answered it as off (INV-886).
            if (call.claim.compareAndSet(false, true)) {
                waiting.remove(call)
                // Claimed after the BBS was turned off, before turning off reached it: answered as off, never run, so
                // nothing is applied after the screens show the BBS off (INV-898).
                if (!running) call.done.completeExceptionally(BbsOff())
                else try {
                    val result = action(desk, host)
                    // Written before it is reported done: a process ended right after the SYSOP's tap keeps the
                    // decision (INV-275).
                    if (write) state.persist()
                    call.done.complete(result)
                } catch (e: Exception) {
                    call.done.completeExceptionally(e)
                }
            }
        }
        // Registered before the check, so a turn-off either sees this call and answers it or is seen here (INV-886).
        waiting += call
        if (!running) {
            waiting.remove(call)
            throw BbsOff()
        }
        actions += job
        return try {
            call.done.get(ACTION_WAIT_S, TimeUnit.SECONDS)
        } catch (late: TimeoutException) {
            // Never started: withdrawn, so it can never apply after the SYSOP was told it timed out (INV-886).
            if (call.claim.compareAndSet(false, true)) {
                waiting.remove(call)
                actions.remove(job)
                throw late
            }
            // Already running: its own result, within one more wait; past that it is said to be still running.
            try {
                call.done.get(ACTION_WAIT_S, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw ActionStillRunning()
            }
        } catch (failed: ExecutionException) {
            // Answered as off by a turn-off: the same refusal as a call made after it.
            throw (failed.cause as? BbsOff) ?: failed
        }
    }

    /** A SYSOP call waiting for the worker: claimed once, by the worker to run it or by its caller or a turn-off. */
    private class Pending<T>(val done: CompletableFuture<T>) { val claim = AtomicBoolean(false) }

    /** The calls admitted and not yet claimed; a turn-off answers each at once (INV-886). */
    private val waiting: MutableSet<Pending<*>> = ConcurrentHashMap.newKeySet()

    /** The BBS is off: a call made after turning off, or one still queued when it turned off. */
    class BbsOff : IllegalStateException("the BBS is off")

    /** A call the worker had started was still running after two waits; its outcome is not known yet (INV-886). */
    class ActionStillRunning : TimeoutException("the BBS is still doing this")

    /** False while this device has no network: the page says so instead of showing friends as reachable (QA-09.16). */
    @Volatile var online: Boolean = true
        private set

    /**
     * The device's network was lost, came back or moved (IMPLEMENTATION-BASELINE-541; QA-09.16, AV-10). Told on the network
     * watcher's thread, so only the flag is set here and the relays are woken on the BBS's own thread. A loss ends nothing by
     * itself: a friend's link survives a switch that finishes inside its 30 seconds (INV-230) and otherwise ends then; on
     * return the relays reconnect at once ([RelayPool.networkChanged]) and the announcement continues as before.
     */
    fun networkChanged(event: NetworkWatch.Event) {
        online = event != NetworkWatch.Event.LOST
        if (event == NetworkWatch.Event.AVAILABLE && running) actions += { pool?.networkChanged() }
    }

    /** The SYSOP approves a caller: the answer is sent at once to one who is waiting (found 2026-09-29: it waited for a poll). */
    fun approve(fingerprint: ByteArray, length: TrustStore.Length) = sysop { desk, _ -> publish(desk.approve(fingerprint, length)) }

    fun decline(fingerprint: ByteArray) = sysop { desk, _ -> publish(desk.decline(fingerprint)) }

    /** A call notice's answer (baseline 653): false when that caller is no longer waiting, and then nothing changes. */
    fun answerFromNotice(fingerprint: ByteArray, letIn: Boolean): Boolean =
        sysop { desk, _ -> desk.answerWaiting(fingerprint, letIn)?.let { publish(it); true } ?: false }

    /** How many friends may be on at once; kept for next time (INV-289). Lowering it drops nobody already on. */
    fun setLimit(limit: Int) = sysop { _, host -> require(limit in 1..BbsHost.MAX_FRIENDS); state.limit = limit; host.limit = limit }

    fun pause(fingerprint: ByteArray) = sysop { _, host -> host.pause(fingerprint) }
    fun resume(fingerprint: ByteArray) = sysop { _, host -> host.trust.unpause(fingerprint) }
    fun revoke(fingerprint: ByteArray) = sysop { _, host -> host.revoke(fingerprint) }
    fun kick(fingerprint: ByteArray) = sysop { _, host -> host.kick(fingerprint) }
    fun unblock(fingerprint: ByteArray) = sysop { _, host -> host.trust.unblock(fingerprint) }

    /** Blocked callers hear nothing; a connected friend is closed at once. */
    fun block(fingerprint: ByteArray) = sysop { desk, host -> publish(desk.block(fingerprint)); host.block(fingerprint) }

    /**
     * The SYSOP names the BBS and words its welcome; kept for next time (INV-275) and shown to callers from now on. False,
     * nothing changed, when [BbsState.rename] refuses them (INV-283).
     */
    fun rename(name: String, welcome: String): Boolean = sysop { _, host ->
        state.rename(name, welcome).also { renamed ->
            if (renamed) { host.name = requireNotNull(state.name); host.welcome = requireNotNull(state.welcome) }
        }
    }

    /** The observer gets relay enums and attempt counters, never URIs or server-supplied problem strings. */
    private fun transportHealthSink(): ((Rendezvous.Health) -> Unit)? = onTransportHealth?.let { observer ->
        { health -> observer(health, pool?.health().orEmpty()) }
    }

    private fun loop() {
        try {
            while (running) {
                var busy = false
                while (true) { val sealed = inbox.poll() ?: break; publish(desk.receive(sealed)); busy = true }
                while (true) { val action = actions.poll() ?: break; action(); busy = true }
                if (receivingOwner != null) {
                    reconcileApprovals()
                    if (drainReceiving()) busy = true
                }
                if (selectedEndpoint != null) selectedRemaining = SELECTED_PER_TURN
                desk.takeAdmitted().forEach(::meet)
                if (filePolicy) {
                    reconcileApprovals()
                    if (drainSelected()) busy = true
                }
                meetings.toList().forEach { m -> if (service(m)) busy = true }
                host.pump()
                if (filePolicy) meetings.toList().forEach { m ->
                    reconcileFileEnd(m)
                    if (m.callFailure != null) end(m, dropped = m.joined)
                }
                val now = clock()
                if (now - lastTick >= TICK_MS) { lastTick = now; publish(desk.tick()); host.tick(); persistQuietly() }
                // A route joining after the first write must get the current announcement without a five-minute gap.
                // Check once per tick; retain only the current bounded relay set, not a history of connection attempts.
                if (now - lastAnnounceTry >= TICK_MS) {
                    lastAnnounceTry = now
                    val connected = pool?.status()?.filter { it.state == RelayPool.State.CONNECTED }
                        ?.map { it.relay to it.attempts }?.toSet().orEmpty()
                    if (now - lastAnnounce >= announceMs || connected.any { it !in announcedConnections }) {
                        if (announce() > 0) { lastAnnounce = now; announcedConnections = connected }
                    }
                }
                if (!busy) Thread.sleep(IDLE_MS)
            }
        } catch (_: InterruptedException) {
            // Turned off while waiting.
        } finally {
            try { shutDown() } finally { finishRelaySettings() }
        }
    }

    /** At most eight results for this actual host, after ordinary actions, not eight per Friend. */
    private fun drainReceiving(): Boolean {
        val owner = receivingOwner ?: return false
        owner.expire()
        var moved = false
        var remaining = 8
        while (remaining-- > 0) {
            val event = owner.poll() ?: break
            check(host.receiveRelayCompletion(event)) { "unowned receiving completion" }
            moved = true
        }
        return host.advanceRelayReceiving() || moved
    }

    /**
     * The state written on the timer: a failure (a full disk) is kept in [writeProblem] for the screens and tried again
     * on the next tick; it never ends the BBS. A SYSOP action also reports the same failure to that action.
     */
    private fun persistQuietly() {
        try { state.persist() } catch (_: java.io.IOException) { /* Retained by the state; the next tick retries. */ }
    }

    /** The last write of the state that failed, or null once one succeeds (BBS-SERVICE.md §3). */
    val writeProblem: java.io.IOException? get() = state.writeProblem

    /** How many relays took the announcement; it is valid from the wall clock's now, as callers' devices will judge it. */
    private fun announce(): Int =
        pool?.publish(Announcement.create(identity, sealKeys.public, wall() / 1000, ANNOUNCEMENT_TTL_S, Bip340.newSecretKey())) ?: 0

    private fun publish(out: List<BbsDesk.Outgoing>) = out.forEach { o ->
        pool?.publish(Envelope.event(o.tag, o.sealed, Bip340.newSecretKey(), wall() / 1000))
    }

    private fun meet(admission: BbsDesk.Admission) {
        val socket = openSocket()
        try {
            lateinit var meeting: Meeting
            val selectedPool = pool
            val owner = poolOwner
            val binding = if (selectedEndpoint != null && selectedPool != null && owner != null)
                selectedPool.selectedHandle()?.let { SelectedBinding(selectedPool, owner, it) } else null
            val policy = if (binding == null) null else Rendezvous.SelectedFiles(checkNotNull(selectedEndpoint), binding.handle,
                isCurrent = { currentSelected(meeting) },
                output = { packet, bulk ->
                    val out = desk.sendSelectedAfter(admission, packet)
                    binding.pool.offerSelected(binding.handle,
                        Envelope.event(out.tag, out.sealed, Bip340.newSecretKey(), wall() / 1000), bulk) == RelayPool.SelectedOffer.ACCEPTED
                }, bulkMaySend = { binding.pool.bulkReady(binding.handle) },
                maxControlMessageBytes = SessionProtocol.MAX_BYTES,
                maxBulkMessageBytes = SessionProtocol.Bulk.HEADER + SessionProtocol.Bulk.CHUNK,
                deliver = { channel, message ->
                    val exact = meeting.channel
                    if (exact != null && currentSelected(meeting) && meeting.closingAt == null) {
                        ModemTrafficMeter.noteRx()
                        if (channel == ReliableLink.BULK) host.receiveFileBulk(admission.fingerprint, exact, message)
                        else host.receiveFileControl(admission.fingerprint, exact, message)
                    }
                }, onEnded = { reason -> if (meeting.pendingFileEnd == null) meeting.pendingFileEnd = reason.name.lowercase() })
            publicMeetings.removeAll { it.state == Rendezvous.State.ENDED && it.publicFilesRetired }
            val publicPolicy = publicFileRoute?.let { factory ->
                check(selectedEndpoint == null)
                val route = factory()
                Rendezvous.PublicFiles(route, deliver = { channel, message ->
                    val exact = meeting.channel
                    if (exact != null && meeting.approvalCurrent && meeting.admission.active &&
                        meeting.closingAt == null && meetings.any { it === meeting }) {
                        ModemTrafficMeter.noteRx()
                        if (channel == ReliableLink.BULK) host.receiveFileBulk(admission.fingerprint, exact, message)
                        else host.receiveFileControl(admission.fingerprint, exact, message)
                    }
                }, onEnded = { reason -> if (meeting.pendingFileEnd == null) meeting.pendingFileEnd = reason.name.lowercase() },
                    canReceive = { receivingOwner?.canAcceptPublicFrame() == true },
                    isCurrent = { running && meeting.approvalCurrent && meeting.admission.active &&
                        meeting.closingAt == null && meetings.any { it === meeting } })
            }
            val rendezvous = Rendezvous(admission.session, socket, clock,
                deliver = { channel, message ->
                    // Nothing more is taken from a call the BBS is closing: its friend has gone, or another call replaced it.
                    if (meeting.closingAt == null) {
                        ModemTrafficMeter.noteRx()
                        if (channel == ReliableLink.BULK) host.receiveBulk(admission.fingerprint, message) else host.receive(admission.fingerprint, message)
                    }
                },
                signal = { packet -> publish(listOf(desk.sendAfter(admission, packet))) },
                allowLoopback = allowLoopback, selectedFiles = policy,
                publicFiles = publicPolicy, onHealth = transportHealthSink())
            meeting = Meeting(admission, socket, rendezvous, filePolicy, binding)
            if (publicPolicy != null) publicMeetings += rendezvous
            meetings += meeting
            // Gathered on its own thread so no other call or chat waits for a slow STUN server.
            Thread({ meeting.own = try { candidates(socket) } catch (_: Exception) { emptyList() } }, "goldenage-bbs-addresses")
                .apply { isDaemon = true; start() }
        } catch (failure: Throwable) {
            fun cleanup(action: () -> Unit) { try { action() } catch (next: Throwable) {
                if (next !== failure) failure.addSuppressed(next)
            } }
            cleanup { socket.close() }
            cleanup { admission.session.close() }
            cleanup { desk.release(admission) }
            throw failure
        }
    }

    /** One turn for a meeting: its relay signals, its socket, joining the host once connected, ending when it ends. */
    private fun service(m: Meeting): Boolean = callOperation(m, false) { serviceOwned(m) }

    private fun serviceOwned(m: Meeting): Boolean {
        var busy = false
        if (m.selectedAttempted) {
            while (selectedRemaining > 0) {
                val signal = m.admission.pollSignal() ?: break
                if (signal.selected) {
                    selectedRemaining--
                    if (currentSelected(m) && signal.poolOwner === m.binding?.owner && matches(m.binding, signal.origin))
                        selectedOperation(m, Unit) { m.rendezvous.onSelectedSignal(signal.packet, checkNotNull(signal.origin)) }
                } else m.rendezvous.onSignal(signal.packet)
                busy = true
                if (m.callFailure != null) break
            }
            // Once the actor-wide inner budget is spent, selected entries remain unpolled; legacy still progresses.
            if (m.callFailure == null) while (true) {
                val legacy = m.admission.poll() ?: break
                m.rendezvous.onSignal(legacy)
                busy = true
            }
            selectedOperation(m, Unit) { m.rendezvous.pumpSelected() }
            reconcileFileEnd(m)
            if (m.callFailure != null) { end(m, dropped = m.joined); return true }
        }
        if (!m.started) {
            // The friend's addresses wait in the admission's inbox until this side's are ready.
            m.rendezvous.start(m.own ?: return busy)
            m.started = true
        }
        if (!m.selectedAttempted)
            while (true) { val packet = m.admission.poll() ?: break; m.rendezvous.onSignal(packet); busy = true }
        // What this friend's socket holds, up to a bound per turn, so an upload is never held to a few datagrams per turn and
        // one friend's flood never starves the others (baseline 548).
        if (m.rendezvous.drain(MAX_DATAGRAMS_PER_TURN) > 0) busy = true
        // The BBS ended this call with its reason (Kick, time up, Pause...): the link stays up until that last word is
        // acknowledged, or GOODBYE_MS at most, so the friend is told why instead of hearing a link fall silent (baseline 548;
        // a reason sent and then cut off with its link was the failure in SPIGOT-334 and Netcode for GameObjects #3786).
        m.closingAt?.let { at ->
            val done = m.rendezvous.chatSettled || m.rendezvous.state == Rendezvous.State.ENDED || clock() - at >= GOODBYE_MS
            if (done) end(m, dropped = false)
            return busy || done
        }
        val state = m.rendezvous.state
        if (!m.joined && (state == Rendezvous.State.DIRECT || state == Rendezvous.State.SLOW_LANE)) {
            m.joined = true
            m.slowFileMode = m.selectedAttempted && state == Rendezvous.State.SLOW_LANE
            val channel = object : BbsHost.Channel {
                override fun send(message: ByteArray) = callOperation(m, false) {
                    ModemTrafficMeter.noteTx()
                    m.rendezvous.send(ReliableLink.CHAT, message)
                }
                override fun sendBulk(message: ByteArray) = callOperation(m, false) {
                    ModemTrafficMeter.noteTx()
                    m.rendezvous.send(ReliableLink.BULK, message)
                }
                override val publicStreamFiles get() = publicFileRoute != null
                override val relayFileControlOnly get() = m.slowFileMode
                override val relayFileLimit get() = (if (m.slowFileMode)
                    selectedOperation<Long?>(m, null) { m.rendezvous.relayFileLimit } else null).also { m.observedFileLimit = it }
                override fun sendFileControl(message: ByteArray) = selectedOperation(m, false) {
                    ModemTrafficMeter.noteTx()
                    m.rendezvous.sendFileControl(message)
                }
                override fun sendFileBulk(message: ByteArray) = selectedOperation(m, false) {
                    ModemTrafficMeter.noteTx()
                    m.rendezvous.sendFileBulk(message)
                }
                override val canSendFiles get() = m.rendezvous.state == Rendezvous.State.DIRECT
                // Closed once its goodbye has gone (above); a reason queued just before is not cut off with the link.
                override fun close() { if (m.closingAt == null) m.closingAt = clock() }
            }
            m.channel = channel // host.join sends WELCOME synchronously; file callbacks require this exact owner.
            if (!host.join(m.admission.fingerprint, m.admission.name, channel)) { end(m, dropped = false); return true }
            reconcileFileEnd(m)
            busy = true
        }
        if (m.rendezvous.state == Rendezvous.State.ENDED) { end(m, dropped = m.joined); busy = true }
        return busy
    }

    private fun matches(binding: SelectedBinding?, origin: RelayPool.Origin?): Boolean = binding != null && origin != null &&
        origin.relay.toASCIIString() == binding.handle.relay.toASCIIString() && origin.generation == binding.handle.generation

    private fun currentSelected(m: Meeting): Boolean {
        val binding = m.binding ?: return false
        return running && m.approvalCurrent && m.closingAt == null && m.admission.active && meetings.any { it === m } &&
            pool === binding.pool && poolOwner === binding.owner && binding.pool.selectedHandle() === binding.handle
    }

    private fun currentFileRoute(m: Meeting): Boolean = if (publicFileRoute == null) currentSelected(m) else
        running && m.approvalCurrent && m.closingAt == null && m.admission.active &&
            meetings.any { it === m } && m.rendezvous.publicFilesReady

    /** Nonmutating observations: admit() could erase the record Host.tick needs for its time-up BYE. */
    private fun reconcileApprovals() {
        val opted = meetings.filter { it.selectedAttempted && it.approvalCurrent }
        if (opted.isEmpty()) return
        val devices = state.trust.devices().associateBy { it.fingerprint }
        for (m in opted) {
            val fingerprint = m.admission.fingerprint
            val device = devices[com.goldenageretro.peer.relay.NostrEvent.hex(fingerprint)]
            if (device == null || device.length == null || device.blocked || device.paused || state.trust.isBlocked(fingerprint) ||
                state.trust.refusesRedial(fingerprint) || state.trust.approvalOver(fingerprint) || m.closingAt != null || !m.admission.active) {
                m.approvalCurrent = false
                m.channel?.let { host.fileRouteEnded(m.admission.fingerprint, it, "approval-ended") }
            }
        }
    }

    private fun reconcileFileEnd(m: Meeting) {
        if (!m.slowFileMode || m.fileEndReported) return
        if (publicFileRoute == null && m.binding == null && m.pendingFileEnd == null) m.pendingFileEnd = "relay-unavailable"
        val reason = m.pendingFileEnd ?: return
        val channel = m.channel ?: return
        m.fileEndReported = true
        host.fileRouteEnded(m.admission.fingerprint, channel, reason)
    }

    private inline fun <T> selectedOperation(m: Meeting, refused: T, action: () -> T): T = try { action() } catch (failure: Exception) {
        if (!m.selectedAttempted) throw failure
        if (m.rendezvous.state == Rendezvous.State.ENDED || m.admission.session.closed) {
            retainCallFailure(m, failure)
            refused
        } else if (m.rendezvous.fileEnd != null) {
            selectedFailure = failure
            val priorFile = m.fileFailure
            if (priorFile == null) m.fileFailure = failure
            else if (priorFile !== failure) priorFile.addSuppressed(failure)
            if (m.pendingFileEnd == null) m.pendingFileEnd = checkNotNull(m.rendezvous.fileEnd).name.lowercase()
            refused
        } else throw failure
    }

    private inline fun <T> callOperation(m: Meeting, refused: T, action: () -> T): T = try { action() } catch (failure: Exception) {
        if (!m.selectedAttempted || (m.rendezvous.state != Rendezvous.State.ENDED && !m.admission.session.closed)) throw failure
        retainCallFailure(m, failure)
        refused // Channel callbacks defer removal until host.pump has returned.
    }

    private fun retainCallFailure(m: Meeting, failure: Exception) {
        selectedFailure = failure
        val priorCall = m.callFailure
        if (priorCall == null) m.callFailure = failure else if (priorCall !== failure) priorCall.addSuppressed(failure)
    }

    private fun offerSelected(record: SelectedInbound) {
        repeat(4) {
            val count = selectedCount.get()
            if (count >= SELECTED_CAPACITY) { droppedSelected(); return }
            if (selectedCount.compareAndSet(count, count + 1)) {
                try { selectedInbox.add(record) } catch (failure: Throwable) { selectedCount.decrementAndGet(); throw failure }
                return
            }
        }
        droppedSelected()
    }

    private fun droppedSelected() {
        repeat(4) {
            val count = selectedDropped.get()
            if (count == Long.MAX_VALUE || selectedDropped.compareAndSet(count, count + 1)) return
        }
    }

    private fun drainSelected(): Boolean {
        var moved = false
        repeat(SELECTED_PER_TURN) {
            val record = selectedInbox.poll() ?: return moved
            selectedCount.decrementAndGet()
            moved = true
            val live = meetings.firstOrNull { currentSelected(it) && it.binding?.owner === record.owner && matches(it.binding, record.origin) }
            if (live != null) desk.receiveSelected(record.sealed, record.origin, record.owner)
        }
        return moved
    }

    private fun clearSelected() { while (selectedInbox.poll() != null) selectedCount.decrementAndGet() }

    private fun end(m: Meeting, dropped: Boolean) {
        // Remove identity first. Every owned cleanup is attempted even if a callback throws.
        if (!meetings.remove(m)) return
        m.approvalCurrent = false
        var failure: Exception? = m.callFailure
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Exception) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        cleanup { if (dropped && host.connected().any { it.channel === m.channel }) host.dropped(m.admission.fingerprint) }
        cleanup { m.rendezvous.end() }
        if (m.rendezvous.publicFilesRetired) publicMeetings.remove(m.rendezvous)
        cleanup { m.socket.close() }
        cleanup { desk.release(m.admission) }
        // An already observed shared-crypto failure belongs to this call, not unrelated friends.
        if (m.callFailure == null) failure?.let { throw it }
    }

    private fun shutDown() {
        poolOwner = null
        clearSelected()
        var failure: Exception? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Exception) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        cleanup { host.turnOff() }
        cleanup { host.detachRelayReceiving() }
        cleanup { receivingOwner?.detachActor() }
        cleanup { desk.turnOff() }
        meetings.toList().forEach { m -> cleanup { end(m, dropped = false) } }
        cleanup { pool?.close() }
        pool = null
        clearSelected()
        cleanup { persistQuietly() }
        failure?.let { throw it }
    }

    /** Pure registry retirement and cancellation; actual storage retirement still gates replacement. */
    private fun detachReceiving(primary: Throwable? = null) {
        var failure = primary
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Throwable) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        cleanup { host.detachRelayReceiving() }
        cleanup { receivingOwner?.detachActor() }
        if (primary == null) failure?.let { throw it }
    }

    /**
     * Turns the BBS off at once (INV-140) without waiting: no new work is admitted, receiving is detached and the
     * worker is told to end. Safe on the main thread (INV-858); [awaitStopped] waits for the worker elsewhere. Every
     * SYSOP call still queued is answered now as off, never left to wait out its time (INV-886).
     */
    fun stop() {
        closeAdmission()
        try {
            waiting.toList().forEach { call ->
                if (call.claim.compareAndSet(false, true)) {
                    waiting.remove(call)
                    call.done.completeExceptionally(BbsOff())
                }
            }
        } finally {
            try { detachReceiving() } finally { worker.interrupt() }
        }
    }

    /**
     * Turning off's first step: no new work is admitted, and a queued call the worker claims from here on is answered
     * as off (INV-898). [stop] then answers every call still queued. Visible to tests, which hold the worker between
     * the two steps.
     */
    internal fun closeAdmission() {
        running = false
    }

    /** Waits up to [millis] for the worker to finish; true once it has. Never call on the main thread (INV-858). */
    fun awaitStopped(millis: Long = CLOSE_WAIT_MS): Boolean {
        if (worker.isAlive) worker.join(millis)
        return !worker.isAlive
    }

    /** True once the worker has finished: nothing of this BBS still runs. */
    val stopped: Boolean get() = !worker.isAlive

    /** Turns the BBS off at once (INV-140) and waits for the worker to finish. */
    override fun close() {
        stop()
        awaitStopped(CLOSE_WAIT_MS)
    }

    val isOn: Boolean get() = running

    companion object {
        const val SUBSCRIPTION = "bbs-in"
        private const val SELECTED_SUBSCRIPTION = "bbs-selected-in"
        private const val SELECTED_CAPACITY = 64
        private const val SELECTED_PER_TURN = 8
        private const val SELECTED_CONTENT_MAX = 2840
        private const val SELECTED_SEALED_MAX = 2130
        const val TICK_MS = 1_000L
        const val IDLE_MS = 10L
        /** The most datagrams one friend's socket gives per turn before the next friend and the BBS's other work. */
        const val MAX_DATAGRAMS_PER_TURN = 256
        /** The longest a closed call's link stays up for its goodbye to be acknowledged (a few resends at 200 ms and more). */
        const val GOODBYE_MS = 2_000L
        const val ANNOUNCEMENT_TTL_S = 600L
        const val ACTION_WAIT_S = 10L
        const val CLOSE_WAIT_MS = 5_000L
    }
}
