/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Explicit IDs or every match of the complete current Library game query, never navigation results. */
enum class LibraryCaptureMode { Selected, AllMatches }

/**
 * Exact displayed draft/query/data evidence. [matchCount] is the complete query count for AllMatches and the
 * persisted draft count for Selected; neither a loaded page count nor an unknown remote total is accepted.
 */
class LibraryCaptureCommand private constructor(val operationId: UUID, val expected: LibrarySelectionSnapshot,
    val query: LibraryGameQuery, val mode: LibraryCaptureMode, private val legacyDisplayed: LibraryPlatformRead.Ready?,
    val matchCount: Long, val unified: UnifiedLibrarySummary?, internal val matches: LibraryPreviewMembership?) {
    /** Historical source/constructor surface; a unified command never fabricates local browse authority. */
    constructor(operationId: UUID, expected: LibrarySelectionSnapshot, query: LibraryGameQuery,
        mode: LibraryCaptureMode, displayed: LibraryPlatformRead.Ready, matchCount: Long) :
        this(operationId, expected, query, mode, displayed, matchCount, null, null)

    constructor(operationId: UUID, expected: LibrarySelectionSnapshot, query: LibraryGameQuery,
        mode: LibraryCaptureMode, unified: UnifiedLibrarySummary, matchCount: Long) :
        this(operationId, expected, query, mode, null, matchCount, unified, null)

    /** Both the visible result and an effective-genre draft are bound to the exact resolver output. */
    constructor(operationId: UUID, expected: LibrarySelectionSnapshot, query: LibraryGameQuery,
        mode: LibraryCaptureMode, displayed: LibraryEffectiveGenreSearchInput.UnifiedMatches) :
        this(operationId, expected, query, mode, null,
            if (mode == LibraryCaptureMode.Selected) expected.selectedCount else displayed.games.size.toLong(),
            displayed.summary, LibraryPreviewMembership.freeze(query, displayed))

    val displayed: LibraryPlatformRead.Ready get() = checkNotNull(legacyDisplayed)

    /** Retain old named copy arguments and exact old command fields for existing producers. */
    fun copy(operationId: UUID = this.operationId, expected: LibrarySelectionSnapshot = this.expected,
        query: LibraryGameQuery = this.query, mode: LibraryCaptureMode = this.mode,
        displayed: LibraryPlatformRead.Ready? = legacyDisplayed, matchCount: Long = this.matchCount): LibraryCaptureCommand =
        LibraryCaptureCommand(operationId, expected, query, mode, displayed, matchCount, unified, matches)

    operator fun component1() = operationId
    operator fun component2() = expected
    operator fun component3() = query
    operator fun component4() = mode
    operator fun component5() = displayed
    operator fun component6() = matchCount
    override fun equals(other: Any?): Boolean = other is LibraryCaptureCommand && operationId == other.operationId &&
        expected == other.expected && query == other.query && mode == other.mode &&
        legacyDisplayed == other.legacyDisplayed && matchCount == other.matchCount && unified == other.unified &&
        matches?.digest == other.matches?.digest
    override fun hashCode(): Int {
        var result = operationId.hashCode()
        result = 31 * result + expected.hashCode(); result = 31 * result + query.hashCode()
        result = 31 * result + mode.hashCode(); result = 31 * result + (legacyDisplayed?.hashCode() ?: 0)
        result = 31 * result + matchCount.hashCode()
        if (unified != null) result = 31 * result + unified.hashCode()
        return matches?.let { 31 * result + it.digest.hashCode() } ?: result
    }
    override fun toString(): String = "LibraryCaptureCommand(operationId=$operationId, expected=$expected, " +
        "query=$query, mode=$mode, displayed=$legacyDisplayed, matchCount=$matchCount)"

    internal fun digest(): String {
        expected.context.encoded()
        require(expected.context.specification == query.specification && expected.epoch > 0 &&
            expected.revision >= 0 && expected.selectedCount in 0..LibrarySelectionRows.MAX_TARGETS &&
            (expected.revision > 0 || expected.selectedCount == 0L))
        require(matchCount in 0..LibraryCaptureRows.MAX_TARGETS)
        require(mode != LibraryCaptureMode.Selected || matchCount == expected.selectedCount)
        if (unified != null) {
            require(query.unified && legacyDisplayed == null)
            LibraryUnifiedCaptureIdentity.validate(this)
            return MessageDigest.getInstance("SHA-256").digest(identity().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        require(!query.unified && legacyDisplayed != null && matches == null)
        require(displayed.summary.scope == query.scope && displayed.filter == query.filter &&
            (mode != LibraryCaptureMode.AllMatches || displayed.summary.completeScope) && displayed.summary.visibleCount >= 0 &&
            (mode != LibraryCaptureMode.AllMatches || matchCount <= displayed.summary.visibleCount))
        if (query.collection != null) {
            val proof = displayed.collection
            requireNotNull(proof)
            require(proof == displayed.summary.collection)
            require(proof.collectionId == query.collection.collectionId)
            require(proof.generation == expected.generation && proof.epoch == expected.epoch)
            require(proof.collectionsRevision >= 0 && proof.collectionRevision > 0)
        } else {
            require(displayed.collection == null && displayed.summary.collection == null)
        }
        require(displayed.change.generation == expected.generation.toString() && displayed.change.browseId != null)
        require(displayed.summary.browseId.toString() == displayed.change.browseId &&
            displayed.summary.userStateEpoch == displayed.change.gameState &&
            displayed.summary.unavailableCount in 0..displayed.summary.visibleCount &&
            displayed.summary.unclassifiedCount in 0..displayed.summary.visibleCount)
        require(displayed.authority.generation == expected.generation &&
            displayed.authority.browseId == displayed.summary.browseId &&
            displayed.authority.browseHeadRevision == displayed.change.browseHeadRevision &&
            displayed.authority.browseClock == displayed.change.browseClock &&
            displayed.authority.membershipRevision == displayed.change.membership &&
            // A historical authority omits only the historical zero fence, never a new nonzero proof revision.
            (displayed.authority.aliasClock ?: 0L) == displayed.change.aliasClock)
        val identity = identity()
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Fixed-field scope identity, bounded independently of the caller's platform-group collection. */
    internal fun identity(): String {
        if (unified != null) return LibraryUnifiedCaptureIdentity.encode(this)
        val change = displayed.change
        require(listOf(change.browseHeadRevision, change.gameState, change.roots, change.membership,
            change.folderChoices, change.browseClock, change.storeRevision, change.aliasClock).all { it >= 0 })
        require(UUID.fromString(change.generation).toString() == change.generation)
        require(change.browseId != null && UUID.fromString(change.browseId).toString() == change.browseId)
        val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use { out ->
            if (query.collection == null) {
                out.writeInt(if (displayed.authority.aliasClock == null) 1 else 3)
                out.writeUTF(operationId.toString())
                out.writeUTF(expected.generation.toString()); out.writeLong(expected.epoch)
                out.writeUTF(expected.context.id.toString()); out.writeUTF(query.specification)
                out.writeLong(expected.revision); out.writeLong(expected.selectedCount)
                out.writeUTF(mode.name); out.writeLong(matchCount)
                out.writeUTF(change.generation); out.writeUTF(change.browseId)
                out.writeLong(change.browseHeadRevision); out.writeLong(change.gameState); out.writeLong(change.roots)
                out.writeLong(change.membership); out.writeLong(change.folderChoices)
                out.writeLong(change.browseClock); out.writeLong(change.storeRevision)
                out.writeLong(displayed.summary.visibleCount); out.writeLong(displayed.summary.unavailableCount)
                out.writeLong(displayed.summary.unclassifiedCount)
                out.writeUTF(displayed.summary.sourceBuildId.toString())
                out.writeBoolean(displayed.summary.completeScope)
            } else {
                out.writeInt(if (displayed.authority.aliasClock == null) 2 else 4)
                out.writeUTF(operationId.toString())
                out.writeUTF(expected.generation.toString()); out.writeLong(expected.epoch)
                out.writeUTF(expected.context.id.toString()); out.writeUTF(query.specification)
                out.writeLong(expected.revision); out.writeLong(expected.selectedCount)
                out.writeUTF(mode.name); out.writeLong(matchCount)
                out.writeUTF(change.generation); out.writeUTF(change.browseId)
                out.writeLong(change.browseHeadRevision); out.writeLong(change.gameState); out.writeLong(change.roots)
                out.writeLong(change.membership); out.writeLong(change.folderChoices)
                out.writeLong(change.browseClock); out.writeLong(change.storeRevision)
                out.writeLong(displayed.summary.visibleCount); out.writeLong(displayed.summary.unavailableCount)
                out.writeLong(displayed.summary.unclassifiedCount)
                out.writeUTF(displayed.summary.sourceBuildId.toString())
                out.writeBoolean(displayed.summary.completeScope)
                val proof = displayed.collection!!
                out.writeUTF(proof.generation.toString())
                out.writeLong(proof.epoch)
                out.writeUTF(proof.collectionId.toString())
                out.writeLong(proof.collectionsRevision)
                out.writeLong(proof.collectionRevision)
            }
            displayed.authority.aliasClock?.let(out::writeLong)
        } }.toByteArray()
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }
}

/** A Ready capture is inspection-only. Capturing is incomplete, including after process loss; it cannot resume. */
enum class LibraryCaptureState { Capturing, Ready, Incomplete }

/** Resource/failure facts, never an inferred rollback or successful Favorite addition. */
enum class LibraryCaptureFailure { Cancelled, Deadline, Capacity, Changed, Invalid, Unavailable }

/** Persisted capture progress only; the store has not changed Favorites. */
data class LibraryCapturedSnapshot(val operationId: UUID, val snapshotId: UUID, val generation: UUID,
    val epoch: Long, val context: LibrarySelectionContext, val state: LibraryCaptureState,
    val expectedCount: Long, val capturedCount: Long, val visitedCount: Long, val failure: LibraryCaptureFailure?) {
    val inspectionOnly: Boolean get() = true
}

/** One immutable captured target. An ineligible original is represented instead of following a replacement ID. */
data class LibraryCapturedTarget(val gameId: UUID, val identityLinkRevision: Long, val eligibleAtCapture: Boolean,
    val favoriteAtCapture: Boolean?, val favoriteRevision: Long)

/** A bounded inspection cursor belongs to one sealed snapshot, not to a mutable Library view. */
data class LibraryCaptureCursor(val snapshotId: UUID, val afterGameId: UUID)

/** Up to48 immutable targets and one keyset cursor. */
data class LibraryCapturedPage(val snapshot: LibraryCapturedSnapshot, val targets: List<LibraryCapturedTarget>,
    val next: LibraryCaptureCursor?)

/** Exact persisted result, explicit refusal, or uncertainty requiring read-only resolution of the same command. */
sealed interface LibraryCaptureResult {
    data class Recorded(val snapshot: LibraryCapturedSnapshot) : LibraryCaptureResult
    data class Retired(val operationId: UUID) : LibraryCaptureResult
    data class Unknown(val operationId: UUID) : LibraryCaptureResult
    data object NotRecorded : LibraryCaptureResult
    data object InvalidCommand : LibraryCaptureResult
    data object OperationIdReused : LibraryCaptureResult
    data object Changed : LibraryCaptureResult
    data object Capacity : LibraryCaptureResult
    data object Busy : LibraryCaptureResult
}

/** One purpose-specific capture owner; no implicit start, replay, Favorite write, network or source-file access. */
class LibraryBulkCapture internal constructor(private val store: DurableStore) {
    /** Bounded stored contexts only; failure throws, and inspection grants no cleanup or execution. */
    suspend fun historyContexts(): List<LibrarySelectionContext> =
        store.assetTransaction { meta -> LibraryCaptureContexts.read(this, meta) }

    /** Bounded inspection, including incomplete and older-epoch records; it grants no resumed work. */
    suspend fun history(context: LibrarySelectionContext, after: LibraryCaptureHistoryCursor? = null): LibraryCaptureHistoryRead {
        context.encoded()
        currentCoroutineContext().ensureActive()
        return try { store.assetTransaction { meta -> LibraryCaptureRows.history(this, meta, context, after) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { LibraryCaptureHistoryRead.Unknown }
    }

    /** A live consumer holds this lease for its whole operation, rather than one page read. */
    suspend fun use(snapshot: LibraryCapturedSnapshot): LibraryCaptureUse? {
        if (snapshot.state != LibraryCaptureState.Ready) return null
        val lease = store.libraryCaptureUses.acquire(snapshot) ?: return null
        try {
            val valid = store.assetTransaction { meta -> meta.generation == snapshot.generation.toString() &&
                LibraryCaptureRows.captured(this, snapshot.operationId) == snapshot }
            if (!valid) { lease.close(); return null }
            return lease
        } catch (failure: Throwable) { lease.close(); throw failure }
    }

    /** Resolve uncertainty read-only, without acquiring an execution or cleanup permit. */
    suspend fun resolveRetire(command: LibraryCaptureRetireCommand): LibraryCaptureRetireResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) { return LibraryCaptureRetireResult.InvalidCommand }
        currentCoroutineContext().ensureActive()
        return try { store.assetTransaction { meta -> LibraryCaptureRetirement.resolve(this, meta, command, digest) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { LibraryCaptureRetireResult.Unknown(command.operationId) }
    }

    /** Explicit cleanup refuses a live capture, same-snapshot consumer or durable Favorite dependency. */
    suspend fun retire(command: LibraryCaptureRetireCommand): LibraryCaptureRetireResult {
        val digest = try { command.digest() } catch (_: IllegalArgumentException) { return LibraryCaptureRetireResult.InvalidCommand }
        val known = resolveRetire(command)
        if (known != LibraryCaptureRetireResult.NotRecorded) return known
        if (!store.libraryCaptureGate.tryLock()) return LibraryCaptureRetireResult.Busy
        try {
            val lease = store.libraryCaptureUses.retire(command.expected) ?: return LibraryCaptureRetireResult.Busy
            try {
                return try { store.callerBoundTransaction { meta -> LibraryCaptureRows.retire(this, meta, command, digest) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { LibraryCaptureRetireResult.Unknown(command.operationId) }
            } finally { lease.close() }
        } finally { store.libraryCaptureGate.unlock() }
    }

    /** Read-only exact operation resolution; it never fills a partial snapshot from the current query. */
    suspend fun resolve(command: LibraryCaptureCommand): LibraryCaptureResult {
        val digest = validated(command) ?: return LibraryCaptureResult.InvalidCommand
        currentCoroutineContext().ensureActive()
        return try { store.assetTransaction { meta -> LibraryCaptureRows.resolve(this, meta, command, digest) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LibraryCaptureResult.Unknown(command.operationId) }
    }

    /** Inspect at most48 sealed targets. A partial/failed job cannot masquerade as a usable target set. */
    suspend fun page(command: LibraryCaptureCommand, after: LibraryCaptureCursor? = null): LibraryCapturedPage {
        val digest = requireNotNull(validated(command))
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibraryCaptureRows.page(this, meta, command, digest, after) }
    }

    /** Exact original sealed snapshot inspection, even after a later receipt epoch. No action is resumed. */
    suspend fun page(snapshot: LibraryCapturedSnapshot, after: LibraryCaptureCursor? = null): LibraryCapturedPage {
        snapshot.context.encoded()
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibraryCaptureRows.page(this, meta, snapshot, after) }
    }

    /** Current eligible previews for one immutable target page; absent originals remain explicit nulls. */
    suspend fun previews(snapshot: LibraryCapturedSnapshot, after: LibraryCaptureCursor? = null): LibraryCapturedPreviewPage {
        snapshot.context.encoded()
        currentCoroutineContext().ensureActive()
        return store.assetTransaction { meta -> LibraryCapturedPreviews.page(this, meta, snapshot, after) }
    }

    /**
     * Capture exactly once. Both the reader and writer are structured children of this action; the reader sends a
     * bounded page and waits for its durable acknowledgment before reading another. Restart/retry reports the old
     * job, and only a fresh explicit operation may start a new capture. No effects are resumed by inspection.
     */
    suspend fun capture(command: LibraryCaptureCommand): LibraryCaptureResult {
        val digest = validated(command) ?: return LibraryCaptureResult.InvalidCommand
        val known = resolve(command)
        if (known != LibraryCaptureResult.NotRecorded) return known
        // Read-only retries bypass the optional-work budget. Waiting consumes the existing full deadline.
        return try {
            withTimeout(CAPTURE_MILLIS) {
                LibraryBackgroundWork.run { captureOwned(command, digest) }
            }
        } catch (_: LibraryBackgroundBusyException) {
            LibraryCaptureResult.Busy
        } catch (_: TimeoutCancellationException) {
            // Waiting may end before admission; never infer rollback of an uncertain writer acknowledgment.
            LibraryCaptureResult.Unknown(command.operationId)
        }
    }

    private suspend fun captureOwned(command: LibraryCaptureCommand, digest: String): LibraryCaptureResult {
        // Another caller may have recorded this exact operation while we waited. Never create it again.
        val known = resolve(command)
        if (known != LibraryCaptureResult.NotRecorded) return known
        if (!store.libraryCaptureGate.tryLock()) return LibraryCaptureResult.Busy
        var created = false
        val deadline = android.os.SystemClock.elapsedRealtime() + CAPTURE_MILLIS
        val caller = currentCoroutineContext()
        fun live() {
            caller.ensureActive()
            if (android.os.SystemClock.elapsedRealtime() >= deadline)
                throw LibraryCaptureRejected(LibraryCaptureFailure.Deadline)
        }
        try {
            return withTimeout(CAPTURE_MILLIS) {
                if (!store.libraryCaptureHeadroom(command.matchCount)) return@withTimeout LibraryCaptureResult.Capacity
                val admitted = store.callerBoundTransaction { meta ->
                    live()
                    LibraryCaptureRows.admit(this, meta, command, digest, System.currentTimeMillis())
                }
                if (!admitted.created) return@withTimeout admitted.result
                created = true
                val snapshot = (admitted.result as LibraryCaptureResult.Recorded).snapshot
                coroutineScope {
                    val pages = Channel<ReadFrame>(Channel.RENDEZVOUS)
                    val acknowledgments = Channel<Unit>(Channel.RENDEZVOUS)
                    val reader = launch(Dispatchers.IO) {
                        try {
                            store.libraryCaptureRead { meta, readerLive ->
                                fun checkLive() { live(); readerLive() }
                                LibraryCaptureEnumeration.read(this, meta, command, ::checkLive) { frame ->
                                    checkLive(); pages.send(ReadFrame(frame, ::checkLive)); acknowledgments.receive()
                                    if (!frame.complete) checkLive()
                                }
                            }
                        } finally { pages.close() }
                    }
                    try {
                        var recorded = snapshot
                        for (read in pages) {
                            val frame = read.frame
                            read.checkReader()
                            if (!store.libraryCaptureHeadroom(command.matchCount)) throw CaptureCapacity()
                            recorded = store.callerBoundTransaction { meta ->
                                read.checkReader()
                                if (frame.complete) LibraryCaptureRows.seal(this, meta, command, digest,
                                    snapshot.snapshotId, frame.visited, read.checkReader)
                                else LibraryCaptureRows.append(this, meta, command, digest, snapshot.snapshotId,
                                    frame.targets, frame.visited, frame.afterGameId)
                                        .also { read.checkReader() }
                            }
                            acknowledgments.send(Unit)
                        }
                        reader.join()
                        check(recorded.state == LibraryCaptureState.Ready)
                        LibraryCaptureResult.Recorded(recorded)
                    } finally {
                        reader.cancel()
                        pages.cancel(); acknowledgments.cancel()
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            return if (created) incomplete(command, digest, LibraryCaptureFailure.Deadline)
                else LibraryCaptureResult.Unknown(command.operationId)
        } catch (cancelled: CancellationException) {
            if (created) incomplete(command, digest, LibraryCaptureFailure.Cancelled)
            throw cancelled
        } catch (failure: LibraryCaptureRejected) {
            return if (created) incomplete(command, digest, failure.reason)
                else LibraryCaptureResult.Unknown(command.operationId)
        } catch (_: CaptureCapacity) {
            return if (created) incomplete(command, digest, LibraryCaptureFailure.Capacity)
                else LibraryCaptureResult.Capacity
        } catch (_: Exception) {
            // A writer exception is not rollback proof. Incomplete updates only an unsealed job; readback may find
            // Ready if its final COMMIT succeeded but acknowledgment was lost. Resolve before any new operation.
            return if (created) incomplete(command, digest, LibraryCaptureFailure.Unavailable)
                else LibraryCaptureResult.Unknown(command.operationId)
        } finally { store.libraryCaptureGate.unlock() }
    }

    private suspend fun incomplete(command: LibraryCaptureCommand, digest: String,
        failure: LibraryCaptureFailure): LibraryCaptureResult = withContext(NonCancellable + Dispatchers.IO) {
        try { store.assetTransaction { meta -> LibraryCaptureRows.incomplete(this, meta, command, digest, failure) } }
        catch (_: Exception) { LibraryCaptureResult.Unknown(command.operationId) }
    }

    private fun validated(command: LibraryCaptureCommand): String? = try { command.digest() }
        catch (_: IllegalArgumentException) { null }

    private class CaptureCapacity : RuntimeException()
    private data class ReadFrame(val frame: LibraryCaptureEnumeration.Frame, val checkReader: () -> Unit)
    /** Existing logical reservation limit, shared with explicit-list consumers rather than copied there. */
    companion object {
        const val MAX_TARGETS = LibraryCaptureRows.MAX_TARGETS
        private const val CAPTURE_MILLIS = 60_000L
    }
}

/** Frozen search results, independent of display order. The map is a read-only snapshot under the capture limit. */
internal class LibraryPreviewMembership private constructor(private val links: Map<UUID, Long>, val digest: String,
    val specification: String) {
    val size: Long get() = links.size.toLong()
    operator fun get(id: UUID): Long? = links[id]

    companion object {
        fun freeze(query: LibraryGameQuery,
            displayed: LibraryEffectiveGenreSearchInput.UnifiedMatches): LibraryPreviewMembership {
            require(query.matchesInterpretation(displayed.parsed) &&
                (query.effectiveGenres == null || query.effectiveGenres == displayed.authority) &&
                query.displayedTitles == displayed.displayedTitles)
            val games = displayed.games
            require(games.size.toLong() <= LibraryCaptureRows.MAX_TARGETS)
            val links = sortedMapOf<UUID, Long>()
            for (game in games) {
                require(game.identityLinkRevision > 0 && links.put(game.gameId, game.identityLinkRevision) == null)
            }
            val hash = MessageDigest.getInstance("SHA-256")
            val field = java.nio.ByteBuffer.allocate(24)
            for ((id, link) in links) {
                field.clear()
                field.putLong(id.mostSignificantBits)
                field.putLong(id.leastSignificantBits)
                field.putLong(link)
                hash.update(field.array())
            }
            // Bind card-title observations as well as exact membership for this capture.
            for ((id, title) in displayed.displayedTitles.toSortedMap()) {
                for (value in listOf(id, title)) {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                    hash.update(bytes)
                }
            }
            return LibraryPreviewMembership(Collections.unmodifiableMap(links),
                hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }, query.specification)
        }
    }
}

/** Unified request v5 retains its historical bytes. v6 appends an exact searched membership digest. */
internal object LibraryUnifiedCaptureIdentity {
    fun validate(command: LibraryCaptureCommand) {
        val summary = requireNotNull(command.unified)
        require(summary.scope == LibraryPages.scope(command.query.scope) &&
            summary.selection == LibraryPages.selection(command.query.filter))
        checkSummary(summary, command.expected.generation, command.expected.epoch)
        val pin = summary.stamp.pin
        require(command.query.localeTag == pin.build.localeTag && command.query.collationVersion == pin.build.sortVersion &&
            LibraryBrowseTitles(command.query.localeTag).normalizerVersion == pin.build.normalizerVersion &&
            command.query.collection?.collectionId == pin.collection?.collectionId)
        require(command.mode != LibraryCaptureMode.AllMatches || command.matchCount <= summary.totals.games)
        val searchedMatches = when (command.mode) {
            LibraryCaptureMode.AllMatches -> command.query.hasSearch
            LibraryCaptureMode.Selected -> command.query.effectiveGenres != null
        }
        require((command.matches != null) == searchedMatches)
        require(command.matches == null || command.matches.specification == command.query.specification)
        if (command.matches != null && command.mode == LibraryCaptureMode.AllMatches) {
            require(command.matches.size == command.matchCount)
        }
    }

    fun encode(command: LibraryCaptureCommand): String {
        validate(command)
        val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use { out ->
            out.writeInt(if (command.matches == null) 5 else 6)
            out.writeUTF(command.operationId.toString()); out.writeUTF(command.expected.generation.toString())
            out.writeLong(command.expected.epoch); out.writeUTF(command.expected.context.id.toString())
            out.writeUTF(command.query.specification); out.writeLong(command.expected.revision)
            out.writeLong(command.expected.selectedCount); out.writeUTF(command.mode.name); out.writeLong(command.matchCount)
            write(out, checkNotNull(command.unified))
            command.matches?.let { out.writeUTF(it.digest) }
        } }.toByteArray()
        return java.util.Base64.getEncoder().encodeToString(bytes).also {
            require(it.toByteArray(Charsets.UTF_8).size <= 12_288)
        }
    }

    private fun write(out: DataOutputStream, summary: UnifiedLibrarySummary) {
        fun text(value: String?) { out.writeBoolean(value != null); if (value != null) out.writeUTF(value) }
        fun number(value: Long?) { out.writeBoolean(value != null); if (value != null) out.writeLong(value) }
        out.writeUTF(summary.scope.name)
        when (val selector = summary.selection) {
            UnifiedLibrarySelection.All -> out.writeUTF("all")
            UnifiedLibrarySelection.UnresolvedLocal -> out.writeUTF("unresolved")
            is UnifiedLibrarySelection.RetroPlatform -> { out.writeUTF("platform"); out.writeUTF(selector.platformId) }
            is UnifiedLibrarySelection.ProviderKind -> { out.writeUTF("provider"); out.writeUTF(selector.kind.wire) }
        }
        val pin = summary.stamp.pin; val build = pin.build; val source = pin.currentSource
        out.writeUTF(pin.head.scopeKind); out.writeUTF(pin.head.indexId); out.writeLong(pin.head.revision)
        out.writeUTF(build.indexId); out.writeUTF(build.ownerGeneration); out.writeLong(build.sourceEpoch)
        out.writeLong(build.sourceStoreRevision); text(build.sourceBrowseId); number(build.sourceBrowseHeadRevision)
        out.writeLong(build.sourceBrowseClock); out.writeLong(build.sourceMembershipRevision)
        out.writeUTF(build.localeTag); out.writeUTF(build.sortVersion); out.writeLong(build.normalizerVersion)
        out.writeUTF(build.phase); number(build.activeSlot?.toLong()); text(build.afterGameId)
        out.writeLong(build.buildRevision); out.writeLong(build.outputRevision); out.writeLong(build.gameCount)
        out.writeLong(build.localCount); out.writeLong(build.providerOnlyCount); out.writeLong(build.providerKindCount)
        out.writeLong(pin.outputClock)
        out.writeUTF(source.provider.generation.toString()); out.writeLong(source.provider.epoch)
        out.writeLong(source.provider.storeRevision); text(source.browseId?.toString()); number(source.browseHeadRevision)
        out.writeLong(source.browseClock); out.writeLong(source.membershipRevision)
        out.writeUTF(source.localeTag); out.writeUTF(source.sortVersion); out.writeLong(source.normalizerVersion)
        out.writeLong(pin.choiceClock); out.writeBoolean(pin.collection != null)
        pin.collection?.let {
            out.writeUTF(it.generation.toString()); out.writeLong(it.epoch); out.writeUTF(it.collectionId.toString())
            out.writeLong(it.collectionsRevision); out.writeLong(it.collectionRevision)
        }
        out.writeLong(pin.aliasClock); out.writeLong(summary.totals.games)
        out.writeLong(summary.totals.unavailable); out.writeLong(summary.totals.unresolvedLocal)
    }

    /** Exact mirror for history retirement; legacy versions never enter this decoder. */
    fun read(input: java.io.DataInputStream, generation: UUID, epoch: Long): UnifiedLibrarySummary {
        fun bool(): Boolean = input.readUnsignedByte().let { require(it in 0..1); it == 1 }
        fun text(): String? = if (bool()) input.readUTF() else null
        fun number(): Long? = if (bool()) input.readLong() else null
        val scope = UnifiedLibraryScope.valueOf(input.readUTF())
        val selector = when (input.readUTF()) {
            "all" -> UnifiedLibrarySelection.All
            "unresolved" -> UnifiedLibrarySelection.UnresolvedLocal
            "platform" -> UnifiedLibrarySelection.RetroPlatform(input.readUTF())
            "provider" -> UnifiedLibrarySelection.ProviderKind(
                com.goldenageretro.persistence.providers.GameProviderKind(input.readUTF()))
            else -> error("Unknown unified capture selector")
        }
        val head = UnifiedLibraryHeadRow(input.readUTF(), input.readUTF(), input.readLong())
        val build = UnifiedLibraryBuildRow(input.readUTF(), input.readUTF(), input.readLong(), input.readLong(),
            text(), number(), input.readLong(), input.readLong(), input.readUTF(), input.readUTF(), input.readLong(),
            input.readUTF(), number()?.let { require(it == 1L); 1 }, text(), input.readLong(), input.readLong(),
            input.readLong(), input.readLong(), input.readLong(), input.readLong())
        val output = input.readLong()
        val provider = ProviderReadStamp(uuid(input.readUTF()), input.readLong(), input.readLong())
        val source = UnifiedLibrarySourceStamp(provider, text()?.let(::uuid), number(), input.readLong(),
            input.readLong(), input.readUTF(), input.readUTF(), input.readLong())
        val choices = input.readLong()
        val collection = if (bool()) LibraryCollectionScopeProof(uuid(input.readUTF()), input.readLong(),
            uuid(input.readUTF()), input.readLong(), input.readLong()) else null
        val pin = UnifiedLibraryViewPin(head, build, output, source, choices, collection, input.readLong())
        val totals = UnifiedLibraryTotals(input.readLong(), input.readLong(), input.readLong())
        return UnifiedLibrarySummary(UnifiedLibraryStamp(pin), selector, scope, totals).also {
            checkSummary(it, generation, epoch)
        }
    }

    private fun uuid(value: String): UUID = UUID.fromString(value).also { require(it.toString() == value) }

    private fun checkSummary(summary: UnifiedLibrarySummary, generation: UUID, epoch: Long) {
        val pin = summary.stamp.pin; val build = pin.build; val source = pin.currentSource
        (summary.selection as? UnifiedLibrarySelection.ProviderKind)?.let { require(it.kind in LibraryPages.PROVIDER_ROWS) }
        require(epoch > 0 && pin.head.scopeKind == "unified_library" && pin.head.revision > 0)
        uuid(pin.head.indexId); uuid(build.indexId); uuid(build.ownerGeneration)
        require(pin.head.indexId == build.indexId && build.ownerGeneration == generation.toString() && build.sourceEpoch == epoch)
        require(build.phase == "published" && build.activeSlot == null && build.sourceStoreRevision >= 0 &&
            build.buildRevision > 0 && build.outputRevision > 0 && pin.outputClock >= build.outputRevision)
        build.sourceBrowseId?.let(::uuid); build.afterGameId?.let(::uuid)
        require((build.sourceBrowseId == null && build.sourceBrowseHeadRevision == null) ||
            (build.sourceBrowseId != null && checkNotNull(build.sourceBrowseHeadRevision) > 0))
        require(build.sourceBrowseClock >= 0 && build.sourceMembershipRevision >= 0 &&
            build.normalizerVersion > 0 && build.localeTag.length in 1..64 && build.sortVersion.length in 1..128)
        require(build.gameCount >= 0 && build.localCount >= 0 && build.providerOnlyCount >= 0 &&
            Math.addExact(build.localCount, build.providerOnlyCount) == build.gameCount &&
            build.providerKindCount >= build.providerOnlyCount && build.providerKindCount <= Math.multiplyExact(128L, build.gameCount))
        require((build.afterGameId == null) == (build.gameCount == 0L))
        require(source.provider.generation == generation && source.provider.epoch == epoch && source.provider.storeRevision >= 0)
        require((source.browseId == null && source.browseHeadRevision == null) ||
            (source.browseId != null && checkNotNull(source.browseHeadRevision) > 0))
        require(source.browseClock >= 0 && source.membershipRevision >= 0 && source.localeTag == build.localeTag &&
            source.sortVersion == build.sortVersion && source.normalizerVersion == build.normalizerVersion &&
            pin.choiceClock >= 0 && pin.aliasClock >= 0)
        pin.collection?.let { require(it.generation == generation && it.epoch == epoch &&
            it.collectionsRevision >= 0 && it.collectionRevision > 0) }
        require(summary.totals.games in 0..build.gameCount && summary.totals.unavailable in 0..summary.totals.games &&
            summary.totals.unresolvedLocal in 0..summary.totals.games)
    }
}
