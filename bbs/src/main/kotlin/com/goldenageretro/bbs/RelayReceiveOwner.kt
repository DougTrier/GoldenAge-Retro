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

import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One actual actor's selected receiving storage. Admission is never READY, publication or known cleanup. */
internal class RelayReceiveOwner(private val role: Role, private val elapsed: () -> Long) {
    internal var maxFileBytes: Long = SessionProtocol.RELAY_FILE_LIMIT
        private set
    internal constructor(role: Role, elapsed: () -> Long, publicStreamFiles: Boolean) : this(role, elapsed) {
        if (publicStreamFiles) maxFileBytes = com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES
    }
    internal enum class Role(val handles: Int, val targets: Int) { HOST(10, FileAreas.MAX_AREAS), CALLER(1, 1) }
    internal enum class Direction { UPLOAD, DOWNLOAD }
    internal enum class Offer { ACCEPTED, BUSY, REFUSED }
    internal class TargetLease internal constructor()
    internal class Key internal constructor(val owner: Any, val channel: Any, val slot: Any, val generation: Any,
        val target: Any, val targetGeneration: Any, val request: String, val transfer: String,
        val direction: Direction, val created: Long, val size: Long)
    internal class Handle internal constructor(val key: Key)
    internal sealed class BeginOffer {
        class Accepted(val handle: Handle) : BeginOffer()
        data object Busy : BeginOffer()
        data object Refused : BeginOffer()
    }
    internal class Candidate internal constructor(val name: String)
    internal class Grant internal constructor()
    internal class Publication internal constructor(val name: String, val reference: String)
    internal class TargetOffer internal constructor()
    internal sealed class Outcome {
        data object Begun : Outcome()
        class Resumed(val offset: Long) : Outcome()
        class Written(val actualWritten: Long) : Outcome()
        data object Prepared : Outcome()
        class CandidateReady(val candidate: Candidate?) : Outcome()
        data object Collision : Outcome()
        class Published(val publication: Publication, val current: Boolean) : Outcome()
        class Refused(val cleanupKnown: Boolean, val cause: Throwable? = null) : Outcome()
        class Unknown(val cause: Throwable? = null) : Outcome()
        data object Skipped : Outcome()
        class TargetPrepared(val offer: TargetOffer) : Outcome()
        data object TargetUnavailable : Outcome()
        class TargetUnknown(val cause: Throwable) : Outcome()
    }
    internal class Completion internal constructor(val handle: Handle?, val outcome: Outcome)
    internal enum class End { REFUSED, PUBLISHED, CHECKPOINTED, UNKNOWN }
    internal data class Terminal(val end: End, val cleanupKnown: Boolean, val cause: Throwable? = null)
    internal data class Retirement(val workerStarted: Boolean, val workerFinalized: Boolean,
        val workerThreadEnded: Boolean, val cleanupKnown: Boolean, val quarantined: Boolean,
        val handles: Int, val credits: Int, val queuedActiveBytes: Int, val queuedCommands: Int,
        val unconsumedCompletions: Int, val operationActive: Boolean, val retainedBeginAttempts: Int,
        val retainedIncoming: Int, val retainedPrepared: Int, val problem: Throwable?)

    private class Target(val inbox: FileInbox, val identity: Any, val generation: Any, var revoked: Boolean = false)
    private enum class Stage { BEGIN, OPEN, PREPARED, ISSUED, TERMINAL }
    private class Record(val handle: Handle, val lease: TargetLease, val target: Target, val name: String, val sha: ByteArray, val resumeScope: String?) {
        var stage = Stage.BEGIN
        var credits = 0
        var cancel = false
        var preserve = false
        var cleaning = false
        var finishOffered = false
        var attempt: FileInbox.RelayBeginAttempt? = null
        var incoming: FileInbox.Incoming? = null
        var prepared: FileInbox.Incoming.PreparedPublication? = null
        var actualCandidate: FileInbox.PublicationCandidate? = null
        var candidate: Candidate? = null
        var grant: Grant? = null
        var grantSubmitted = false
        var grantUsed = false
        var received: Received? = null
        var publication: Publication? = null
        var publicationTaken = false
        var terminal: Terminal? = null
    }
    private enum class Kind { BEGIN, WRITE, FINISH, CANDIDATE, PUBLISH, PREPARE }
    private class Command(val kind: Kind, val record: Record? = null, val offset: Long = 0,
        var payload: ByteArray? = null, val bytes: Int = 0, val grant: Grant? = null)
    private class Envelope(val completion: Completion, val record: Record?)
    private sealed class Work {
        class Operation(val command: Command) : Work()
        class Cleanup(val record: Record) : Work()
    }

    private val gate = ReentrantLock()
    private val changed = gate.newCondition()
    private val identity = Any()
    private val targets = IdentityHashMap<TargetLease, Target>()
    private val records = IdentityHashMap<Handle, Record>()
    private val queue = ArrayDeque<Command>()
    private val completions = ArrayDeque<Envelope>()
    private val worker = Thread({ runWorker() }, "bbs-selected-receive-" + role.name.lowercase()).apply { isDaemon = true }
    private var startReserved = false
    private var workerStarted = false
    private var launchSettled = false
    private var workerFinalized = false
    private var detached = false
    private var active: Command? = null
    private var credits = 0
    private var bytes = 0
    private var lastNow = 0L
    private var problem: Throwable? = null
    private var preparationAttempted = false
    private var callerTargetBound = false
    private var preparationUnknown = false
    private var preparationFailure: Throwable? = null
    private var preparation: (() -> FileInbox?)? = null
    private var offeredTarget: FileInbox? = null
    private var targetOffer: TargetOffer? = null
    private var targetTaken = false
    private var takenTarget: FileInbox? = null
    private var hostRegistryIdentity: Any? = null

    /** One actual host domain, claimed before any IO/target admission; identity remains consumed after retirement. */
    internal fun claimHostRegistry(identity: Any): Boolean = gate.withLock {
        if (role != Role.HOST || detached || problem != null || preparationUnknown) return@withLock false
        val previous = hostRegistryIdentity
        if (previous != null) return@withLock previous === identity
        if (startReserved || targets.isNotEmpty() || records.isNotEmpty() || credits != 0 || preparationAttempted) return@withLock false
        hostRegistryIdentity = identity
        true
    }
    internal val targetRole: Role get() = role
    internal fun acceptsRelayTargets(): Boolean = gate.withLock { !detached && problem == null && !preparationUnknown }

    /** Pure target token; factory qualification and one-shot actor claim are deliberately a later integration. */
    fun bindTarget(inbox: FileInbox, target: Any, generation: Any): TargetLease? = gate.withLock {
        if (detached || problem != null || preparationUnknown) return@withLock null
        pruneTargetsLocked()
        targets.entries.firstOrNull { !it.value.revoked && it.value.inbox === inbox &&
            it.value.identity === target && it.value.generation === generation }?.let { return@withLock it.key }
        if (role == Role.CALLER && (callerTargetBound || (preparationAttempted && (!targetTaken || takenTarget !== inbox)))) return@withLock null
        if (targets.values.count { !it.revoked } >= role.targets) return@withLock null
        TargetLease().also { targets[it] = Target(inbox, target, generation); if (role == Role.CALLER) { callerTargetBound = true; takenTarget = null } }
    }

    fun revokeTarget(lease: TargetLease) = gate.withLock {
        targets[lease]?.revoked = true
        records.values.filter { it.lease === lease }.forEach { it.cancel = true; if (!detached) it.preserve = false }
        changed.signalAll()
    }

    /** Withdraw one authenticated channel's access without revoking the area's other friends. */
    internal fun revokeTargetAccess(lease: TargetLease, channel: Any) = gate.withLock {
        records.values.filter { it.lease === lease && it.handle.key.channel === channel }.forEach { it.cancel = true; it.preserve = false }
        changed.signalAll()
    }
    fun offerBegin(lease: TargetLease, channel: Any, slot: Any, generation: Any, request: String, transfer: String,
        direction: Direction, created: Long, name: String, size: Long, sha256: ByteArray, resumeScope: String? = null): BeginOffer {
        var start = false
        val result = gate.withLock {
            val target = targets[lease]
            if (detached || problem != null || preparationUnknown || (role == Role.CALLER && preparationAttempted && !targetTaken) ||
                target == null || target.revoked ||
                created < 0 || size !in 0L..maxFileBytes || sha256.size != 32 || request.isEmpty() || request.length > 64 ||
                transfer.isEmpty() || transfer.length > 64 || name.length > 1024) return@withLock BeginOffer.Refused
            val now = nowLocked()
            if (now < created || now - created >= lifetimeFor(size, maxFileBytes)) return@withLock BeginOffer.Refused
            if (records.values.any { it.handle.key.channel === channel && it.handle.key.slot === slot &&
                    it.handle.key.generation === generation }) return@withLock BeginOffer.Refused
            if (credits == CREDITS || records.size >= role.handles) return@withLock BeginOffer.Busy
            val key = Key(identity, channel, slot, generation, target.identity, target.generation,
                request, transfer, direction, created, size)
            val handle = Handle(key)
            val record = Record(handle, lease, target, name, sha256.copyOf(), resumeScope)
            records[handle] = record
            enqueueLocked(Command(Kind.BEGIN, record))
            start = reserveStartLocked()
            BeginOffer.Accepted(handle)
        }
        startWorker(start)
        return result
    }

    /** Nonblocking public-stream input credit; the actor alone admits writes, while the worker only releases credits. */
    internal fun canAcceptPublicFrame(): Boolean = gate.withLock {
        !detached && credits < CREDITS && bytes <= MAX_BYTES - com.goldenageretro.peer.meet.PublicFileRoute.MAX_FRAME_BYTES
    }

    /** Existing whole-array entry preserves its original length/default contract. */
    fun offerWrite(handle: Handle, offset: Long, data: ByteArray, length: Int = data.size): Offer =
        offerWrite(handle, offset, data, 0, length)

    /** Credit and byte capacity are reserved before this bounded immutable wire-range copy. */
    fun offerWrite(handle: Handle, offset: Long, data: ByteArray, start: Int, length: Int): Offer {
        var workerStart = false
        val result = gate.withLock {
            val record = records[handle] ?: return@withLock Offer.REFUSED
            if (!admissibleLocked(record) || record.finishOffered || (record.stage != Stage.BEGIN && record.stage != Stage.OPEN) ||
                start < 0 || start > data.size || length < 0 || length > data.size - start ||
                offset < 0 || offset > record.handle.key.size ||
                length.toLong() > record.handle.key.size - offset) return@withLock Offer.REFUSED
            if (credits == CREDITS || length > MAX_BYTES - bytes) return@withLock Offer.BUSY
            credits++
            record.credits++
            bytes += length
            try {
                val copy = data.copyOfRange(start, start + length)
                queue.addLast(Command(Kind.WRITE, record, offset, copy, length))
            } catch (failure: Throwable) {
                credits--; record.credits--; bytes -= length
                throw failure
            }
            changed.signalAll()
            workerStart = reserveStartLocked()
            Offer.ACCEPTED
        }
        startWorker(workerStart)
        return result
    }

    fun offerFinish(handle: Handle): Offer = offerSimple(handle, Kind.FINISH)
    fun offerCandidate(handle: Handle): Offer = offerSimple(handle, Kind.CANDIDATE)

    private fun offerSimple(handle: Handle, kind: Kind): Offer {
        var start = false
        val result = gate.withLock {
            val record = records[handle] ?: return@withLock Offer.REFUSED
            if (!admissibleLocked(record)) return@withLock Offer.REFUSED
            if (kind == Kind.FINISH && record.finishOffered) return@withLock Offer.REFUSED
            if (kind == Kind.CANDIDATE && !record.finishOffered) return@withLock Offer.REFUSED
            if (credits == CREDITS) return@withLock Offer.BUSY
            if (kind == Kind.FINISH) record.finishOffered = true
            enqueueLocked(Command(kind, record))
            start = reserveStartLocked()
            Offer.ACCEPTED
        }
        startWorker(start)
        return result
    }

    /** Actor has checked live access; concrete revocation and issue use this same monitor. */
    fun authorize(handle: Handle, candidate: Candidate): Grant? = gate.withLock {
        val record = records[handle] ?: return@withLock null
        if (!admissibleLocked(record) || record.stage != Stage.PREPARED || record.candidate !== candidate) return@withLock null
        record.grant?.let { return@withLock if (!record.grantSubmitted && !record.grantUsed) it else null }
        Grant().also { record.grant = it }
    }

    fun offerPublish(handle: Handle, grant: Grant): Offer {
        var start = false
        val result = gate.withLock {
            val record = records[handle] ?: return@withLock Offer.REFUSED
            if (!admissibleLocked(record) || record.stage != Stage.PREPARED || record.grant !== grant ||
                record.grantSubmitted || record.grantUsed) return@withLock Offer.REFUSED
            if (credits == CREDITS) return@withLock Offer.BUSY
            record.grantSubmitted = true
            enqueueLocked(Command(Kind.PUBLISH, record, grant = grant))
            start = reserveStartLocked()
            Offer.ACCEPTED
        }
        startWorker(start)
        return result
    }

    /** Flags do not need a command credit, even when all eight are held by unconsumed completions. */
    fun cancel(handle: Handle, preserve: Boolean = false) = gate.withLock {
        records[handle]?.let {
            // Discard is irreversible for this record; a later call-end cannot revive revoked/failed recovery.
            it.preserve = preserve && it.resumeScope != null && (!it.cancel || it.preserve)
            it.cancel = true
        }
        changed.signalAll()
    }

    fun expire() = gate.withLock {
        val now = nowLocked()
        records.values.forEach { if (now < it.handle.key.created || now - it.handle.key.created >= lifetimeFor(it.handle.key.size, maxFileBytes)) it.cancel = true }
        changed.signalAll()
    }

    fun isCurrent(handle: Handle): Boolean = gate.withLock {
        records[handle]?.let { it.terminal == null && liveLocked(it) } ?: false
    }

    fun poll(): Completion? = gate.withLock {
        if (detached || completions.isEmpty()) return@withLock null
        val value = completions.removeFirst()
        credits--
        value.record?.let { it.credits-- }
        value.completion
    }

    fun terminal(handle: Handle): Terminal? = gate.withLock { records[handle]?.terminal }

    fun release(handle: Handle): Boolean = gate.withLock {
        val record = records[handle] ?: return@withLock false
        if (record.terminal?.cleanupKnown != true || record.credits != 0 || record.cleaning || active?.record === record)
            return@withLock false
        records.remove(handle)
        pruneTargetsLocked()
        true
    }

    /** Returns only the already-published value after exact current acceptance; it performs no IO. */
    fun takePublished(handle: Handle, publication: Publication): Received? = gate.withLock {
        val record = records[handle] ?: return@withLock null
        if (record.publication !== publication || record.publicationTaken || !liveLocked(record)) return@withLock null
        record.publicationTaken = true
        record.received
    }

    /** Direct offer and preparation compete for the same one-shot caller attempt, not arbitrary action tasks. */
    fun offerTargetOnce(inbox: FileInbox?): Boolean = gate.withLock {
        if (!canOfferTargetLocked()) return@withLock false
        preparationAttempted = true
        credits++
        completeLocked(null, targetOutcomeLocked(inbox))
        true
    }

    fun prepareTargetOnce(prepare: () -> FileInbox?): Boolean {
        var start = false
        val accepted = gate.withLock {
            if (!canOfferTargetLocked()) return@withLock false
            preparationAttempted = true
            preparation = prepare
            enqueueLocked(Command(Kind.PREPARE))
            start = reserveStartLocked()
            true
        }
        startWorker(start)
        return accepted
    }

    /** An inert inbox only; future actor factory-claim/target checks are mandatory and not implemented here. */
    fun takeTarget(offer: TargetOffer): FileInbox? = gate.withLock {
        if (detached || targetOffer !== offer || targetTaken) return@withLock null
        targetTaken = true
        offeredTarget.also { takenTarget = it; offeredTarget = null }
    }

    fun detachActor() = gate.withLock {
        detached = true
        targets.values.forEach { it.revoked = true }
        records.values.forEach { if (!it.cancel) it.preserve = it.resumeScope != null; it.cancel = true }
        while (completions.isNotEmpty()) {
            val value = completions.removeFirst(); credits--; value.record?.let { it.credits-- }
        }
        offeredTarget = null
        takenTarget = null
        if (!startReserved) { workerFinalized = true; pruneKnownLocked() }
        changed.signalAll()
    }

    fun retirement(): Retirement = gate.withLock {
        Retirement(workerStarted, workerFinalized, (!startReserved || launchSettled) && !worker.isAlive,
            active == null && queue.isEmpty() && records.values.all { it.terminal?.cleanupKnown == true } &&
                !preparationUnknown && preparation == null && problem == null,
            preparationUnknown || problem != null || records.values.any { it.terminal?.end == End.UNKNOWN },
            records.size + if (preparation != null || preparationUnknown) 1 else 0, credits, bytes,
            queue.size, completions.size, active != null || records.values.any { it.cleaning },
            records.values.count { it.attempt != null }, records.values.count { it.incoming != null },
            records.values.count { it.prepared != null }, problem ?: preparationFailure)
    }

    /** External lifecycle only: never call from an actor, Android lock or this worker. */
    fun awaitRetirement(timeoutMillis: Long): Retirement {
        require(timeoutMillis in 1..2000)
        check(Thread.currentThread() !== worker && !gate.isHeldByCurrentThread)
        worker.join(timeoutMillis)
        return retirement()
    }

    private fun canOfferTargetLocked() = role == Role.CALLER && !detached && !preparationAttempted &&
        problem == null && !callerTargetBound && records.isEmpty() && credits < CREDITS

    private fun targetOutcomeLocked(inbox: FileInbox?): Outcome {
        if (inbox == null) return Outcome.TargetUnavailable
        offeredTarget = inbox
        return Outcome.TargetPrepared(TargetOffer().also { targetOffer = it })
    }

    private fun nowLocked(): Long {
        val now = elapsed() // Sole trusted callback: production elapsedRealtime; tests atomic get, never IO.
        check(now >= 0 && now >= lastNow) { "selected receiving elapsed clock moved backwards" }
        lastNow = now
        return now
    }

    private fun liveLocked(record: Record): Boolean {
        val now = nowLocked()
        val key = record.handle.key
        val live = !detached && problem == null && !record.cancel && !record.target.revoked &&
            records[record.handle] === record && now >= key.created && now - key.created < lifetimeFor(key.size, maxFileBytes)
        if (!live) { record.cancel = true; changed.signalAll() }
        return live
    }

    private fun admissibleLocked(record: Record) = record.terminal == null && liveLocked(record)

    private fun enqueueLocked(command: Command) {
        credits++
        command.record?.let { it.credits++ }
        queue.addLast(command)
        changed.signalAll()
    }

    private fun reserveStartLocked(): Boolean {
        if (startReserved) return false
        startReserved = true
        return true
    }

    private fun startWorker(start: Boolean) {
        if (!start) return
        try { worker.start() } catch (failure: Throwable) {
            gate.withLock {
                problem = failure
                detached = true
                records.values.forEach { it.cancel = true }
                // No replacement or resource-certainty claim after a failed platform submission.
                if (worker.state == Thread.State.NEW) {
                    workerFinalized = true
                    discardQueuedLocked()
                    records.values.forEach { it.terminal = Terminal(End.UNKNOWN, false, failure) }
                }
                changed.signalAll()
            }
            if (failure is Error) throw failure
        } finally { gate.withLock { launchSettled = true; changed.signalAll() } }
    }

    private fun runWorker() {
        gate.withLock { workerStarted = true }
        try {
            while (true) {
                val work = nextWork() ?: break
                when (work) {
                    is Work.Cleanup -> {
                        try { settle(work.record) }
                        finally { gate.withLock { work.record.cleaning = false; pruneKnownLocked() } }
                    }
                    is Work.Operation -> {
                        val outcome = execute(work.command)
                        gate.withLock {
                            bytes -= work.command.bytes
                            work.command.payload = null
                            active = null
                            completeLocked(work.command.record, outcome)
                            pruneKnownLocked()
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            gate.withLock {
                problem = failure
                detached = true
                preparationUnknown = preparationUnknown || preparation != null
                records.values.forEach { it.cancel = true; it.terminal = Terminal(End.UNKNOWN, false, failure) }
                active?.let { bytes -= it.bytes; it.payload = null; credits--; it.record?.let { r -> r.credits-- } }
                active = null
                discardQueuedLocked()
                while (completions.isNotEmpty()) { val value = completions.removeFirst(); credits--; value.record?.let { it.credits-- } }
            }
            throw failure
        } finally { gate.withLock { workerFinalized = true; changed.signalAll() } }
    }

    private fun nextWork(): Work? = gate.withLock {
        var cancel = records.values.firstOrNull { it.cancel && it.terminal == null && !it.cleaning }
        while (cancel == null && queue.isEmpty() && !detached) {
            changed.await()
            cancel = records.values.firstOrNull { it.cancel && it.terminal == null && !it.cleaning }
        }
        val selected = cancel
        when {
            selected != null -> Work.Cleanup(selected.also { it.cleaning = true })
            queue.isNotEmpty() -> Work.Operation(queue.removeFirst().also { active = it })
            else -> { pruneKnownLocked(); null }
        }
    }

    private fun issue(command: Command): Boolean = gate.withLock {
        val record = checkNotNull(command.record)
        if (!admissibleLocked(record)) return@withLock false
        if (command.kind == Kind.PUBLISH) {
            if (record.stage != Stage.PREPARED || record.grant !== command.grant || record.grantUsed ||
                record.candidate == null || record.actualCandidate == null) return@withLock false
            record.grantUsed = true
            record.stage = Stage.ISSUED
        }
        true
    }

    private fun execute(command: Command): Outcome {
        if (command.kind == Kind.PREPARE) {
            if (gate.withLock { detached }) { gate.withLock { preparation = null }; return Outcome.Skipped }
            return try {
                val inbox = checkNotNull(preparation).invoke()
                gate.withLock {
                    preparation = null
                    if (detached) Outcome.Skipped else targetOutcomeLocked(inbox)
                }
            } catch (failure: Exception) {
                gate.withLock { preparationUnknown = true; preparationFailure = failure }
                Outcome.TargetUnknown(failure)
            }
        }
        val record = checkNotNull(command.record)
        if (command.kind == Kind.BEGIN && gate.withLock { record.terminal == null }) {
            val attempt = record.target.inbox.prepareRelayBegin(record.name, record.handle.key.size, record.resumeScope, record.sha)
            gate.withLock { record.attempt = attempt } // Retain the ACTUAL attempt before begin can issue storage IO.
        }
        if (!issue(command)) { settle(record); return Outcome.Skipped }
        return when (command.kind) {
            Kind.BEGIN -> when (val begun = checkNotNull(record.attempt).begin()) {
                is FileInbox.RelayBeginResult.Opened -> {
                    gate.withLock { record.incoming = begun.incoming; record.stage = Stage.OPEN }
                    if (gate.withLock { liveLocked(record) })
                        if (record.resumeScope != null) Outcome.Resumed(begun.incoming.written) else Outcome.Begun else { settle(record); Outcome.Skipped }
                }
                is FileInbox.RelayBeginResult.Failed -> {
                    gate.withLock { record.terminal = Terminal(if (begun.cleanup === FileInbox.RelayAbandon.Removed) End.REFUSED else End.UNKNOWN,
                        begun.cleanup === FileInbox.RelayAbandon.Removed, begun.cause); record.stage = Stage.TERMINAL }
                    if (begun.cleanup === FileInbox.RelayAbandon.Removed) Outcome.Refused(true, begun.cause) else Outcome.Unknown(begun.cause)
                }
                FileInbox.RelayBeginResult.Refused -> { knownRefusal(record); Outcome.Refused(true) }
                FileInbox.RelayBeginResult.Unavailable -> { unknown(record); Outcome.Unknown() }
            }
            Kind.WRITE -> {
                val incoming = record.incoming ?: return Outcome.Skipped
                when (val written = incoming.writeRelay(command.offset, checkNotNull(command.payload))) {
                    is FileInbox.RelayWrite.Written -> Outcome.Written(written.actualWritten)
                    is FileInbox.RelayWrite.Refused -> {
                        val known = written.cleanup === FileInbox.RelayAbandon.Removed
                        gate.withLock { record.terminal = Terminal(if (known) End.REFUSED else End.UNKNOWN, known); record.stage = Stage.TERMINAL }
                        Outcome.Refused(known)
                    }
                    FileInbox.RelayWrite.Unavailable -> { unknown(record); Outcome.Unknown() }
                }
            }
            Kind.FINISH -> {
                val incoming = record.incoming ?: return Outcome.Skipped
                when (val prepared = incoming.prepareRelayFinish(record.sha)) {
                    is FileInbox.RelayPreparation.Ready -> {
                        gate.withLock { record.prepared = prepared.publication; record.stage = Stage.PREPARED }
                        if (gate.withLock { liveLocked(record) }) Outcome.Prepared else { settle(record); Outcome.Skipped }
                    }
                    is FileInbox.RelayPreparation.Failed -> {
                        val known = prepared.cleanup === FileInbox.RelayAbandon.Removed
                        gate.withLock { record.terminal = Terminal(if (known) End.REFUSED else End.UNKNOWN, known); record.stage = Stage.TERMINAL }
                        Outcome.Refused(known)
                    }
                    FileInbox.RelayPreparation.Unavailable -> { unknown(record); Outcome.Unknown() }
                }
            }
            Kind.CANDIDATE -> {
                val actual = record.prepared?.nextCandidate()
                if (actual == null) { settle(record); Outcome.CandidateReady(null) } else gate.withLock {
                    if (record.actualCandidate !== actual) {
                        record.actualCandidate = actual; record.candidate = Candidate(actual.name)
                        record.grant = null; record.grantSubmitted = false; record.grantUsed = false
                    }
                    Outcome.CandidateReady(record.candidate)
                }
            }
            Kind.PUBLISH -> publish(record)
            Kind.PREPARE -> error("preparation dispatched twice")
        }
    }

    private fun publish(record: Record): Outcome = when (val result = checkNotNull(record.prepared).publishRelay(checkNotNull(record.actualCandidate))) {
        is RelayPublicationFolder.Result.Published -> gate.withLock {
            val publication = Publication(result.received.name, result.received.ref)
            record.received = result.received; record.publication = publication
            record.terminal = Terminal(End.PUBLISHED, true); record.stage = Stage.TERMINAL
            Outcome.Published(publication, liveLocked(record))
        }
        RelayPublicationFolder.Result.Collision -> {
            gate.withLock { record.stage = Stage.PREPARED; record.actualCandidate = null; record.candidate = null;
                record.grant = null; record.grantSubmitted = false; record.grantUsed = false }
            if (!gate.withLock { liveLocked(record) }) settle(record)
            Outcome.Collision
        }
        RelayPublicationFolder.Result.Refused -> { settle(record); Outcome.Refused(gate.withLock { record.terminal?.cleanupKnown == true }) }
        RelayPublicationFolder.Result.Unknown -> { unknown(record); Outcome.Unknown() }
    }

    private fun settle(record: Record) {
        if (gate.withLock { record.terminal != null }) return
        val incoming = record.incoming
        val outcome = if (incoming != null) if (gate.withLock { record.preserve }) incoming.pauseRelay() else incoming.abandonRelay() else when (val result = record.attempt?.settle()) {
            null, FileInbox.RelayBeginResult.Refused -> FileInbox.RelayAbandon.Removed
            is FileInbox.RelayBeginResult.Failed -> result.cleanup
            else -> FileInbox.RelayAbandon.Unknown
        }
        gate.withLock {
            record.stage = Stage.TERMINAL
            record.terminal = when (outcome) {
                FileInbox.RelayAbandon.Removed -> Terminal(End.REFUSED, true)
                FileInbox.RelayAbandon.Checkpointed -> Terminal(End.CHECKPOINTED, true)
                is FileInbox.RelayAbandon.Published -> Terminal(End.PUBLISHED, true)
                FileInbox.RelayAbandon.Unknown -> Terminal(End.UNKNOWN, false)
            }
        }
    }

    private fun knownRefusal(record: Record) = gate.withLock { record.terminal = Terminal(End.REFUSED, true); record.stage = Stage.TERMINAL }
    private fun unknown(record: Record) = gate.withLock { record.terminal = Terminal(End.UNKNOWN, false); record.stage = Stage.TERMINAL }

    private fun completeLocked(record: Record?, outcome: Outcome) {
        if (detached) { credits--; record?.let { it.credits-- } }
        else completions.addLast(Envelope(Completion(record?.handle, outcome), record))
    }

    private fun discardQueuedLocked() {
        while (queue.isNotEmpty()) {
            val command = queue.removeFirst(); bytes -= command.bytes; command.payload = null
            credits--; command.record?.let { it.credits-- }
        }
    }

    private fun pruneKnownLocked() {
        if (!detached) return
        val iterator = records.values.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next()
            if (record.terminal?.cleanupKnown == true && record.credits == 0 && !record.cleaning && active?.record !== record) iterator.remove()
        }
        pruneTargetsLocked()
    }

    private fun pruneTargetsLocked() {
        val iterator = targets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.revoked && records.values.none { it.lease === entry.key }) iterator.remove()
        }
    }

    internal companion object {
        private const val CREDITS = 8
        private const val MAX_BYTES = 65_536
        private const val LIFETIME = 300_000L
        /** One immutable public-file budget shared by protocol slots and actual storage records. */
        internal fun lifetimeFor(size: Long, maximum: Long): Long =
            if (maximum <= SessionProtocol.RELAY_FILE_LIMIT) LIFETIME else
                (120_000L + ((size + 65_535L) / 65_536L) * 1_000L).coerceIn(LIFETIME, 3_600_000L)

    }
}
