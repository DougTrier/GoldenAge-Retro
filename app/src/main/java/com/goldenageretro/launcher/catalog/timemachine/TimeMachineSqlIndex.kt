/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import java.io.File

/** Indexed local game release-date record stored in SQLite for sub-millisecond year/month queries. */
internal data class IndexedLocalGameDate(
    val gameId: String,
    val platformId: String,
    val title: String,
    val releaseYear: Int,
    val releaseMonth: Int?,
    val source: String,
)

/**
 * Hardened rebuildable SQLite index (`BundledSQLiteDriver` + `SQLITE_OPEN_NOFOLLOW`) storing:
 * 1. `local_game_dates` indexed by `(release_year, release_month, platform_id)` so 7,500–25,000+ game
 *    libraries answer Time Machine year/month queries in milliseconds without repeated filesystem scans.
 * 2. `newspaper_dispatches` indexed by `(year, month, category)` for fast offline retrieval and bounded
 *    LRU eviction of online historical newspaper enrichment.
 */
internal class TimeMachineSqlIndex(context: Context) {
    private val app = context.applicationContext
    // Resolve /data/user/0 -> /data/data lazily off main so SQLITE_OPEN_NOFOLLOW guards the DB leaf cleanly.
    private val dbFile: File by lazy {
        val parent = runCatching { app.filesDir.canonicalFile }.getOrElse { app.filesDir }
        File(parent, DB_NAME)
    }
    private val driver = BundledSQLiteDriver()

    fun readStamp(): String? = readOnly { db ->
        db.prepare("SELECT v FROM index_meta WHERE k = 'stamp'").use { stmt ->
            if (stmt.step()) stmt.getText(0) else null
        }
    }

    fun replaceLocalDates(stamp: String, rows: List<IndexedLocalGameDate>) {
        readWrite { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                db.execSQL("DELETE FROM local_game_dates")
                db.prepare(
                    "INSERT OR REPLACE INTO local_game_dates " +
                        "(game_id, platform_id, title, release_year, release_month, source) " +
                        "VALUES (?, ?, ?, ?, ?, ?)",
                ).use { stmt ->
                    for (r in rows) {
                        stmt.reset()
                        stmt.bindText(1, r.gameId)
                        stmt.bindText(2, r.platformId)
                        stmt.bindText(3, r.title)
                        stmt.bindLong(4, r.releaseYear.toLong())
                        if (r.releaseMonth != null) stmt.bindLong(5, r.releaseMonth.toLong()) else stmt.bindNull(5)
                        stmt.bindText(6, r.source)
                        stmt.step()
                    }
                }
                db.prepare("INSERT OR REPLACE INTO index_meta (k, v) VALUES ('stamp', ?)").use { stmt ->
                    stmt.bindText(1, stamp)
                    stmt.step()
                }
                db.execSQL("COMMIT")
            } catch (e: Exception) {
                runCatching { db.execSQL("ROLLBACK") }
                throw e
            }
        }
    }

    /** Fast indexed query by year (or decade) and optional month/platform filter. */
    fun queryLocalDates(
        year: Int,
        month: Int?,
        decadeOnly: Boolean,
        platformFilter: String?,
    ): List<IndexedLocalGameDate> = readOnly { db ->
        val minY = if (decadeOnly) (year / 10) * 10 else year
        val maxY = if (decadeOnly) minY + 9 else year
        val sql = buildString {
            append("SELECT game_id, platform_id, title, release_year, release_month, source ")
            append("FROM local_game_dates WHERE release_year BETWEEN ? AND ? ")
            if (platformFilter != null) append("AND platform_id = ? ")
            if (month != null && !decadeOnly) {
                // Exclude titles whose verified release month is a DIFFERENT month; keep exact month + year-only rows.
                append("AND (release_month = ? OR release_month IS NULL) ")
                append("ORDER BY CASE WHEN release_month = ? THEN 0 ELSE 1 END, release_year ASC, LOWER(title) ASC")
            } else {
                append("ORDER BY release_year ASC, LOWER(title) ASC")
            }
        }
        db.prepare(sql).use { stmt ->
            var idx = 1
            stmt.bindLong(idx++, minY.toLong())
            stmt.bindLong(idx++, maxY.toLong())
            if (platformFilter != null) stmt.bindText(idx++, platformFilter)
            if (month != null && !decadeOnly) {
                stmt.bindLong(idx++, month.toLong())
                stmt.bindLong(idx, month.toLong())
            }
            buildList {
                while (stmt.step()) {
                    val m = if (stmt.isNull(4)) null else stmt.getLong(4).toInt()
                    add(
                        IndexedLocalGameDate(
                            gameId = stmt.getText(0),
                            platformId = stmt.getText(1),
                            title = stmt.getText(2),
                            releaseYear = stmt.getLong(3).toInt(),
                            releaseMonth = m,
                            source = stmt.getText(5),
                        ),
                    )
                }
            }
        }
    }.orEmpty()

    /** Instant < 1 ms primary-key lookup of a single game's indexed release date. */
    fun queryLocalDateByGameId(gameId: String): IndexedLocalGameDate? = readOnly { db ->
        db.prepare(
            "SELECT game_id, platform_id, title, release_year, release_month, source " +
                "FROM local_game_dates WHERE game_id = ?",
        ).use { stmt ->
            stmt.bindText(1, gameId)
            if (!stmt.step()) return@use null
            val m = if (stmt.isNull(4)) null else stmt.getLong(4).toInt()
            IndexedLocalGameDate(
                gameId = stmt.getText(0),
                platformId = stmt.getText(1),
                title = stmt.getText(2),
                releaseYear = stmt.getLong(3).toInt(),
                releaseMonth = m,
                source = stmt.getText(5),
            )
        }
    }

    /**
     * Reads a cached historical newspaper dispatch by `(year, month, category)`.
     * When [allowStale] is true (e.g. offline mode or refresh failure), expired or clock-skewed
     * entries remain readable instead of vanishing.
     */
    fun readDispatch(
        year: Int,
        month: Int,
        category: String,
        ttlMs: Long,
        allowStale: Boolean = false,
    ): OnlineYearDispatch? {
        val now = System.currentTimeMillis()
        var lastAccess = 0L
        val found = readOnly { db ->
            db.prepare(
                "SELECT summary, source_name, source_url, saved_at, last_access_at FROM newspaper_dispatches " +
                    "WHERE year = ? AND month = ? AND category = ?",
            ).use { stmt ->
                stmt.bindLong(1, year.toLong())
                stmt.bindLong(2, month.toLong())
                stmt.bindText(3, category)
                if (!stmt.step()) return@use null
                val savedAt = stmt.getLong(3)
                lastAccess = stmt.getLong(4)
                val age = now - savedAt
                if (!allowStale && age !in 0L..ttlMs) return@use null
                OnlineYearDispatch(
                    year = year,
                    summary = stmt.getText(0),
                    sourceName = stmt.getText(1),
                    sourceUrl = stmt.getText(2),
                    retrievedAtMs = savedAt,
                    fromCache = true,
                )
            }
        }
        // Avoid write amplification on every cache hit: only touch last_access_at at most once per hour.
        if (found != null && (now - lastAccess) > ACCESS_TOUCH_INTERVAL_MS) {
            runCatching {
                readWrite { db ->
                    db.prepare(
                        "UPDATE newspaper_dispatches SET last_access_at = ? " +
                            "WHERE year = ? AND month = ? AND category = ?",
                    ).use { stmt ->
                        stmt.bindLong(1, now)
                        stmt.bindLong(2, year.toLong())
                        stmt.bindLong(3, month.toLong())
                        stmt.bindText(4, category)
                        stmt.step()
                    }
                }
            }
        }
        return found
    }

    /** Writes a verified historical dispatch into SQLite and enforces bounded LRU row eviction. */
    fun saveDispatch(year: Int, month: Int, category: String, dispatch: OnlineYearDispatch, maxRows: Int = 400) {
        saveDispatches(listOf(Triple(year, month, category) to dispatch), maxRows = maxRows)
    }

    /** Writes a batch of verified historical dispatches in one atomic SQLite transaction with bounded LRU eviction. */
    fun saveDispatches(
        entries: List<Pair<Triple<Int, Int, String>, OnlineYearDispatch>>,
        maxRows: Int = 600,
    ) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        readWrite { db ->
            db.execSQL("BEGIN IMMEDIATE")
            try {
                db.prepare(
                    "INSERT OR REPLACE INTO newspaper_dispatches " +
                        "(year, month, category, summary, source_name, source_url, saved_at, last_access_at) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                ).use { stmt ->
                    for ((key, dispatch) in entries) {
                        val (year, month, category) = key
                        stmt.reset()
                        stmt.bindLong(1, year.toLong())
                        stmt.bindLong(2, month.toLong())
                        stmt.bindText(3, category)
                        stmt.bindText(4, dispatch.summary)
                        stmt.bindText(5, dispatch.sourceName)
                        stmt.bindText(6, dispatch.sourceUrl)
                        stmt.bindLong(7, dispatch.retrievedAtMs)
                        stmt.bindLong(8, now)
                        stmt.step()
                    }
                }
                db.prepare(
                    "DELETE FROM newspaper_dispatches WHERE rowid IN (" +
                        "SELECT rowid FROM newspaper_dispatches ORDER BY last_access_at DESC LIMIT -1 OFFSET ?)",
                ).use { stmt ->
                    stmt.bindLong(1, maxRows.coerceAtLeast(32).toLong())
                    stmt.step()
                }
                db.execSQL("COMMIT")
            } catch (e: Exception) {
                runCatching { db.execSQL("ROLLBACK") }
                throw e
            }
        }
    }

    fun trimDispatches(maxRows: Int): Boolean = readWrite { db ->
        db.prepare(
            "DELETE FROM newspaper_dispatches WHERE rowid IN (" +
                "SELECT rowid FROM newspaper_dispatches ORDER BY last_access_at DESC LIMIT -1 OFFSET ?)",
        ).use { stmt ->
            stmt.bindLong(1, maxRows.coerceAtLeast(32).toLong())
            stmt.step()
        }
        true
    } == true

    fun clearDispatches(): Boolean = readWrite { db ->
        db.execSQL("DELETE FROM newspaper_dispatches")
        db.execSQL("VACUUM")
        true
    } == true

    fun databaseSizeBytes(): Long = dbFile.takeIf { it.isFile }?.length() ?: 0L

    private fun <T> readOnly(block: (SQLiteConnection) -> T): T? = synchronized(LOCK) {
        val f = dbFile
        if (!f.exists()) return@synchronized null
        if (isInvalidDbFile(f)) {
            unlinkWithSidecars(f)
            return@synchronized null
        }
        val first = runCatching {
            driver.open(f.absolutePath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW).use { db ->
                db.prepare("PRAGMA busy_timeout = 3000").use { it.step() }
                if (!hasCoreSchema(db)) return@use null
                block(db)
            }
        }
        if (first.isSuccess) return@synchronized first.getOrNull()
        val err = first.exceptionOrNull()
        // Recoverable hot rollback journal (e.g. after mid-transaction process kill) fails SQLITE_OPEN_READONLY
        // with SQLITE_READONLY — recover cleanly via ONE read-write open instead of deleting the database!
        if (!isCorruptionError(err)) {
            val recovered = runCatching {
                driver.open(f.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW).use { db ->
                    db.prepare("PRAGMA busy_timeout = 3000").use { it.step() }
                    if (!hasCoreSchema(db)) return@use null
                    block(db)
                }
            }
            if (recovered.isSuccess) return@synchronized recovered.getOrNull()
            if (isCorruptionError(recovered.exceptionOrNull())) {
                unlinkWithSidecars(f)
            }
            return@synchronized null
        }
        unlinkWithSidecars(f)
        null
    }

    private fun hasCoreSchema(db: SQLiteConnection): Boolean =
        db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='local_game_dates'").use { it.step() }

    private fun <T> readWrite(block: (SQLiteConnection) -> T): T? = synchronized(LOCK) {
        val f = dbFile
        f.parentFile?.mkdirs()
        if (f.exists() && isInvalidDbFile(f)) {
            unlinkWithSidecars(f)
        }
        val first = runCatching {
            driver.open(f.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_NOFOLLOW).use { db ->
                ensureSchema(db)
                block(db)
            }
        }
        if (first.isSuccess) return@synchronized first.getOrNull()
        // Self-heal rebuildable index ONLY on genuine corruption (SQLITE_CORRUPT / SQLITE_NOTADB);
        // never delete healthy data on transient SQLITE_BUSY, SQLITE_FULL, or storage IO errors.
        if (!isCorruptionError(first.exceptionOrNull())) return@synchronized null
        unlinkWithSidecars(f)
        runCatching {
            driver.open(f.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_NOFOLLOW).use { db ->
                ensureSchema(db)
                block(db)
            }
        }.getOrNull()
    }

    internal fun isCorruptionError(t: Throwable?): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            val msg = cur.message?.lowercase().orEmpty()
            if ("corrupt" in msg || "not a database" in msg || "malformed" in msg || "file is encrypted" in msg) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun isInvalidDbFile(f: File): Boolean {
        val path = f.toPath()
        if (java.nio.file.Files.isSymbolicLink(path)) return true
        if (!f.isFile) return true
        return f.length() > MAX_DB_BYTES
    }

    private fun unlinkWithSidecars(f: File) {
        listOf(f, File("${f.path}-journal"), File("${f.path}-wal"), File("${f.path}-shm")).forEach { target ->
            runCatching {
                if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
            }
        }
    }

    private fun ensureSchema(db: SQLiteConnection) {
        // DELETE journal mode matches SearchTitleCache & LibrarySearchIndex: leaves zero -wal/-shm sidecars
        // after commit so cold SQLITE_OPEN_READONLY opens never fail or silently drop the cache.
        db.prepare("PRAGMA busy_timeout = 3000").use { it.step() }
        db.prepare("PRAGMA max_page_count = $MAX_DB_PAGES").use { it.step() }
        db.prepare("PRAGMA journal_mode = DELETE").use { it.step() }
        db.prepare("PRAGMA synchronous = NORMAL").use { it.step() }
        db.execSQL("PRAGMA user_version = $SCHEMA_VERSION")
        db.execSQL("CREATE TABLE IF NOT EXISTS index_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS local_game_dates (" +
                "game_id TEXT PRIMARY KEY, " +
                "platform_id TEXT NOT NULL, " +
                "title TEXT NOT NULL, " +
                "release_year INTEGER NOT NULL, " +
                "release_month INTEGER, " +
                "source TEXT NOT NULL" +
                ")",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_tm_year_month ON local_game_dates(release_year, release_month, platform_id)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_tm_platform_year ON local_game_dates(platform_id, release_year, release_month)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS newspaper_dispatches (" +
                "year INTEGER NOT NULL, " +
                "month INTEGER NOT NULL, " +
                "category TEXT NOT NULL, " +
                "summary TEXT NOT NULL, " +
                "source_name TEXT NOT NULL, " +
                "source_url TEXT NOT NULL, " +
                "saved_at INTEGER NOT NULL, " +
                "last_access_at INTEGER NOT NULL, " +
                "PRIMARY KEY (year, month, category)" +
                ")",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_tm_dispatch_lru ON newspaper_dispatches(last_access_at)",
        )
    }

    companion object {
        private const val DB_NAME = "time_machine_index.db"
        private const val SCHEMA_VERSION = 1
        private const val ACCESS_TOUCH_INTERVAL_MS = 3_600_000L
        private const val MAX_DB_BYTES = 256L * 1024L * 1024L
        private const val MAX_DB_PAGES = 65_536 // ~256 MiB at 4 KiB page size (matches 250 MB settings cap)
        private val LOCK = Any()
    }
}
