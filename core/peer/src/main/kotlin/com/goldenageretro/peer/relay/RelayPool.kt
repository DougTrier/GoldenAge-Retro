/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import com.goldenageretro.peer.meet.RelayFileCapability
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Several Nostr relays used together (IMPLEMENTATION-BASELINE-63; INV-219, INV-246, INV-249, INV-250).
 *
 * - **One connection per relay**, each on its own thread; a relay that fails or answers busy (HTTP 429/503) is retried
 *   after an exponential backoff with jitter (so many devices never return in lockstep), capped at [Settings.maxBackoffMs].
 *   The backoff is reset only by a connection that stayed up [Settings.stableMs] — a relay that accepts and drops at once
 *   (flapping) keeps backing off.
 * - **Subscriptions are sent again on every new connection**, so a reconnect never silently ends one; [unsubscribe]
 *   sends CLOSE and forgets it. A temporary server-ended subscription also enters the reconnect/backoff path,
 *   even when the WebSocket itself still answers pings.
 * - **Relays are untrusted:** an event is delivered only when its id is right, its BIP-340 signature is valid and it
 *   matches the subscription's own filter. Only then is its id remembered, so a relay sending a forged copy of a genuine
 *   id first cannot suppress the real event (nostr-tools #560). Remembered ids are bounded ([Settings.seenCapacity]).
 * - **Liveness:** each connection is pinged every [Settings.pingEveryMs]; one silent for [Settings.idleTimeoutMs] is
 *   treated as broken and reconnected.
 * - **Clock:** retry waits and the stable-connection rule run on the monotonic clock only (IMPLEMENTATION-BASELINE-530;
 *   INV-222), so changing the device's clock never stalls a reconnect or resets a backoff.
 * - **Network changes:** when the device's network comes back or moves, [networkChanged] retries waiting relays at once and
 *   replaces connections made on the old network, each relay at most once per [Settings.stableMs] (on the same clock).
 */
class RelayPool(
    relays: List<URI>,
    private val onEvent: (subscription: String, event: NostrEvent) -> Unit,
    private val settings: Settings = Settings(),
    private val connector: (URI) -> WebSocket = { WebSocket.connect(it, settings.connectTimeoutMs, settings.idleTimeoutMs) },
    /** Told each time a relay will be retried: which, after how many failures in a row, and how long it waits (screens, tests). */
    private val onRetry: (relay: URI, failuresInARow: Int, waitMs: Long) -> Unit = { _, _, _ -> },
    /** How a retry waits; null is the real wait (woken early by [close]). Tests pass one that records and returns (INV-265). */
    private val waiter: ((Long) -> Unit)? = null,
    /**
     * The monotonic clock, in milliseconds, that every retry wait and the stable-connection rule are measured on (INV-222):
     * never the wall clock, which the person or the network may set back or forward. Tests pass one they move.
     */
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
    private val selectedEndpoint: RelayFileCapability.Endpoint? = null,
    /** Trusted selected-only test override. Throwing without an owned cleanup outcome is UNKNOWN, never retired. */
    private val selectedConnector: ((URI) -> WebSocket.SelectedConnectResult)? = null,
) : Closeable {
    data class Settings(
        val baseBackoffMs: Long = 1_000,
        val maxBackoffMs: Long = 300_000,
        val stableMs: Long = 30_000,
        val connectTimeoutMs: Int = 10_000,
        val idleTimeoutMs: Int = 60_000,
        val pingEveryMs: Long = 25_000,
        val seenCapacity: Int = 4_096,
        /**
         * CPU time each relay may spend checking signatures, as a token bucket: it refills at [verifyMsPerSecond] and holds
         * at most [verifyBurstMs], so a normal burst (a call's few events) always passes and a flood is held to the refill
         * rate; beyond it events are dropped unchecked (INV-249). Measured in time, not checks: one check costs about 1.5 ms
         * on the PC and over 30 ms on the Odin. A plain per-second budget dropped a genuine call answer on the Odin.
         */
        val verifyMsPerSecond: Long = 100,
        val verifyBurstMs: Long = 500,
    )

    enum class State { CONNECTING, CONNECTED, WAITING, CLOSED }

    data class Status(val relay: URI, val state: State, val attempts: Long, val failuresInARow: Int, val lastProblem: String?)
    /** Untrusted server reports counted for diagnosis only, without URIs, event ids or free-form server text. */
    data class Health(val state: State, val attempts: Long, val refusalReports: Long,
        val rateLimitReports: Long, val subscriptionClosures: Long, val publicationBackoffMs: Long)

    /** Actual configured relay and this pool's non-reused successful connection generation. */
    data class Origin(val relay: URI, val generation: Long)

    enum class SelectedOffer { ACCEPTED, BACKPRESSURE, UNAVAILABLE }
    enum class SelectedLifetime { CONNECTING, LIVE, RETIRING, RETIRED, UNKNOWN }
    enum class SelectedStage { CONNECTOR, CLAIM, SETUP, CONTROL, READER, PINGER, WRITER, RAW_ABORT, WRAPPER, THREAD }
    class SelectedHandle private constructor(val relay: URI, val generation: Long) {
        companion object { internal fun create(relay: URI, generation: Long) = SelectedHandle(relay, generation) }
    }
    data class SelectedStatus(
        val lifetime: SelectedLifetime, val generation: Long?, val stage: SelectedStage?,
        val originalFailure: Throwable?, val cleanupFailure: Throwable?, val quarantined: Boolean,
        val interrupted: Boolean,
        val connectFailure: WebSocket.SelectedConnectResult.Failure? = null,
        val output: RelayWriter.State? = null,
    )
    private class SelectedAttempt(val generation: Long) {
        val settled = CountDownLatch(1)
        @Volatile var cancelled = false
        @Volatile var deadline: Long? = null
        @Volatile var lateReclamationDeadline: Long? = null
        @Volatile var connection: SelectedConnection? = null
        @Volatile var setupComplete = false
        @Volatile var interrupted = false
        @Volatile var returnedSocket: WebSocket? = null
        @Volatile var pendingWriter: RelayWriter? = null
        @Volatile var knownRetirement = false
        @Volatile var failedConnect: WebSocket.SelectedConnectResult.Failure? = null
        @Volatile var view = SelectedStatus(SelectedLifetime.CONNECTING, generation, SelectedStage.CONNECTOR,
            null, null, false, false)
        var original: Throwable? = null
        var cleanup: Throwable? = null
        var stage: SelectedStage = SelectedStage.CONNECTOR
    }
    private class SelectedConnection(
        val socket: WebSocket, val writer: RelayWriter, val generation: Long, val handle: SelectedHandle,
        val pinger: Thread, val attempt: SelectedAttempt,
    ) { val readExited = CountDownLatch(1) }

    private class Subscription(
        val filter: Map<String, Any?>,
        val relay: URI? = null,
        val callback: ((Origin, NostrEvent) -> Unit)? = null,
    ) { val identity = Any() }
    private data class SeenKey(val registration: Any?, val id: String)
    // This lock linearizes selected callbacks with replacement, removal and connection retirement.
    private val admission = Any()
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    private val generations = AtomicLong()
    private val seen = object : LinkedHashMap<SeenKey, Unit>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SeenKey, Unit>?) = size > settings.seenCapacity
    }
    private val random = SecureRandom()
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val wake = lock.newCondition()
    @Volatile private var closed = false

    /** Events refused because their id, signature or filter match was wrong. */
    val refused = AtomicLong()

    /** Events dropped unchecked because their relay had used its signature-check budget for the second. */
    val throttled = AtomicLong()

    /** Total CPU time spent checking signatures, in nanoseconds. */
    val verifyNanos = AtomicLong()

    // Last: creating the relays starts their threads, which use everything above.
    private val relays = relays.also { configured ->
        selectedEndpoint?.let { endpoint ->
            val identity = endpoint.uri.toASCIIString()
            require(configured.count { it.toASCIIString() == identity } == 1) { "selected endpoint is not exactly configured" }
            require(configured.count {
                RelayFileCapability.Endpoint.fromLocalPolicy(it, endpoint.uri.scheme == "ws")?.uri?.toASCIIString() == identity
            } == 1) { "selected endpoint has a configured alias" }
        }
    }.distinct().map { Relay(it) }

    init {
        require(this.relays.isNotEmpty()) { "no relays" }
        this.relays.forEach { it.thread.start() }
    }

    /** How many event ids are remembered for deduplication; never more than [Settings.seenCapacity]. */
    val seenCount: Int get() = synchronized(seen) { seen.size }

    /** Whether this event id was delivered (and is still remembered). */
    fun hasSeen(id: String): Boolean = synchronized(seen) { seen.containsKey(SeenKey(null, id)) }

    fun status(): List<Status> = relays.map { Status(it.uri, it.state, it.attempts.get(), it.retry.failuresInARow, it.lastProblem) }
    fun health(): List<Health> = relays.map {
        Health(it.state, it.attempts.get(), it.refusalReports.get(),
            it.rateLimitReports.get(), it.subscriptionClosures.get(), it.publicationBackoffMs())
    }

    fun subscribe(id: String, filter: Map<String, Any?>) {
        checkRegistrationCaller()
        register(id, Subscription(filter))
    }

    /**
     * Receives only from an exact configured relay. A registration has its own dedup namespace; replacing it never
     * inherits the old registration's remembered ids. The callback must return promptly, as it runs on the relay reader.
     * A configured but disconnected relay is allowed: its REQ is replayed on its next connection, without fallback.
     */
    fun subscribeFrom(id: String, filter: Map<String, Any?>, relay: URI, callback: (Origin, NostrEvent) -> Unit) {
        checkRegistrationCaller()
        require(relays.any { it.uri.toASCIIString() == relay.toASCIIString() }) { "relay is not exactly configured" }
        register(id, Subscription(filter.toMap(), relay, callback))
    }

    private fun checkRegistrationCaller() {
        if (selectedEndpoint != null)
            check(!Thread.holdsLock(admission)) { "selected registration must not await under admission" }
    }

    private data class SelectedReceipt(val owner: SelectedConnection, val receipt: RelayWriter.RequiredTextReceipt)

    /** Required control JSON is prepared outside admission with existing JSON limits and a bounded owned snapshot. */
    private fun prepareSelectedControl(message: List<Any?>): RelayWriter.PreparedRequiredText {
        var items = 0
        var characters = 0L
        fun copy(value: Any?, depth: Int): Any? {
            require(depth <= Json.MAX_DEPTH && ++items <= Json.MAX_ITEMS) { "selected control JSON bounds" }
            return when (value) {
                null, is Boolean, is Int, is Long -> value
                is String -> {
                    characters += value.length
                    require(characters <= RelayWriter.MAX_FRAME_BYTES) { "selected control text too large" }
                    value
                }
                is List<*> -> {
                    val count = value.size
                    require(count in 0..(Json.MAX_ITEMS - items)) { "selected control list too large" }
                    ArrayList<Any?>(count).also { result ->
                        for (index in 0 until count) result.add(copy(value[index], depth + 1))
                    }
                }
                is Map<*, *> -> {
                    val count = value.size
                    require(count in 0..(Json.MAX_ITEMS - items)) { "selected control map too large" }
                    val entries = value.entries.iterator()
                    LinkedHashMap<String, Any?>(count).also { result ->
                        repeat(count) {
                            val entry = entries.next()
                            val key = entry.key as? String ?: throw IllegalArgumentException("selected control key is not text")
                            copy(key, depth + 1)
                            result[key] = copy(entry.value, depth + 1)
                        }
                    }
                }
                else -> throw IllegalArgumentException("unsupported selected control JSON value")
            }
        }
        return RelayWriter.prepareRequiredText(Json.write(copy(message, 0)))
    }

    private fun register(id: String, next: Subscription) {
        val selected = selectedRelay() ?: return registerLegacy(id, next)
        val required = if (next.relay == null || selected.matches(next.relay))
            prepareSelectedControl(listOf("REQ", id, next.filter)) else null
        var closeFailure: IllegalArgumentException? = null
        val close = try { prepareSelectedControl(listOf("CLOSE", id)) }
            catch (problem: IllegalArgumentException) { closeFailure = problem; null }
        val receipts = ArrayList<SelectedReceipt>(2)
        val previous = synchronized(admission) {
            require(subscriptions.size < MAX_SUBSCRIPTIONS || subscriptions.containsKey(id)) { "too many subscriptions" }
            val old = subscriptions[id]
            val closeSelected = old != null && (old.relay != null || next.relay != null) &&
                (old.relay == null || selected.matches(old.relay))
            if (closeSelected && close == null) throw checkNotNull(closeFailure)
            subscriptions[id] = next
            val owner = selected.controlOwner()
            if (owner != null) {
                if (closeSelected) selected.enqueueRequired(owner, checkNotNull(close), receipts)
                if (required != null && selected.controlOwner() === owner) selected.enqueueRequired(owner, required, receipts)
            }
            old
        }
        selected.awaitRequired(receipts)
        // Legacy relays retain their own CLOSE-before-REQ paths. No unselected wire-order repair is implied.
        if (previous != null && (previous.relay != null || next.relay != null))
            relays.filter { !it.selected && (previous.relay == null || it.matches(previous.relay)) }.forEach { it.send(listOf("CLOSE", id)) }
        relays.filter { !it.selected && (next.relay == null || it.matches(next.relay)) }.forEach { it.send(listOf("REQ", id, next.filter)) }
    }

    fun unsubscribe(id: String) {
        checkRegistrationCaller()
        val selected = selectedRelay() ?: return unsubscribeLegacy(id)
        var closeFailure: IllegalArgumentException? = null
        val close = try { prepareSelectedControl(listOf("CLOSE", id)) }
            catch (problem: IllegalArgumentException) { closeFailure = problem; null }
        val receipts = ArrayList<SelectedReceipt>(1)
        val previous = synchronized(admission) {
            val old = subscriptions[id] ?: return@synchronized null
            val closeSelected = old.relay == null || selected.matches(old.relay)
            if (closeSelected && close == null) throw checkNotNull(closeFailure)
            subscriptions.remove(id)
            val owner = selected.controlOwner()
            if (closeSelected && owner != null) selected.enqueueRequired(owner, checkNotNull(close), receipts)
            old
        }
        selected.awaitRequired(receipts)
        previous ?: return
        relays.filter { !it.selected && (previous.relay == null || it.matches(previous.relay)) }.forEach { it.send(listOf("CLOSE", id)) }
    }

    private fun registerLegacy(id: String, next: Subscription) {
        val previous = synchronized(admission) {
            require(subscriptions.size < MAX_SUBSCRIPTIONS || subscriptions.containsKey(id)) { "too many subscriptions" }
            subscriptions.put(id, next)
        }
        if (previous != null && (previous.relay != null || next.relay != null)) {
            relays.filter { previous.relay == null || it.matches(previous.relay) }.forEach { it.send(listOf("CLOSE", id)) }
        }
        relays.filter { next.relay == null || it.matches(next.relay) }.forEach { it.send(listOf("REQ", id, next.filter)) }
    }

    private fun unsubscribeLegacy(id: String) {
        val previous = synchronized(admission) { subscriptions.remove(id) } ?: return
        relays.filter { previous.relay == null || it.matches(previous.relay) }.forEach { it.send(listOf("CLOSE", id)) }
    }

    /** Sends [event] to every connected relay; returns how many it was written to. */
    fun publish(event: NostrEvent): Int = relays.count { it.send(listOf("EVENT", event.toMap())) }

    private fun selectedRelay(): Relay? = relays.firstOrNull { it.selected }

    fun selectedHandle(): SelectedHandle? = synchronized(admission) { selectedRelay()?.liveHandle() }
    fun selectedStatus(): SelectedStatus? = selectedRelay()?.selectedView
    fun bulkReady(handle: SelectedHandle): Boolean = synchronized(admission) {
        selectedRelay()?.readyBulk(handle) == true
    }

    fun offerSelected(handle: SelectedHandle, event: NostrEvent, bulk: Boolean): SelectedOffer {
        val text = try {
            // Local signing need not pass the inbound parser. Bound counts before indexed reads, then encode our snapshot.
            var characters = event.content.length.toLong() + event.id.length + event.pubkey.length + event.sig.length
            if (characters > RelayWriter.MAX_FRAME_BYTES) return SelectedOffer.UNAVAILABLE
            val tags = event.tags
            val count = tags.size
            if (count !in 0..NostrEvent.MAX_TAGS) return SelectedOffer.UNAVAILABLE
            val boundedTags = ArrayList<List<String>>(count)
            for (index in 0 until count) {
                val tag = tags[index]
                val values = tag.size
                if (values !in 0..NostrEvent.MAX_TAG_VALUES) return SelectedOffer.UNAVAILABLE
                val boundedTag = ArrayList<String>(values)
                for (valueIndex in 0 until values) {
                    val value = tag[valueIndex]
                    characters += value.length
                    if (characters > RelayWriter.MAX_FRAME_BYTES) return SelectedOffer.UNAVAILABLE
                    boundedTag.add(value)
                }
                boundedTags.add(boundedTag)
            }
            val fields = event.toMap().toMutableMap()
            fields["tags"] = boundedTags
            Json.write(listOf("EVENT", fields))
        } catch (_: Exception) { return SelectedOffer.UNAVAILABLE }
        return synchronized(admission) {
            val relay = selectedRelay() ?: return@synchronized SelectedOffer.UNAVAILABLE
            relay.offer(handle, text, bulk)
        }
    }

    /** Observe selected resources only; default/unselected whole-pool close is not claimed bounded. */
    fun awaitSelectedRetirement(timeoutMillis: Long = 2_000): SelectedStatus? {
        require(timeoutMillis in 0..4_000)
        return selectedRelay()?.observeRetirement(timeoutMillis)
    }

    override fun close() {
        closed = true
        lock.lock(); try { wake.signalAll() } finally { lock.unlock() }
        // Revoke selected ownership before any legacy close can block. This does not bound unselected close.
        relays.filter { it.selected }.forEach { it.stop() }
        relays.filterNot { it.selected }.forEach { it.stop() }
    }

    /**
     * The device's network came back or moved to another (IMPLEMENTATION-BASELINE-541; QA-09.16, INV-246, INV-250): a relay
     * waiting to retry tries again now, with its backoff started afresh, and a connection made before the change is replaced,
     * because Android ends connections on a network that is no longer the default and one left on it hears nothing
     * (t3code #12608). Each relay acts on this at most once per [Settings.stableMs] ([RetryPolicy.networkChanged]), measured
     * on [elapsed], so a network that flaps never makes a tight loop.
     */
    fun networkChanged() {
        if (closed) return
        relays.filter { it.selected }.forEach { it.networkChanged() }
        relays.filterNot { it.selected }.forEach { it.networkChanged() }
        lock.lock(); try { wake.signalAll() } finally { lock.unlock() }
    }

    /**
     * Waits [ms] on [elapsed] (INV-222, INV-322): a wall clock set back never stretches a retry into hours, nor does one set
     * forward cut it short. The clock is read again at least every [WAIT_SLICE_MS], so the wait follows it. A change of
     * network ([woken]) ends the wait at once (IMPLEMENTATION-BASELINE-541).
     */
    private fun waitMs(ms: Long, woken: () -> Boolean = { false }) {
        val until = elapsed() + ms
        lock.lock()
        try {
            while (!closed && !woken()) {
                val left = until - elapsed()
                if (left <= 0) return
                wake.await(minOf(left, WAIT_SLICE_MS), java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        } finally { lock.unlock() }
    }


    /**
     * Cheapest checks first, the signature (milliseconds of CPU on a handheld) last and within the relay's budget: the id,
     * the filter, whether this id was already delivered (only verified ids are remembered, so a forged copy of a
     * delivered id is dropped either way), then the signature.
     */
    private fun deliver(relay: Relay, socket: WebSocket, generation: Long, subscription: String, raw: Any?) {
        val registration = subscriptions[subscription] ?: return
        // JSON's envelope has been read, but no event parsing/signature/dedup work precedes origin admission.
        if (registration.relay != null && !relay.matches(registration.relay)) return
        val event = (NostrEvent.read(raw) as? NostrEvent.Read.Ok)?.event
        if (event == null || !matches(registration.filter, event)) { refused.incrementAndGet(); return }
        val key = SeenKey(if (registration.relay == null) null else registration.identity, event.id)
        if (synchronized(seen) { seen.containsKey(key) }) return
        if (!relay.mayVerify()) { throttled.incrementAndGet(); return }
        val started = System.nanoTime()
        val valid = event.signatureValid()
        relay.spent(System.nanoTime() - started)
        if (!valid) { refused.incrementAndGet(); return }
        if (registration.relay == null) {
            val fresh = synchronized(seen) { if (seen.containsKey(key)) false else { seen[key] = Unit; true } }
            if (fresh) onEvent(subscription, event)
        } else synchronized(admission) {
            // Verification runs outside this lock. Neither a replaced registration nor a retired socket authorizes it.
            if (closed || subscriptions[subscription] !== registration || !relay.current(socket, generation)) return
            val fresh = synchronized(seen) { if (seen.containsKey(key)) false else { seen[key] = Unit; true } }
            if (fresh) registration.callback!!.invoke(Origin(relay.uri, generation), event)
        }
    }

    private inner class Relay(val uri: URI) {
        val selected = selectedEndpoint?.uri?.toASCIIString() == uri.toASCIIString()
        @Volatile private var selectedCurrent: SelectedConnection? = null
        @Volatile private var selectedAttempt: SelectedAttempt? = null
        @Volatile private var quarantined = false
        @Volatile private var lastBulkEmitterAt: Long? = null
        @Volatile var selectedView = SelectedStatus(SelectedLifetime.CONNECTING, null, SelectedStage.CONNECTOR, null, null, false, false)
            private set
        @Volatile var state = State.WAITING
        @Volatile var lastProblem: String? = null
        val attempts = AtomicLong()
        val refusalReports = AtomicLong()
        val rateLimitReports = AtomicLong()
        val subscriptionClosures = AtomicLong()
        @Volatile private var publishAfter = Long.MIN_VALUE / 2
        private var publicationLimitFailures = 0

        fun publicationBackoffMs(): Long {
            val now = elapsed()
            return if (now >= publishAfter) 0 else (publishAfter - now).coerceAtMost(PUBLICATION_BACKOFF_MAX_MS)
        }

        private fun publicationRateLimited() {
            if (selected) return // The explicitly selected file writer retains its separate admission contract.
            publicationLimitFailures = (publicationLimitFailures + 1).coerceAtMost(31)
            val wait = backoffMs(publicationLimitFailures, PUBLICATION_BACKOFF_BASE_MS,
                PUBLICATION_BACKOFF_MAX_MS, random.nextDouble())
            publishAfter = maxOf(publishAfter, elapsed() + wait)
        }

        private fun validPublicationReport(message: List<*>): Boolean {
            val id = message.getOrNull(1) as? String ?: return false
            return message.size == 4 && id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' }
        }
        @Volatile private var socket: WebSocket? = null
        @Volatile private var generation = 0L

        fun matches(other: URI): Boolean = uri.toASCIIString() == other.toASCIIString()
        fun current(ws: WebSocket, value: Long): Boolean = if (selected) {
            val owner = selectedCurrent
            owner != null && owner.socket === ws && owner.generation == value && value > 0
        } else socket === ws && generation == value && value > 0
        private fun retire() = synchronized(admission) { generation = 0L }
        /** The retry rule and the check budget are decided by [RetryPolicy] and [TokenBucket], tested in virtual time. */
        val retry = RetryPolicy(settings.baseBackoffMs, settings.maxBackoffMs, settings.stableMs) { random.nextDouble() }
        private val bucket = TokenBucket(settings.verifyMsPerSecond, settings.verifyBurstMs, System::nanoTime)

        /** Called only from this relay's own thread: whether the bucket has signature-check time left. */
        fun mayVerify(): Boolean = bucket.mayProceed()

        fun spent(nanos: Long) { bucket.spent(nanos); verifyNanos.addAndGet(nanos) }
        val thread = Thread({ run() }, "relay ${uri.host}").apply { isDaemon = true }

        fun send(message: List<Any?>): Boolean {
            // No queue or replay: ordinary BBS reliability retries through the other available relays.
            // A refused relay's subscriptions and WebSocket pings continue during its publication cooldown.
            if (!selected && message.firstOrNull() == "EVENT" && elapsed() < publishAfter) return false
            val ws = if (selected) synchronized(admission) { selectedCurrent?.socket } ?: return false
                else socket ?: return false
            return try { ws.sendText(Json.write(message)); true } catch (_: Exception) { false }
        }

        fun stop() {
            if (selected) { cancelSelected(); return }
            retire(); socket?.close(); thread.interrupt()
        }

        /** Set by a change of network: the current or next wait ends at once, then it is cleared. */
        @Volatile private var woken = false

        /** See [RelayPool.networkChanged]; called from the owner's thread. */
        fun networkChanged() {
            if (!retry.networkChanged(elapsed())) return
            woken = true
            if (selected) { cancelSelected(); return }
            retire()
            socket?.close()
        }

        // Methods which commit admission/retirement are called under the existing admission monitor.
        fun controlOwner(): SelectedConnection? = selectedCurrent?.takeIf {
            !closed && !quarantined && !it.attempt.cancelled && it.generation == generation &&
                it.socket === socket && it.writer.state().phase == RelayWriter.Phase.OPEN
        }

        /** Called only under admission; the prepared frame has no caller-controlled encoding left to run. */
        fun enqueueRequired(owner: SelectedConnection, prepared: RelayWriter.PreparedRequiredText, receipts: MutableList<SelectedReceipt>) {
            if (selectedCurrent !== owner || owner.generation != generation || owner.attempt.cancelled || closed || quarantined) return
            try { receipts.add(SelectedReceipt(owner, owner.writer.submitRequiredText(prepared))) }
            catch (problem: IOException) { retireRequired(owner, problem) }
        }

        private fun retireRequired(owner: SelectedConnection, problem: IOException) = synchronized(admission) {
            record(owner.attempt, SelectedStage.CONTROL, problem)
            startRetirement(owner.attempt, false) // Exact captured owner; never abort a replacement generation.
        }

        fun awaitRequired(receipts: List<SelectedReceipt>) {
            check(!Thread.holdsLock(admission)) { "selected control completion under admission" }
            for ((owner, receipt) in receipts) {
                try { owner.writer.awaitRequiredText(receipt) }
                catch (problem: IOException) { retireRequired(owner, problem) }
            }
        }

        fun liveHandle(): SelectedHandle? = selectedCurrent?.takeIf {
            it.attempt.setupComplete && !it.attempt.cancelled && !closed && !quarantined &&
                it.writer.state().phase == RelayWriter.Phase.OPEN
        }?.handle

        fun readyBulk(handle: SelectedHandle): Boolean {
            val owner = selectedCurrent ?: return false
            if (owner.handle !== handle || liveHandle() !== handle) return false
            val state = owner.writer.state()
            val previous = lastBulkEmitterAt
            return state.bulkFrames == 0 && RelayWriter.MAX_RETAINED_BYTES - state.retainedUtf8Bytes >= RelayWriter.MAX_FRAME_BYTES &&
                (previous == null || elapsed() - previous >= 1_000)
        }

        fun offer(handle: SelectedHandle, text: String, bulk: Boolean): SelectedOffer {
            val owner = selectedCurrent ?: return SelectedOffer.UNAVAILABLE
            if (owner.handle !== handle || liveHandle() !== handle) return SelectedOffer.UNAVAILABLE
            if (bulk && !readyBulk(handle)) return SelectedOffer.BACKPRESSURE
            return when (if (bulk) owner.writer.bulk(text) else owner.writer.control(text)) {
                RelayWriter.Offer.ACCEPTED -> SelectedOffer.ACCEPTED
                RelayWriter.Offer.BACKPRESSURE -> SelectedOffer.BACKPRESSURE
                else -> SelectedOffer.UNAVAILABLE
            }
        }

        private fun view(attempt: SelectedAttempt, lifetime: SelectedLifetime) {
            val next = SelectedStatus(lifetime, attempt.generation, attempt.stage, attempt.original,
                attempt.cleanup, quarantined, attempt.interrupted, attempt.failedConnect,
                (attempt.connection?.writer ?: attempt.pendingWriter)?.state())
            attempt.view = next
            if (selectedAttempt === attempt) selectedView = next
        }

        private fun unknown(attempt: SelectedAttempt, stage: SelectedStage, problem: Throwable? = null) = synchronized(admission) {
            if (attempt.settled.count == 0L && attempt.view.lifetime == SelectedLifetime.RETIRED && stage != SelectedStage.THREAD)
                return@synchronized
            quarantined = true
            attempt.stage = stage
            if (attempt.cleanup == null) attempt.cleanup = problem
            view(attempt, SelectedLifetime.UNKNOWN)
        }

        private fun beginSelected(): SelectedAttempt? = synchronized(admission) {
            if (closed || quarantined) return@synchronized null
            if (generations.get() == Long.MAX_VALUE) {
                quarantined = true
                selectedView = SelectedStatus(SelectedLifetime.UNKNOWN, null, SelectedStage.CLAIM,
                    IOException("relay generation exhausted"), null, true, false)
                return@synchronized null
            }
            SelectedAttempt(generations.incrementAndGet()).also {
                selectedAttempt = it
                selectedView = it.view
                state = State.CONNECTING
                attempts.incrementAndGet()
            }
        }

        private fun startRetirement(attempt: SelectedAttempt, normal: Boolean) = synchronized(admission) {
            if (attempt.settled.count == 0L) return@synchronized
            val graceful = normal && !attempt.cancelled && !closed && !quarantined
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(if (graceful) 4_000 else 2_000)
            val previous = attempt.deadline
            if (previous == null || deadline - previous < 0) attempt.deadline = deadline
            attempt.cancelled = true
            val owner = attempt.connection
            if (selectedCurrent === owner) { selectedCurrent = null; socket = null; generation = 0L }
            val output = owner?.writer ?: attempt.pendingWriter
            if (graceful) output?.requestClose() else output?.close()
            if (!quarantined) view(attempt, SelectedLifetime.RETIRING)
        }

        private fun cancelSelected() {
            synchronized(admission) {
                val attempt = selectedAttempt
                if (attempt == null) {
                    if (closed) selectedView = SelectedStatus(SelectedLifetime.RETIRED, null, null, null, null, false, false)
                } else startRetirement(attempt, false)
            }
            // No pre-connect abort executor and no claim that interrupt cancels DNS/TLS. The attempt stays owned.
        }

        private fun remaining(attempt: SelectedAttempt): Long =
            ((attempt.lateReclamationDeadline ?: attempt.deadline ?: System.nanoTime()) - System.nanoTime()).coerceAtLeast(0)

        private fun record(attempt: SelectedAttempt, stage: SelectedStage, problem: Throwable?, cleanup: Boolean = false) =
            synchronized(admission) {
                attempt.stage = stage
                if (cleanup) { if (attempt.cleanup == null) attempt.cleanup = problem }
                else if (attempt.original == null) attempt.original = problem
                view(attempt, if (quarantined) SelectedLifetime.UNKNOWN else SelectedLifetime.RETIRING)
            }

        private fun finishSelected(attempt: SelectedAttempt, known: Boolean) = synchronized(admission) {
            val deadline = attempt.deadline
            if (!known || (deadline != null && System.nanoTime() - deadline >= 0)) quarantined = true
            attempt.knownRetirement = known
            if (selectedCurrent === attempt.connection) { selectedCurrent = null; socket = null; generation = 0L }
            view(attempt, if (known) SelectedLifetime.RETIRED else SelectedLifetime.UNKNOWN)
            attempt.settled.countDown()
        }

        private fun pingSelected(owner: SelectedConnection) {
            try {
                while (!closed && !owner.attempt.cancelled && selectedCurrent === owner) {
                    Thread.sleep(settings.pingEveryMs)
                    if (!closed && !owner.attempt.cancelled && selectedCurrent === owner) owner.socket.ping()
                }
            } catch (problem: Exception) {
                if (!owner.attempt.cancelled && !closed) {
                    synchronized(admission) {
                        record(owner.attempt, SelectedStage.PINGER, problem)
                        startRetirement(owner.attempt, false)
                    }
                }
            }
        }

        private fun joinWriter(attempt: SelectedAttempt, writer: RelayWriter): Boolean {
            while (true) {
                val left = remaining(attempt)
                try {
                    if (writer.awaitTermination(minOf(2_000, TimeUnit.NANOSECONDS.toMillis(left)))) return true
                } catch (_: InterruptedException) { attempt.interrupted = true }
                if (remaining(attempt) == 0L) return false
            }
        }

        private fun joinPinger(attempt: SelectedAttempt, pinger: Thread): Boolean {
            while (pinger.isAlive) {
                val left = remaining(attempt)
                if (left <= 0) return false
                try { pinger.join(left / 1_000_000, (left % 1_000_000).toInt()) }
                catch (_: InterruptedException) { attempt.interrupted = true }
            }
            return true
        }

        private fun cleanSelected(owner: SelectedConnection, normal: Boolean): Boolean {
            val attempt = owner.attempt
            attempt.interrupted = Thread.interrupted() || attempt.interrupted
            try {
                owner.readExited.countDown()
                startRetirement(attempt, normal)
                owner.pinger.interrupt()
                record(attempt, SelectedStage.WRITER, null)
                val writerDone = joinWriter(attempt, owner.writer)
                record(attempt, SelectedStage.PINGER, null)
                val pingerDone = joinPinger(attempt, owner.pinger) // Independent cleanup even if writer join failed.
                val raw = owner.writer.state()
                if (!writerDone || !pingerDone || !raw.rawAbortSucceeded) {
                    val stage = if (!writerDone) SelectedStage.WRITER else if (!pingerDone) SelectedStage.PINGER else SelectedStage.RAW_ABORT
                    unknown(attempt, stage, raw.abortFailure ?: IOException("selected retirement unproven"))
                    return false
                }
                record(attempt, SelectedStage.WRAPPER, null)
                // May block inside a provider. External observation can quarantine; this thread remains the owner.
                return when (owner.writer.disposeTransport()) {
                    RelayWriter.Disposal.COMPLETE -> true
                    else -> {
                        unknown(attempt, SelectedStage.WRAPPER,
                            owner.writer.state().disposalFailure ?: IOException("selected wrapper disposal unproven"))
                        false
                    }
                }
            } finally { attempt.interrupted = Thread.interrupted() || attempt.interrupted }
        }

        private fun makeSelected(attempt: SelectedAttempt, ws: WebSocket): SelectedConnection {
            val writer = RelayWriter(ws) { lastBulkEmitterAt = elapsed() }
            attempt.pendingWriter = writer
            lateinit var owner: SelectedConnection
            val pinger = Thread({ pingSelected(owner) }, "selected relay ping ${uri.host}").apply { isDaemon = true }
            owner = SelectedConnection(ws, writer, attempt.generation, SelectedHandle.create(uri, attempt.generation), pinger, attempt)
            attempt.connection = owner
            return owner
        }

        private fun runSelected() {
            var restoreInterrupt = false
            try {
                while (!closed && !quarantined) {
                    val attempt = beginSelected() ?: break
                    val outcome = try {
                        selectedConnector?.invoke(uri) ?: WebSocket.connectSelected(uri, settings.connectTimeoutMs, settings.idleTimeoutMs)
                    } catch (problem: Throwable) {
                        if (problem is InterruptedException) attempt.interrupted = true
                        WebSocket.SelectedConnectResult.Failure(problem, false, false)
                    }
                    if (Thread.interrupted() || attempt.interrupted) {
                        attempt.interrupted = true
                        startRetirement(attempt, false)
                    }
                    var wasConnected = false
                    when (outcome) {
                        is WebSocket.SelectedConnectResult.Failure -> {
                            attempt.failedConnect = outcome // Retains all secondary errors and any failed cleanup owners.
                            record(attempt, SelectedStage.CONNECTOR, outcome.original)
                            synchronized(admission) {
                                if (attempt.cleanup == null) attempt.cleanup = outcome.rawCleanupFailure ?: outcome.wrapperCleanupFailure
                            }
                            finishSelected(attempt, outcome.cleanupKnown)
                        }
                        is WebSocket.SelectedConnectResult.Ready -> {
                            val oldDeadline = attempt.deadline
                            if (attempt.cancelled && oldDeadline != null && System.nanoTime() - oldDeadline >= 0) {
                                unknown(attempt, SelectedStage.CONNECTOR, IOException("late selected connector return"))
                                // Reclaim the newly returned resource; never extend the original observer deadline.
                                attempt.lateReclamationDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_000)
                            }
                            attempt.returnedSocket = outcome.socket
                            val owner = try { makeSelected(attempt, outcome.socket) } catch (problem: Throwable) {
                                // A bad trusted factory may have returned another owner's socket. Never abort that owner.
                                record(attempt, SelectedStage.CLAIM, problem)
                                val writer = attempt.pendingWriter
                                var known = false
                                if (writer != null) {
                                    startRetirement(attempt, false)
                                    val joined = joinWriter(attempt, writer)
                                    if (joined && writer.state().rawAbortSucceeded) known = writer.disposeTransport() == RelayWriter.Disposal.COMPLETE
                                }
                                finishSelected(attempt, known)
                                null
                            }
                            if (owner != null) {
                                var normal = false
                                try {
                                    val publish = synchronized(admission) {
                                        if (closed || quarantined || attempt.cancelled) false else {
                                            selectedCurrent = owner
                                            socket = owner.socket
                                            generation = owner.generation
                                            state = State.CONNECTED
                                            true
                                        }
                                    }
                                    if (publish) {
                                        wasConnected = true
                                        retry.connected(elapsed())
                                        subscriptions.forEach { (id, registration) ->
                                            if (registration.relay == null || matches(registration.relay)) {
                                                val prepared = prepareSelectedControl(listOf("REQ", id, registration.filter))
                                                val receipts = ArrayList<SelectedReceipt>(1)
                                                synchronized(admission) {
                                                    if (subscriptions[id] === registration && controlOwner() === owner)
                                                        enqueueRequired(owner, prepared, receipts)
                                                }
                                                awaitRequired(receipts)
                                            }
                                        }
                                        synchronized(admission) {
                                            if (!attempt.cancelled && !closed && !quarantined) {
                                                attempt.setupComplete = true
                                                view(attempt, SelectedLifetime.LIVE)
                                            }
                                        }
                                        if (!attempt.cancelled && !closed && !quarantined) {
                                            owner.pinger.start()
                                            while (!closed && !attempt.cancelled && selectedCurrent === owner) {
                                                when (val message = owner.socket.receive()) {
                                                    is WebSocket.Message.Closed -> { normal = true; lastProblem = "closed ${message.code}"; break }
                                                    is WebSocket.Message.Text -> handle(message.text, owner.socket, owner.generation)
                                                }
                                            }
                                        }
                                    }
                                } catch (problem: Throwable) {
                                    record(attempt, if (attempt.setupComplete) SelectedStage.READER else SelectedStage.SETUP, problem)
                                    if (problem is InterruptedException) attempt.interrupted = true
                                } finally {
                                    val known = cleanSelected(owner, normal)
                                    finishSelected(attempt, known)
                                }
                            }
                        }
                    }
                    restoreInterrupt = attempt.interrupted || restoreInterrupt
                    if (closed || quarantined || restoreInterrupt) break
                    state = State.WAITING
                    val wait = if (wasConnected) retry.disconnected(elapsed()) else retry.connectFailed()
                    onRetry(uri, retry.failuresInARow, wait)
                    try { pause(wait) } catch (_: InterruptedException) { restoreInterrupt = true; break }
                }
            } finally {
                state = State.CLOSED
                if (restoreInterrupt) Thread.currentThread().interrupt()
            }
        }

        fun observeRetirement(timeoutMillis: Long): SelectedStatus {
            check(Thread.currentThread() !== thread) { "selected connection owner cannot observe its own retirement" }
            var interrupted = Thread.interrupted() // Entry flags count even when every resource already retired.
            try {
                val attempt = synchronized(admission) { selectedAttempt }
                if (attempt == null) {
                    if (!closed) return selectedView.copy(interrupted = interrupted || selectedView.interrupted)
                    // Stop can win before beginSelected; still observe the actual owner thread.
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(minOf(timeoutMillis, 2_000))
                    while (thread.isAlive) {
                        val left = deadline - System.nanoTime()
                        if (left <= 0) break
                        try { thread.join(left / 1_000_000, (left % 1_000_000).toInt()) }
                        catch (_: InterruptedException) { interrupted = true }
                    }
                    return synchronized(admission) {
                        if (thread.isAlive) {
                            quarantined = true
                            selectedView = SelectedStatus(SelectedLifetime.UNKNOWN, null, SelectedStage.THREAD,
                                null, IOException("selected owner thread not retired"), true, interrupted)
                        } else selectedView = SelectedStatus(SelectedLifetime.RETIRED, null, null, null, null, quarantined, interrupted)
                        selectedView
                    }
                }
                if (!attempt.cancelled && attempt.settled.count != 0L)
                    return attempt.view.copy(interrupted = interrupted || attempt.view.interrupted)
                val started = System.nanoTime()
                val requested = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
                fun left(): Long {
                    val local = requested - (System.nanoTime() - started)
                    val ownerDeadline = attempt.deadline
                    return if (ownerDeadline == null) local.coerceAtLeast(0)
                        else minOf(local, ownerDeadline - System.nanoTime()).coerceAtLeast(0)
                }
                while (attempt.settled.count != 0L && left() > 0) {
                    try { attempt.settled.await(left(), TimeUnit.NANOSECONDS) }
                    catch (_: InterruptedException) { interrupted = true }
                }
                if (attempt.settled.count != 0L) unknown(attempt, attempt.stage, IOException("selected retirement deadline"))
                if (closed && attempt.view.lifetime == SelectedLifetime.RETIRED) {
                    while (thread.isAlive && left() > 0) {
                        val remaining = left()
                        if (remaining <= 0) break
                        try { thread.join(remaining / 1_000_000, (remaining % 1_000_000).toInt()) }
                        catch (_: InterruptedException) { interrupted = true }
                    }
                    if (thread.isAlive) unknown(attempt, SelectedStage.THREAD, IOException("selected owner thread not retired"))
                }
                if (closed && !thread.isAlive && attempt.knownRetirement && attempt.view.lifetime == SelectedLifetime.UNKNOWN) {
                    synchronized(admission) { view(attempt, SelectedLifetime.RETIRED) }
                }
                return attempt.view.copy(interrupted = interrupted || attempt.view.interrupted)
            } finally { if (interrupted) Thread.currentThread().interrupt() }
        }

        private fun pause(ms: Long) {
            (waiter ?: { waitMs(it) { woken } })(ms)
            woken = false
        }

        private fun run() {
            if (selected) { runSelected(); return }
            runLegacy()
        }

        private fun runLegacy() {
            while (!closed) {
                state = State.CONNECTING
                attempts.incrementAndGet()
                val ws = try {
                    connector(uri)
                } catch (e: Exception) {
                    lastProblem = e.message ?: e.javaClass.simpleName
                    state = State.WAITING
                    val wait = retry.connectFailed()
                    onRetry(uri, retry.failuresInARow, wait)
                    pause(wait)
                    continue
                }
                if (closed) { ws.close(); break }
                retry.connected(elapsed())
                val connectedGeneration = synchronized(admission) {
                    if (closed || generations.get() == Long.MAX_VALUE) null else {
                        val next = generations.incrementAndGet()
                        generation = next
                        socket = ws
                        next
                    }
                }
                if (connectedGeneration == null) {
                    if (!closed) lastProblem = "relay generation exhausted"
                    ws.close()
                    break
                }
                state = State.CONNECTED
                subscriptions.forEach { (id, registration) ->
                    if (registration.relay == null || matches(registration.relay)) send(listOf("REQ", id, registration.filter))
                }
                try {
                    val pinger = Thread({
                        try {
                            while (!closed && socket === ws) {
                                Thread.sleep(settings.pingEveryMs)
                                if (socket === ws) ws.ping()
                            }
                        } catch (_: Exception) { }
                    }, "relay ping ${uri.host}").apply { isDaemon = true; start() }
                    while (!closed) {
                        when (val m = ws.receive()) {
                            is WebSocket.Message.Closed -> { lastProblem = "closed ${m.code}"; break }
                            is WebSocket.Message.Text -> handle(m.text, ws, connectedGeneration)
                        }
                    }
                    pinger.interrupt()
                } catch (e: Exception) {
                    if (!closed) lastProblem = e.message ?: e.javaClass.simpleName
                } finally {
                    synchronized(admission) { generation = 0L; socket = null }
                    ws.close()
                }
                // Only a connection that held counts as recovery; a flapping relay keeps its backoff growing (RetryPolicy).
                // How long it held is measured on the monotonic clock, so a clock change never fakes or hides a recovery.
                val wait = retry.disconnected(elapsed())
                if (closed) break
                state = State.WAITING
                onRetry(uri, retry.failuresInARow, wait)
                pause(wait)
            }
            state = State.CLOSED
        }

        private fun handle(text: String, ws: WebSocket, generation: Long) {
            val message = try { Json.parse(text) } catch (_: JsonException) { return } as? List<*> ?: return
            when (message.firstOrNull()) {
                "EVENT" -> if (message.size == 3) (message[1] as? String)?.let { deliver(this, ws, generation, it, message[2]) }
                "CLOSED" -> {
                    subscriptionClosures.incrementAndGet()
                    val reason = (message.getOrNull(2) as? String)?.take(120).orEmpty()
                    lastProblem = "subscription closed: $reason"
                    val registration = (message.getOrNull(1) as? String)?.let { subscriptions[it] }
                    // A healthy WebSocket can outlive its subscription. Recover a temporary server error
                    // through the existing bounded reconnect/backoff path, which replays active REQs.
                    if (reason.startsWith("error:") && registration != null &&
                        (registration.relay == null || matches(registration.relay)) && current(ws, generation))
                        throw IOException("relay ended an active subscription")
                }
                "NOTICE" -> lastProblem = "notice: ${(message.getOrNull(1) as? String)?.take(120)}"
                "OK" -> if (message.getOrNull(2) == false) {
                    refusalReports.incrementAndGet()
                    val reason = (message.getOrNull(3) as? String)?.take(120).orEmpty()
                    if (reason.startsWith("rate-limited:")) {
                        if (validPublicationReport(message) && current(ws, generation)) publicationRateLimited()
                        rateLimitReports.incrementAndGet()
                    }
                    lastProblem = "refused: $reason"
                } else if (message.getOrNull(2) == true && validPublicationReport(message) &&
                    current(ws, generation) && elapsed() >= publishAfter) {
                    // A late OK cannot end a cooldown early; successful publication afterwards resets its escalation.
                    publicationLimitFailures = 0
                }
            }
        }
    }

    companion object {
        const val MAX_SUBSCRIPTIONS = 16
        private const val PUBLICATION_BACKOFF_BASE_MS = 60_000L
        private const val PUBLICATION_BACKOFF_MAX_MS = 300_000L
        /** The longest a retry wait sleeps before reading its clock again. */
        private const val WAIT_SLICE_MS = 1_000L

        /**
         * Equal jitter: the delay d doubles from [base] per failure up to [max], and the wait is d/2 plus a random share
         * ([r] in 0..1) of d/2 — spread out, so many devices never retry in lockstep, and never faster than d/2.
         */
        fun backoffMs(failures: Int, base: Long, max: Long, r: Double): Long {
            val d = minOf(max, base * (1L shl (failures - 1).coerceIn(0, 30)))
            return d / 2 + (r * (d / 2)).toLong()
        }

        /**
         * Whether [event] matches a NIP-01 [filter]; the relay's word is not taken for it. A filter key this client
         * does not understand matches nothing, so an unchecked condition never lets an event through.
         */
        fun matches(filter: Map<String, Any?>, event: NostrEvent): Boolean = filter.all { (key, value) ->
            val list = value as? List<*>
            when {
                key == "limit" -> true
                key == "kinds" -> list != null && list.any { (it as? Number)?.toLong() == event.kind.toLong() }
                key == "authors" -> list != null && event.pubkey in list
                key == "ids" -> list != null && event.id in list
                key == "since" -> (value as? Number)?.let { event.createdAt >= it.toLong() } ?: false
                key == "until" -> (value as? Number)?.let { event.createdAt <= it.toLong() } ?: false
                key.length == 2 && key[0] == '#' -> list != null &&
                    event.tags.any { it.size >= 2 && it[0] == key.substring(1) && it[1] in list }
                else -> false
            }
        }
    }
}
