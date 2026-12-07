/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import java.io.File
import java.nio.file.Files

/**
 * Rebuildable SQLite cache of resolved display titles (`gameId -> title`, where empty string means proven no custom
 * display title) under `cacheDir`. Eliminates cold post-reboot SAF folder walks and thousands of `details.json` reads
 * during the first Library search, while staying bound to the current library browse head and edit stamp.
 */
internal class SearchTitleCache private constructor(private val fileProvider: () -> File) {
    internal constructor(file: File) : this({ file })

    // Android exposes cacheDir via /data/user/0 (a symlink to /data/data); resolve the parent lazily on a worker
    // thread so Main-thread composition never performs filesystem I/O while SQLITE_OPEN_NOFOLLOW still protects
    // the database leaf against symlinks.
    constructor(context: Context) : this({
        val appContext = context.applicationContext
        val parent = runCatching { appContext.cacheDir.canonicalFile }.getOrElse { appContext.cacheDir }
        File(parent, FILE_NAME)
    })

    private val file: File by lazy(fileProvider)

    private val driver = BundledSQLiteDriver()
    private val lock = Any()

    /**
     * Reads all cached titles when the stored stamp matches [expectedStamp]; returns null on miss, mismatch, or
     * corruption (corrupt/oversized files are evicted so the next write rebuilds cleanly).
     */
    fun readAll(expectedStamp: String): Map<String, String>? {
        if (expectedStamp.isEmpty() || expectedStamp.length > MAX_STAMP_LENGTH) return null
        return synchronized(lock) {
            if (isOversizedOrSymlink()) {
                unlinkWithSidecars()
                return@synchronized null
            }
            if (!file.exists()) return@synchronized null
            try {
                driver.open(file.absolutePath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW).use { db ->
                    val storedStamp = db.prepare("SELECT stamp FROM title_meta WHERE id = 1").use { stmt ->
                        if (stmt.step()) stmt.getText(0) else null
                    }
                    if (storedStamp != expectedStamp) return@synchronized null
                    val out = HashMap<String, String>()
                    db.prepare("SELECT game_id, title FROM search_titles").use { stmt ->
                        while (stmt.step()) {
                            if (out.size >= MAX_ENTRIES) return@synchronized null
                            out[stmt.getText(0)] = stmt.getText(1)
                        }
                    }
                    out
                }
            } catch (_: Exception) {
                unlinkWithSidecars()
                null
            }
        }
    }

    /** Upserts [entries] under [stamp], resetting existing rows if the stored stamp differs. */
    fun putAll(stamp: String, entries: Map<String, String>) {
        if (stamp.isEmpty() || stamp.length > MAX_STAMP_LENGTH || entries.isEmpty()) return
        if (entries.size > MAX_ENTRIES) {
            clear()
            return
        }
        synchronized(lock) {
            if (isOversizedOrSymlink()) unlinkWithSidecars()
            try {
                file.parentFile?.mkdirs()
                driver.open(
                    file.absolutePath,
                    SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_NOFOLLOW,
                ).use { db ->
                    ensureSchema(db)
                    db.inTransaction {
                        val existingStamp = db.prepare("SELECT stamp FROM title_meta WHERE id = 1").use { stmt ->
                            if (stmt.step()) stmt.getText(0) else null
                        }
                        if (existingStamp != stamp) {
                            db.execSQL("DELETE FROM search_titles")
                            db.prepare("INSERT OR REPLACE INTO title_meta (id, stamp) VALUES (1, ?)").use { stmt ->
                                stmt.bindText(1, stamp)
                                stmt.step()
                            }
                        }
                        val count = db.prepare("SELECT COUNT(*) FROM search_titles").use { stmt ->
                            if (stmt.step()) stmt.getLong(0) else 0L
                        }
                        if (count + entries.size > MAX_ENTRIES) {
                            db.execSQL("DELETE FROM search_titles")
                        }
                        db.prepare("INSERT OR REPLACE INTO search_titles (game_id, title) VALUES (?, ?)").use { stmt ->
                            for ((id, title) in entries) {
                                if (id.length > MAX_ID_LENGTH || title.length > MAX_TITLE_LENGTH) continue
                                stmt.reset()
                                stmt.bindText(1, id)
                                stmt.bindText(2, title)
                                stmt.step()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                unlinkWithSidecars()
            }
        }
    }

    /** Evicts a single [gameId] row after an art/title edit or scrape so the next search re-reads it fresh. */
    fun delete(gameId: String) {
        synchronized(lock) {
            if (isOversizedOrSymlink()) {
                unlinkWithSidecars()
                return
            }
            if (!file.exists()) return
            try {
                driver.open(file.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW).use { db ->
                    db.inTransaction {
                        db.prepare("DELETE FROM search_titles WHERE game_id = ?").use { stmt ->
                            stmt.bindText(1, gameId)
                            stmt.step()
                        }
                    }
                }
            } catch (_: Exception) {
                unlinkWithSidecars()
            }
        }
    }

    /** Removes the cache file and any WAL/SHM/journal sidecars after a library scan or folder change. */
    fun clear() {
        synchronized(lock) { unlinkWithSidecars() }
    }

    private fun ensureSchema(db: SQLiteConnection) {
        // DELETE journal mode matches LibrarySearchIndex: leaves zero -wal/-shm sidecars after commit so cold
        // SQLITE_OPEN_READONLY opens after a reboot or process kill never fail and evict the cache.
        db.prepare("PRAGMA journal_mode = DELETE").use { it.step() }
        db.prepare("PRAGMA synchronous = NORMAL").use { it.step() }
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS title_meta (" +
                "id INTEGER PRIMARY KEY CHECK (id = 1), " +
                "stamp TEXT NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS search_titles (" +
                "game_id TEXT PRIMARY KEY NOT NULL, " +
                "title TEXT NOT NULL)",
        )
    }

    private inline fun SQLiteConnection.inTransaction(block: () -> Unit) {
        execSQL("BEGIN IMMEDIATE")
        var committed = false
        try {
            block()
            execSQL("COMMIT")
            committed = true
        } finally {
            if (!committed) runCatching { execSQL("ROLLBACK") }
        }
    }

    private fun isOversizedOrSymlink(): Boolean {
        if (Files.isSymbolicLink(file.toPath())) return true
        if (!file.exists()) return false
        if (!file.isFile) return true
        return file.length() > MAX_FILE_BYTES
    }

    private fun unlinkWithSidecars() {
        val parent = file.parentFile ?: return
        for (target in listOf(file) + SIDECAR_SUFFIXES.map { File(parent, file.name + it) }) {
            runCatching { Files.deleteIfExists(target.toPath()) }
        }
    }

    companion object {
        private const val FILE_NAME = "search-titles-v1.sqlite"
        private const val MAX_ENTRIES = 100_000
        private const val MAX_FILE_BYTES = 16L * 1024 * 1024
        private const val MAX_STAMP_LENGTH = 512
        private const val MAX_ID_LENGTH = 128
        private const val MAX_TITLE_LENGTH = 4_096
        private val SIDECAR_SUFFIXES = listOf("-wal", "-shm", "-journal")
    }
}
