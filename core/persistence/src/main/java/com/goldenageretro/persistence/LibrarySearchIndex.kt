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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.execSQL
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException

/**
 * Atomic file replacement and corrupt/oversized eviction for the rebuildable search-index SQLite cache (GA-IND-004).
 * Never follows symlinks when unlinking or replacing cache files and cleans WAL/SHM/journal sidecars cleanly.
 */
internal object SearchIndexCacheFiles {
    private val SIDECAR_SUFFIXES = listOf("-wal", "-shm", "-journal")

    fun unlinkWithSidecars(file: File) {
        val parent = file.parentFile ?: return
        for (target in listOf(file) + SIDECAR_SUFFIXES.map { File(parent, file.name + it) }) {
            runCatching { Files.deleteIfExists(target.toPath()) }
        }
    }

    fun isOversizedOrEmpty(file: File, maxFileBytes: Long): Boolean {
        if (!file.exists()) return false
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile) return true
        val length = file.length()
        return length !in 1L..maxFileBytes
    }

    fun replaceAtomically(target: File, maxFileBytes: Long, buildTemp: (File) -> Unit) {
        val parent = requireNotNull(target.parentFile) { "search index has no parent directory" }
        val temp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        var published = false
        try {
            buildTemp(temp)
            check(temp.isFile && temp.length() in 1L..maxFileBytes) { "built search index exceeds bounds" }
            // Drop any stale WAL/SHM/journal sidecars belonging to the old cache before swapping in the new DB.
            for (suffix in SIDECAR_SUFFIXES) {
                runCatching { Files.deleteIfExists(File(parent, target.name + suffix).toPath()) }
            }
            // Also drop any temp sidecars after SQLite has closed the temp connection.
            for (suffix in SIDECAR_SUFFIXES) {
                runCatching { Files.deleteIfExists(File(parent, temp.name + suffix).toPath()) }
            }
            if (Files.isSymbolicLink(target.toPath())) {
                Files.deleteIfExists(target.toPath())
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            published = true
        } finally {
            if (!published) unlinkWithSidecars(temp)
        }
    }
}

/** One rebuildable view. The caller decides whether its Library and genre authority is still current. */
internal object LibrarySearchIndex {
    data class Entry(val game: LibraryGamePreview, val resolution: GenreProvenance.Resolution)

    private const val FILE = "library-search-index-v1.sqlite"
    const val MAX_ENTRIES = 25_000
    private const val MAX_KEY_LENGTH = 4_096
    private const val MAX_PAYLOAD_BYTES = 24 * 1024 * 1024
    internal const val MAX_FILE_BYTES = 64L * 1024 * 1024
    private const val DIGEST_BYTES = 32
    private val driver = BundledSQLiteDriver()

    fun read(context: Context, key: String, expectedCount: Int): List<Entry>? {
        if (!eligible(key, expectedCount)) return null
        val file = cacheFile(context)
        return try {
            if (!file.exists()) return null
            if (SearchIndexCacheFiles.isOversizedOrEmpty(file, MAX_FILE_BYTES)) {
                SearchIndexCacheFiles.unlinkWithSidecars(file)
                return null
            }
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW).use { db ->
                db.transaction("BEGIN") {
                    val expected = db.prepare(
                        "SELECT digest FROM search_head WHERE id = 1 AND view_key = ? AND entry_count = ? " +
                            "AND typeof(digest) = 'blob' AND length(digest) = $DIGEST_BYTES"
                    ).use { head ->
                        head.bindText(1, key)
                        head.bindLong(2, expectedCount.toLong())
                        if (head.step()) head.getBlob(0) else null
                    } ?: return@transaction null
                    readEntries(db, key, expectedCount, expected)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Corrupt, schema-mismatched, or unreadable cache file: evict so the next write rebuilds cleanly (GA-IND-004).
            SearchIndexCacheFiles.unlinkWithSidecars(file)
            null
        }
    }

    private fun readEntries(db: SQLiteConnection, key: String, count: Int, expected: ByteArray): List<Entry>? {
        val digest = viewDigest(key, count)
        val games = HashSet<UUID>()
        val entries = ArrayList<Entry>(count)
        var bytes = 0
        db.prepare("SELECT position, length(payload), payload FROM search_entries ORDER BY position").use { cursor ->
            while (cursor.step()) {
                val size = cursor.getLong(1)
                if (entries.size == count || cursor.getLong(0) != entries.size.toLong() ||
                    size !in 1L..LibrarySearchIndexCodec.MAX_ROW_BYTES.toLong() ||
                    size > MAX_PAYLOAD_BYTES - bytes) return null
                val payload = cursor.getBlob(2)
                if (payload.size.toLong() != size) return null
                bytes += payload.size
                val entry = LibrarySearchIndexCodec.decode(payload)
                if (!games.add(entry.game.gameId)) return null
                digest.add(payload)
                entries.add(entry)
            }
        }
        return entries.takeIf { it.size == count && MessageDigest.isEqual(expected, digest.digest()) }
    }

    fun write(context: Context, key: String, entries: List<Entry>) {
        if (!eligible(key, entries.size)) return
        val file = cacheFile(context)
        SearchIndexCacheFiles.replaceAtomically(file, MAX_FILE_BYTES) { temp ->
            driver.open(temp.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_NOFOLLOW).use { db ->
                val pageBytes = db.prepare("PRAGMA page_size").use { page ->
                    check(page.step())
                    page.getLong(0).also { check(it in 512..65_536) }
                }
                val maxPages = MAX_FILE_BYTES / pageBytes
                db.prepare("PRAGMA max_page_count = $maxPages").use { limit ->
                    check(limit.step() && limit.getLong(0) == maxPages)
                }
                db.transaction("BEGIN IMMEDIATE") {
                    db.execSQL("CREATE TABLE IF NOT EXISTS search_head (id INTEGER PRIMARY KEY CHECK(id = 1), " +
                        "view_key TEXT NOT NULL, entry_count INTEGER NOT NULL, digest BLOB NOT NULL CHECK(length(digest) = 32))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS search_entries (position INTEGER PRIMARY KEY, payload BLOB NOT NULL)")
                    db.execSQL("DELETE FROM search_entries")
                    db.execSQL("DELETE FROM search_head")
                    val digest = writeEntries(db, key, entries)
                    db.prepare("INSERT INTO search_head (id, view_key, entry_count, digest) VALUES (1, ?, ?, ?)").use { head ->
                        head.bindText(1, key)
                        head.bindLong(2, entries.size.toLong())
                        head.bindBlob(3, digest)
                        head.step()
                    }
                }
            }
        }
    }

    private fun writeEntries(db: SQLiteConnection, key: String, entries: List<Entry>): ByteArray {
        val digest = viewDigest(key, entries.size)
        val games = HashSet<UUID>()
        var totalBytes = 0
        db.prepare("INSERT INTO search_entries (position, payload) VALUES (?, ?)").use { row ->
            entries.forEachIndexed { position, entry ->
                check(games.add(entry.game.gameId))
                val payload = LibrarySearchIndexCodec.encode(entry)
                totalBytes += payload.size
                check(totalBytes <= MAX_PAYLOAD_BYTES)
                digest.add(payload)
                row.bindLong(1, position.toLong())
                row.bindBlob(2, payload)
                row.step()
                row.reset()
            }
        }
        return digest.digest()
    }

    private fun eligible(key: String, count: Int): Boolean =
        key.length in 1..MAX_KEY_LENGTH && count in 0..MAX_ENTRIES

    // Android can expose its own cache directory through /data/user/0. Leave the database leaf
    // unresolved so SQLite still refuses a symlink at that filename.
    private fun cacheFile(context: Context): File = File(context.cacheDir.canonicalFile, FILE)

    private fun viewDigest(key: String, count: Int): MessageDigest =
        MessageDigest.getInstance("SHA-256").apply {
            add(key.toByteArray(Charsets.UTF_8))
            addLength(count)
        }

    private fun MessageDigest.add(bytes: ByteArray) {
        addLength(bytes.size)
        update(bytes)
    }

    private fun MessageDigest.addLength(value: Int) {
        update((value ushr 24).toByte())
        update((value ushr 16).toByte())
        update((value ushr 8).toByte())
        update(value.toByte())
    }

    private inline fun <T> SQLiteConnection.transaction(begin: String, body: () -> T): T {
        execSQL(begin)
        try {
            val result = body()
            execSQL("COMMIT")
            return result
        } catch (error: Exception) {
            try {
                execSQL("ROLLBACK")
            } catch (rollback: Exception) {
                error.addSuppressed(rollback)
            }
            throw error
        }
    }
}
