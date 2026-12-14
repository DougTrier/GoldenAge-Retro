/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.StatFs
import androidx.room.PooledConnection
import androidx.room.Transactor
import androidx.room.useWriterConnection
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteStatement
import java.util.UUID
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.takeWhile
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Internal transaction substrate. It is deliberately not yet wired to editable UI. */
internal class DurableStore private constructor(private val context: Context, private val name: String, private val path: String) {
    /** Local namespace identity, stable across generation recovery; never a portable capability. */
    internal val providerAuthority: String = MessageDigest.getInstance("SHA-256")
        .digest("GoldenageRetro/provider-store/v1\n$path".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private object ScheduledAdmission : AbstractCoroutineContextElement(Key) {
        object Key : CoroutineContext.Key<ScheduledAdmission>
    }
    private suspend fun <T> scheduled(block: suspend () -> T): T = withContext(ScheduledAdmission) { block() }
    private suspend fun admitWriter(): Boolean {
        if (coroutineContext[ScheduledAdmission.Key] == null) return admission.tryLock()
        admission.lock() // One already-bounded shared worker waits; no command replay.
        return true
    }
    @Volatile private var db: StoreDatabase? = null
    // Readers may bypass admission only after the writer that created store_meta has committed.
    @Volatile private var metaInitialized = false
    private val admission = Mutex()
    /**
     * Bounded concurrent WAL reader permits (DEF-01). Lock ordering DAG:
     * libraryReaderLease -> lifecycle -> admission -> concurrentReaders.
     * Readers never acquire admission while holding a permit, so close/recovery can drain permits deadlock-free.
     */
    private val concurrentReaders = Semaphore(READER_PERMITS)
    /** Tests only: holds the writer as a background worker would, so a user edit meets a busy store. */
    internal suspend fun holdWriterForTesting() = admission.lock()
    internal fun releaseWriterForTesting() = admission.unlock()
    internal val writerHeldForTesting: Boolean get() = admission.isLocked
    /** One live foreground scan owner across controllers sharing this store; never persisted. */
    internal val scanForegroundGate = Mutex()
    /** One live paged publisher, including the gaps between its transactions. Process death releases ownership. */
    internal val unifiedPublicationGate = Mutex()
    /** One bulk Library capture, shared by both screens/controllers; never restored as a live action. */
    internal val libraryCaptureGate = Mutex()
    internal val libraryCaptureUses = LibraryCaptureUses()
    internal val libraryFavoriteRunGate = Mutex()
    private val providerWatches = ProviderAuthorityWatches()
    private val lifecycle = Mutex()
    /** Only replacement/close and the single fixed Library reader take this lease, never ordinary edit queues. */
    private val libraryReaderLease = Mutex()
    private var queue: EditQueue? = null
    private var navigationQueue: NavigationQueue? = null
    private var genreQueue: UserGenreQueue? = null
    private var collectionQueue: CollectionEditQueue? = null
    @Volatile private var closed = false
    @Volatile private var recovering = false
    private var assetImports: AssetImports? = null
    private var scanStaging: ScanStaging? = null
    private var scanAdmissions: ScanAdmissionCheckpoints? = null
    private var scanScheduler: ScanAdmissionScheduler? = null
    private var scanPublicationReceipts: ScanPublicationReceipts? = null
    private var rootScopeRelations: RootScopeRelations? = null
    private var reconciliationProvenance: RootReconciliationProvenances? = null
    private var reconciliationOutcomes: ReconciliationOutcomes? = null
    private var currentReconciliationOutcomes: CurrentReconciliationOutcomes? = null
    private var classificationProposals: ClassificationProposals? = null
    private var manualMappings: ManualMappings? = null
    private var classificationConflicts: ClassificationConflicts? = null
    /** Advances whenever the open database is closed, by recovery inspection or close (baseline 250). */
    private val databaseTurns = MutableStateFlow(0L)

    /** Optional reconciliation samples space before entering its writer transaction. */
    internal suspend fun reconciliationHeadroom(estimatedPeakBytes: Long): Boolean = withContext(Dispatchers.IO) {
        val space = ScanTrace.time("statfs") { StatFs(DatabaseGenerations.directory(context, name).path) }
        ReconciliationGrowthBudget.hasHeadroom(space.availableBytes, space.totalBytes, estimatedPeakBytes)
    }

    suspend fun assets(): AssetImports = lifecycle.withLock {
        check(!closed)
        snapshot()
        assetImports ?: AssetImports(this, DurableFiles.open(context,
            "assets-${DatabaseGenerations.directory(context, name).name.removePrefix("database-")}"))
            .also { assetImports = it }
    }

    // Called while AssetImports holds its work lock. Recovery/close drain that lock first;
    // normal settings writes need not wait for retained-generation integrity inspection.
    internal suspend fun stageRetention(operationId: UUID): StageRetention = withContext(Dispatchers.IO) {
        check(!closed && !recovering)
        StageReferences.inspect(context, name, operationId)
    }

    /** Inspection-only Library selection drafts use the same process-shared store and writer admission. */
    fun librarySelections(): LibrarySelections = LibrarySelections(this)
    fun libraryFavorites(): LibraryFavorites = LibraryFavorites(this)

    /** Inspection-only immutable target capture; this boundary exposes no Favorite mutation. */
    fun libraryBulkCapture(): LibraryBulkCapture = LibraryBulkCapture(this)

    /** Physical optional-work headroom, separate from encoded record accounting and ordinary Undo retention. */
    internal suspend fun libraryCaptureHeadroom(targets: Long): Boolean = withContext(Dispatchers.IO) {
        require(targets in 0..LibraryCaptureRows.MAX_TARGETS)
        val peak = Math.addExact(Math.multiplyExact(targets, 2048L), 64L * 1024 * 1024)
        val space = StatFs(DatabaseGenerations.directory(context, name).path)
        ReconciliationGrowthBudget.hasHeadroom(space.availableBytes, space.totalBytes, peak)
    }

    /**
     * A single fixed reader transaction. Its caller runs in a structured child; writer acknowledgments run in the
     * parent, outside Room's reader context. The reader lease keeps recovery/close from replacing its database;
     * writer admission is released before enumeration. No connection or statement escapes the callback.
     */
    internal suspend fun <T> libraryCaptureRead(block: suspend PooledConnection.(StoreMeta, () -> Unit) -> T): T {
        check(libraryCaptureGate.isLocked)
        return librarySnapshotRead({ throw LibraryCaptureRejected(LibraryCaptureFailure.Capacity) }, block)
    }

    internal suspend fun <T> librarySearchRead(block: suspend PooledConnection.(StoreMeta, () -> Unit) -> T): T =
        librarySnapshotRead({ error("Search snapshot WAL budget reached") }, block)

    internal suspend fun <T> libraryPublicationRead(block: suspend PooledConnection.(StoreMeta, () -> Unit) -> T): T =
        librarySnapshotRead({ throw java.io.IOException("Publication verification WAL budget reached") }, block)

    private class SnapshotTarget(val database: StoreDatabase, val wal: java.io.File)

    private suspend fun <T> librarySnapshotRead(onCapacity: () -> Nothing,
        block: suspend PooledConnection.(StoreMeta, () -> Unit) -> T): T = withContext(Dispatchers.IO) {
        libraryReaderLease.withLock {
            // A cold store has no active manifest until database() prepares its first generation.
            val ready = db?.takeIf { metaInitialized && !closed && !recovering }
            val target = ready?.let {
                val wal = java.io.File(DatabaseGenerations.activeFile(context, name).path + "-wal")
                if (wal.length() <= CAPTURE_WAL_LIMIT) SnapshotTarget(it, wal) else null
            } ?: run {
                admission.withLock {
                    val writerAcquiredAt = System.nanoTime()
                    try {
                        check(!closed && !recovering)
                        // Resolve active WAL inside writer admission after database() so generation switches never race.
                        val currentDb = database()
                        if (!metaInitialized) {
                            currentDb.useWriterConnection { writer ->
                                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                                    initialize(this)
                                }
                            }
                            metaInitialized = true
                        }
                        val wal = java.io.File(DatabaseGenerations.activeFile(context, name).path + "-wal")
                        if (wal.length() > CAPTURE_WAL_LIMIT) reclaimWal(currentDb)
                        SnapshotTarget(currentDb, wal)
                    } finally {
                        ScanTrace.writerHeld(writerAcquiredAt)
                    }
                }
            }
            val database = target.database
            val wal = target.wal
            val caller = coroutineContext
            fun live() {
                caller.ensureActive()
                if (wal.length() > CAPTURE_WAL_LIMIT) onCapacity()
            }
            live()
            val readerRequested = System.nanoTime()
            database.useReaderConnection { reader ->
                ScanTrace.elapsed("wal.reader_acquire", readerRequested)
                reader.withTransaction(Transactor.SQLiteTransactionType.DEFERRED) {
                    val meta = metadata(this) // First read pins the WAL snapshot.
                    live()
                    block(meta, ::live)
                }
            }
        }
    }

    /**
     * Checkpoints and truncates the WAL when no reader holds it; with one, the checkpoint reports busy and leaves the log
     * as it is, so real pressure is still measured. Called under writer admission, like every store write. A failure
     * here only means nothing was reclaimed.
     */
    private suspend fun reclaimWal(database: StoreDatabase) {
        try {
            database.useWriterConnection { writer -> writer.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { it.step() } }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    /** Warm the ordinary store, then retain its generation while a nonblocking external-commit fence is observed. */
    internal suspend fun <T> backupCapture(read: suspend () -> T): T = withContext(Dispatchers.IO) {
        libraryReaderLease.withLock {
            snapshot()
            BackupDatabaseFence.capture(DatabaseGenerations.activeFile(context, name), read)
        }
    }

    /** Verified-start snapshot authority shares the same replacement lease and writer admission as the live store. */
    internal suspend fun <T> knownGoodCapture(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        libraryReaderLease.withLock {
            admission.withLock {
                check(!closed && !recovering)
                block()
            }
        }
    }

    // Module-internal journal authority. External file I/O must finish outside this transaction.
    internal suspend fun <T> assetTransaction(block: suspend PooledConnection.(StoreMeta) -> T): T =
        transaction(null, block)

    /**
     * Cancellable read-only WAL transaction (`BEGIN DEFERRED` on a reader connection).
     * Does not acquire writer [admission] once the database and `store_meta` are initialized,
     * allowing concurrent UI reads alongside long-running writers and scans.
     */
    internal suspend fun <T> readTransaction(block: suspend PooledConnection.(StoreMeta) -> T): T =
        withContext(Dispatchers.IO) {
            if (db == null || !metaInitialized) ensureReadyForRead()
            concurrentReaders.withPermit {
                check(!closed)
                if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
                val database = db?.takeIf { metaInitialized }
                    ?: throw DatabaseRecoveryRequired("Recovery inspection is active")
                val readerRequested = System.nanoTime()
                database.useReaderConnection { reader ->
                    ScanTrace.elapsed("wal.reader_acquire", readerRequested)
                    reader.withTransaction(Transactor.SQLiteTransactionType.DEFERRED) {
                        block(metadata(this))
                    }
                }
            }
        }

    /** Ensures the database is open and `store_meta` row id=1 exists before lock-free WAL reads begin. */
    private suspend fun ensureReadyForRead() {
        admission.withLock {
            check(!closed)
            if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
            val database = database()
            if (!metaInitialized) {
                database.useWriterConnection { writer ->
                    qualify(writer)
                    writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                        initialize(this)
                    }
                }
                metaInitialized = true
            }
        }
    }

    /** Drains all in-flight [readTransaction] readers under [admission] before closing the underlying database. */
    private suspend fun <T> withDrainedReaders(releaseAfter: Boolean, block: suspend () -> T): T {
        repeat(READER_PERMITS) { concurrentReaders.acquire() }
        return try {
            block()
        } finally {
            if (releaseAfter) repeat(READER_PERMITS) { concurrentReaders.release() }
        }
    }

    /** An obsolete observer may leave the queue. After admission the store owns the entire guarded read. */
    internal suspend fun libraryChangeStamp(): LibraryChangeRead =
        transaction(null, { LibraryChangeStamps.read(this, it) }, cancellableStampWait = true)

    internal suspend fun <T> formatRootLookup(block: suspend PooledConnection.(StoreMeta) -> T): T =
        transaction(null, block, traceFormatRoot = true)

    internal suspend fun <T> formatBatchTransaction(block: suspend PooledConnection.(StoreMeta) -> T): T =
        transaction(null, block, formatBatch = true)

    /**
     * [assetTransaction] for a write that must not take effect for a caller who has already gone, such as claiming a
     * launch return (baseline 119). The caller's own context is captured here, outside the store's NonCancellable
     * boundary, and checked once more as the final decision before BEGIN: after writer admission, connection
     * qualification and the BeforeBegin probe. A caller cancelled at or before that check gets its
     * CancellationException and nothing is written. From BEGIN on the transaction belongs to the store: it commits, or
     * rolls back on its own failure, even if the caller is cancelled meanwhile, and that caller may not get the result.
     */
    internal suspend fun <T> callerBoundTransaction(block: suspend PooledConnection.(StoreMeta) -> T): T =
        transaction(coroutineContext, block)

    /**
     * Hints, for one collector while it collects, that what the Library shows may have changed (baseline 250 C1): first
     * one hint once Room has registered the observer, then Room's own invalidation of the tables those changes are
     * written to. The first hint is the request for the collector's verification read, so a change after registration
     * is either seen by that read or hinted again; no hint, the first included, is ever the change itself; the stamp
     * read ([LibraryChangeStamps]) decides. Only source tables are observed: Room's observer adds
     * TEMP triggers to the tables it watches, and every guarded clock refuses a temp trigger on its own table. The
     * flow fails once the database it observes is closed by recovery inspection or close; stopping collection removes
     * only Room's observer, never the process-shared store.
     */
    internal fun libraryChangeHints(includeCollections: Boolean = false, includeGenres: Boolean = false): Flow<Unit> =
        tableHints(LIBRARY_CHANGE_TABLES +
            (if (includeCollections) arrayOf("library_collection", "library_collection_member") else emptyArray()) +
            // Data-table hints only: guarded marker tables must never acquire Room invalidation triggers.
            (if (includeGenres) arrayOf("user_game_genre", "user_game_genre_member", "source_game_genre",
                "source_game_genre_member", "source_genre_authority", "provider_connection") else emptyArray()))

    /** Draft/job observation does not register triggers on guarded Library clock tables. */
    internal fun librarySelectionHints(): Flow<Unit> = tableHints(arrayOf("library_selection_context", "library_selection_target",
        "library_favorite_job", "library_capture_job"))

    /**
     * Committed user_field hints with [libraryChangeHints]' contract (baseline 283): one initial hint once Room's observer
     * is registered, then its invalidations; a hint is only a request for the collector's own exact verification read,
     * never a value. Collecting registers one removable observer; stopping collection removes only it.
     */
    internal fun userFieldHints(): Flow<Unit> = tableHints(arrayOf("user_field"))

    private fun tableHints(tables: Array<String>): Flow<Unit> = flow {
        val (turn, database) = withContext(Dispatchers.IO) {
            admission.withLock {
                check(!closed)
                if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
                databaseTurns.value to database()
            }
        }
        val replaced = flow { databaseTurns.first { it != turn }; emit(false) }
        merge(database.invalidationTracker.createFlow(*tables, emitInitialState = true).map { true },
            replaced).takeWhile { it }.collect { emit(Unit) }
        error("Library change observation ended with its database")
    }

    private suspend fun <T> withTransactionAdmission(cancellableStampWait: Boolean, admitted: suspend (Long) -> T): T =
        admission.withLock {
            val acquiredAt = System.nanoTime()
            if (cancellableStampWait) withContext(NonCancellable) { admitted(acquiredAt) } else admitted(acquiredAt)
        }

    /** The one store transaction; a [caller] context, when given, is checked as the last step before BEGIN. */
    private suspend fun <T> transaction(caller: CoroutineContext?,
        block: suspend PooledConnection.(StoreMeta) -> T, formatBatch: Boolean = false,
        traceFormatRoot: Boolean = false, cancellableStampWait: Boolean = false): T =
        withContext(if (cancellableStampWait) Dispatchers.IO else NonCancellable + Dispatchers.IO) {
            val requested = ScanTrace.walkStarted()
            val writerRequestedAt = System.nanoTime()
            withTransactionAdmission(cancellableStampWait) { writerAcquiredAt ->
                try {
                    if (traceFormatRoot) ScanTrace.elapsed("format.root.writer_wait", writerRequestedAt)
                    ScanTrace.elapsed("txn.admission_wait", writerRequestedAt)
                    ProjectionTrace.elapsed("writer.admission", writerRequestedAt)
                    val projectionWriterAcquired = ProjectionTrace.start()
                    ScanTrace.walkElapsed("walk.db.admission_wait", requested)
                    check(!closed)
                    if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
                    val database = database()
                    val writerRequested = ScanTrace.walkStarted()
                    val result = ScanTrace.time("txn.total") { database.useWriterConnection { writer ->
                        ScanTrace.walkElapsed("walk.db.writer_pool_wait", writerRequested)
                        val policy = ScanTrace.time("txn.qualify") { qualify(writer) }
                        TransactionProbe.reached(TransactionStep.BeforeBegin, policy)
                        // The caller's own job, never this NonCancellable replacement: the final pre-BEGIN decision.
                        caller?.ensureActive()
                        ScanTrace.time("txn.transaction") { ProjectionTrace.time("writer.transaction") {
                            ScanTrace.formatBatchTransaction(formatBatch) {
                                val entry = ScanTrace.walkStarted()
                                var bodyEnd = 0L
                                val committed = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                                    ScanTrace.walkElapsed("walk.db.begin_boundary", entry)
                                    try {
                                        ScanTrace.time("txn.initialize") { initialize(this) }
                                        ScanTrace.time("txn.body") { ProjectionTrace.time("writer.body") { block(metadata(this)) } }
                                    } finally {
                                        bodyEnd = ScanTrace.walkStarted()
                                    }
                                }
                                metaInitialized = true
                                ScanTrace.walkElapsed("walk.db.commit_boundary", bodyEnd)
                                committed
                            }
                        } }
                    } }
                    database.invalidationTracker.refreshAsync()
                    ProjectionTrace.elapsed("writer.held", projectionWriterAcquired)
                    if (traceFormatRoot) ScanTrace.elapsed("format.root.writer_held", writerAcquiredAt)
                    result
                } finally {
                    ScanTrace.writerHeld(writerAcquiredAt)
                }
            }
        }

    suspend fun edits(): EditQueue = lifecycle.withLock { editQueue() }
    // lifecycle lock owns construction; do not reacquire it inside navigation queue setup.
    private suspend fun editQueue(): EditQueue {
        check(!closed)
        return queue ?: EditQueue(snapshot(), { scheduled { edit(it) } }, ::snapshot,
            { scheduled { changePreset(it) } }, { scheduled { applyPreset(it) } },
            { scheduled { scopedUndo(it) } }, { scheduled { storeDraft(it) } },
            { scheduled { finishDraft(it) } }).also { queue = it }
    }

    suspend fun checkpoints(): NavigationQueue = lifecycle.withLock {
        check(!closed)
        navigationQueue ?: NavigationQueue(editQueue().scheduler, { scheduled { checkpoint(it) } }, ::navigation)
            .also { navigationQueue = it }
    }

    /** The store-owned user genre queue on the shared foreground worker (baseline 134); recovery and close reset it. */
    suspend fun genreEdits(): UserGenreQueue = lifecycle.withLock {
        check(!closed)
        genreQueue ?: UserGameGenres.forStore(this).let { genres ->
            UserGenreQueue(editQueue().scheduler, { scheduled { genres.set(it) } }, { scheduled { genres.read(it) } },
                { scheduled { genres.receipt(it) } })
        }.also { genreQueue = it }
    }

    /** Automatic collection edits share the existing store-owned foreground scheduler. */
    internal suspend fun collectionEdits(): CollectionEditQueue = lifecycle.withLock {
        check(!closed)
        collectionQueue ?: LibraryCollections.forTesting(this).let { collections ->
            CollectionEditQueue(editQueue().scheduler, { scheduled { collections.execute(it) } },
                { scheduled { collections.get(it) } }, { scheduled { collections.receipt(it) } })
        }.also { collectionQueue = it }
    }

    companion object {
        /** Write-ahead log a capture may hold in front of it before it is refused for capacity (baseline 266). */
        private const val CAPTURE_WAL_LIMIT = 64L * 1024 * 1024
        /** Concurrent WAL reader pool bound (OwnedSqliteDriver caps total connections at 8). */
        private const val READER_PERMITS = 6
        /** The published browse head, game choices, folders and folder ticks (baseline 250); never a clock table. */
        private val LIBRARY_CHANGE_TABLES = arrayOf("library_browse_head", "library_game_state", "library_root",
            "library_root_include", "game_alias", "game_content_hash")
        private val owners = mutableMapOf<String, DurableStore>()
        @Synchronized
        fun open(context: Context, name: String): DurableStore {
            require(name.matches(Regex("[a-zA-Z0-9_-]{1,80}\\.db")))
            val path = context.applicationContext.getDatabasePath(name).canonicalPath
            return owners.getOrPut(path) {
                DurableStore(context.applicationContext, name, path)
            }
        }
    }

    suspend fun navigationStatus(): NavigationStatus = assetTransaction { NavigationCheckpoints.status(this, it) }

    /** Bounded ordinary observation; no reference returned here grants secret-use authority. */
    suspend fun providerStatus(): ProviderStatus = assetTransaction { ProviderTransactions.status(this, it) }
    suspend fun provider(id: UUID): ProviderRead = assetTransaction { ProviderTransactions.read(this, it, id) }

    /** Exact maintenance predicate; an uncertain reply is retried with the same revoked handle. */
    internal suspend fun clearProviderReference(id: UUID, expected: ProviderCredentialReference): ProviderReferenceClear {
        coroutineContext.ensureActive()
        return assetTransaction { meta ->
            ProviderTransactions.clearReference(this, meta, id, expected) { providerWatches.invalidate(it) }
                .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
        }.also { TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply) }
    }

    /** Metadata-only scan staging; provider I/O and publication remain outside this lane. */
    suspend fun scans(): ScanStaging = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        scanStaging?.takeIf { it.ownerGeneration == owner } ?: ScanStaging(this, owner).also { scanStaging = it }
    }

    /** Durable retry bookkeeping only; it cannot start a provider operation. */
    suspend fun scanAdmissions(): ScanAdmissionCheckpoints = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        scanAdmissions?.takeIf { it.ownerGeneration == owner }
            ?: ScanAdmissionCheckpoints(this, owner).also { scanAdmissions = it }
    }

    /** The sole default scheduler for this store generation; it never opens a provider query. */
    suspend fun scanScheduler(): ScanAdmissionScheduler = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        scanScheduler?.takeIf { it.ownerGeneration == owner } ?: ScanAdmissionScheduler(
            scanAdmissions?.takeIf { it.ownerGeneration == owner }
                ?: ScanAdmissionCheckpoints(this, owner).also { scanAdmissions = it },
            { android.os.SystemClock.elapsedRealtime() },
        ).also { scanScheduler = it }
    }

    /** Root-scoped completed-staging evidence only; it cannot create visible library content. */
    suspend fun scanPublicationReceipts(): ScanPublicationReceipts = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        scanPublicationReceipts?.takeIf { it.ownerGeneration == owner }
            ?: ScanPublicationReceipts(this, owner).also { scanPublicationReceipts = it }
    }

    suspend fun rootScopeRelations(): RootScopeRelations = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        rootScopeRelations?.takeIf { it.ownerGeneration == owner }
            ?: RootScopeRelations(this, owner).also { rootScopeRelations = it }
    }

    suspend fun reconciliationProvenance(): RootReconciliationProvenances = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        reconciliationProvenance?.takeIf { it.ownerGeneration == owner }
            ?: RootReconciliationProvenances(this, owner).also { reconciliationProvenance = it }
    }

    /** Retained reconciliation evidence only; this lane cannot project a library entry. */
    suspend fun reconciliationOutcomes(): ReconciliationOutcomes = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        reconciliationOutcomes?.takeIf { it.ownerGeneration == owner }
            ?: ReconciliationOutcomes(this, owner).also { reconciliationOutcomes = it }
    }

    /** Read-only current-evidence view; it cannot classify or project a retained outcome. */
    suspend fun currentReconciliationOutcomes(): CurrentReconciliationOutcomes = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        currentReconciliationOutcomes?.takeIf { it.ownerGeneration == owner }
            ?: CurrentReconciliationOutcomes(this, owner).also { currentReconciliationOutcomes = it }
    }

    /** Immutable classification evidence lane; it cannot assign a platform or project a game. */
    suspend fun classificationProposals(): ClassificationProposals = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        classificationProposals?.takeIf { it.ownerGeneration == owner }
            ?: ClassificationProposals(this, owner).also { classificationProposals = it }
    }

    /** Explicit mapping evidence lane; it cannot classify or project a candidate. */
    suspend fun manualMappings(): ManualMappings = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        manualMappings?.takeIf { it.ownerGeneration == owner }
            ?: ManualMappings(this, owner).also { manualMappings = it }
    }

    /** Diagnostic evidence lane; it cannot resolve or assign a classification. */
    suspend fun classificationConflicts(): ClassificationConflicts = lifecycle.withLock {
        check(!closed)
        val owner = snapshot().generation
        classificationConflicts?.takeIf { it.ownerGeneration == owner }
            ?: ClassificationConflicts(this, owner).also { classificationConflicts = it }
    }

    /** Vault-to-ordinary lock order; release the SQLite transaction before the trusted action. */
    internal suspend fun <T> withCurrentProvider(id: UUID, action: suspend (ProviderRead) -> T): T =
        withProviderObservation({ writer, meta -> ProviderTransactions.read(writer, meta, id) }, action)

    internal suspend fun <T> withWatchedProvider(id: UUID, client: Job,
        action: suspend (ProviderRead, ProviderAuthorityWatch) -> T): T {
        var watch: ProviderAuthorityWatch? = null
        return try {
            withCurrentProvider(id) { actual ->
                val registered = providerWatches.register(id, client)
                watch = registered
                client.ensureActive()
                action(actual, registered)
            }.also { coroutineContext.ensureActive() }
        } catch (error: Throwable) {
            watch?.close()
            throw error
        }
    }

    internal suspend fun <T> withProviderInventory(action: suspend (ProviderCredentialInventory) -> T): T =
        withProviderObservation({ writer, meta -> ProviderTransactions.inventory(writer, meta) }, action)

    private suspend fun <T, R> withProviderObservation(read: suspend (PooledConnection, StoreMeta) -> T,
        action: suspend (T) -> R): R {
        coroutineContext.ensureActive()
        return withContext(NonCancellable + Dispatchers.IO) {
            admission.withLock {
                check(!closed)
                if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
                val database = database()
                val observed = database.useWriterConnection { writer ->
                    qualify(writer)
                    writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                        initialize(this)
                        read(this, metadata(this))
                    }
                }
                metaInitialized = true
                action(observed)
            }
        }
    }

    /** Low-level real-store CAS. The vault coordinator must reconcile this commit before activation. */
    suspend fun changeProvider(command: ProviderCommand): ProviderResult {
        coroutineContext.ensureActive()
        val digest = try { command.digest() } catch (_: IllegalArgumentException) { return ProviderResult.Invalid }
        // A commit may precede a lost reply: an unknown outcome keeps exact retry evidence, never reported as absence.
        return writerCommand(ProviderResult.Busy, ProviderResult.Closed, ProviderResult.RecoveryRequired,
            ProviderResult.OutcomeUnknown, {
                initialize(this)
                ProviderTransactions.mutate(this, metadata(this), command, digest) { providerWatches.invalidate(it) }
                    .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
            })
    }
    suspend fun navigation(slot: NavigationSlot): NavigationRead = assetTransaction { NavigationCheckpoints.read(this, it, slot) }
    suspend fun navigationSlots(workspace: UUID? = null, after: NavigationSlot? = null, limit: Int = 32): List<NavigationSummary> =
        assetTransaction { NavigationCheckpoints.list(this, workspace, after, limit) }

    // Low-level authority; ordinary navigation consumers use the store-owned checkpoints() lane.
    suspend fun checkpoint(command: NavigationCommand): NavigationResult {
        coroutineContext.ensureActive()
        val digest = try { command.digest() } catch (_: IllegalArgumentException) { return NavigationResult.Invalid }
        return writerCommand(NavigationResult.Busy, NavigationResult.Closed, NavigationResult.RecoveryRequired,
            NavigationResult.OutcomeUnknown, {
                initialize(this); NavigationCheckpoints.mutate(this, metadata(this), command, digest)
                    .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
            })
    }

    suspend fun namedPreset(id: UUID): NamedPreset? = assetTransaction { Presets.read(this, id) }
    suspend fun namedPresets(after: UUID? = null, limit: Int = 48): List<PresetSummary> = assetTransaction { Presets.list(this, after, limit) }

    // Low-level substrate; ordinary consumers submit through the store-owned foreground queue.
    suspend fun changePreset(command: PresetCommand): PresetResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        val digest = try { frozen.digest() } catch (_: IllegalArgumentException) { return PresetResult.Invalid }
        return writerCommand(PresetResult.Busy, PresetResult.Closed, PresetResult.RecoveryRequired,
            PresetResult.OutcomeUnknown, {
                initialize(this)
                Presets.mutate(this, metadata(this), frozen, digest)
                    .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
            })
    }

    suspend fun draft(id: UUID): EditorDraft? = assetTransaction { meta -> Drafts.read(this, meta, id) }
    suspend fun drafts(workspace: UUID? = null): List<EditorDraft> = assetTransaction { meta -> Drafts.list(this, meta, workspace) }

    suspend fun storeDraft(command: StoreDraftCommand): DraftResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(content = command.content.copy(fields = command.content.fields.take(65).toList()),
            imports = command.imports.entries.take(65).associate { it.key to it.value })
        val digest = try { frozen.digest() } catch (_: IllegalArgumentException) { return DraftResult.Invalid }
        return draftCommand { meta -> Drafts.store(this, meta, frozen, digest) }
    }

    suspend fun finishDraft(command: FinishDraftCommand): DraftResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList(), values = command.values.take(65).toList())
        val digest = try { frozen.digest() } catch (_: IllegalArgumentException) { return DraftResult.Invalid }
        return draftCommand { meta -> Drafts.finish(this, meta, frozen, digest) }
    }

    private suspend fun draftCommand(mutate: suspend PooledConnection.(StoreMeta) -> DraftResult): DraftResult =
        writerCommand(DraftResult.Busy, DraftResult.Closed, DraftResult.RecoveryRequired, DraftResult.OutcomeUnknown, {
            initialize(this); mutate(metadata(this))
                .also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
        })

    // Low-level transaction entries; ordinary consumers use the store-owned foreground queue.
    suspend fun edit(command: EditCommand): EditResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(changes = command.changes.take(65).toList())
        val digest = try { frozen.canonicalDigest() } catch (_: IllegalArgumentException) {
            return EditResult.InvalidCommand
        }
        return fieldCommand(frozen.generation, frozen.epoch, frozen.operationId, digest) { meta, now ->
            val target = if (frozen.action == EditAction.SetFields) null else
                UndoJournal.settingsRecords(this).singleOrNull { it.id == frozen.targetOperationId }
                    ?: return@fieldCommand EditResult.UndoUnavailable
            val inverse = target?.let { UndoJournal.fields(this, it.id) }
            if (inverse != null && inverse.any { it.key.owner != frozen.owner }) {
                return@fieldCommand EditResult.InvalidCommand
            }
            if (target != null) {
                val edits = checkNotNull(inverse) { "Undo target requires inverse edits" }
                check(edits.all { it.afterRevision == target.revision })
            }
            val changes = when (frozen.action) {
                EditAction.SetFields -> frozen.changes
                EditAction.Undo -> requireNotNull(inverse).map { FieldEdit(it.key, it.afterRevision, it.before.value) }
                EditAction.DiscardUndo -> {
                    if (target?.protected != true) return@fieldCommand EditResult.UndoUnavailable
                    emptyList()
                }
            }
            FieldTransactions.commit(this, meta, frozen.operationId, digest, changes, now, target)
        }
    }

    /** One explicit per-game choice through the same qualified, serialized durable writer boundary. */
    internal suspend fun setGameState(command: GameStateSet): GameStateWrite = setGameState(command, false).write

    /** The same write, with optional exact transaction snapshots for the Library's immediate reset (baseline 252). */
    internal suspend fun setGameStateStamped(command: GameStateSet): StampedGameStateWrite = setGameState(command, true)

    private suspend fun setGameState(command: GameStateSet, capture: Boolean): StampedGameStateWrite {
        coroutineContext.ensureActive()
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return StampedGameStateWrite(GameStateWrite.InvalidCommand)
        }
        return gameStateCommand(
            { meta, now -> LibraryGameStateTransactions.set(this, meta, command, digest, now) },
            { result -> LibraryGameStateTransactions.receiptMatches(this, command.operationId,
                command.gameId, command.field, command.identityLinkRevision,
                command.expectedFieldRevision, digest, result) },
            capture,
        )
    }

    /**
     * One hide admitted only while its selection's scope authority holds (baseline 193), checked inside this same
     * serialized IMMEDIATE write transaction before anything is written; Busy, closed, recovery and unknown outcomes
     * keep their own names.
     */
    internal suspend fun setGameStateChecked(command: CheckedGameStateSet): GameStateWrite {
        coroutineContext.ensureActive()
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return GameStateWrite.InvalidCommand
        }
        val set = command.set
        return gameStateCommand(
            { meta, now -> LibraryGameStateTransactions.setChecked(this, meta, command, digest, now) },
            { result -> LibraryGameStateTransactions.receiptMatches(this, set.operationId,
                set.gameId, set.field, set.identityLinkRevision,
                set.expectedFieldRevision, digest, result) },
        ).write
    }

    /** A new revision-safe Undo; the target inverse is consumed only with the committed replacement. */
    internal suspend fun undoGameState(command: GameStateUndo): GameStateWrite {
        coroutineContext.ensureActive()
        val digest = try { command.digest() } catch (_: IllegalArgumentException) {
            return GameStateWrite.InvalidCommand
        }
        return gameStateCommand(
            { meta, now -> LibraryGameStateTransactions.undo(this, meta, command, digest, now) },
            { result -> LibraryGameStateTransactions.receiptMatches(this, command.operationId,
                command.gameId, command.field, command.identityLinkRevision,
                command.targetRevision, digest, result) },
        ).write
    }

    private suspend fun gameStateCommand(
        mutate: suspend PooledConnection.(StoreMeta, Long) -> GameStateWrite,
        verify: suspend PooledConnection.(GameStateWrite.Durable) -> Boolean,
        capture: Boolean = false,
    ): StampedGameStateWrite {
        return writerCommand(StampedGameStateWrite(GameStateWrite.Busy), StampedGameStateWrite(GameStateWrite.Closed),
            StampedGameStateWrite(GameStateWrite.RecoveryRequired),
            StampedGameStateWrite(GameStateWrite.OutcomeUnknown), {
                initialize(this)
                val meta = metadata(this)
                val before = if (capture) optionalChangeStamp(this, meta) else null
                // Undo is stamped and aged on its steady clock (baseline 530; INV-322).
                val write = mutate(this, meta, UndoJournal.now(this))
                val after = if (capture && write is GameStateWrite.Durable) optionalChangeStamp(this) else null
                TransactionProbe.reached(TransactionStep.BeforeCommit)
                if (write is GameStateWrite.Durable) StampedGameStateWrite(write, before, after, meta.generation)
                else StampedGameStateWrite(write)
            }) { writer, outcome ->
            // A durable write is read back on the same writer before it is reported.
            val written = outcome.write
            if (written is GameStateWrite.Durable) check(verify(writer, written))
        }
    }

    /** Optional UI evidence must never turn a verified durable write into an unsaved edit. */
    private suspend fun optionalChangeStamp(db: PooledConnection, meta: StoreMeta? = null): LibraryChangeStamp? = try {
        (LibraryChangeStamps.read(db, meta ?: metadata(db)) as? LibraryChangeRead.Current)?.stamp
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    suspend fun applyPreset(command: ApplyPresetCommand): EditResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        val digest = try { frozen.digest() } catch (_: IllegalArgumentException) { return EditResult.InvalidCommand }
        return fieldCommand(frozen.generation, frozen.epoch, frozen.operationId, digest) { meta, now ->
            val preset = Presets.read(this, frozen.presetId)
            if (preset == null || preset.revision != frozen.presetRevision || preset.current.id != frozen.snapshotId) {
                return@fieldCommand EditResult.PresetChanged(preset?.revision)
            }
            check(preset.revision <= meta.revision && preset.current.capturedRevision <= meta.revision)
            if (frozen.fields.map { it.key }.toSet() != preset.current.fields.keys) {
                return@fieldCommand EditResult.InvalidCommand
            }
            val changes = frozen.fields.sortedBy { it.key.wire }.map {
                FieldEdit(it.key, it.revision, preset.current.fields.getValue(it.key).value)
            }
            FieldTransactions.commit(this, meta, frozen.operationId, digest, changes, now)
        }
    }

    suspend fun scopedUndo(command: ScopedUndoCommand): EditResult {
        coroutineContext.ensureActive()
        val frozen = command.copy(fields = command.fields.take(65).toList())
        val digest = try { frozen.digest() } catch (_: IllegalArgumentException) { return EditResult.InvalidCommand }
        return fieldCommand(frozen.generation, frozen.epoch, frozen.operationId, digest) { meta, now ->
            val target = UndoJournal.settingsRecords(this).singleOrNull { it.id == frozen.targetOperationId }
                ?: return@fieldCommand EditResult.UndoUnavailable
            if (target.revision != frozen.targetRevision) return@fieldCommand EditResult.InvalidCommand
            val inverse = UndoJournal.fields(this, target.id)
            if (inverse.map { it.key }.toSet() != frozen.fields.toSet()) return@fieldCommand EditResult.InvalidCommand
            check(target.revision <= meta.revision && inverse.all { it.afterRevision == target.revision })
            val changes = if (frozen.action == EditAction.Undo) {
                inverse.map { FieldEdit(it.key, it.afterRevision, it.before.value) }
            } else {
                if (!target.protected) return@fieldCommand EditResult.UndoUnavailable
                emptyList()
            }
            FieldTransactions.commit(this, meta, frozen.operationId, digest, changes, now, target)
        }
    }

    private suspend fun fieldCommand(generation: UUID, epoch: Long, operationId: UUID, digest: String,
        mutate: suspend PooledConnection.(StoreMeta, Long) -> EditResult): EditResult =
        // A notification error after the commit is not a rollback: the receipt remains authoritative.
        writerCommand(EditResult.Busy, EditResult.Closed, EditResult.RecoveryRequired, EditResult.OutcomeUnknown, {
            initialize(this)
            val meta = metadata(this)
            if (meta.generation != generation.toString()) return@writerCommand EditResult.WrongGeneration
            val receipt = OperationReceipts.find(this, operationId)
            if (receipt != null) return@writerCommand if (receipt.digest == digest) {
                EditResult.Durable(operationId, receipt.revision)
            } else EditResult.OperationIdReused
            if (!OperationReceipts.admit(this, meta, epoch)) return@writerCommand EditResult.OutcomeExpired
            val now = UndoJournal.now(this)
            UndoJournal.prune(this, now)
            mutate(meta, now).also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
        })

    /**
     * The one durable writer boundary every write command passes through, the serialized and qualified writer:
     * the writer admitted, or [busy]; a closed store and an active recovery refused by name ([closed], [recovery]); one
     * qualified IMMEDIATE transaction running [transaction], with the probes at the same steps as ever; [afterCommit]
     * on the same writer once it committed; the invalidation refresh; and any failure the command's [unknown] outcome,
     * never reported as absence. Cancellation of the caller never interrupts a write in flight (NonCancellable).
     */
    private suspend fun <R> writerCommand(busy: R, closed: R, recovery: R, unknown: R,
        transaction: suspend PooledConnection.() -> R,
        afterCommit: suspend (PooledConnection, R) -> Unit = { _, _ -> }): R {
        if (!admitWriter()) return busy
        return try {
            withContext(NonCancellable + Dispatchers.IO) {
                if (this@DurableStore.closed) return@withContext closed
                if (recovering) return@withContext recovery
                try {
                    val database = database()
                    val result = database.useWriterConnection { writer ->
                        val policy = qualify(writer)
                        TransactionProbe.reached(TransactionStep.BeforeBegin, policy)
                        val outcome =
                            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) { transaction() }
                        metaInitialized = true
                        afterCommit(writer, outcome)
                        outcome
                    }
                    TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
                    database.invalidationTracker.refreshAsync()
                    result
                } catch (error: Exception) { TransactionProbe.failed(error); unknown }
            }
        } finally { admission.unlock() }
    }

    suspend fun snapshot(): StoreSnapshot = withContext(Dispatchers.IO) {
        admission.withLock {
            check(!closed)
            if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
            database().useWriterConnection { writer ->
                val policy = qualify(writer)
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    initialize(this)
                    val meta = metadata(this)
                    StoreSnapshot(UUID.fromString(meta.generation), meta.revision, meta.epoch,
                        SettingKey.entries.associateWith { field(this, it) }, policy)
                }.also { metaInitialized = true }
            }
        }
    }

    suspend fun undoHistory(): List<UndoEntry> = withContext(Dispatchers.IO) {
        admission.withLock {
            check(!closed)
            if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
            database().useWriterConnection { writer ->
                qualify(writer)
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    DurableStoreSql.readUndoHistory(this)
                }
            }
        }
    }

    suspend fun inspectRecovery(): RecoveryInventory = withContext(NonCancellable + Dispatchers.IO) {
        libraryReaderLease.withLock {
            lifecycle.withLock {
                assetImports?.close()
                assetImports = null
                scanStaging = null
                queue?.close() // Both accepted lanes finish before their database is inspected.
                queue = null
                navigationQueue = null
                genreQueue = null
                collectionQueue = null
                admission.withLock {
                    check(!closed)
                    recovering = true
                    metaInitialized = false
                    withDrainedReaders(releaseAfter = true) {
                        providerWatches.invalidate()
                        db?.close()
                        db = null
                        databaseTurns.value++
                        DatabaseRecovery.inspect(context, name)
                    }
                }
            }
        }
    }

    suspend fun recover(selected: RecoveryCandidate, operationId: UUID): RecoveryApplied =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                admission.withLock {
                    check(!closed && recovering)
                    DatabaseRecovery.apply(context, name, selected, operationId).also { recovering = false }
                }
            }
        }

    suspend fun cancelRecoveryInspection() = lifecycle.withLock {
        admission.withLock { check(!closed); recovering = false }
    }

    suspend fun inspectRecoveryMetadata(): MetadataInventory = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            admission.withLock {
                check(!closed && recovering) { "Inspect recovery before reconciling metadata" }
                RecoveryMetadata.inspect(context, name)
            }
        }
    }

    suspend fun discardRecoveryMetadata(selected: PendingMetadata): MetadataDiscardResult =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                admission.withLock {
                    check(!closed && recovering) { "Inspect recovery before reconciling metadata" }
                    RecoveryMetadata.discard(context, name, selected)
                }
            }
        }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        libraryReaderLease.withLock {
            lifecycle.withLock {
                assetImports?.close()
                assetImports = null
                scanStaging = null
                queue?.close()
                genreQueue = null
                collectionQueue = null
                admission.withLock {
                    metaInitialized = false
                    withDrainedReaders(releaseAfter = true) {
                        providerWatches.invalidate()
                        synchronized(Companion) {
                            if (!closed) {
                                db?.close()
                                db = null
                                databaseTurns.value++
                                closed = true
                                owners.remove(path)
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun inspectRetirement(): RetirementInventory = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            admission.withLock {
                check(!closed && recovering)
                GenerationRetirement.inspect(context, name)
            }
        }
    }

    suspend fun retireGeneration(request: RetirementRequest): RetirementApplied =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                admission.withLock {
                    check(!closed && recovering)
                    GenerationRetirement.apply(context, name, request.copy(choice = request.choice.copy(files = request.choice.files.toList())))
                }
            }
        }

    suspend fun inspectRetirementStop(): RetirementStopInventory = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            admission.withLock {
                check(!closed && recovering)
                RetirementStop.inspect(context, name)
            }
        }
    }

    suspend fun stopRetirement(request: RetirementStopRequest): RetirementStopped =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                admission.withLock {
                    check(!closed && recovering)
                    RetirementStop.apply(context, name, request)
                }
            }
        }

    suspend fun inspectMaintenanceRecovery(): MaintenanceRecoveryInventory = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            admission.withLock {
                check(!closed && recovering)
                MaintenanceRecovery.inspect(context, name)
            }
        }
    }

    suspend fun recoverMaintenance(request: MaintenanceRecoveryRequest): RecoveryApplied =
        withContext(NonCancellable + Dispatchers.IO) {
            lifecycle.withLock {
                admission.withLock {
                    check(!closed && recovering)
                    val choice = request.choice.copy(records = request.choice.records.toList())
                    DatabaseRecovery.apply(context, name, choice.source, request.operationId, choice)
                        .also { recovering = false }
                }
            }
        }

    private suspend fun database(): StoreDatabase {
        return db ?: DatabaseGenerations.room(context, DatabaseGenerations.prepare(context, name)).also { db = it }
    }

    /** Queue cancellably. Once BEGIN starts, complete the atomic FULL WAL publication and checkpoint. */
    internal suspend fun <T> bulkScanTransaction(
        largeInitialScan: Boolean = false,
        block: suspend PooledConnection.(StoreMeta) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val caller = coroutineContext
            DurableStoreSql.withBulkAdmission(admission) {
                caller.ensureActive()
                withContext(NonCancellable) {
                    check(!closed)
                    if (recovering) throw DatabaseRecoveryRequired("Recovery inspection is active")
                    val database = database()
                    val outcome = database.useWriterConnection { writer ->
                        DurableStoreSql.runBulkScan(writer, caller, largeInitialScan, block)
                    }
                    metaInitialized = true
                    database.invalidationTracker.refreshAsync()
                    outcome
                }
            }
        }

    private suspend fun qualify(writer: Transactor): WriterPolicy = DurableStoreSql.qualifyWriter(writer)

    private suspend fun initialize(connection: PooledConnection) {
        DurableStoreSql.initializeMeta(connection)
    }

    internal suspend fun metadata(connection: PooledConnection): StoreMeta = DurableStoreSql.readMeta(connection)

    private suspend fun field(connection: PooledConnection, key: SettingKey): FieldState =
        FieldTransactions.read(connection, key)

    private suspend fun execute(connection: PooledConnection, sql: String, bind: SQLiteStatement.() -> Unit) =
        DurableStoreSql.execute(connection, sql, bind)
}
