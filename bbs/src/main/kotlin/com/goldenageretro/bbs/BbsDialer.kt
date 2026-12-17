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
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.PublicFileRoute
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.net.NetworkWatch
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Calling a friend's BBS (IMPLEMENTATION-BASELINE-79): finds its signed announcement on the relays, dials, waits for the
 * SYSOP, meets, and joins as a guest, all on one worker thread. [view] is what the screen shows. One call per dialer;
 * [hangUp] ends it at any stage at once. Nothing of this device is sent before the SYSOP lets it in but its name and the
 * proof of its key (INV-142, INV-291). A number that answered before accepts only that key (INV-290).
 */
class BbsDialer(
    private val identity: IdentityKey,
    private val relays: List<URI>,
    private val myName: String,
    private val book: PhoneBook,
    /**
     * The monotonic clock, in milliseconds, that looking, the call's waits and resends and the meeting run on (baseline 530;
     * INV-222): a clock change never ends a call early nor leaves it looking for ever.
     */
    private val clock: () -> Long,
    private val candidates: (DatagramSocket) -> List<InetSocketAddress>,
    private val openSocket: () -> DatagramSocket = { DatagramSocket() },
    private val allowLoopback: Boolean = false,
    private val poolSettings: RelayPool.Settings = RelayPool.Settings(),
    private val lookMs: Long = 20_000,
    /** Where downloads are saved, checked and never overwriting (baseline 90); none, no downloads. */
    downloads: FileInbox? = null,
    /** The wall clock, only for relay event times and an announcement's validity, which other devices set by theirs. */
    private val wall: () -> Long = clock,
    private val selectedEndpoint: RelayFileCapability.Endpoint? = null,
    /** Legacy DIRECT receiving is independent of the fixed selected-only receiving capability. */
    directDownloads: FileInbox? = downloads,
    private val publicFileRoute: (() -> PublicFileRoute)? = null,
    private val onTransportHealth: ((Rendezvous.Health, List<RelayPool.Health>) -> Unit)? = null,
) : AutoCloseable {
    enum class Status { LOOKING, NOT_FOUND, WAITING, CONNECTING, CONNECTED, FULL, DECLINED, UNAVAILABLE, NOT_THE_SAME_BBS, ENDED }

    data class View(val number: String, val status: Status, val bbsName: String = "", val welcome: String = "",
        val chat: List<BbsGuest.ChatLine> = emptyList(), val endReason: String? = null,
        /** While waiting: the SYSOP's greeting, once whole and checked; played only when chosen (INV-212). */
        val greeting: ByteArray? = null,
        /** This call's one message: sent, and the BBS's answer once it comes (KEPT, OFF, REFUSED, FULL). */
        val messageSent: Boolean = false, val messageResult: VoiceMail.Result? = null,
        /** Connected: the boards this friend may see, and the posts of those read (baseline 86). */
        val boards: List<BbsGuest.Board> = emptyList(), val posts: Map<String, List<BbsGuest.Post>> = emptyMap(),
        /** Connected: the file areas this friend may see, the files of those listed, the download under way, what was
         * saved, how many could not be, and the BBS's refusals ("needs-direct", "busy", "gone"...) (baseline 90). */
        val areas: List<BbsGuest.Area> = emptyList(), val files: Map<String, List<BbsGuest.RemoteFile>> = emptyMap(),
        val downloading: BbsGuest.Progress? = null, val saved: List<String> = emptyList(), val notSaved: Int = 0,
        val refusals: List<String> = emptyList(),
        /** The upload under way, the names the BBS kept, and how many it did not (baseline 91). */
        val sending: BbsGuest.Sending? = null, val sent: List<String> = emptyList(), val notSent: Int = 0,
        val sentRevision: Long = 0, val savedRevision: Long = 0,
        /** False while this device has no network; once the call is over, as it was when it ended (QA-09.16). */
        val network: Boolean = true,
        val relayFileRoute: RelayFileRoute = RelayFileRoute.LEGACY, val relayFileLimit: Long? = null,
        val relayFileRefusal: String? = null, val relayFileDispositions: Map<String, RelayFileDisposition> = emptyMap(),
        val relayMetadataRefreshRefusal: SessionProtocol.FileMetadataRefusal? = null,
        val relayMetadataRefreshTimeout: RelayFileMetadataTimeout? = null, val effectiveLane: Rendezvous.State? = null,
        val relayFileWorkPending: Boolean = false, val pickedUploadRefusal: String? = null,
        val relayFileResumeSupported: Boolean = false) {
        /** Why the call ended, when the screen has more to say than its status ([endingOf]); null otherwise. */
        val ending: Ending? get() = endingOf(endReason)
    }

    /**
     * Why a call ended, each said in its own words on the screen (IMPLEMENTATION-BASELINE-548; BBS-CONNECTION-CONTRACT.md §6):
     * the friend's time ran out ("Your time on this BBS is up"), the SYSOP kicked them, the BBS closed the call (off, pause,
     * remove or block, which the caller is not told apart), or this device's network dropped or changed (QA-09.16).
     */
    enum class Ending { TIME_UP, KICKED, CLOSED, NETWORK }

    @Volatile var view: View = View("", Status.LOOKING)
        private set

    sealed class PickedUploadCheck {
        object Direct : PickedUploadCheck()
        class Selected(val ticket: PickedUploadTicket) : PickedUploadCheck() { val maxFileBytes: Long get() = ticket.limit }
        class Refused(val reason: String) : PickedUploadCheck()
    }
    /** Live, one-shot authority. Its constructor and fields are inaccessible to Android callers. */
    class PickedUploadTicket internal constructor(
        internal val owner: BbsDialer, internal val call: Any, internal val rendezvous: Any,
        internal val binding: Any, internal val limit: Long, internal val area: String,
        internal val name: String, internal val size: Long,
    ) { internal val submitted = AtomicBoolean() }

    private class PickedQuery<T : Any>(val inspect: () -> T) {
        val done = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        @Volatile var answer: T? = null
        @Volatile var failure: Exception? = null
        fun cancel() { cancelled.set(true); done.countDown() }
    }
    private val pickedQuery = AtomicReference<PickedQuery<*>?>()

    private class SelectedBinding(val pool: RelayPool, val owner: Any, val handle: RelayPool.SelectedHandle)
    private class SelectedInbound(bytes: ByteArray, val origin: RelayPool.Origin, val owner: Any) {
        val sealed = bytes.copyOf()
    }
    @Volatile private var poolOwner: Any? = null
    private val selectedInbox = ConcurrentLinkedQueue<SelectedInbound>()
    private val selectedCount = AtomicInteger()
    private val selectedDropped = AtomicLong()
    private var selectedRemaining = 0
    private var selectedBinding: SelectedBinding? = null
    private val filePolicy = selectedEndpoint != null || publicFileRoute != null
    private var pendingAreas = false
    private var pendingListing: String? = null
    private var slowFileMode = false
    private var pendingFileEnd: String? = null
    private var fileEndReported = false
    private var selectedFailure: Exception? = null
    private var callFailure: Exception? = null
    private var meetingSession: Session? = null

    private val announcements = ConcurrentLinkedQueue<NostrEvent>()
    private val replies = ConcurrentLinkedQueue<ByteArray>()
    private val actions = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var considered = 0
    @Volatile private var running = false
    @Volatile private var online = true
    /** When this device's network was last lost, regained or moved, on [clock]; null when it has not changed. */
    @Volatile private var networkChangedAt: Long? = null
    private var pool: RelayPool? = null
    private var worker: Thread? = null
    private val relayKey = Bip340.newSecretKey()

    private var number = ""
    private var call: BbsCall? = null
    private var valid: Announcement.Check.Valid? = null
    private var pinned = false
    private var socket: DatagramSocket? = null
    private var rendezvous: Rendezvous? = null
    @Volatile private var own: List<InetSocketAddress>? = null
    private var met = false
    /** Datagrams taken from the call's socket this turn; any at all and the loop goes round again at once. */
    private var heard = 0
    private val receivingOwner = if (filePolicy) RelayReceiveOwner(RelayReceiveOwner.Role.CALLER, clock, publicFileRoute != null) else null
    private val receivingChannel = Any()
    private val receivingState = AtomicReference(if (receivingOwner == null) BbsReceivingTargetState.UNAVAILABLE else BbsReceivingTargetState.PREPARING)
    @Volatile private var receivingInbox: FileInbox? = null
    private var receivingLease: RelayReceiveOwner.TargetLease? = initialiseReceiving(downloads)
    private val guest = (if (!filePolicy) BbsGuest(directDownloads) else BbsGuest(directDownloads, clock)).also { value ->
        if (publicFileRoute != null) value.enablePublicStream()
        if (filePolicy) value.requireAsyncReceiving(receivingOwner, receivingChannel)
        val inbox = receivingInbox; val lease = receivingLease
        if (inbox != null && lease != null) value.attachReceivingTarget(inbox, lease)
    }
    val receivingTargetState: BbsReceivingTargetState get() {
        val owner = receivingOwner ?: return BbsReceivingTargetState.UNAVAILABLE
        val retired = owner.retirement()
        return when {
            retired.quarantined -> BbsReceivingTargetState.UNKNOWN
            retired.workerFinalized -> BbsReceivingTargetState.REVOKED
            receivingInbox?.relayTargetIdentity() == null && receivingState.get() == BbsReceivingTargetState.ATTACHED -> BbsReceivingTargetState.REVOKED
            else -> receivingState.get()
        }
    }
    val receivingRetirement: BbsReceivingRetirement get() {
        val storage = receivingOwner?.retirement()?.receivingSnapshot()
            ?: BbsReceivingRetirement(false, true, true, true, false)
        val networkEnded = rendezvous?.publicFilesRetired != false
        return storage.copy(workerThreadEnded = storage.workerThreadEnded && networkEnded)
    }

    private fun initialiseReceiving(inbox: FileInbox?): RelayReceiveOwner.TargetLease? {
        val owner = receivingOwner ?: return null
        if (inbox == null) return null
        check(owner.offerTargetOnce(inbox))
        val outcome = checkNotNull(owner.poll()).outcome
        check(outcome is RelayReceiveOwner.Outcome.TargetPrepared)
        val offered = checkNotNull(owner.takeTarget(outcome.offer))
        val lease = offered.claimRelayReceivingOwner(owner)
        if (lease == null) receivingState.set(BbsReceivingTargetState.UNAVAILABLE)
        else { receivingInbox = offered; receivingState.set(BbsReceivingTargetState.ATTACHED) }
        return lease
    }

    /** One bounded attempt, not target attachment, receiving READY or a saved file. */
    fun offerRelayReceivingTarget(inbox: FileInbox?): Boolean {
        val accepted = receivingOwner?.offerTargetOnce(inbox) ?: false
        if (accepted) receivingState.compareAndSet(BbsReceivingTargetState.PREPARING, BbsReceivingTargetState.OFFERED)
        return accepted
    }
    /** Fixed-snapshot preparation only; callback must retire its own resources before normal return. */
    fun prepareRelayReceivingTargetOnce(prepare: () -> FileInbox?): Boolean =
        receivingOwner?.prepareTargetOnce(prepare) ?: false

    private fun drainReceiving(): Boolean {
        val owner = receivingOwner ?: return false
        owner.expire()
        var moved = false
        var remaining = 8
        while (remaining-- > 0) {
            val event = owner.poll() ?: break
            moved = true
            if (event.handle != null) check(guest.receiveRelayCompletion(event)) { "unowned caller receiving completion" }
            else when (val outcome = event.outcome) {
                is RelayReceiveOwner.Outcome.TargetPrepared -> {
                    val inbox = owner.takeTarget(outcome.offer)
                    val lease = inbox?.claimRelayReceivingOwner(owner)
                    if (inbox != null && lease != null && running && owner.acceptsRelayTargets()) {
                        receivingInbox = inbox; receivingLease = lease
                        guest.attachReceivingTarget(inbox, lease)
                        if (!guest.relayFileControlOnly) guest.downloads = inbox
                        receivingState.set(BbsReceivingTargetState.ATTACHED)
                    } else receivingState.set(BbsReceivingTargetState.UNAVAILABLE)
                }
                RelayReceiveOwner.Outcome.TargetUnavailable -> receivingState.set(BbsReceivingTargetState.UNAVAILABLE)
                is RelayReceiveOwner.Outcome.TargetUnknown -> receivingState.set(BbsReceivingTargetState.UNKNOWN)
                else -> error("unexpected caller target completion")
            }
        }
        return guest.advanceRelayReceiving() || moved
    }

    /** Dials [number] (XXX-XXX-XXXX). */
    fun dial(number: String) {
        check(worker == null) { "one call per dialer" }
        this.number = number
        view = View(number, Status.LOOKING)
        running = true
        val owner = Any()
        poolOwner = owner
        val joined = try { RelayPool(relays, { sub, event ->
            if (sub == ANNOUNCE) {
                // A flooding relay is heard only so far: at most MAX_ANNOUNCEMENTS are ever considered (INV-291).
                if (considered < MAX_ANNOUNCEMENTS) { considered++; announcements += event }
            } else Envelope.sealedOf(event)?.let(replies::add)
        }, poolSettings, selectedEndpoint = selectedEndpoint) }
        catch (failure: Exception) { poolOwner = null; running = false; receivingOwner?.detachActor(); throw failure }
        pool = joined
        try {
            joined.subscribe(ANNOUNCE, mapOf("kinds" to listOf(Announcement.KIND), "#d" to listOf(Announcement.topicOf(number))))
        } catch (failure: Exception) {
            poolOwner = null; running = false
            try { joined.close() } catch (cleanup: Exception) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            pool = null
            clearSelected()
            receivingOwner?.detachActor()
            throw failure
        }
        try { worker = Thread({ loop() }, "goldenage-bbs-call").apply { isDaemon = true; start() } }
        catch (failure: Throwable) { receivingOwner?.detachActor(); throw failure }
    }

    /**
     * While waiting: leaves [audio] as this call's one message (INV-212). Refused here if the check refuses it or a message
     * was already left, so a bad recording never leaves the device; false then.
     */
    fun leaveMessage(audio: ByteArray): Boolean {
        if (VoiceCheck.check(audio) !is VoiceCheck.Result.Accepted) return false
        actions += {
            val c = call
            if (c != null && c.state == BbsCall.State.WAITING && !view.messageSent) {
                c.leaveMessage(audio).forEach(::publish)
                view = view.copy(messageSent = true)
            }
        }
        return true
    }

    /** Asks for a board's posts once connected. */
    fun read(board: String) { actions += { if (view.status == Status.CONNECTED) sendMain(ReliableLink.CHAT, guest.read(board)) } }

    /** Posts [text] on [board] once connected; the BBS cleans and keeps it (INV-145). */
    fun post(board: String, text: String) {
        actions += { if (view.status == Status.CONNECTED) sendMain(ReliableLink.CHAT, guest.post(board, text)) }
    }

    /** Saves this call's downloads into [inbox] from now on: the folder chosen during the call. */
    fun saveTo(inbox: FileInbox) { actions += { guest.downloads = inbox } }

    /** Sends [source] as [name] into [area] once connected; the BBS checks it whole and never replaces anything (INV-315). */
    fun upload(area: String, name: String, source: FileAreas.Source, sha256: ByteArray) {
        actions += { if (view.status == Status.CONNECTED) {
            synchronizeFileMode()
            if (slowFileMode) guest.queueRelayUpload(area, name, source, sha256)
            else sendMain(ReliableLink.CHAT, guest.upload(area, name, source, sha256))
        } }
    }

    /** Off-actor, bounded, source-free admission. Direct retains the original unrestricted path. */
    fun checkPickedUpload(area: String, name: String, size: Long): PickedUploadCheck {
        if (!running) return PickedUploadCheck.Refused("relay-unavailable")
        return pickedInspect<PickedUploadCheck>(PickedUploadCheck.Refused("preparation-busy")) {
            val c = call
            val r = rendezvous
            if (!running || c == null || r == null || view.status != Status.CONNECTED || guest.state != BbsGuest.State.IN)
                PickedUploadCheck.Refused("relay-unavailable")
            else if (r.state == Rendezvous.State.DIRECT) PickedUploadCheck.Direct
            else if (r.state != Rendezvous.State.SLOW_LANE) PickedUploadCheck.Refused("relay-unavailable")
            else if (!filePolicy) PickedUploadCheck.Refused("needs-direct")
            else {
                synchronizeFileMode()
                val binding = activeFileBinding()
                val limit = guest.relayFileLimit
                val reason = if (!currentFileRoute(c) || binding == null || limit == null) "relay-unavailable"
                    else guest.pickedUploadRefusal(area, name, size)
                if (reason != null) PickedUploadCheck.Refused(reason)
                else PickedUploadCheck.Selected(PickedUploadTicket(this, c, r, checkNotNull(binding),
                    checkNotNull(limit), area, name, size))
            }
        }
    }

    fun checkPickedUploadCurrent(ticket: PickedUploadTicket): Boolean =
        pickedInspect(false) { !ticket.submitted.get() && pickedTicketRefusal(ticket) == null }

    /** True means dispatch admitted only. Actor admission/refusal and SAVED remain separate observations. */
    fun submitPickedUpload(ticket: PickedUploadTicket, source: FileAreas.Source, sha: ByteArray): Boolean {
        if (!running || ticket.owner !== this || sha.size != 32 || !ticket.submitted.compareAndSet(false, true)) return false
        val digest = sha.copyOf()
        val bounded = PickedUpload.bounded(source, ticket.size, ticket.limit)
        actions += {
            val reason = pickedTicketRefusal(ticket)
            if (reason != null) view = view.copy(pickedUploadRefusal = reason)
            else {
                val accepted = guest.queueRelayUpload(ticket.area, ticket.name, bounded, digest)
                view = view.copy(pickedUploadRefusal = if (accepted) null else guest.relayFileRefusal ?: "relay-unavailable")
            }
        }
        return true
    }

    private fun pickedTicketRefusal(ticket: PickedUploadTicket): String? {
        if (!running || ticket.owner !== this || call !== ticket.call || rendezvous !== ticket.rendezvous)
            return "call-changed"
        val c = call ?: return "call-changed"
        if (view.status != Status.CONNECTED || guest.state != BbsGuest.State.IN || rendezvous?.state != Rendezvous.State.SLOW_LANE)
            return "relay-unavailable"
        synchronizeFileMode()
        if (activeFileBinding() !== ticket.binding || !currentFileRoute(c) || guest.relayFileLimit != ticket.limit)
            return "relay-unavailable"
        return guest.pickedUploadRefusal(ticket.area, ticket.name, ticket.size)
    }

    private fun <T : Any> pickedInspect(fallback: T, inspect: () -> T): T {
        if (!running || Thread.currentThread() === worker) return fallback
        val query = PickedQuery(inspect)
        if (!pickedQuery.compareAndSet(null, query)) return fallback
        if (!running) {
            query.cancel(); pickedQuery.compareAndSet(query, null)
            return fallback
        }
        actions += {
            try {
                if (!query.cancelled.get()) {
                    val answer = try { query.inspect() } catch (failure: Exception) { query.failure = failure; null }
                    if (!query.cancelled.get()) query.answer = answer
                }
            } finally {
                pickedQuery.compareAndSet(query, null)
                query.done.countDown()
            }
        }
        try {
            if (!query.done.await(2, TimeUnit.SECONDS)) query.cancel()
        } catch (_: InterruptedException) {
            query.cancel(); Thread.currentThread().interrupt()
        }
        if (query.cancelled.get()) return fallback
        query.failure?.let { throw it }
        return query.answer ?: fallback
    }

    private fun cancelPickedQuery() { pickedQuery.getAndSet(null)?.cancel() }

    /** Asks for an area's files once connected. */
    fun listFiles(area: String) { actions += { if (view.status == Status.CONNECTED) {
        synchronizeFileMode()
        if (slowFileMode) {
            if (publicFileRoute != null) {
                // One explicit unsent selection survives an in-flight area refresh; accepted requests are never replayed.
                if (SessionProtocol.transferId(area) != null) pendingListing = area
            } else guest.queueRelayListFiles(area)
        } else sendMain(ReliableLink.CHAT, guest.listFiles(area))
    } } }

    /** Optional metadata is requested explicitly; READY never fetches areas or sources. */
    fun listAreas() { actions += { if (view.status == Status.CONNECTED) {
        synchronizeFileMode()
        if (slowFileMode) {
            if (publicFileRoute != null) { pendingAreas = true; rendezvous?.requestPublicFiles() }
            else guest.queueRelayAreas()
        }
    } } }

    fun refreshFiles(area: String) = listFiles(area)

    /** Asks for a file once connected; it arrives into the download folder, checked, never overwriting (INV-143, INV-5D-09). */
    fun download(file: String) { actions += { if (view.status == Status.CONNECTED) {
        synchronizeFileMode()
        if (slowFileMode) guest.queueRelayDownload(file)
        else if (guest.downloading == null) sendMain(ReliableLink.CHAT, guest.download(file))
    } } }

    /** Sends a chat line once connected; ignored otherwise. */
    fun chat(text: String) { actions += { if (view.status == Status.CONNECTED) sendMain(ReliableLink.CHAT, guest.chat(text)) } }

    /** How many announcements this call has taken from the relays (at most [MAX_ANNOUNCEMENTS]). */
    fun considered(): Int = considered

    /**
     * This device's network was lost, came back or moved (IMPLEMENTATION-BASELINE-541; QA-09.16, AV-10). Told on the network
     * watcher's thread: only noted here; the relays are woken on the call's own thread. A loss ends nothing by itself: a
     * direct link survives a switch that finishes inside its 30 seconds (INV-230, INV-220) and otherwise ends then, saying
     * that the network dropped or changed ([NETWORK]).
     */
    fun networkChanged(event: NetworkWatch.Event) {
        online = event != NetworkWatch.Event.LOST
        networkChangedAt = clock()
        if (event == NetworkWatch.Event.AVAILABLE && running) actions += { pool?.networkChanged() }
    }

    /**
     * Why a call that ended on its own did, when this device's network is to blame: it has none now, or it was lost or moved
     * within the 30 seconds a silent link is given (INV-230). Null otherwise; the screen then says the plain status.
     */
    private fun networkReason(): String? {
        val changed = networkChangedAt
        return if (!online || (changed != null && clock() - changed <= ReliableLink.CONSENT_MS)) NETWORK else null
    }

    /** Ends the call at once, at any stage (INV-291). */
    fun hangUp() = close()

    /** The observer gets relay enums and attempt counters, never URIs or server-supplied problem strings. */
    private fun transportHealthSink(): ((Rendezvous.Health) -> Unit)? = onTransportHealth?.let { observer ->
        { health -> observer(health, pool?.health().orEmpty()) }
    }

    private fun loop() {
        val started = clock()
        var lastTick = 0L
        try {
            while (running) {
                var busy = false
                if (view.network != online) view = view.copy(network = online)
                if (call == null) {
                    while (call == null) { val event = announcements.poll() ?: break; consider(event); busy = true }
                    if (call == null && view.status == Status.LOOKING && clock() - started >= lookMs) { finish(Status.NOT_FOUND, networkReason()); break }
                    if (view.status == Status.NOT_THE_SAME_BBS) break
                }
                val c = call
                if (c != null) {
                    while (true) { val sealed = replies.poll() ?: break; c.receive(sealed)?.let(::publish); busy = true }
                    val now = clock()
                    if (now - lastTick >= TICK_MS) { lastTick = now; c.tick()?.let(::publish); c.voiceTick().forEach(::publish) }
                    if (!filePolicy && !follow(c)) break
                }
                while (true) { val action = actions.poll() ?: break; action(); busy = true }
                if (drainReceiving()) busy = true
                if (filePolicy && c != null && !follow(c)) break
                if (filePolicy && call != null && rendezvous != null) {
                    selectedRemaining = SELECTED_PER_TURN
                    if (drainSelected()) busy = true
                    if (!serviceSelected(checkNotNull(call))) break
                }
                if (heard > 0) { heard = 0; busy = true }
                if (!busy) idle()
            }
        } catch (_: InterruptedException) {
            // Hung up while waiting.
        } finally {
            shutDown()
        }
    }

    /**
     * Nothing came this turn (IMPLEMENTATION-BASELINE-548). Once the call has its socket, the wait is on the socket itself, so
     * it ends the moment a datagram arrives; before that, a plain sleep. Either way at most [IDLE_MS], so actions and the
     * relays' replies wait no longer than they did; every timeout is still measured on [clock].
     */
    private fun idle() {
        val r = rendezvous
        if (met && r != null && r.state != Rendezvous.State.ENDED) { if (callOperation(false) { r.pump(IDLE_MS.toInt()) }) heard++ } else Thread.sleep(IDLE_MS)
    }

    private fun consider(event: NostrEvent) {
        when (val check = Announcement.check(event, number, wall() / 1000, book.pinned(number))) {
            is Announcement.Check.Valid -> {
                valid = check
                val c = BbsCall(identity, check, Announcement.topicOf(number), myName, clock)
                call = c
                pool?.subscribe(REPLY, Envelope.filter(c.replyTag))
                val selectedPool = pool
                val owner = poolOwner
                if (selectedEndpoint != null && selectedPool != null && owner != null) {
                    selectedPool.subscribeFrom(SELECTED_REPLY, Envelope.filter(CallFrame.selectedTag(c.replyTag)), selectedEndpoint.uri) { origin, incoming ->
                        if (running && poolOwner === owner && incoming.content.length <= SELECTED_CONTENT_MAX) {
                            val bytes = Envelope.sealedOf(incoming)
                            if (bytes != null && bytes.size <= SELECTED_SEALED_MAX) offerSelected(SelectedInbound(bytes, origin, owner))
                            else droppedSelected()
                        } else droppedSelected()
                    }
                }
                publish(c.start())
            }
            is Announcement.Check.Refused -> if (check.why == Announcement.Refusal.IDENTITY_CHANGED) finish(Status.NOT_THE_SAME_BBS)
        }
    }

    /** Follows the call's state; false when the call is over. */
    private fun follow(c: BbsCall): Boolean {
        when (c.state) {
            BbsCall.State.DIALING, BbsCall.State.PROVING -> {}
            BbsCall.State.WAITING -> {
                if (!pin(null)) return false
                val greeting = view.greeting ?: c.greeting()
                if (view.status != Status.WAITING || view.greeting !== greeting || view.messageResult != c.messageResult)
                    view = view.copy(status = Status.WAITING, greeting = greeting, messageResult = c.messageResult)
            }
            BbsCall.State.DECLINED -> { if (!pin(null)) return false; finish(Status.DECLINED); return false }
            BbsCall.State.UNAVAILABLE, BbsCall.State.FAILED -> { finish(Status.UNAVAILABLE, networkReason()); return false }
            BbsCall.State.IDENTITY_CHANGED -> { finish(Status.NOT_THE_SAME_BBS); return false }
            BbsCall.State.APPROVED -> { if (!pin(null)) return false; return meet(c) }
        }
        return true
    }

    /** The BBS proved it holds the announced key: the number is remembered with it (pinned on the first answer). */
    private fun pin(name: String?): Boolean {
        if (pinned && name == null) return true
        val fingerprint = valid?.fingerprint ?: return false
        val existingPin = book.pinned(number)
        if (existingPin != null && !existingPin.contentEquals(fingerprint)) {
            finish(Status.NOT_THE_SAME_BBS); running = false; return false
        }
        val saved = try {
            book.answered(number, fingerprint, name)
        } catch (_: Exception) {
            false
        }
        if (!saved) {
            val nowPinned = book.pinned(number)
            if (nowPinned != null && !nowPinned.contentEquals(fingerprint)) {
                finish(Status.NOT_THE_SAME_BBS)
            } else {
                finish(Status.UNAVAILABLE)
            }
            running = false
            return false
        }
        pinned = true
        return true
    }

    private fun meet(c: BbsCall): Boolean = callOperation(false) { meetOwned(c) }

    private fun meetOwned(c: BbsCall): Boolean {
        if (rendezvous == null) {
            val session = c.takeSession() ?: return true
            meetingSession = session // Retain before resume binding, socket creation or policy construction can fail.
            if (publicFileRoute != null) guest.bindResumePeer(SessionProtocol.hex(checkNotNull(valid).fingerprint))
            val s = openSocket()
            socket = s
            val selectedPool = pool
            val owner = poolOwner
            val binding = if (selectedEndpoint != null && selectedPool != null && owner != null)
                selectedPool.selectedHandle()?.let { SelectedBinding(selectedPool, owner, it) } else null
            selectedBinding = binding
            val policy = if (binding == null) null else Rendezvous.SelectedFiles(checkNotNull(selectedEndpoint), binding.handle,
                isCurrent = { currentSelected(c) },
                output = { packet, bulk ->
                    val out = c.sendSelectedAfter(packet)
                    binding.pool.offerSelected(binding.handle, Envelope.event(out.tag, out.sealed, relayKey, wall() / 1000), bulk) ==
                        RelayPool.SelectedOffer.ACCEPTED
                }, bulkMaySend = { binding.pool.bulkReady(binding.handle) },
                maxControlMessageBytes = SessionProtocol.MAX_BYTES,
                maxBulkMessageBytes = SessionProtocol.Bulk.HEADER + SessionProtocol.Bulk.CHUNK,
                deliver = { channel, message ->
                    if (currentSelected(c)) {
                        ModemTrafficMeter.noteRx()
                        synchronizeFileMode()
                        reconcileFileEnd()
                        if (channel == ReliableLink.BULK) guest.receiveFileBulk(message) else guest.receiveFileControl(message)
                    }
                }, onEnded = { reason -> if (pendingFileEnd == null) pendingFileEnd = reason.name.lowercase() })
            val publicPolicy = publicFileRoute?.let { factory ->
                check(selectedEndpoint == null)
                Rendezvous.PublicFiles(factory(), deliver = { channel, message ->
                    if (running && call === c && c.state == BbsCall.State.APPROVED && guest.state != BbsGuest.State.ENDED) {
                        ModemTrafficMeter.noteRx()
                        synchronizeFileMode()
                        reconcileFileEnd()
                        if (channel == ReliableLink.BULK) guest.receiveFileBulk(message) else guest.receiveFileControl(message)
                    }
                }, onEnded = { reason -> if (pendingFileEnd == null) pendingFileEnd = reason.name.lowercase() },
                    canReceive = { receivingOwner?.canAcceptPublicFrame() == true },
                    isCurrent = { running && call === c && c.state == BbsCall.State.APPROVED && guest.state != BbsGuest.State.ENDED })
            }
            rendezvous = Rendezvous(session, s, clock,
                deliver = { channel, message ->
                    ModemTrafficMeter.noteRx()
                    synchronizeFileMode() // SLOW must latch before the first synchronous WELCOME is parsed.
                    if (channel == ReliableLink.BULK) guest.receiveBulk(message) else guest.receive(message)
                }, signal = { packet -> publish(c.sendAfter(packet)) },
                allowLoopback = allowLoopback, selectedFiles = policy,
                publicFiles = publicPolicy, onHealth = transportHealthSink())
            view = view.copy(status = Status.CONNECTING)
            // Gathered off this thread: a slow STUN server never holds up the call.
            Thread({ own = try { candidates(s) } catch (_: Exception) { emptyList() } }, "goldenage-bbs-call-addresses")
                .apply { isDaemon = true; start() }
        }
        val r = checkNotNull(rendezvous)
        if (filePolicy) {
            selectedOperation(Unit) { r.pumpSelected() }
            synchronizeFileMode()
            // Configured calls service unopened AFTERs before candidates; fresh reliable resends recover early main refusal.
            while (true) { val legacy = c.pollAfter() ?: break; r.onSignal(legacy) }
            if (callFailure != null) { finish(Status.ENDED, networkReason()); return false }
        }
        if (!met) { r.start(own ?: return true); met = true }
        while (true) { val packet = c.pollAfter() ?: break; r.onSignal(packet) }
        // Everything the socket holds, up to a bound, so a download is never held to a few datagrams per turn (baseline 548:
        // four per turn and a 20 ms sleep had held a caller to about 150 KB/s).
        heard = r.drain(MAX_DATAGRAMS_PER_TURN)
        // An upload's bytes, as the bulk channel has room (INV-231).
        synchronizeFileMode()
        if (!slowFileMode) guest.pump { bytes ->
            ModemTrafficMeter.noteTx()
            r.send(ReliableLink.BULK, bytes)
        }
        when (guest.state) {
            BbsGuest.State.IN -> {
                if (view.status != Status.CONNECTED && !pin(guest.bbsName)) return false
                view = view.copy(status = Status.CONNECTED, bbsName = guest.bbsName, welcome = guest.welcome, chat = guest.chat.toList(),
                    boards = guest.boards, posts = guest.posts.toMap(), areas = guest.areas, files = guest.files.toMap(),
                    downloading = guest.downloading, saved = guest.downloaded.map { it.name },
                    notSaved = guest.saveFailureRevision,
                    refusals = guest.refusals.toList(), sending = guest.sending, sent = guest.uploaded.toList(),
                    notSent = guest.uploadFailed,
                    sentRevision = guest.sentRevision, savedRevision = guest.savedRevision)
            }
            BbsGuest.State.FULL -> { finish(Status.FULL); return false }
            BbsGuest.State.ENDED -> { finish(Status.ENDED, guest.endReason ?: networkReason()); return false }
            BbsGuest.State.CONNECTING -> {}
        }
        if (r.state == Rendezvous.State.ENDED) { finish(Status.ENDED, guest.endReason ?: networkReason()); return false }
        publishFileView()
        return true
    }

    /**
     * The call's end, shown in one step with its transfers settled (nightly 10-14): a half-received file is deleted and
     * reported in the same view that says the call ended, so nobody reading "ended" sees a file still downloading.
     */
    private fun finish(status: Status, reason: String? = null) {
        ModemTrafficMeter.clearActivity()
        pendingListing = null
        guest.end()
        view = view.copy(status = status, endReason = reason, downloading = null, sending = null,
            notSaved = guest.saveFailureRevision, notSent = guest.uploadFailed)
        publishFileView()
    }

    private fun publish(o: BbsDesk.Outgoing) {
        pool?.publish(Envelope.event(o.tag, o.sealed, relayKey, wall() / 1000))
    }

    private fun sendMain(channel: Int, message: ByteArray): Boolean = rendezvous?.let { r ->
        callOperation(false) {
            ModemTrafficMeter.noteTx()
            r.send(channel, message)
        }
    } ?: false

    private fun currentSelected(c: BbsCall): Boolean {
        val binding = selectedBinding ?: return false
        return running && call === c && c.state == BbsCall.State.APPROVED && pool === binding.pool &&
            poolOwner === binding.owner && binding.pool.selectedHandle() === binding.handle &&
            rendezvous?.state != Rendezvous.State.ENDED && guest.state != BbsGuest.State.ENDED
    }

    private fun activeFileBinding(): Any? = if (publicFileRoute != null) rendezvous?.publicFileBinding else selectedBinding

    private fun currentFileRoute(c: BbsCall): Boolean = if (publicFileRoute == null) currentSelected(c) else
        running && call === c && c.state == BbsCall.State.APPROVED && guest.state != BbsGuest.State.ENDED &&
            rendezvous?.publicFilesReady == true

    private fun synchronizeFileMode() {
        if (!filePolicy) return
        val r = rendezvous ?: return
        if (r.state == Rendezvous.State.SLOW_LANE && !slowFileMode) {
            slowFileMode = true
            guest.waitForRelayFiles()
            if (publicFileRoute == null && selectedBinding == null && pendingFileEnd == null) pendingFileEnd = "relay-unavailable"
        }
        if (slowFileMode) {
            val limit = selectedOperation<Long?>(null) { r.relayFileLimit }
            reconcileFileEnd() // Preserve the original pending reason before the capability setter observes null.
            guest.relayFileLimit = limit
        }
    }

    private fun reconcileFileEnd() {
        if (!slowFileMode || fileEndReported) return
        val reason = pendingFileEnd ?: return
        fileEndReported = true
        pendingListing = null
        guest.fileRouteEnded(reason)
    }

    private fun publishFileView() {
        if (!filePolicy) return
        val metadataTimeout = guest.relayMetadataRefreshTimeout
        val workPending = guest.relayFileWorkPending // Maintain on the actor before copying terminal state/dispositions.
        view = view.copy(relayFileRoute = guest.relayFileRoute, relayFileLimit = guest.relayFileLimit,
            relayFileResumeSupported = guest.relayFileResumeSupported,
            relayFileRefusal = guest.relayFileRefusal ?: pendingFileEnd.takeIf { guest.relayFileRoute == RelayFileRoute.ENDED },
            relayFileDispositions = guest.relayFileDispositions.toMap(),
            relayMetadataRefreshRefusal = guest.relayMetadataRefreshRefusal,
            relayMetadataRefreshTimeout = metadataTimeout, effectiveLane = rendezvous?.state,
            relayFileWorkPending = workPending)
    }

    private fun drainMeetingSignals(c: BbsCall) {
        val r = rendezvous ?: return
        while (selectedRemaining > 0) {
            val entry = c.pollSignal() ?: break
            synchronizeFileMode()
            if (!entry.selected) callOperation(Unit) { r.onSignal(entry.packet) }
            else {
                selectedRemaining--
                val binding = selectedBinding
                val origin = entry.origin
                if (currentSelected(c) && binding != null && origin != null && entry.poolOwner === binding.owner &&
                    origin.relay.toASCIIString() == binding.handle.relay.toASCIIString() && origin.generation == binding.handle.generation)
                    selectedOperation(Unit) { r.onSelectedSignal(entry.packet, origin) }
            }
            if (callFailure != null) return
        }
        // Do not poll and discard an over-budget selected packet. Legacy-only polling preserves main progress.
        while (true) {
            val legacy = c.pollAfter() ?: return
            synchronizeFileMode()
            callOperation(Unit) { r.onSignal(legacy) }
            if (callFailure != null) return
        }
    }

    private fun serviceSelected(c: BbsCall): Boolean {
        drainMeetingSignals(c)
        val r = rendezvous ?: return true
        selectedOperation(Unit) { r.pumpSelected() }
        synchronizeFileMode()
        reconcileFileEnd()
        if (callFailure != null) { finish(Status.ENDED, networkReason()); return false }
        if (slowFileMode && met) {
            if (pendingAreas && r.publicFilesReady && guest.queueRelayAreas()) pendingAreas = false
            pendingListing?.let { area ->
                if (r.publicFilesReady && guest.queueRelayListFiles(area)) pendingListing = null
            }
            guest.pumpRelayControl { selectedOperation(false) { r.sendFileControl(it) } }
            reconcileFileEnd()
            guest.pump { selectedOperation(false) { r.sendFileBulk(it) } }
        }
        publishFileView()
        return true
    }

    private inline fun <T> selectedOperation(refused: T, action: () -> T): T = try { action() } catch (failure: Exception) {
        val r = rendezvous
        if (!filePolicy || r == null) throw failure
        if (r.state == Rendezvous.State.ENDED || meetingSession?.closed == true) {
            retainCallFailure(failure); refused
        } else if (r.fileEnd != null) {
            val priorSelected = selectedFailure
            if (priorSelected == null) selectedFailure = failure
            else if (priorSelected !== failure) priorSelected.addSuppressed(failure)
            if (pendingFileEnd == null) pendingFileEnd = checkNotNull(r.fileEnd).name.lowercase()
            refused
        } else throw failure
    }

    private inline fun <T> callOperation(refused: T, action: () -> T): T = try { action() } catch (failure: Exception) {
        if (!filePolicy || (rendezvous?.state != Rendezvous.State.ENDED && meetingSession?.closed != true)) throw failure
        retainCallFailure(failure)
        finish(Status.ENDED, networkReason())
        refused
    }

    private fun retainCallFailure(failure: Exception) {
        val priorCall = callFailure
        if (priorCall == null) callFailure = failure else if (priorCall !== failure) priorCall.addSuppressed(failure)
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
            val c = call
            val binding = selectedBinding
            if (c != null && binding != null && currentSelected(c) && record.owner === binding.owner &&
                record.origin.relay.toASCIIString() == binding.handle.relay.toASCIIString() && record.origin.generation == binding.handle.generation)
                c.receiveSelected(record.sealed, record.origin, record.owner)
        }
        return moved
    }

    private fun clearSelected() { while (selectedInbox.poll() != null) selectedCount.decrementAndGet() }

    private fun shutDown() {
        pendingListing = null
        running = false
        cancelPickedQuery()
        receivingOwner?.detachActor()
        poolOwner = null
        clearSelected()
        var failure: Exception? = callFailure
        fun cleanup(action: () -> Unit) {
            try { action() } catch (next: Exception) {
                val before = failure
                if (before == null) failure = next else if (before !== next) before.addSuppressed(next)
            }
        }
        val r = rendezvous
        cleanup {
            if (r != null && guest.state == BbsGuest.State.IN && r.state != Rendezvous.State.ENDED) {
                r.send(ReliableLink.CHAT, guest.leave())
                repeat(LEAVE_PUMPS) { r.pump(LEAVE_PUMP_MS) }
            }
        }
        cleanup { call?.close() }
        cleanup { rendezvous?.end() }
        cleanup { meetingSession?.close() }
        cleanup { socket?.close() }
        cleanup { pool?.close() }
        pool = null
        clearSelected()
        cleanup {
            guest.end()
            view = view.copy(downloading = null, sending = null,
                notSaved = guest.saveFailureRevision, notSent = guest.uploadFailed)
            if (view.status in setOf(Status.LOOKING, Status.WAITING, Status.CONNECTING, Status.CONNECTED)) finish(Status.ENDED)
            publishFileView()
        }
        if (callFailure == null) failure?.let { throw it }
    }

    override fun close() {
        running = false
        cancelPickedQuery()
        receivingOwner?.detachActor()
        worker?.let { it.interrupt(); if (it.isAlive && it != Thread.currentThread()) it.join(CLOSE_WAIT_MS) }
    }

    companion object {
        /** [View.endReason] of a call that ended because this device's network dropped or changed (QA-09.16). */
        const val NETWORK = "network"

        /**
         * The [Ending] an end reason names: every reason the BBS gives ([BbsGuest.REASONS]) and [NETWORK]; null for none or
         * one this version does not know, so the plain status is said and nothing is guessed.
         */
        fun endingOf(reason: String?): Ending? = when (reason) {
            BbsGuest.TIME_UP -> Ending.TIME_UP
            BbsGuest.KICKED -> Ending.KICKED
            BbsGuest.CLOSED -> Ending.CLOSED
            NETWORK -> Ending.NETWORK
            else -> null
        }
        const val MAX_ANNOUNCEMENTS = 32
        private const val LEAVE_PUMPS = 10
        private const val LEAVE_PUMP_MS = 30
        private const val ANNOUNCE = "announce"
        private const val REPLY = "reply"
        private const val SELECTED_REPLY = "reply-selected"
        private const val SELECTED_CAPACITY = 64
        private const val SELECTED_PER_TURN = 8
        private const val SELECTED_CONTENT_MAX = 2840
        private const val SELECTED_SEALED_MAX = 2130
        private const val TICK_MS = 500L
        private const val IDLE_MS = 20L
        /** The most datagrams one turn takes before the loop's other work; well under what the socket's 1 MiB buffer holds. */
        const val MAX_DATAGRAMS_PER_TURN = 256
        private const val CLOSE_WAIT_MS = 3_000L
    }
}
