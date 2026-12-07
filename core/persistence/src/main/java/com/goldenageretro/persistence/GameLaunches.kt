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
import androidx.room.Entity
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One launch as recorded before it is dispatched (IMPLEMENTATION-BASELINE-52, INV-21, INV-177): which game went to which
 * emulator by which route, and where the user returns. Written durably first, because the app may be killed while the game
 * runs; a record never dispatched is abandoned, never replayed, and a dispatched one is returned to once.
 */
@Entity(tableName = "launch_record")
internal data class LaunchRecordRow(@PrimaryKey val launchId: String, val gameId: String, val platformId: String,
    val emulatorPackage: String, val emulatorVersion: String, val route: String, val state: String, val failure: String?,
    val returnSurface: String, val returnQuery: String?, val createdMillis: Long, val sequence: Long, val returnedMillis: Long?)

/**
 * The emulator route a user chose for one game (IMPLEMENTATION-BASELINE-52 decision 2, slice A2). The user's choice is never
 * replaced by a default or an update (INV-133); only the user changes or clears it.
 */
@Entity(tableName = "game_emulator_choice")
internal data class GameEmulatorChoiceRow(@PrimaryKey val gameId: String, val routeId: String?, val revision: Long,
    val routeFingerprint: String?, val askEveryTime: Boolean?)

internal object SchemaFiftyTwoToFiftyThree : Migration(52, 53) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE launch_record ADD COLUMN returnedMillis INTEGER")
        connection.execSQL(GameLaunches.CREATE_CHOICE)
    }
}

internal object SchemaFiftyOneToFiftyTwo : Migration(51, 52) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(GameLaunches.CREATE)
    }
}

/** Where a launch stands. Only [Dispatched] is returned to, once; nothing moves back to [Preparing]. */
enum class LaunchState(internal val wire: String) {
    Preparing("preparing"), Dispatched("dispatched"), Refused("refused"), Abandoned("abandoned"), Returned("returned");
    internal companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: error("Unknown launch state") }
}

/**
 * What the caller asks to record before dispatch. [returnQuery] is kept for other return surfaces only: a voice launch
 * never stores what was heard, whatever its caller sends (INV-162, baseline 115).
 */
data class LaunchRequest(val gameId: String, val platformId: String, val emulatorPackage: String, val emulatorVersion: String,
    val route: String, val returnSurface: String, val returnQuery: String?)

/** One launch as stored before it was sent: the game, the emulator and route, its state, and where to return. */
data class LaunchRecord(val launchId: String, val gameId: String, val platformId: String, val emulatorPackage: String,
    val emulatorVersion: String, val route: String, val state: LaunchState, val failure: String?, val returnSurface: String,
    val returnQuery: String?, val createdMillis: Long, val returnedMillis: Long? = null) {
    /** Came back within [QUICK_MILLIS] of being sent: the next choice of this game offers another emulator. */
    val quickReturn: Boolean get() = state == LaunchState.Returned && returnedMillis != null && returnedMillis - createdMillis in 0 until QUICK_MILLIS

    companion object { const val QUICK_MILLIS: Long = 30_000 }
}

/** A game's file as its folder grants it, or why it cannot be handed over. */
sealed interface LaunchSource {
    /** [treeUri] is the folder's persisted grant; the document is [documentId] under it. */
    data class Ready(val treeUri: String, val documentId: String, val title: String?, val platformId: String?) : LaunchSource
    data object NotInLibrary : LaunchSource
    data object FolderUnavailable : LaunchSource
    /**
     * The game's folder is held but away now (a network share out of reach): the Library's own record of the game, so a
     * verified copy kept on this device can be played (baseline 617); without a copy it is refused as unavailable.
     */
    data class FolderAway(val treeUri: String, val documentId: String, val title: String?, val platformId: String?) : LaunchSource
    /** The Library last found this game's files incomplete (a disc its playlist or sheet names is missing, or its source
     *  was unavailable when the Library was published); it is never sent (INV-429). */
    data object Incomplete : LaunchSource
    data object Unavailable : LaunchSource
}

/** One read-only snapshot of every game's launch source at the current browse head, for bulk search title lookups. */
data class BulkLaunchSources(
    val ready: Map<String, LaunchSource.Ready>,
    val unreadyIds: Set<String>,
    val browseId: String? = null,
)

/** Launch records on the shared store, each written before its launch is sent. */
class GameLaunches private constructor(private val store: DurableStore) {

    /**
     * Records the launch durably before dispatch and returns it. An earlier record still [LaunchState.Preparing] belonged to a
     * launch that never reached dispatch (the app died first); it becomes [LaunchState.Abandoned] and is never replayed.
     */
    suspend fun prepare(request: LaunchRequest, nowMillis: Long): LaunchRecord {
        LaunchRows.validate(request)
        val id = UUID.randomUUID().toString()
        // INV-162: SQL NULL for a voice launch, whoever asks; no transcript, command or speech hash replaces the words.
        val returnQuery = if (request.returnSurface == VOICE) null else request.returnQuery
        return store.journal {
            usePrepared("UPDATE launch_record SET state='abandoned' WHERE state='preparing'") { it.step() }
            TransactionProbe.reached(TransactionStep.AfterPreconditions)
            val sequence = usePrepared("SELECT coalesce(max(sequence),0)+1 FROM launch_record") { check(it.step()); it.getLong(0) }
            LibraryProjectionQueries.execute(this, "INSERT INTO launch_record(launchId,gameId,platformId,emulatorPackage,emulatorVersion," +
                "route,state,failure,returnSurface,returnQuery,createdMillis,sequence) VALUES (?,?,?,?,?,?,'preparing',NULL,?,?,?,?)",
                listOf(id, request.gameId, request.platformId, request.emulatorPackage, request.emulatorVersion, request.route,
                    request.returnSurface, returnQuery, nowMillis, sequence))
            TransactionProbe.reached(TransactionStep.AfterRecordWrite)
            // A bounded history: the most recent launches are enough for return and "Play with another emulator".
            usePrepared("DELETE FROM launch_record WHERE sequence<=?") { it.bindLong(1, sequence - HISTORY); it.step() }
            TransactionProbe.reached(TransactionStep.AfterRetainedRemoval)
            LaunchRows.read(this, id) ?: error("Launch record not written")
        }
    }

    /** Preparing → dispatched, once. False if the record moved on meanwhile (never re-dispatched). */
    suspend fun dispatched(launchId: String): Boolean =
        store.journal { LaunchRows.move(this, launchId, LaunchState.Preparing, LaunchState.Dispatched, null) }

    /** Preparing → refused, with the refusal kind shown to the user (the emulator's, never ours; INV-177). */
    suspend fun refused(launchId: String, failure: String): Boolean {
        require(failure.length in 1..64)
        return store.journal { LaunchRows.move(this, launchId, LaunchState.Preparing, LaunchState.Refused, failure) }
    }

    /** Dispatched → returned: the return is handled once, and a restored dispatched launch is never replayed (INV-21). */
    suspend fun returned(launchId: String, nowMillis: Long): Boolean =
        store.journal { LaunchRows.markReturned(this, launchId, nowMillis) }

    /**
     * Claims the return from the most recent launch, once (INV-21, INV-177; baseline 117). In one durable journal
     * transaction: the voice-query cleanup every journal operation makes, the newest launch by sequence — which
     * must be [LaunchState.Dispatched]; an older dispatched launch is never fallen back to — and its conditional
     * move to returned at [nowMillis], acknowledged only when exactly that one row changed. Gives back that launch
     * as it was read before the move, and only once the transaction has committed; null when there is nothing to
     * return to or the move was not acknowledged. A failure propagates and rolls back the whole claim.
     *
     * Cancellation (baseline 119): a caller cancelled before it enters, while it waits for the writer, or up to the
     * store's final pre-BEGIN check of its own job claims nothing and gets its CancellationException; the launch stays
     * dispatched for a later caller. Once the transaction has begun, the store commits it even if the caller is then
     * cancelled, so that caller may consume the return without receiving it. That last window is not closed here.
     */
    suspend fun takeReturn(nowMillis: Long): LaunchRecord? {
        // Already cancelled: do not wait for the writer at all. The journal checks this caller again before BEGIN.
        currentCoroutineContext().ensureActive()
        return store.journal(callerBound = true) {
            LaunchRows.newest(this)?.let { LaunchRows.read(this, it) }?.takeIf { it.state == LaunchState.Dispatched }
                ?.also { TransactionProbe.reached(TransactionStep.AfterPreconditions) }
                ?.takeIf { LaunchRows.markReturned(this, it.launchId, nowMillis) }
        }
    }

    /** The most recent launch of [gameId], to offer another emulator after a quick return. */
    suspend fun latestFor(gameId: String): LaunchRecord? = store.journal {
        usePrepared("SELECT launchId FROM launch_record WHERE gameId=? ORDER BY sequence DESC LIMIT 1") {
            it.bindText(1, gameId); if (it.step()) it.getText(0) else null
        }?.let { LaunchRows.read(this, it) }
    }

    /** The route the user chose for [gameId], or null for the system's default. */
    suspend fun choice(gameId: String): String? = store.assetTransaction {
        usePrepared("SELECT routeId FROM game_emulator_choice WHERE gameId=?") {
            it.bindText(1, gameId); if (it.step() && !it.isNull(0)) it.getText(0) else null
        }
    }

    /** Guarded game/system preference reads and writes share this launcher's store (baseline264). */
    fun preferences(): LaunchPreferences = LaunchPreferences(store)

    /** Play history on this launcher's store (baseline497); it never reads or changes this journal's records. */
    fun history(): PlayHistory = PlayHistory(store)

    /** Per-game screen order on this launcher's store (baseline 558); it never reads or writes the arrangement. */
    fun screenOrders(): GameScreenOrders = GameScreenOrders(store)

    /** Records the user's route for [gameId] durably, or clears it with null (back to the system's default). */
    suspend fun choose(gameId: String, routeId: String?) {
        LibraryProjectionQueries.requireCanonicalUuid(gameId)
        require(routeId == null || routeId.length in 1..64)
        store.assetTransaction {
            LaunchChoiceRows.chooseLegacy(this, gameId, routeId)
        }
    }

    /** The newest launch, whatever its state. */
    suspend fun latest(): LaunchRecord? = store.journal { LaunchRows.newest(this)?.let { LaunchRows.read(this, it) } }

    /**
     * The game's file in the current library: its folder's grant and document, or why it cannot be handed over. Reads the
     * published browse head, the source generation and the folder's current grant; nothing is written.
     */
    suspend fun source(gameId: String): LaunchSource = try {
        store.assetTransaction {
            val head = LibraryBrowseQueries.head(this) ?: return@assetTransaction LaunchSource.NotInLibrary
            sourceAtHead(this, head.browseId, gameId)
        }
    } catch (_: android.database.SQLException) { LaunchSource.Unavailable }
    catch (_: java.io.IOException) { LaunchSource.Unavailable }

    /**
     * Read database sources for one bounded set of proposed genre candidates. This is just a current Library lookup.
     * The caller still needs live storage access and an exact content read, then a fresh source lookup and authority check.
     */
    suspend fun sources(gameIds: List<UUID>): Map<UUID, LaunchSource> {
        require(gameIds.size <= LibraryBrowseReader.PAGE_SIZE)
        if (gameIds.isEmpty()) return emptyMap()
        val ids = gameIds.toList()
        require(ids.toSet().size == ids.size)
        val caller = currentCoroutineContext()
        val found = try {
            store.callerBoundTransaction {
                val head = LibraryBrowseQueries.head(this)
                val results = LinkedHashMap<UUID, LaunchSource>(ids.size)
                for (id in ids) {
                    caller.ensureActive()
                    results[id] = if (head == null) LaunchSource.NotInLibrary
                        else sourceAtHead(this, head.browseId, id.toString())
                }
                results
            }
        } catch (_: android.database.SQLException) { ids.associateWith { LaunchSource.Unavailable } }
        catch (_: java.io.IOException) { ids.associateWith { LaunchSource.Unavailable } }
        caller.ensureActive()
        return found
    }

    /** Current published browse head ID in one read-only WAL query, or null if unavailable / never built. */
    suspend fun currentBrowseId(): String? {
        currentCoroutineContext().ensureActive()
        return try {
            store.librarySearchRead { _, live ->
                live()
                LibraryBrowseQueries.head(this)?.browseId
            }
        } catch (_: android.database.SQLException) {
            null
        } catch (_: java.io.IOException) {
            null
        } catch (_: LibraryBackgroundBusyException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    /**
     * Reads all launch sources at the current published browse head in one read-only WAL query (no writer lock),
     * separating [BulkLaunchSources.ready] entries from transiently unavailable [BulkLaunchSources.unreadyIds].
     * Returns null on transient SQL/IO error so callers never negative-cache misses.
     */
    suspend fun searchSources(): BulkLaunchSources? {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        return try {
            store.librarySearchRead { _, live ->
                live()
                val head = LibraryBrowseQueries.head(this)
                    ?: return@librarySearchRead BulkLaunchSources(emptyMap(), emptySet(), null)
                val ready = LinkedHashMap<String, LaunchSource.Ready>()
                val unready = HashSet<String>()
                usePrepared(
                    "SELECT e.gameId, r.grantUri, r.availability, e.sourceDocumentId, e.displayTitle, " +
                        "e.platformId, e.unavailable, ${LibraryPendingSources1202.entry} " +
                        "FROM library_browse_entry e " +
                        "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
                        "LEFT JOIN library_root r ON r.rootId=g.rootId " +
                        "WHERE e.browseId=?",
                ) { row ->
                    row.bindText(1, head.browseId)
                    while (row.step()) {
                        live()
                        val gameId = row.getText(0)
                        val grant = if (row.isNull(1)) null else row.getText(1)
                        val availability = if (row.isNull(2)) null else row.getText(2)
                        val document = row.getText(3)
                        val title = if (row.isNull(4)) null else row.getText(4)
                        val platform = if (row.isNull(5)) null else row.getText(5)
                        val unavailable = row.getLong(6) != 0L
                        val pending = row.getLong(7) != 0L
                        if (grant != null && availability == AVAILABLE && !unavailable && !pending) {
                            ready[gameId] = LaunchSource.Ready(grant, document, title, platform)
                        } else if (grant != null || availability != null || pending) {
                            // Root missing/away, entry unavailable, or pending-name fence: transient,
                            // never negative-cache.
                            unready.add(gameId)
                        }
                    }
                }
                BulkLaunchSources(ready, unready, head.browseId)
            }
        } catch (_: android.database.SQLException) {
            null
        } catch (_: java.io.IOException) {
            null
        } catch (_: LibraryBackgroundBusyException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private suspend fun sourceAtHead(db: PooledConnection, browse: String, gameId: String): LaunchSource {
        val entry = launchSourceEntry(db, browse, gameId) ?: return LaunchSource.NotInLibrary
        // Old published heads may predate pending-name admission. Refuse before folder-away/copy fallback.
        if (entry.pending) return LaunchSource.Incomplete
        val root = db.usePrepared("SELECT r.grantUri, r.availability FROM scan_generation g JOIN library_root r ON r.rootId=g.rootId " +
            "WHERE g.generationId=?") {
            it.bindText(1, entry.generation)
            if (!it.step()) null else (if (it.isNull(0)) null else it.getText(0)) to it.getText(1)
        } ?: return LaunchSource.NotInLibrary
        val grant = root.first
        return if (grant == null) LaunchSource.FolderUnavailable
        // Away and complete: the record is kept for a copy; an incomplete game is never played from anywhere (INV-429).
        else if (root.second != AVAILABLE) {
            if (entry.unavailable) LaunchSource.FolderUnavailable
            else LaunchSource.FolderAway(grant, entry.document, entry.title, entry.platform)
        }
        // Marked incomplete by the Library itself: the launcher's file check reads only the entry document (a .m3u),
        // never the discs it names, so this is said here and nothing is sent (INV-429).
        else if (entry.unavailable) LaunchSource.Incomplete
        else LaunchSource.Ready(grant, entry.document, entry.title, entry.platform)
    }

    companion object {
        internal const val CREATE = "CREATE TABLE launch_record (launchId TEXT NOT NULL, gameId TEXT NOT NULL, platformId TEXT NOT NULL, " +
            "emulatorPackage TEXT NOT NULL, emulatorVersion TEXT NOT NULL, route TEXT NOT NULL, state TEXT NOT NULL, failure TEXT, " +
            "returnSurface TEXT NOT NULL, returnQuery TEXT, createdMillis INTEGER NOT NULL, sequence INTEGER NOT NULL, PRIMARY KEY(launchId))"
        internal const val CREATE_CHOICE = "CREATE TABLE game_emulator_choice (gameId TEXT NOT NULL, routeId TEXT NOT NULL, " +
            "revision INTEGER NOT NULL, PRIMARY KEY(gameId))"
        private const val HISTORY = 32L
        private const val AVAILABLE = "available"
        private const val STORE_NAME = "goldenage-retro.db"
        fun open(context: Context): GameLaunches = GameLaunches(DurableStore.open(context.applicationContext, STORE_NAME))
        internal fun forTesting(store: DurableStore): GameLaunches = GameLaunches(store)
    }
}

/** One current cached source, including the reserved-name fence independently of its old unavailable flag. */
private data class CachedLaunchSource1202(val generation: String, val document: String, val platform: String?,
    val title: String?, val unavailable: Boolean, val pending: Boolean)

private suspend fun launchSourceEntry(db: PooledConnection, browseId: String, gameId: String): CachedLaunchSource1202? =
    db.usePrepared("SELECT sourceGenerationId, sourceDocumentId, platformId, displayTitle, unavailable, " +
        "${LibraryPendingSources1202.entry} FROM library_browse_entry e WHERE browseId=? AND gameId=?") { row ->
        row.bindText(1, browseId); row.bindText(2, gameId)
        if (!row.step()) null else CachedLaunchSource1202(row.getText(0), row.getText(1),
            if (row.isNull(2)) null else row.getText(2), if (row.isNull(3)) null else row.getText(3),
            row.getLong(4) != 0L, row.getLong(PENDING_SOURCE_COLUMN) != 0L)
    }

private const val PENDING_SOURCE_COLUMN = 5

/** The voice-search return surface (the app's RETURN_VOICE): its launches never store a query (INV-162). */
private const val VOICE = "voice"

/**
 * One launch-journal operation in the store's own durable transaction. First, a query an earlier version stored
 * with a voice launch is cleared, so no journal read or move hands recognised words back (INV-162, baseline 115).
 * Idempotent and repeated on every operation: no remembered completion lets an older writer or another owner
 * slip past. A failed clear fails, and rolls back, the whole operation. Logical only: SQLite may still hold old
 * bytes in free pages, its WAL or earlier generations. Every other column, history and emulator choice is untouched.
 * [callerBound]: the store's [DurableStore.callerBoundTransaction], so a caller cancelled before BEGIN writes nothing,
 * not even this cleanup; every other operation keeps the ordinary [DurableStore.assetTransaction].
 * The [TransactionProbe] steps here and in [GameLaunches]/[LaunchRows] are where the owned-AVD harness ends the process
 * (baseline 542: BeforeCommit at the block's end, AfterCommitBeforeReply once committed); a release build's probe does
 * nothing.
 */
private suspend fun <T> DurableStore.journal(callerBound: Boolean = false, block: suspend PooledConnection.() -> T): T {
    val operation: suspend PooledConnection.(StoreMeta) -> T = {
        usePrepared("UPDATE launch_record SET returnQuery=NULL WHERE returnSurface=? AND returnQuery IS NOT NULL") {
            cleared ->
            cleared.bindText(1, VOICE); cleared.step()
        }
        block().also { TransactionProbe.reached(TransactionStep.BeforeCommit) }
    }
    return (if (callerBound) callerBoundTransaction(operation) else assetTransaction(operation))
        .also { TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply) }
}

/** The launch journal's row reads and moves, each run inside one [journal] transaction by its caller. */
private object LaunchRows {
    /** The newest launch's ID by sequence, or null for an empty journal. */
    suspend fun newest(db: PooledConnection): String? = db.usePrepared(
        "SELECT launchId FROM launch_record ORDER BY sequence DESC LIMIT 1") { if (it.step()) it.getText(0) else null }

    /** [from] → [to] for [launchId], with [failure]; true only when exactly that one row changed. */
    suspend fun move(db: PooledConnection, launchId: String, from: LaunchState, to: LaunchState,
        failure: String?): Boolean {
        db.usePrepared("UPDATE launch_record SET state=?, failure=? WHERE launchId=? AND state=?") {
            it.bindText(1, to.wire); if (failure == null) it.bindNull(2) else it.bindText(2, failure)
            it.bindText(3, launchId); it.bindText(4, from.wire); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        return changedOne(db)
    }

    /** Dispatched → returned for [launchId] at [nowMillis]; true only when exactly that one row changed. */
    suspend fun markReturned(db: PooledConnection, launchId: String, nowMillis: Long): Boolean {
        db.usePrepared("UPDATE launch_record SET state='returned', returnedMillis=? " +
            "WHERE launchId=? AND state='dispatched'") {
            it.bindLong(1, nowMillis); it.bindText(2, launchId); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        return changedOne(db)
    }

    /** Whether the statement just run changed exactly one row: its acknowledgement, never assumed. */
    private suspend fun changedOne(db: PooledConnection): Boolean =
        db.usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L }

    suspend fun read(db: PooledConnection, id: String): LaunchRecord? = db.usePrepared(
        "SELECT launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state,failure,returnSurface," +
            "returnQuery,createdMillis,returnedMillis FROM launch_record WHERE launchId=?") {
        it.bindText(1, id)
        if (!it.step()) null else LaunchRecord(it.getText(0), it.getText(1), it.getText(2), it.getText(3), it.getText(4),
            it.getText(5), LaunchState.of(it.getText(6)), if (it.isNull(7)) null else it.getText(7), it.getText(8),
            if (it.isNull(9)) null else it.getText(9), it.getLong(10), if (it.isNull(11)) null else it.getLong(11))
    }

    fun validate(r: LaunchRequest) {
        LibraryProjectionQueries.requireCanonicalUuid(r.gameId)
        require(r.platformId.length in 1..64 && r.emulatorPackage.length in 1..255 && r.emulatorVersion.length in 1..128 &&
            r.route.length in 1..64 && r.returnSurface.length in 1..32 && (r.returnQuery?.length ?: 0) <= 512)
    }
}
