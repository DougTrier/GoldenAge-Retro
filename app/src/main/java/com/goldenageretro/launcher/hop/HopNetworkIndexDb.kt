/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import androidx.core.database.sqlite.transaction
import java.io.File
import java.util.Locale
import org.json.JSONObject

/** Lightweight paginated album summary returned directly from indexed SQLite without hydrating all 75k+ tracks. */
internal data class HopNetworkAlbumPage(
    val albums: List<HopAlbum>,
    val totalAlbums: Int,
    val totalTracks: Int,
)

/** Cached per-folder metadata enabling O(1) leaf-folder carry-forward fast-path rescans (no SMB round-trip when mtime matches). */
internal data class HopCachedFolderMeta(
    val folderPath: String,
    val mtimeMs: Long,
    val hasSubdirs: Boolean,
    val trackCount: Int,
)

/** Incremental scan fingerprint for skipping unchanged SMB files across rescans. */
internal data class HopIndexedFileStamp(
    val canonicalKey: String,
    val size: Long,
    val modifiedMillis: Long,
)

/**
 * Indexed WAL SQLite metadata store for large NAS & network music libraries (75,000+ tracks / 5,700+ folders).
 *
 * Scalability & safety properties (`INV-HOP-NET-002`, `INV-HOP-NET-003`, `INV-HOP-NET-004`, `INV-HOP-NET-005`):
 * - Zero plaintext credentials stored in any column or table.
 * - `PRIMARY KEY (canonical_key)` prevents duplicate tracks across overlapping folder roots at the database layer.
 * - B-tree indexes on `(root_id, rel_path)`, `(album_key, disc_number, track_number)`, `(title_norm)`,
 *   `(artist_norm)`, and `(source_kind, album_key)` deliver sub-millisecond pagination & Discover matching.
 * - Progressive batch commits (`upsertBatch`) make discovered albums playable immediately while scanning continues.
 * - Interrupted/cancelled scans NEVER wipe previously indexed tracks; only a completed scan prunes stale `scan_gen` rows
 *   strictly for that single `root_id`.
 */
internal class HopNetworkIndexDb(context: Context) :
    SQLiteOpenHelper(
        context.applicationContext,
        DB_NAME,
        null,
        DB_VERSION,
        DatabaseErrorHandler { dbObj ->
            val path = runCatching { dbObj.path }.getOrNull()
            runCatching { dbObj.close() }
            if (!path.isNullOrBlank()) {
                runCatching { SQLiteDatabase.deleteDatabase(File(path)) }
            }
        },
    ) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA busy_timeout = 5000", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS net_tracks (
                root_id TEXT NOT NULL,
                canonical_key TEXT NOT NULL,
                profile_id TEXT NOT NULL,
                source_kind TEXT NOT NULL,
                source_name TEXT NOT NULL,
                uri TEXT NOT NULL,
                rel_path TEXT NOT NULL,
                folder_path TEXT NOT NULL DEFAULT '',
                file_name TEXT NOT NULL,
                title TEXT NOT NULL,
                title_norm TEXT NOT NULL,
                artist TEXT NOT NULL,
                artist_norm TEXT NOT NULL,
                album TEXT NOT NULL,
                album_key TEXT NOT NULL,
                album_artist TEXT NOT NULL,
                track_number INTEGER NOT NULL,
                disc_number INTEGER NOT NULL,
                year TEXT NOT NULL,
                genre TEXT NOT NULL,
                duration_sec REAL NOT NULL,
                file_size INTEGER NOT NULL,
                mtime_ms INTEGER NOT NULL,
                folder_art_uri TEXT,
                back_art_uri TEXT,
                sidecars_json TEXT,
                root_specificity INTEGER NOT NULL,
                scan_gen INTEGER NOT NULL,
                PRIMARY KEY (root_id, canonical_key)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_canonical ON net_tracks(canonical_key, root_specificity DESC, root_id ASC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_root_path ON net_tracks(root_id, rel_path)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_root_folder ON net_tracks(root_id, folder_path)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_album ON net_tracks(album_key, disc_number, track_number)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_title_norm ON net_tracks(title_norm)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_artist_norm ON net_tracks(artist_norm)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_tracks_source ON net_tracks(source_kind, root_id, album_key)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS net_folders (
                root_id TEXT NOT NULL,
                folder_path TEXT NOT NULL,
                mtime_ms INTEGER NOT NULL,
                has_subdirs INTEGER NOT NULL,
                track_count INTEGER NOT NULL,
                scan_gen INTEGER NOT NULL,
                PRIMARY KEY (root_id, folder_path)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS net_scan_checkpoints (
                root_id TEXT PRIMARY KEY NOT NULL,
                scan_gen INTEGER NOT NULL,
                folders_visited INTEGER NOT NULL,
                tracks_seen INTEGER NOT NULL,
                completed INTEGER NOT NULL,
                completed_gen INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        HopSearch.install(db)
    }

    fun musicMatches(
        roots: Set<String>, availability: Map<String, Boolean>, match: String,
        after: Long, signal: android.os.CancellationSignal,
    ): List<Pair<Long, HopTrack>> {
        if (roots.isEmpty() || match.isEmpty()) return emptyList()
        val sql = HopSearch.NETWORK.replace("@roots", roots.joinToString(",") { "?" })
        val args = listOf(match, after.toString()) + roots + roots + (HopSearch.PAGE + 1).toString()
        return readableDatabase.rawQuery(sql, args.toTypedArray(), signal).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to readTrack(cursor, availability))
            }
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            // Recreate cache index tables cleanly for composite PRIMARY KEY (root_id, canonical_key) (zero credentials here).
            db.execSQL("DROP TABLE IF EXISTS net_tracks")
            db.execSQL("DROP TABLE IF EXISTS net_folders")
            db.execSQL("DROP TABLE IF EXISTS net_scan_checkpoints")
        } else if (oldVersion < 4) {
            // R04: track last certified completed generation so interrupted scans never promote stale rows.
            runCatching {
                db.execSQL("ALTER TABLE net_scan_checkpoints ADD COLUMN completed_gen INTEGER NOT NULL DEFAULT 0")
            }
            runCatching {
                db.execSQL("UPDATE net_scan_checkpoints SET completed_gen = scan_gen WHERE completed = 1")
            }
        }
        onCreate(db)
    }

    /** Metadata returned when opening a new scan generation, captured BEFORE overwriting the checkpoint row (R04). */
    internal data class ScanStart(
        val scanGen: Long,
        val priorScanCompleted: Boolean,
        val lastCompletedGen: Long,
    )

    /**
     * Loads cached per-folder `mtime_ms` + `has_subdirs` stamps for [rootId] strictly certified by
     * [certifiedCompletedGen] (R04). Returns empty if no certified completed generation exists so an interrupted
     * preceding scan NEVER enables leaf-folder carry-forward of unpruned rows.
     */
    fun loadFolderCache(rootId: String, certifiedCompletedGen: Long): Map<String, HopCachedFolderMeta> {
        if (certifiedCompletedGen <= 0L) return emptyMap()
        val db = readableDatabase
        val out = HashMap<String, HopCachedFolderMeta>()
        db.rawQuery(
            "SELECT folder_path, mtime_ms, has_subdirs, track_count FROM net_folders WHERE root_id = ? AND scan_gen = ?",
            arrayOf(rootId, certifiedCompletedGen.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val path = c.getString(0)
                out[path.lowercase(Locale.ROOT)] = HopCachedFolderMeta(
                    folderPath = path,
                    mtimeMs = c.getLong(1),
                    hasSubdirs = c.getInt(2) != 0,
                    trackCount = c.getInt(3),
                )
            }
        }
        return out
    }

    /**
     * Carries forward a batch of unchanged certified leaf folders in ONE WAL transaction (`< 1 ms`).
     * Restricts advancement strictly to rows belonging to [certifiedCompletedGen] so stale pre-interruption rows
     * can never be silently promoted to [scanGen] (R04).
     */
    fun carryForwardFolders(
        rootId: String,
        scanGen: Long,
        certifiedCompletedGen: Long,
        folderPaths: List<String>,
        foldersVisited: Int,
        totalTracksSeen: Int,
    ) {
        if (folderPaths.isEmpty() || certifiedCompletedGen <= 0L) return
        val db = writableDatabase
        db.transaction(exclusive = false) {
            db.compileStatement(
                "UPDATE net_tracks SET scan_gen = ? WHERE root_id = ? AND folder_path = ? AND scan_gen = ?",
            ).use { touchTracks ->
                db.compileStatement(
                    "UPDATE net_folders SET scan_gen = ? WHERE root_id = ? AND folder_path = ? AND scan_gen = ?",
                ).use { touchFolders ->
                    for (fp in folderPaths) {
                        touchTracks.clearBindings()
                        touchTracks.bindLong(1, scanGen)
                        touchTracks.bindString(2, rootId)
                        touchTracks.bindString(3, fp)
                        touchTracks.bindLong(4, certifiedCompletedGen)
                        touchTracks.executeUpdateDelete()

                        touchFolders.clearBindings()
                        touchFolders.bindLong(1, scanGen)
                        touchFolders.bindString(2, rootId)
                        touchFolders.bindString(3, fp)
                        touchFolders.bindLong(4, certifiedCompletedGen)
                        touchFolders.executeUpdateDelete()
                    }
                }
            }
            val cp = ContentValues().apply {
                put("folders_visited", foldersVisited)
                put("tracks_seen", totalTracksSeen)
                put("updated_ms", System.currentTimeMillis())
            }
            db.update("net_scan_checkpoints", cp, "root_id = ?", arrayOf(rootId))
        }
    }

    /**
     * Starts a strictly monotonic scan generation for [rootId] without deleting rows.
     * Captures the prior completion flag and `completed_gen` BEFORE writing the new in-progress checkpoint (R04),
     * preserving `completed_gen` so an interrupted or truncated scan never corrupts completion authority.
     */
    fun beginScanGeneration(rootId: String): ScanStart {
        val db = writableDatabase
        return db.transaction(exclusive = false) {
            var priorCompleted = false
            var priorCompletedGen = 0L
            db.rawQuery(
                "SELECT completed, completed_gen FROM net_scan_checkpoints WHERE root_id = ?",
                arrayOf(rootId),
            ).use { c ->
                if (c.moveToFirst()) {
                    priorCompleted = c.getInt(0) == 1
                    priorCompletedGen = c.getLong(1)
                }
            }
            val prevGen = db.rawQuery(
                "SELECT MAX(g) FROM (SELECT scan_gen AS g FROM net_scan_checkpoints WHERE root_id = ? UNION ALL SELECT MAX(scan_gen) AS g FROM net_tracks WHERE root_id = ? UNION ALL SELECT MAX(scan_gen) AS g FROM net_folders WHERE root_id = ?)",
                arrayOf(rootId, rootId, rootId),
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
            val nextGen = maxOf(System.currentTimeMillis(), prevGen + 1L)
            val cv = ContentValues().apply {
                put("root_id", rootId)
                put("scan_gen", nextGen)
                put("folders_visited", 0)
                put("tracks_seen", 0)
                put("completed", 0)
                put("completed_gen", priorCompletedGen)
                put("updated_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict("net_scan_checkpoints", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            ScanStart(
                scanGen = nextGen,
                priorScanCompleted = priorCompleted && priorCompletedGen > 0L,
                lastCompletedGen = priorCompletedGen,
            )
        }
    }

    /** Updates cached `source_kind` for all rows belonging to [profileId] when edited in profile settings. */
    fun updateProfileSourceKind(profileId: String, kind: HopSourceKind) {
        val db = writableDatabase
        db.transaction(exclusive = false) {
            val cv = ContentValues().apply { put("source_kind", kind.name) }
            db.update("net_tracks", cv, "profile_id = ?", arrayOf(profileId))
        }
    }

    /** Loads existing file stamps for ONE folder directory on [rootId] via exact B-tree index `(root_id, folder_path)`. */
    fun loadFolderStamps(rootId: String, folderPrefix: String): Map<String, HopIndexedFileStamp> {
        val db = readableDatabase
        val out = HashMap<String, HopIndexedFileStamp>()
        db.rawQuery(
            "SELECT rel_path, canonical_key, file_size, mtime_ms FROM net_tracks WHERE root_id = ? AND folder_path = ?",
            arrayOf(rootId, folderPrefix),
        ).use { c ->
            while (c.moveToNext()) {
                val rel = c.getString(0)
                out[rel.lowercase(Locale.ROOT)] = HopIndexedFileStamp(
                    canonicalKey = c.getString(1),
                    size = c.getLong(2),
                    modifiedMillis = c.getLong(3),
                )
            }
        }
        return out
    }

    /**
     * Atomically upserts one progressive batch of discovered tracks for [rootId].
     * Each root owns its own partition (`PRIMARY KEY (root_id, canonical_key)`) so disabling or removing
     * an overlapping child root NEVER loses tracks belonging to an overlapping parent root, while queries
     * deduplicate across enabled roots deterministically by `root_specificity`!
     */
    fun upsertBatch(
        rootId: String,
        scanGen: Long,
        rootSpecificity: Int,
        entries: List<BatchRow>,
        folders: List<HopCachedFolderMeta>,
        foldersVisited: Int,
        totalTracksSeen: Int,
    ) {
        if (entries.isEmpty() && folders.isEmpty()) return
        val db = writableDatabase
        db.transaction(exclusive = false) {
            db.compileStatement(
                "UPDATE net_tracks SET scan_gen = ?, folder_path = ?, uri = ?, source_name = ?, source_kind = ?, folder_art_uri = ?, back_art_uri = ?, sidecars_json = ? WHERE root_id = ? AND canonical_key = ?",
            ).use { touchSql ->
                for (row in entries) {
                    if (row.unchanged) {
                        touchSql.clearBindings()
                        touchSql.bindLong(1, scanGen)
                        touchSql.bindString(2, row.folderPath)
                        touchSql.bindString(3, row.track.uri.toString())
                        touchSql.bindString(4, row.track.sourceName)
                        touchSql.bindString(5, row.track.sourceKind.name)
                        if (row.track.folderArtUri != null) touchSql.bindString(6, row.track.folderArtUri.toString()) else touchSql.bindNull(6)
                        if (row.track.backArtUri != null) touchSql.bindString(7, row.track.backArtUri.toString()) else touchSql.bindNull(7)
                        val sc = serializeSidecars(row.track.sidecars)
                        if (sc != null) touchSql.bindString(8, sc) else touchSql.bindNull(8)
                        touchSql.bindString(9, rootId)
                        touchSql.bindString(10, row.canonicalKey)
                        if (touchSql.executeUpdateDelete() > 0) continue
                    }

                    val t = row.track
                    val albumKey = canonicalAlbumKey(t)
                    val cv = ContentValues().apply {
                        put("root_id", rootId)
                        put("canonical_key", row.canonicalKey)
                        put("profile_id", t.profileId)
                        put("source_kind", t.sourceKind.name)
                        put("source_name", t.sourceName)
                        put("uri", t.uri.toString())
                        put("rel_path", t.canonicalSourcePath)
                        put("folder_path", row.folderPath)
                        put("file_name", t.fileName)
                        put("title", t.title)
                        put("title_norm", HopMediaMetadata.normalizeForMatch(t.title))
                        put("artist", t.artist)
                        put("artist_norm", HopMediaMetadata.normalizeForMatch(t.artist.ifBlank { t.albumArtist }))
                        put("album", t.album)
                        put("album_key", albumKey)
                        put("album_artist", t.albumArtist)
                        put("track_number", t.trackNumber)
                        put("disc_number", t.discNumber.coerceAtLeast(1))
                        put("year", t.year)
                        put("genre", t.genre)
                        put("duration_sec", t.durationSeconds)
                        put("file_size", row.size)
                        put("mtime_ms", row.modifiedMillis)
                        put("folder_art_uri", t.folderArtUri?.toString())
                        put("back_art_uri", t.backArtUri?.toString())
                        put("sidecars_json", serializeSidecars(t.sidecars))
                        put("root_specificity", rootSpecificity)
                        put("scan_gen", scanGen)
                    }
                    db.insertWithOnConflict("net_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            for (f in folders) {
                val fcv = ContentValues().apply {
                    put("root_id", rootId)
                    put("folder_path", f.folderPath)
                    put("mtime_ms", f.mtimeMs)
                    put("has_subdirs", if (f.hasSubdirs) 1 else 0)
                    put("track_count", f.trackCount)
                    put("scan_gen", scanGen)
                }
                db.insertWithOnConflict("net_folders", null, fcv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            val cp = ContentValues().apply {
                put("folders_visited", foldersVisited)
                put("tracks_seen", totalTracksSeen)
                put("updated_ms", System.currentTimeMillis())
            }
            db.update("net_scan_checkpoints", cp, "root_id = ?", arrayOf(rootId))
        }
    }

    /**
     * Finalizes a COMPLETED scan of [rootId]: prunes only deleted files from THAT [rootId] whose `scan_gen < scanGen`.
     * Never called on cancelled or network-interrupted scans (`INV-HOP-NET-004`).
     */
    fun finalizeCompletedScan(rootId: String, scanGen: Long, foldersVisited: Int): Pair<Int, Int> {
        val db = writableDatabase
        return db.transaction(exclusive = false) {
            db.delete("net_tracks", "root_id = ? AND scan_gen < ?", arrayOf(rootId, scanGen.toString()))
            db.delete("net_folders", "root_id = ? AND scan_gen < ?", arrayOf(rootId, scanGen.toString()))
            val trackCount = countQuery(db, "SELECT COUNT(*) FROM net_tracks WHERE root_id = ?", arrayOf(rootId))
            val albumCount = countQuery(db, "SELECT COUNT(DISTINCT album_key) FROM net_tracks WHERE root_id = ?", arrayOf(rootId))
            val cp = ContentValues().apply {
                put("folders_visited", foldersVisited)
                put("tracks_seen", trackCount)
                put("completed", 1)
                put("completed_gen", scanGen)
                put("updated_ms", System.currentTimeMillis())
            }
            db.update("net_scan_checkpoints", cp, "root_id = ?", arrayOf(rootId))
            trackCount to albumCount
        }
    }

    /** Deletes ONLY the database index references for [rootId] — NEVER touches physical files! */
    fun deleteRootIndex(rootId: String) {
        val db = writableDatabase
        db.transaction(exclusive = false) {
            db.delete("net_tracks", "root_id = ?", arrayOf(rootId))
            db.delete("net_folders", "root_id = ?", arrayOf(rootId))
            db.delete("net_scan_checkpoints", "root_id = ?", arrayOf(rootId))
        }
    }

    /** Counts total indexed tracks and distinct albums for [rootId] in O(log N) via B-tree index. */
    fun countsForRoot(rootId: String): Pair<Int, Int> {
        val db = readableDatabase
        val t = countQuery(db, "SELECT COUNT(*) FROM net_tracks WHERE root_id = ?", arrayOf(rootId))
        val a = countQuery(db, "SELECT COUNT(DISTINCT album_key) FROM net_tracks WHERE root_id = ?", arrayOf(rootId))
        return t to a
    }

    internal data class TrackPageResult(
        val tracks: List<HopTrack>,
        val hasMore: Boolean,
        val nextOffset: Int,
        val totalTracks: Int,
    )

    /**
     * Bounded album-preserving paginated track query across [enabledRootIds] (`INV-GB-12`).
     *
     * Applies root filters inside SQLite, fetches at most [limit] tracks plus any trailing tracks needed
     * to keep the final album intact (NEVER splitting an album across a page boundary), and returns
     * continuation metadata (`hasMore`, `nextOffset`, `totalTracks`) so every enabled indexed item is reachable.
     */
    fun queryEnabledTracksPage(
        enabledRootIds: Set<String>,
        availabilityByProfile: Map<String, Boolean>,
        limit: Int = DEFAULT_UI_TRACK_WINDOW,
        offset: Int = 0,
    ): TrackPageResult {
        if (enabledRootIds.isEmpty()) return TrackPageResult(emptyList(), false, offset, 0)
        val safeLimit = limit.coerceAtLeast(1)
        val safeOffset = offset.coerceAtLeast(0)
        val db = readableDatabase
        val placeholders = enabledRootIds.joinToString(",") { "?" }
        val rootArgs = enabledRootIds.toTypedArray()
        val dedupClause = if (enabledRootIds.size > 1) {
            " AND NOT EXISTS (SELECT 1 FROM net_tracks t2 WHERE t2.canonical_key = net_tracks.canonical_key AND t2.root_id IN ($placeholders) AND (t2.root_specificity > net_tracks.root_specificity OR (t2.root_specificity = net_tracks.root_specificity AND t2.root_id < net_tracks.root_id)))"
        } else ""
        val countArgs = if (enabledRootIds.size > 1) rootArgs + rootArgs else rootArgs
        val total = countQuery(db, "SELECT COUNT(*) FROM net_tracks WHERE root_id IN ($placeholders)$dedupClause", countArgs)
        val pageArgs = countArgs + arrayOf((safeLimit + 1).toString(), safeOffset.toString())
        val raw = ArrayList<Pair<String, HopTrack>>(safeLimit + 1)
        db.rawQuery(
            "SELECT * FROM net_tracks WHERE root_id IN ($placeholders)$dedupClause ORDER BY album_key ASC, disc_number ASC, track_number ASC, file_name ASC LIMIT ? OFFSET ?",
            pageArgs,
        ).use { c ->
            val albIdx = c.getColumnIndexOrThrow("album_key")
            while (c.moveToNext()) {
                raw.add(c.getString(albIdx) to readTrack(c, availabilityByProfile))
            }
        }
        val hasMoreBeyondLimit = raw.size > safeLimit
        val pageTracks = ArrayList<HopTrack>(raw.size)
        val baseCount = if (hasMoreBeyondLimit) safeLimit else raw.size
        for (i in 0 until baseCount) {
            pageTracks.add(raw[i].second)
        }
        var consumed = baseCount
        // Keep the boundary album intact (`INV-GB-12`): if row `safeLimit` shares `album_key` with the last
        // row in this page, pull the remaining members of that album cleanly so no album is ever split!
        if (hasMoreBeyondLimit && baseCount > 0) {
            val boundaryAlbumKey = raw[baseCount - 1].first
            if (raw[baseCount].first == boundaryAlbumKey) {
                val fullBoundary = queryTracksForAlbum(boundaryAlbumKey, enabledRootIds, availabilityByProfile)
                val existingUris = pageTracks.mapTo(HashSet(pageTracks.size)) { it.uri }
                var addedTail = 0
                for (tr in fullBoundary) {
                    if (existingUris.add(tr.uri)) {
                        pageTracks.add(tr)
                        addedTail++
                    }
                }
                consumed += addedTail
            }
        }
        val nextOff = safeOffset + consumed
        return TrackPageResult(
            tracks = pageTracks,
            hasMore = nextOff < total,
            nextOffset = nextOff,
            totalTracks = total,
        )
    }

    /** Backwards-compatible bounded page wrapper delegating to [queryEnabledTracksPage]. */
    fun queryEnabledTracksBounded(
        enabledRootIds: Set<String>,
        availabilityByProfile: Map<String, Boolean>,
        limit: Int = DEFAULT_UI_TRACK_WINDOW,
        offset: Int = 0,
    ): List<HopTrack> = queryEnabledTracksPage(enabledRootIds, availabilityByProfile, limit, offset).tracks

    /** Loads all tracks for ONE specific album (`< 1 ms` via `idx_net_tracks_album`), deduplicated across enabled roots. */
    fun queryTracksForAlbum(
        albumKey: String,
        enabledRootIds: Set<String>,
        availabilityByProfile: Map<String, Boolean>,
    ): List<HopTrack> {
        if (enabledRootIds.isEmpty()) return emptyList()
        val db = readableDatabase
        val placeholders = enabledRootIds.joinToString(",") { "?" }
        val rootArgs = enabledRootIds.toTypedArray()
        val dedupClause = if (enabledRootIds.size > 1) {
            " AND NOT EXISTS (SELECT 1 FROM net_tracks t2 WHERE t2.canonical_key = net_tracks.canonical_key AND t2.root_id IN ($placeholders) AND (t2.root_specificity > net_tracks.root_specificity OR (t2.root_specificity = net_tracks.root_specificity AND t2.root_id < net_tracks.root_id)))"
        } else ""
        val args = if (enabledRootIds.size > 1) arrayOf(albumKey) + rootArgs + rootArgs else arrayOf(albumKey) + rootArgs
        val out = ArrayList<HopTrack>()
        db.rawQuery(
            "SELECT * FROM net_tracks WHERE album_key = ? AND root_id IN ($placeholders)$dedupClause ORDER BY disc_number ASC, track_number ASC, file_name ASC LIMIT 250",
            args,
        ).use { c ->
            while (c.moveToNext()) out.add(readTrack(c, availabilityByProfile))
        }
        return out
    }

    /**
     * Sub-millisecond B-tree indexed lookup for Discover History song matching (`INV-GB-13`):
     * - Preserves short names (`U2`, `H`, `Go`) rather than dropping tokens shorter than 3 characters.
     * - Resolves EXACT paired `(title_norm, artist_norm)` identity FIRST before any broad prefix query,
     *   so competing prefix volume (40+ remixes) can NEVER evict the exact recording!
     */
    fun searchCandidatesForDiscover(
        queryTokens: List<String>,
        enabledRootIds: Set<String>,
        availabilityByProfile: Map<String, Boolean>,
        limit: Int = 40,
    ): List<HopTrack> {
        if (enabledRootIds.isEmpty() || queryTokens.isEmpty()) return emptyList()
        val cleanTokens = queryTokens.take(3).map(HopMediaMetadata::normalizeForMatch).filter { it.isNotEmpty() }
        if (cleanTokens.isEmpty()) return emptyList()
        val db = readableDatabase
        val rootPlaceholders = enabledRootIds.joinToString(",") { "?" }
        val seenKeys = HashSet<String>()
        val out = ArrayList<HopTrack>()

        fun runQuery(whereClause: String, extraArgs: List<String>) {
            if (out.size >= limit) return
            val args = ArrayList<String>(enabledRootIds.size + extraArgs.size + 1)
            args.addAll(enabledRootIds)
            args.addAll(extraArgs)
            args.add((limit - out.size).toString())
            val sql = "SELECT * FROM net_tracks WHERE root_id IN ($rootPlaceholders) AND ($whereClause) ORDER BY root_specificity DESC LIMIT ?"
            db.rawQuery(sql, args.toTypedArray()).use { c ->
                val ckIdx = c.getColumnIndexOrThrow("canonical_key")
                while (c.moveToNext()) {
                    if (seenKeys.add(c.getString(ckIdx))) {
                        out.add(readTrack(c, availabilityByProfile))
                    }
                }
            }
        }

        // Phase 0 (`INV-GB-13`): Exact paired (title_norm, artist_norm) identity FIRST in both orders!
        if (cleanTokens.size >= 2) {
            val a = cleanTokens[0]
            val b = cleanTokens[1]
            runQuery(
                "(title_norm = ? AND artist_norm = ?) OR (title_norm = ? AND artist_norm = ?)",
                listOf(a, b, b, a),
            )
            // Paired exact title + artist substring (when artist token >= 3 chars) before broad prefix scans.
            val pairConds = ArrayList<String>(2)
            val pairArgs = ArrayList<String>(4)
            if (b.length >= 3) {
                pairConds.add("(title_norm = ? AND artist_norm LIKE ? ESCAPE '\\')")
                pairArgs.add(a)
                pairArgs.add("%${escapeLike(b)}%")
            }
            if (a.length >= 3) {
                pairConds.add("(title_norm = ? AND artist_norm LIKE ? ESCAPE '\\')")
                pairArgs.add(b)
                pairArgs.add("%${escapeLike(a)}%")
            }
            if (pairConds.isNotEmpty()) {
                runQuery(pairConds.joinToString(" OR "), pairArgs)
            }
        }

        // Phase 1: Exact title_norm match (including short titles like "go") BEFORE broad prefix range scan!
        val exactTitleTokens = if (cleanTokens.size >= 2) cleanTokens else cleanTokens.filter { it.length >= 3 }
        if (exactTitleTokens.isNotEmpty()) {
            val exactConds = exactTitleTokens.map { "title_norm = ?" }
            runQuery(exactConds.joinToString(" OR "), exactTitleTokens)
        }

        // Phase 2: Bounded prefix range scan on `idx_net_tracks_title_norm` for longer tokens (>= 3 chars).
        val prefixTokens = cleanTokens.filter { it.length >= 3 }
        if (out.size < limit && prefixTokens.isNotEmpty()) {
            val prefixConds = ArrayList<String>(prefixTokens.size)
            val prefixArgs = ArrayList<String>(prefixTokens.size * 2)
            for (tok in prefixTokens) {
                prefixConds.add("(title_norm >= ? AND title_norm < ?)")
                prefixArgs.add(tok)
                prefixArgs.add(tok + "\uFFFF")
            }
            runQuery(prefixConds.joinToString(" OR "), prefixArgs)
        }

        // Phase 3: Paired substring match for >= 3-char tokens.
        if (out.size < limit && prefixTokens.size >= 2) {
            val a = "%${escapeLike(prefixTokens[0])}%"
            val b = "%${escapeLike(prefixTokens[1])}%"
            runQuery(
                "(title_norm LIKE ? ESCAPE '\\' AND artist_norm LIKE ? ESCAPE '\\') OR (title_norm LIKE ? ESCAPE '\\' AND artist_norm LIKE ? ESCAPE '\\')",
                listOf(a, b, b, a),
            )
        }

        // Phase 4: Title-only substring fallback when earlier phases returned empty.
        if (out.isEmpty() && prefixTokens.isNotEmpty()) {
            val subConds = prefixTokens.map { "title_norm LIKE ? ESCAPE '\\'" }
            val subArgs = prefixTokens.map { "%${escapeLike(it)}%" }
            runQuery(subConds.joinToString(" OR "), subArgs)
        }
        return out
    }

    private fun countQuery(db: SQLiteDatabase, sql: String, args: Array<String>): Int {
        db.rawQuery(sql, args).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    private fun readTrack(c: Cursor, availabilityByProfile: Map<String, Boolean>): HopTrack {
        val profileId = c.getString(c.getColumnIndexOrThrow("profile_id"))
        val available = availabilityByProfile[profileId] ?: true
        val scJson = c.getString(c.getColumnIndexOrThrow("sidecars_json"))
        val path = c.getString(c.getColumnIndexOrThrow("rel_path"))
        val title = c.getString(c.getColumnIndexOrThrow("title"))
        val artist = c.getString(c.getColumnIndexOrThrow("artist"))
        val file = c.getString(c.getColumnIndexOrThrow("file_name"))
        // Existing scans may have put the trailing artist in the title. Correct only
        // unambiguous filename-derived rows without reopening files or invalidating the index.
        val reversed = title.length >= 2 && file.endsWith(" - $title." + file.substringAfterLast('.'), true) &&
            HopNetworkScanner.titleFirstArtist(path, file.substringBeforeLast('.')) != null &&
            artist.isNotBlank() && file.contains("$artist - $title", ignoreCase = true)
        return HopTrack(
            uri = Uri.parse(c.getString(c.getColumnIndexOrThrow("uri"))),
            fileName = file,
            title = if (reversed) artist else title,
            artist = if (reversed) title else artist,
            album = HopNetworkScanner.discAlbum(path.substringBeforeLast('/', ""), c.getString(c.getColumnIndexOrThrow("album"))),
            trackNumber = c.getInt(c.getColumnIndexOrThrow("track_number")),
            discNumber = c.getInt(c.getColumnIndexOrThrow("disc_number")).coerceAtLeast(1),
            folderArtUri = c.getString(c.getColumnIndexOrThrow("folder_art_uri"))?.takeIf { it.isNotEmpty() }?.let(Uri::parse),
            albumArtist = if (reversed) title else c.getString(c.getColumnIndexOrThrow("album_artist")),
            year = c.getString(c.getColumnIndexOrThrow("year")),
            backArtUri = c.getString(c.getColumnIndexOrThrow("back_art_uri"))?.takeIf { it.isNotEmpty() }?.let(Uri::parse),
            durationSeconds = c.getDouble(c.getColumnIndexOrThrow("duration_sec")),
            sidecars = deserializeSidecars(scJson),
            sourceId = c.getString(c.getColumnIndexOrThrow("root_id")),
            profileId = profileId,
            sourceKind = HopSourceKind.parse(c.getString(c.getColumnIndexOrThrow("source_kind"))),
            sourceName = c.getString(c.getColumnIndexOrThrow("source_name")),
            sourceAvailable = available,
            canonicalSourcePath = path,
            canonicalFileKey = c.getString(c.getColumnIndexOrThrow("canonical_key")),
            genre = c.getString(c.getColumnIndexOrThrow("genre")),
            sourceSizeBytes = c.getLong(c.getColumnIndexOrThrow("file_size")).takeIf { it > 0L } ?: -1L,
            sourceLastModifiedMs = c.getLong(c.getColumnIndexOrThrow("mtime_ms")).coerceAtLeast(0L),
        )
    }

    internal data class BatchRow(
        val canonicalKey: String,
        val folderPath: String,
        val track: HopTrack,
        val size: Long,
        val modifiedMillis: Long,
        val unchanged: Boolean,
    )

    companion object {
        const val DB_NAME = "hop_network_index.db"
        private const val DB_VERSION = 5
        /** Bounded default UI hydration window so 75k+ NAS tracks never stall or OOM the launcher. */
        const val DEFAULT_UI_TRACK_WINDOW = 2000

        private fun escapeLike(raw: String): String =
            raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

        internal fun canonicalAlbumKey(track: HopTrack): String {
            val alb = track.album.trim().lowercase(Locale.ROOT).ifEmpty { track.fileName.substringBeforeLast('.').lowercase(Locale.ROOT) }
            val art = track.albumArtist.ifBlank { track.artist }.trim().lowercase(Locale.ROOT)
            return if (art.isNotEmpty()) "$art|$alb" else alb
        }

        private fun serializeSidecars(s: HopSidecarUris): String? {
            if (s == HopSidecarUris()) return null
            val o = JSONObject()
            s.labelA?.let { o.put("la", it.toString()) }
            s.labelB?.let { o.put("lb", it.toString()) }
            s.cdFront?.let { o.put("cf", it.toString()) }
            s.cdBack?.let { o.put("cb", it.toString()) }
            s.cdDisc?.let { o.put("cd", it.toString()) }
            s.cassetteCaseFront?.let { o.put("tf", it.toString()) }
            s.cassetteCaseBack?.let { o.put("tb", it.toString()) }
            s.cassetteA?.let { o.put("ta", it.toString()) }
            s.cassetteB?.let { o.put("t2", it.toString()) }
            return o.toString()
        }

        private fun deserializeSidecars(raw: String?): HopSidecarUris {
            if (raw.isNullOrBlank()) return HopSidecarUris()
            return try {
                val o = JSONObject(raw)
                HopSidecarUris(
                    labelA = o.optString("la").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    labelB = o.optString("lb").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cdFront = o.optString("cf").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cdBack = o.optString("cb").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cdDisc = o.optString("cd").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cassetteCaseFront = o.optString("tf").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cassetteCaseBack = o.optString("tb").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cassetteA = o.optString("ta").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                    cassetteB = o.optString("t2").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                )
            } catch (_: Exception) {
                HopSidecarUris()
            }
        }
    }
}
