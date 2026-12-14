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

import java.io.File
import java.io.IOException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Where received files land (contract §7; INV-143, INV-263): one folder inside the Goldenage BBS folder. A file is written
 * to a hidden partial file under a random name, in order, never past its declared size; when it is complete its SHA-256 is
 * checked and only then is it moved to a cleaned name that **never overwrites** — `name (2).ext` when taken, chosen against
 * one listing of the folder (INV-312). A wrong hash, a failed write or an abandoned transfer deletes the partial file, and
 * partial files left by a transfer that never ended (the app stopped) are swept after a day (INV-311); nothing
 * half-written is ever visible for long and nothing else in the folder is touched. Nothing received is opened, run or
 * unpacked. A partial file still being written is never swept, whatever the clock says, and ages are read on [clock], the
 * app's [SteadyClock], so a clock set forward while Goldenage runs ages nothing early (baseline 530; INV-322).
 *
 * The folder is an [InboxFolder]: a directory ([DirectoryFolder]) or, on Android, the folder the person picked once.
 */
class FileInbox(private val folder: InboxFolder, private val maxSize: Long = MAX_SIZE, private val clock: () -> Long = System::currentTimeMillis,
    private val relayPermit: () -> String? = { null },
) {
    constructor(folder: File, maxSize: Long = MAX_SIZE) : this(DirectoryFolder(folder), maxSize)

    private var relayBinding: RelayBinding? = null

    /** Pure revocation. It never closes a stream or invokes a legacy permit callback. */
    fun revokeRelayTarget() { relayBinding?.revoke() }

    internal fun claimRelayReceivingOwner(owner: RelayReceiveOwner): RelayReceiveOwner.TargetLease? =
        relayBinding?.claimCaller(this, owner)
    internal fun claimHostRelayReceivingOwner(owner: RelayReceiveOwner, area: String): RelayReceiveOwner.TargetLease? =
        relayBinding?.claimHost(this, owner, area)
    internal fun canClaimHostRelayTarget(owner: RelayReceiveOwner, area: String): Boolean =
        relayBinding?.canClaimHost(owner, area) == true
    internal fun relayClaimMatches(owner: RelayReceiveOwner, lease: RelayReceiveOwner.TargetLease, area: String): Boolean =
        relayBinding?.matches(owner, lease, area) == true
    internal fun relayHandleMatches(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): Boolean =
        relayBinding?.matches(owner, handle) == true
    internal fun ownedRelayFolder(): InboxFolder = folder

    private class RelayBinding(val role: RelayReceiveOwner.Role, val label: String, val expectedOwner: RelayReceiveOwner?, val maximum: Long) {
        private val gate = ReentrantLock()
        private val identity = Any()
        private val generation = Any()
        private var revoked = false
        private var claimed = false
        private var owner: RelayReceiveOwner? = null
        private var lease: RelayReceiveOwner.TargetLease? = null
        private var area: String? = null

        fun permit(): String? = gate.withLock { if (revoked) null else label }
        fun revoke() = gate.withLock {
            revoked = true
            val exact = lease
            if (exact != null) owner?.revokeTarget(exact)
        }
        fun canClaimHost(next: RelayReceiveOwner, nextArea: String): Boolean = gate.withLock {
            !revoked && role == RelayReceiveOwner.Role.HOST && expectedOwner === next && next.acceptsRelayTargets() &&
                (!claimed || (owner === next && area == nextArea && lease != null))
        }
        fun claimCaller(inbox: FileInbox, owner: RelayReceiveOwner): RelayReceiveOwner.TargetLease? =
            claim(inbox, owner, null, RelayReceiveOwner.Role.CALLER)
        fun claimHost(inbox: FileInbox, owner: RelayReceiveOwner, area: String): RelayReceiveOwner.TargetLease? =
            claim(inbox, owner, area, RelayReceiveOwner.Role.HOST)
        private fun claim(inbox: FileInbox, next: RelayReceiveOwner, nextArea: String?, required: RelayReceiveOwner.Role): RelayReceiveOwner.TargetLease? = gate.withLock {
            if (revoked || role != required || next.targetRole != required ||
                (expectedOwner != null && expectedOwner !== next) || !next.acceptsRelayTargets()) return@withLock null
            if (claimed) return@withLock if (role == RelayReceiveOwner.Role.HOST && owner === next && area == nextArea) lease else null
            claimed = true
            owner = next
            area = nextArea
            next.bindTarget(inbox, identity, generation).also { lease = it }
        }
        fun matches(next: RelayReceiveOwner, exact: RelayReceiveOwner.TargetLease, currentArea: String): Boolean = gate.withLock {
            !revoked && owner === next && lease === exact && area == currentArea && next.acceptsRelayTargets()
        }
        fun matches(next: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): Boolean = gate.withLock {
            !revoked && owner === next && handle.key.target === identity && handle.key.targetGeneration === generation
        }
    }
    /** Read-only relay target identity; it never selects a folder or takes a permission. */
    fun relayTargetIdentity(): String? = try {
        relayPermit()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /** Pure selected-backend capability check: no provider/stream/listing IO and no implicit adapter. */
    internal fun relayPublicationSupported(): Boolean = folder is RelayPublicationFolder

    internal sealed class RelayPreparation {
        class Ready(val publication: FileInbox.Incoming.PreparedPublication) : RelayPreparation()
        class Failed(val cleanup: RelayAbandon) : RelayPreparation()
        data object Unavailable : RelayPreparation()
    }
    internal sealed class RelayAbandon {
        data object Checkpointed : RelayAbandon()
        data object Removed : RelayAbandon()
        class Published(val received: Received) : RelayAbandon()
        data object Unknown : RelayAbandon()
    }
    internal sealed class RelayWrite {
        class Written(val actualWritten: Long) : RelayWrite()
        class Refused(val cleanup: RelayAbandon) : RelayWrite()
        data object Unavailable : RelayWrite()
    }
    /** Only object identity of the exact current prepared candidate authorizes an attempt. */
    internal class PublicationCandidate internal constructor(val name: String)

    private val random = SecureRandom()

    internal sealed class RelayBeginResult {
        class Opened(val incoming: Incoming) : RelayBeginResult()
        data object Refused : RelayBeginResult()
        class Failed(val owner: RelayBeginAttempt, val cleanup: RelayAbandon, val cause: Exception?) : RelayBeginResult()
        data object Unavailable : RelayBeginResult()
    }

    /** Pure request preparation. Its owner must retain the attempt before calling begin on its storage worker. */
    internal fun prepareRelayBegin(rawName: String, size: Long, resumeScope: String? = null, sha: ByteArray? = null): RelayBeginAttempt =
        RelayBeginAttempt(SafeName.of(rawName), size, resumeScope, sha)

    /** Single-owner setup, including retained uncertainty before a backend returns an identity. */
    internal inner class RelayBeginAttempt internal constructor(private val name: String?, private val size: Long,
        private val resumeScope: String? = null, private val expectedSha: ByteArray? = null) {
        private val backend = folder as? RelayPublicationFolder
        private var begun = false
        private var busy = false
        private var createIssued = false
        private var outputIssued = false
        private var identityKnown = false
        private var requestedName: String? = null
        private var partial: InboxFolder.Partial? = null
        private var output: OutputStream? = null
        private var transferredIncoming: Incoming? = null
        private var failure: Exception? = null
        private val cleanupFailures = ArrayList<Exception>(3)
        private var settled: RelayBeginResult? = null

        internal fun begin(): RelayBeginResult {
            if (busy || begun || transferredIncoming != null || settled != null) return RelayBeginResult.Unavailable
            begun = true
            busy = true
            try {
                if (name == null || SafeName.of(name) != name || size !in 0..(relayBinding?.maximum ?: RELAY_MAX_SIZE) || size > maxSize || backend == null)
                    return refuse()
                if (resumeScope != null) {
                    if (expectedSha == null) return refuse()
                    val directory = try { (folder as? RelayResumeFolder)?.relayResumeDirectory() }
                        catch (problem: Exception) { remember(problem); return refuse() }
                        ?: return refuse()
                    // A resume record or partial this cannot use is refused like any other unusable folder, never
                    // thrown off this worker's thread (the inventory sweep after Codex's seventeenth re-audit).
                    val store = try { RelayResumeStore.open(directory, resumeScope, name, size, expectedSha, clock) }
                        catch (problem: Exception) { remember(problem); return refuse() }
                        ?: return refuse()
                    val incoming = Incoming(name, size, store.partial, store.output, store)
                    transferredIncoming = incoming
                    return RelayBeginResult.Opened(incoming)
                }
                val requested = try {
                    sweep()
                    val free = folder.freeBytes()
                    if (free >= 0 && free < size + SPACE_MARGIN) return refuse()
                    PART_PREFIX + ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
                } catch (problem: Exception) { remember(problem); return refuse() }
                requestedName = requested
                writing[this] = requested
                createIssued = true
                val owned = try { folder.createPartial(requested).also { partial = it } }
                    catch (problem: Exception) { remember(problem); return cleanup() }
                    ?: return cleanup()
                identityKnown = try { owned.name == requestedName }
                    catch (problem: Exception) { remember(problem); return cleanup() }
                if (!identityKnown) return cleanup()
                outputIssued = true
                val stream = try { owned.output().also { output = it } }
                    catch (problem: Exception) { remember(problem); return cleanup() }
                val incoming = try { Incoming(name, size, owned, stream).also { transferredIncoming = it } }
                    catch (problem: Exception) { remember(problem); return cleanup() }
                writing.remove(this)
                return RelayBeginResult.Opened(incoming)
            } finally { busy = false }
        }

        internal fun settle(): RelayBeginResult {
            if (busy || transferredIncoming != null) return RelayBeginResult.Unavailable
            settled?.let { return it }
            busy = true
            begun = true
            return try { if (!createIssued) refuse() else cleanup() } finally { busy = false }
        }

        private fun refuse(): RelayBeginResult = RelayBeginResult.Refused.also { settled = it }

        private fun remember(problem: Exception) {
            val first = failure
            if (first == null) failure = problem else {
                cleanupFailures += problem
                if (first !== problem) first.addSuppressed(problem)
            }
        }

        private fun cleanup(): RelayBeginResult {
            settled?.let { return it }
            // Cache uncertainty before any cleanup callback; an uncaught VM error cannot authorize a retry.
            settled = RelayBeginResult.Failed(this, RelayAbandon.Unknown, failure)
            val owned = partial
            if (owned == null || !identityKnown) return checkNotNull(settled)
            val stream = output
            val closed = if (!outputIssued) true else if (stream == null) false else
                try { stream.close(); true } catch (problem: Exception) { remember(problem); false }
            val deleted = try { owned.delete(); true } catch (problem: Exception) { remember(problem); false }
            val presence = try { backend?.relayPartialPresence(owned) }
                catch (problem: Exception) { remember(problem); RelayPublicationFolder.PartialPresence.UNKNOWN }
            val clean = closed && deleted && presence == RelayPublicationFolder.PartialPresence.ABSENT
            if (clean) writing.remove(this)
            return RelayBeginResult.Failed(this, if (clean) RelayAbandon.Removed else RelayAbandon.Unknown, failure)
                .also { settled = it }
        }
    }


    /** A transfer in progress; single-threaded. */
    inner class Incoming internal constructor(val name: String, val size: Long, private val partial: InboxFolder.Partial,
        private val out: OutputStream, private val resume: RelayResumeStore? = null,
    ) {
        internal constructor(name: String, size: Long, partial: InboxFolder.Partial) : this(name, size, partial, partial.output())
        var written = resume?.offset ?: 0L
            private set
        private var ended = false
        private var closeSucceeded = false

        init { writing[this] = partial.name }

        /** Writes the next [data] at [offset]; false (and abandoned) when out of order, past the declared size or not written. */
        fun write(offset: Long, data: ByteArray, length: Int = data.size): Boolean {
            if (ended || offset != written || written + length > size) { abandon(); return false }
            try { out.write(data, 0, length) } catch (_: Exception) { abandon(); return false }
            written += length
            return true
        }

        /** Checks the whole file against [sha256]; publishes it under a name that overwrites nothing. Null when refused. */
        fun finish(sha256: ByteArray): Received? = finish(sha256) { true }

        /** Relay's live target/access/deadline is checked again after hashing, immediately before publication. */
        fun finish(sha256: ByteArray, beforePublish: () -> Boolean): Received? {
            if (ended) return null
            ended = true
            try {
                val flushed = try { out.flush(); true } catch (_: Exception) { false }
                closeSucceeded = try { out.close(); true } catch (_: Exception) { false }
                val synced = closeSucceeded && try { partial.sync(); true } catch (_: Exception) { false }
                val hashOk = try {
                    MessageDigest.isEqual(hash(partial.input()), sha256)
                } catch (_: Exception) {
                    false
                }
                val whole = flushed && synced && written == size && hashOk && beforePublish()
                if (!whole) { partial.delete(); return null }
                val (base, ext) = split(name)
                val taken = folder.names().toMutableSet()
                for (n in 1..MAX_COPIES) {
                    val candidate = if (n == 1) name else "$base ($n)$ext"
                    if (candidate in taken) continue
                    if (!beforePublish()) { partial.delete(); return null }
                    val published = try {
                        folder.publish(partial, candidate)
                    } catch (_: Exception) {
                        partial.delete()
                        return null
                    }
                    if (published != null) return published
                    taken += candidate // someone took it between the listing and the move: the next number
                }
                partial.delete()
                return null
            } finally {
                writing.remove(this)
            }
        }

        private var relayFinishStarted = false
        private var relayHashCloseSucceeded = true
        private var relayCleanup: RelayAbandon? = null
        private var relayPrepared: PreparedPublication? = null

        /** Selected stream progress only: one bounded write, never publication or durable completion. */
        internal fun writeRelay(offset: Long, data: ByteArray, length: Int = data.size): RelayWrite {
            if (ended) return RelayWrite.Unavailable
            if (size !in 0..(relayBinding?.maximum ?: RELAY_MAX_SIZE) || offset != written || length !in 0..data.size ||
                written !in 0..size || length.toLong() > size - written) return refuseRelayWrite()
            try { out.write(data, 0, length); resume?.wrote(data, length) } catch (_: Exception) { return refuseRelayWrite() }
            written += length
            return RelayWrite.Written(written)
        }

        private fun refuseRelayWrite(): RelayWrite.Refused {
            ended = true
            relayFinishStarted = true
            closeSucceeded = try { out.close(); true } catch (_: Exception) { false }
            return RelayWrite.Refused(cleanupRelayPartial())
        }

        /** Selected-only: close, hash all bytes with 8KiB scratch, then take exactly one naming snapshot. */
        internal fun prepareRelayFinish(expectedSha32: ByteArray): RelayPreparation {
            if (ended) return RelayPreparation.Unavailable
            val expected = expectedSha32.takeIf { it.size == 32 }?.copyOf()
            ended = true
            relayFinishStarted = true
            val flushed = try { out.flush(); true } catch (_: Exception) { false }
            closeSucceeded = try { out.close(); true } catch (_: Exception) { false }
            val synced = closeSucceeded && try { partial.sync(); true } catch (_: Exception) { false }
            val backend = folder as? RelayPublicationFolder
                ?: return RelayPreparation.Failed(cleanupRelayPartial())
            val whole = expected != null && size in 0..(relayBinding?.maximum ?: RELAY_MAX_SIZE) && flushed && synced &&
                written == size && hashRelayWhole(expected)
            if (!whole) return RelayPreparation.Failed(cleanupRelayPartial())
            val taken = try { backend.relayNames()?.toMutableSet() } catch (_: Exception) { null }
                ?: return RelayPreparation.Failed(cleanupRelayPartial())
            val prepared = PreparedPublication(taken)
            relayPrepared = prepared
            return RelayPreparation.Ready(prepared)
        }

        private fun hashRelayWhole(expected: ByteArray): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(RELAY_HASH_BUFFER)
            relayHashCloseSucceeded = false
            val input = try { partial.input() } catch (_: Exception) { return false }
            var count = 0L
            var readable = true
            try {
                while (true) {
                    val length = try { input.read(buffer) } catch (_: Exception) { readable = false; break }
                    if (length == -1) break
                    if (length !in 1..buffer.size || count + length > size) { readable = false; break }
                    digest.update(buffer, 0, length)
                    count += length
                }
            } finally {
                relayHashCloseSucceeded = try { input.close(); true } catch (_: Exception) { false }
            }
            return readable && relayHashCloseSucceeded && count == size && MessageDigest.isEqual(digest.digest(), expected)
        }

        internal fun pauseRelay(): RelayAbandon {
            if (ended || resume == null || written == 0L || relayPrepared != null) return abandonRelay()
            if (!resume.pause()) return abandonRelay()
            ended = true; relayFinishStarted = true; closeSucceeded = true
            writing.remove(this)
            return RelayAbandon.Checkpointed // no live IO; recovery data is not a published file
        }

        /** Single-owner selected cleanup. An issued uncertain publication must never be followed by blind deletion. */
        internal fun abandonRelay(): RelayAbandon {
            relayPrepared?.let { return it.abandon() }
            // A legacy terminal operation may have published under the same provider identity; do not guess.
            if (ended && !relayFinishStarted) return RelayAbandon.Unknown
            if (!ended) {
                ended = true
                relayFinishStarted = true
                closeSucceeded = try { out.close(); true } catch (_: Exception) { false }
            }
            return cleanupRelayPartial()
        }

        private fun cleanupRelayPartial(): RelayAbandon {
            relayCleanup?.let { return it }
            val deleted = try { partial.delete(); true } catch (_: Exception) { false }
            val resumeDiscarded = try { resume?.discard(); true } catch (_: Exception) { false }
            val presence = try { (folder as? RelayPublicationFolder)?.relayPartialPresence(partial) }
                catch (_: Exception) { RelayPublicationFolder.PartialPresence.UNKNOWN }
            val absent = presence == RelayPublicationFolder.PartialPresence.ABSENT
            val outcome = if (closeSucceeded && relayHashCloseSucceeded && deleted && resumeDiscarded && absent) {
                RelayAbandon.Removed
            } else {
                RelayAbandon.Unknown
            }
            if (outcome === RelayAbandon.Removed) writing.remove(this)
            relayCleanup = outcome
            return outcome
        }

        /** Opaque prepared IO ownership. One actual backend attempt per separately authorized exact candidate. */
        internal inner class PreparedPublication internal constructor(private val taken: MutableSet<String>) {
            private var candidate: PublicationCandidate? = null
            private var terminal: RelayPublicationFolder.Result? = null

            internal fun nextCandidate(): PublicationCandidate? {
                if (relayPrepared !== this || terminal != null) return null
                candidate?.let { return it }
                val (base, ext) = split(name)
                for (number in 1..MAX_COPIES) {
                    val next = if (number == 1) name else "$base ($number)$ext"
                    if (next !in taken) return PublicationCandidate(next).also { candidate = it }
                }
                return null
            }

            internal fun publishRelay(exact: PublicationCandidate): RelayPublicationFolder.Result {
                if (relayPrepared !== this || exact !== candidate) return RelayPublicationFolder.Result.Refused
                terminal?.let { return it }
                val backend = folder as? RelayPublicationFolder ?: return RelayPublicationFolder.Result.Refused
                // Set uncertainty BEFORE issuing IO, including an uncaught VM failure or reentrant backend callback.
                terminal = RelayPublicationFolder.Result.Unknown
                var result = try { backend.publishRelay(partial, exact.name) }
                    catch (_: Exception) { RelayPublicationFolder.Result.Unknown }
                if (result is RelayPublicationFolder.Result.Published && result.received.name != exact.name)
                    result = RelayPublicationFolder.Result.Unknown
                when (result) {
                    RelayPublicationFolder.Result.Collision -> {
                        taken += exact.name
                        candidate = null
                        terminal = null
                    }
                    is RelayPublicationFolder.Result.Published -> {
                        terminal = result
                        try {
                            resume?.published()
                        } finally {
                            writing.remove(this@Incoming)
                        }
                    }
                    else -> terminal = result
                }
                return result
            }

            internal fun abandon(): RelayAbandon {
                if (relayPrepared !== this) return RelayAbandon.Unknown
                when (val result = terminal) {
                    is RelayPublicationFolder.Result.Published -> return RelayAbandon.Published(result.received)
                    RelayPublicationFolder.Result.Unknown -> return RelayAbandon.Unknown
                    else -> Unit
                }
                terminal = RelayPublicationFolder.Result.Refused
                return cleanupRelayPartial()
            }
        }

        /** Explicit cleanup observation for controlled relay targets; failures remain visible to their caller. */
        fun relayCleanupComplete(): Boolean = closeSucceeded && try {
            folder.partials().none { it.name == partial.name }
        } catch (_: Exception) {
            false
        }

        fun abandon() {
            if (!ended) {
                ended = true
                closeSucceeded = try { out.close(); true } catch (_: Exception) { false }
                try { partial.delete() } finally { writing.remove(this) }
            }
        }
    }

    /** A new incoming file, or null: no usable name, too large, or not enough space. Old leftovers are swept first. */
    fun begin(rawName: String, size: Long): Incoming? {
        val name = SafeName.of(rawName) ?: return null
        if (size < 0 || size > maxSize) return null
        sweep()
        val free = folder.freeBytes()
        if (free >= 0 && free < size + SPACE_MARGIN) return null
        val partial = folder.createPartial(PART_PREFIX + ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }) ?: return null
        return try { Incoming(name, size, partial) } catch (_: Exception) { partial.delete(); null }
    }

    /** Relay keeps its exact setup partial observable even if opening or deleting it fails. */
    data class RelayBegin(val incoming: FileInbox.Incoming?, val cleanupError: Boolean = false)
    fun beginRelay(rawName: String, size: Long): RelayBegin {
        val name = SafeName.of(rawName) ?: return RelayBegin(null)
        if (size < 0 || size > maxSize) return RelayBegin(null)
        val partial = try {
            sweep()
            val free = folder.freeBytes()
            if (free >= 0 && free < size + SPACE_MARGIN) return RelayBegin(null)
            folder.createPartial(PART_PREFIX + ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) })
                ?: return RelayBegin(null)
        } catch (_: Exception) { return RelayBegin(null, cleanupError = true) }
        return try { RelayBegin(Incoming(name, size, partial)) } catch (_: Exception) {
            val clean = try {
                partial.delete()
                folder.partials().none { it.name == partial.name }
            } catch (_: Exception) {
                false
            }
            RelayBegin(null, cleanupError = !clean)
        }
    }

    /**
     * Partial files older than [STALE_MS], from transfers that never ended, are deleted; nothing else is touched. One still
     * being written in this process, by any inbox on any folder, is never deleted, however far the clock moves (INV-322).
     */
    fun sweep() {
        val live = synchronized(writing) { snapshotWritingPartials(writing.values) }
        val now = clock()
        folder.partials().filter { it.name !in live && now - it.modifiedAt > STALE_MS }.forEach { it.delete() }
    }

    companion object {
        /** GC may remove weak owners even under the map monitor; never trust a measured singleton. */
        internal fun snapshotWritingPartials(values: Collection<String>): Set<String> =
            values.toCollection(LinkedHashSet())

        /** An inert selected-only target; backend type support is not platform qualification. */
        fun forRelayTarget(folder: InboxFolder, label: String, maxSize: Long = MAX_SIZE,
            clock: () -> Long = System::currentTimeMillis): FileInbox? =
            ownedRelayTarget(folder, label, maxSize, clock, RelayReceiveOwner.Role.CALLER, null)

        fun forPublicRelayTarget(folder: InboxFolder, label: String,
            clock: () -> Long = System::currentTimeMillis): FileInbox? =
            ownedRelayTarget(folder, label, MAX_SIZE, clock, RelayReceiveOwner.Role.CALLER, null,
                com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES)

        internal fun forHostRelayTarget(folder: InboxFolder, label: String, clock: () -> Long,
            owner: RelayReceiveOwner): FileInbox? =
            ownedRelayTarget(folder, label, MAX_SIZE, clock, RelayReceiveOwner.Role.HOST, owner, owner.maxFileBytes)

        private fun ownedRelayTarget(folder: InboxFolder, label: String, maxSize: Long, clock: () -> Long,
            role: RelayReceiveOwner.Role, owner: RelayReceiveOwner?, maximum: Long = RELAY_MAX_SIZE): FileInbox? {
            require(label.length in 1..1024) { "relay target label must contain 1 to 1024 characters" }
            require(maxSize >= 0) { "relay target size must be nonnegative" }
            if (folder !is RelayPublicationFolder || (owner != null &&
                    (owner.targetRole != role || !owner.acceptsRelayTargets()))) return null
            val binding = RelayBinding(role, label, owner, maximum)
            return FileInbox(folder, maxSize, clock, binding::permit).also { it.relayBinding = binding }
        }
        /** 8 GiB: bigger than any cartridge or disc image a friend is likely to share. */
        const val MAX_SIZE = 8L * 1024 * 1024 * 1024
        const val SPACE_MARGIN = 64L * 1024 * 1024
        const val MAX_COPIES = 100
        private const val RELAY_MAX_SIZE = 65_536L
        private const val RELAY_HASH_BUFFER = 8 * 1024
        /** The hidden name every partial file has: this prefix and 16 hex digits. */
        const val PART_PREFIX = ".part-"
        /** A partial file this old belongs to a transfer that can no longer finish. */
        const val STALE_MS = 24L * 60 * 60 * 1000

        /**
         * The partial files being written in this process, by the transfer writing each. Held weakly: a transfer nothing
         * refers to any more can never write again, so its leftover is swept as usual. Partial names are random 64-bit.
         */
        private val writing = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, String>())

        fun isPartial(name: String) = name.length == PART_PREFIX.length + 16 && name.startsWith(PART_PREFIX) &&
            name.substring(PART_PREFIX.length).all { it in '0'..'9' || it in 'a'..'f' }

        fun hash(file: File): ByteArray = hash(file.inputStream())

        fun hash(input: InputStream): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            input.use { while (true) { val n = it.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
            return digest.digest()
        }

        private fun split(name: String): Pair<String, String> {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        }
    }
}

/** A file kept by [FileInbox]: its name as saved and where it is. */
class Received(val name: String, val ref: String, private val open: () -> InputStream) {
    fun readBytes(): ByteArray = open().use { it.readBytes() }
}

/** The folder received files land in (baseline 90): a directory, or on Android the folder picked once. */
interface InboxFolder {
    /** Every name in the folder now, from one listing (never a lookup per name, INV-312). */
    fun names(): Set<String>

    /** A new, empty partial file named [name], or null when it cannot be made. */
    fun createPartial(name: String): Partial?

    /** Moves [partial] to [name] only when nothing has that name; the kept file, or null when the name is taken. */
    fun publish(partial: Partial, name: String): Received?

    /** Bytes free for new files, or -1 when the folder cannot say. */
    fun freeBytes(): Long

    /** The partial files in the folder (named as [FileInbox.isPartial]), for sweeping. */
    fun partials(): List<Partial>

    interface Partial {
        val name: String
        /** When it was last written, in ms since the epoch. */
        val modifiedAt: Long
        fun output(): OutputStream
        fun input(): InputStream
        fun delete()
        /**
         * Forces the written bytes to storage (INV-596); a backend that cannot throws, and its caller refuses the file.
         * No default: an empty one let the picked-folder backend publish unsynced files (INV-617).
         */
        fun sync()
    }
}

/**
 * Selected-only backend contract. Published transfers the partial's ownership; Collision proves a taken name;
 * Refused proves no publication; Unknown retains issued/uncertain ownership and forbids blind partial deletion.
 * Implementing this contract alone does not qualify a filesystem or DocumentsProvider backend.
 */
interface RelayPublicationFolder {
    enum class PartialPresence { ABSENT, PRESENT, UNKNOWN }
    sealed class Result {
        class Published(val received: Received) : Result()
        data object Collision : Result()
        data object Refused : Result()
        data object Unknown : Result()
    }
    /** Exactly one selected naming snapshot, or null when listing is unavailable. No legacy empty fallback. */
    fun relayNames(): Set<String>?
    /** One attempt only. The caller supplies current actor authorization before issuing this operation. */
    fun publishRelay(partial: InboxFolder.Partial, name: String): Result
    /** Exact owned-partial observation; inability is UNKNOWN, never inferred from an empty legacy list. */
    fun relayPartialPresence(partial: InboxFolder.Partial): PartialPresence
}

/** Fixed qualified Directory backend, resolved only by the receiving storage worker under live target authority.
 * Publication continues through the original folder wrapper, retaining its authorization checks.
 */
interface RelayResumeFolder {
    fun relayResumeDirectory(): DirectoryFolder
}

/** A directory on this device's file system. */
class DirectoryFolder(private val dir: File, private val sync: FileSync = FileSync.Platform) :
    InboxFolder, RelayPublicationFolder, RelayResumeFolder {
    /** How bytes and names reach storage (INV-596); tests record the order. */
    interface FileSync {
        fun file(file: File)
        fun directory(dir: File)

        object Platform : FileSync {
            override fun file(file: File) { FileOutputStream(file, true).use { it.fd.sync() } }

            /** Best effort: a folder that cannot be opened for sync (not Linux) leaves the rename to the OS. */
            override fun directory(dir: File) {
                try { java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) } }
                catch (_: IOException) { } catch (_: UnsupportedOperationException) { }
            }
        }
    }

    override fun relayResumeDirectory(): DirectoryFolder = this
    internal fun resumeRoot(): File? {
        dir.mkdirs()
        return dir.canonicalFile.takeIf { !Files.isSymbolicLink(dir.toPath()) && it.isDirectory }
    }
    internal fun resumePartial(name: String): InboxFolder.Partial? = if (FileInbox.isPartial(name))
        File(dir, name).takeIf { it.canonicalFile.parentFile == dir.canonicalFile &&
            Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }?.let(::Part) else null

    private inner class Part(val file: File) : InboxFolder.Partial {
        val relayOwner: DirectoryFolder get() = this@DirectoryFolder
        override val name: String get() = file.name
        override val modifiedAt: Long get() = file.lastModified()
        override fun output(): OutputStream = file.outputStream()
        override fun input(): InputStream = file.inputStream()
        override fun delete() { file.delete() }
        override fun sync() { sync.file(file) }
    }

    override fun names(): Set<String> = dir.list()?.toSet().orEmpty()

    override fun createPartial(name: String): InboxFolder.Partial? {
        dir.mkdirs()
        val file = File(dir, name)
        if (file.canonicalFile.parentFile != dir.canonicalFile) return null
        return try { if (file.createNewFile()) Part(file) else null } catch (_: IOException) { null }
    }

    override fun publish(partial: InboxFolder.Partial, name: String): Received? {
        val from = (partial as Part).file
        val target = File(dir, name)
        if (target.canonicalFile.parentFile != dir.canonicalFile) return null
        return try {
            Files.move(from.toPath(), target.toPath()) // no REPLACE_EXISTING: fails rather than overwrite
            sync.directory(dir)
            target.setExecutable(false, false)
            Received(target.name, target.path) { target.inputStream() }
        } catch (_: FileAlreadyExistsException) {
            null
        }
    }

    override fun relayNames(): Set<String>? = dir.list()?.toSet()

    /** Selected publication keeps collision separate from an unsupported or uncertain issued operation. */
    override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result {
        val paths = try {
            val owned = partial as? Part ?: return RelayPublicationFolder.Result.Refused
            if (owned.relayOwner !== this) return RelayPublicationFolder.Result.Refused
            val root = dir.canonicalFile
            val source = owned.file
            val target = File(dir, name)
            val component = name.isNotEmpty() && name != "." && name != ".." && !name.startsWith('.') &&
                name == name.trim() && name == CallFrame.stripUnsafe(name) && name.none { it in "\\/:*?\"<>|" }
            if (!component || File(name).isAbsolute ||
                source.canonicalFile.parentFile != root || target.canonicalFile.parentFile != root ||
                !FileInbox.isPartial(source.name) || !Files.isRegularFile(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                return RelayPublicationFolder.Result.Refused
            if (Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return RelayPublicationFolder.Result.Collision
            source to target
        } catch (_: Exception) { return RelayPublicationFolder.Result.Refused }
        val (source, target) = paths
        return try {
            Files.move(source.toPath(), target.toPath()) // Same no-REPLACE_EXISTING policy; no retries.
            sync.directory(dir)
            target.setExecutable(false, false)
            RelayPublicationFolder.Result.Published(Received(target.name, target.path) { target.inputStream() })
        } catch (_: FileAlreadyExistsException) {
            try {
                if (Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                    Files.isRegularFile(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) RelayPublicationFolder.Result.Collision
                else RelayPublicationFolder.Result.Unknown
            } catch (_: Exception) { RelayPublicationFolder.Result.Unknown }
        } catch (_: Exception) { RelayPublicationFolder.Result.Unknown }
    }

    /** Selected cleanup distinguishes proved absence from an inaccessible/indeterminate path. */
    override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence = try {
        val owned = partial as? Part
        if (owned == null || owned.relayOwner !== this || !FileInbox.isPartial(owned.file.name) || owned.file.canonicalFile.parentFile != dir.canonicalFile)
            RelayPublicationFolder.PartialPresence.UNKNOWN
        else {
            val path = owned.file.toPath()
            when {
                Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) -> RelayPublicationFolder.PartialPresence.ABSENT
                Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) -> RelayPublicationFolder.PartialPresence.PRESENT
                else -> RelayPublicationFolder.PartialPresence.UNKNOWN
            }
        }
    } catch (_: Exception) { RelayPublicationFolder.PartialPresence.UNKNOWN }


    override fun freeBytes(): Long { dir.mkdirs(); return dir.usableSpace }

    override fun partials(): List<InboxFolder.Partial> =
        dir.listFiles()?.filter { it.isFile && FileInbox.isPartial(it.name) }?.map { Part(it) }.orEmpty()
}
