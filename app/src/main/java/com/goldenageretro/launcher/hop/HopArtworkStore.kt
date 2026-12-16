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
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.StatFs
import androidx.core.database.sqlite.transaction
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** One persisted album provenance record (never mixed into the main game library Room DB). */
internal data class HopAlbumProvenance(
    val albumKey: String,
    val provider: String,
    val releaseMbid: String,
    val releaseGroupMbid: String,
    val matchKind: String,
    val confidence: Int,
    val matchedTitle: String,
    val matchedArtist: String,
    val originalDate: String,
    val editionDate: String,
    val format: String,
    val country: String,
    val catalogNumber: String,
    val status: String,
    val generation: Long,
    val fetchedAt: Long,
    val expiresAt: Long,
)

/** One persisted artwork file record with strict rights & source metadata. */
internal data class HopArtAssetRecord(
    val cacheKey: String,
    val albumKey: String,
    val artType: String,
    val rendition: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val mimeType: String,
    val sourceUrl: String,
    val rightsStatus: String,
    val attribution: String,
    val isUserOverride: Boolean,
    val lastAccessed: Long,
    val createdAt: Long,
    val expiresAt: Long,
)

/**
 * Dedicated SQLite provenance store and bounded LRU disk cache for The Hop artwork.
 *
 * Key invariants:
 * - Isolated in `filesDir/hop_artwork.db` + `filesDir/hop-art/` so it never alters the main launcher Room schema,
 *   backups, themes, or BBS exports.
 * - Uses WAL + `synchronous=FULL` + `foreign_keys=ON` + parameterized queries only.
 * - Deterministic SHA-256 filenames eliminate path traversal and symlink escapes.
 * - User overrides live in `overrides/` and are NEVER evicted or deleted by `clearProviderCache()`.
 * - Every write verifies disk headroom, writes atomically (`tmp` + `fd.sync()` + `ATOMIC_MOVE`), and checks
 *   generation tokens so an in-flight download can never resurrect cleared or disabled provider art.
 */
internal class HopArtworkStore(
    private val dbFile: File,
    private val cacheDir: File,
    private val overrideDir: File,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : Closeable {

    constructor(context: Context) : this(
        dbFile = File(context.applicationContext.filesDir, "hop_artwork.db"),
        cacheDir = File(context.applicationContext.filesDir, "hop-art/cache"),
        overrideDir = File(context.applicationContext.filesDir, "hop-art/overrides"),
    )

    private val lock = Any()
    private var db: SQLiteDatabase? = null

    private fun openLocked(): SQLiteDatabase {
        db?.takeIf { it.isOpen }?.let { return it }
        dbFile.parentFile?.mkdirs()
        cacheDir.mkdirs()
        overrideDir.mkdirs()
        val opened = try {
            openChecked()
        } catch (_: SQLiteException) {
            // If the cache DB is damaged, quarantine it cleanly and rebuild an empty cache without touching user media.
            quarantineCorruptDb()
            openChecked()
        }
        db = opened
        return opened
    }

    private fun openChecked(): SQLiteDatabase {
        val params = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(SQLiteDatabase.CREATE_IF_NECESSARY)
            .setJournalMode("WAL")
            .setSynchronousMode("FULL")
            .build()
        val opened = SQLiteDatabase.openDatabase(dbFile, params)
        opened.setForeignKeyConstraintsEnabled(true)
        opened.transaction {
            if (version == 0) {
                SCHEMA_V1.forEach(::execSQL)
                execSQL("PRAGMA application_id=$APPLICATION_ID")
                version = SCHEMA_VERSION
            }
        }
        return opened
    }

    private fun quarantineCorruptDb() {
        runCatching { db?.close() }
        db = null
        val stamp = wallClock()
        for (suffix in listOf("", "-wal", "-shm")) {
            val f = File(dbFile.parentFile, dbFile.name + suffix)
            if (f.isFile) runCatching { f.renameTo(File(dbFile.parentFile, "${f.name}.corrupt-$stamp")) }
        }
    }

    fun getGeneration(): Long = synchronized(lock) {
        val sql = openLocked()
        sql.rawQuery("SELECT value FROM hop_meta WHERE key = ?", arrayOf("generation")).use { c ->
            if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 1L else 1L
        }
    }

    /** Bumps generation atomically so any stale in-flight downloads refuse to commit. */
    fun bumpGeneration(): Long = synchronized(lock) {
        val sql = openLocked()
        val next = getGeneration() + 1L
        val cv = ContentValues().apply { put("key", "generation"); put("value", next.toString()) }
        sql.insertWithOnConflict("hop_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        next
    }

    fun readProvenance(albumKey: String): HopAlbumProvenance? = synchronized(lock) {
        val sql = openLocked()
        sql.rawQuery(
            """SELECT album_key, provider, release_mbid, release_group_mbid, match_kind, confidence,
               matched_title, matched_artist, original_date, edition_date, format, country,
               catalog_number, status, generation, fetched_at, expires_at
               FROM hop_album_match WHERE album_key = ?""",
            arrayOf(albumKey),
        ).use { c ->
            if (!c.moveToFirst()) return@synchronized null
            HopAlbumProvenance(
                albumKey = c.getString(0), provider = c.getString(1), releaseMbid = c.getString(2),
                releaseGroupMbid = c.getString(3), matchKind = c.getString(4), confidence = c.getInt(5),
                matchedTitle = c.getString(6), matchedArtist = c.getString(7), originalDate = c.getString(8),
                editionDate = c.getString(9), format = c.getString(10), country = c.getString(11),
                catalogNumber = c.getString(12), status = c.getString(13), generation = c.getLong(14),
                fetchedAt = c.getLong(15), expiresAt = c.getLong(16),
            )
        }
    }

    /** Saves [record] only if [record.generation] matches current generation (rejecting stale in-flight writes). */
    fun saveProvenance(record: HopAlbumProvenance): Boolean = synchronized(lock) {
        val sql = openLocked()
        if (record.generation < getGeneration()) return@synchronized false
        val cv = ContentValues().apply {
            put("album_key", record.albumKey); put("provider", record.provider)
            put("release_mbid", record.releaseMbid); put("release_group_mbid", record.releaseGroupMbid)
            put("match_kind", record.matchKind); put("confidence", record.confidence)
            put("matched_title", record.matchedTitle); put("matched_artist", record.matchedArtist)
            put("original_date", record.originalDate); put("edition_date", record.editionDate)
            put("format", record.format); put("country", record.country)
            put("catalog_number", record.catalogNumber); put("status", record.status)
            put("generation", record.generation); put("fetched_at", record.fetchedAt)
            put("expires_at", record.expiresAt)
        }
        sql.insertWithOnConflict("hop_album_match", null, cv, SQLiteDatabase.CONFLICT_REPLACE) >= 0L
    }

    /** Stores validated image bytes atomically on disk + in SQLite, enforcing byte cap & generation freshness. */
    fun storeAsset(
        albumKey: String,
        provider: String,
        releaseId: String,
        artType: String,
        rendition: String,
        bytes: ByteArray,
        mimeType: String,
        sourceUrl: String,
        rightsStatus: String,
        attribution: String,
        isUserOverride: Boolean,
        generation: Long,
        ttlMillis: Long,
        byteCap: Long,
    ): File? = synchronized(lock) {
        val sql = openLocked()
        if (!isUserOverride && generation < getGeneration()) return@synchronized null
        if (HopMediaMetadata.detectImageMime(bytes) == null) return@synchronized null
        val targetDir = if (isUserOverride) overrideDir else cacheDir
        if (!hasDiskHeadroom(targetDir, bytes.size.toLong())) return@synchronized null
        val sha = sha256Hex(bytes)
        val ext = when (mimeType) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
        val safeName = "$sha.$ext"
        val dest = File(targetDir, safeName)
        if (!writeAtomic(dest, bytes)) return@synchronized null
        val now = wallClock()
        val cacheKey = if (isUserOverride) "user:$albumKey:$artType:$rendition" else "$provider:$releaseId:$artType:$rendition"
        val cv = ContentValues().apply {
            put("cache_key", cacheKey); put("album_key", albumKey); put("art_type", artType)
            put("rendition", rendition); put("file_name", safeName); put("bytes", bytes.size.toLong())
            put("sha256", sha); put("mime_type", mimeType); put("source_url", sourceUrl)
            put("rights_status", rightsStatus); put("attribution", attribution)
            put("is_user_override", if (isUserOverride) 1 else 0)
            put("last_accessed", now); put("created_at", now); put("expires_at", if (isUserOverride) Long.MAX_VALUE else now + ttlMillis)
        }
        sql.insertWithOnConflict("hop_art_asset", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        if (!isUserOverride) evictToCapLocked(sql, byteCap)
        dest
    }

    /** Reads an asset file for [albumKey] + [artType] (User override ALWAYS wins over provider cache!). */
    fun findAssetFile(albumKey: String, artType: String, rendition: String? = null): Pair<File, HopArtAssetRecord>? = synchronized(lock) {
        val sql = openLocked()
        val now = wallClock()
        val where = if (rendition != null) "album_key = ? AND art_type = ? AND rendition = ?" else "album_key = ? AND art_type = ?"
        val args = if (rendition != null) arrayOf(albumKey, artType, rendition) else arrayOf(albumKey, artType)
        sql.rawQuery(
            """SELECT cache_key, album_key, art_type, rendition, file_name, bytes, sha256, mime_type,
               source_url, rights_status, attribution, is_user_override, last_accessed, created_at, expires_at
               FROM hop_art_asset WHERE $where
               ORDER BY is_user_override DESC, CASE rendition WHEN '500' THEN 1 WHEN '250' THEN 2 ELSE 3 END
               LIMIT 1""",
            args,
        ).use { c ->
            if (!c.moveToFirst()) return@synchronized null
            val rec = HopArtAssetRecord(
                cacheKey = c.getString(0), albumKey = c.getString(1), artType = c.getString(2),
                rendition = c.getString(3), fileName = c.getString(4), bytes = c.getLong(5),
                sha256 = c.getString(6), mimeType = c.getString(7), sourceUrl = c.getString(8),
                rightsStatus = c.getString(9), attribution = c.getString(10),
                isUserOverride = c.getInt(11) == 1, lastAccessed = c.getLong(12),
                createdAt = c.getLong(13), expiresAt = c.getLong(14),
            )
            if (!rec.isUserOverride && rec.expiresAt < now) return@synchronized null
            val dir = if (rec.isUserOverride) overrideDir else cacheDir
            val f = File(dir, rec.fileName)
            if (!f.isFile) {
                sql.delete("hop_art_asset", "cache_key = ?", arrayOf(rec.cacheKey))
                return@synchronized null
            }
            val touch = ContentValues().apply { put("last_accessed", now) }
            sql.update("hop_art_asset", touch, "cache_key = ?", arrayOf(rec.cacheKey))
            f to rec
        }
    }

    /** Clears all online provider artwork & provenance while strictly preserving user overrides & audio files. */
    fun clearProviderCache(): Long = synchronized(lock) {
        val sql = openLocked()
        bumpGeneration()
        val freed = providerCacheBytesLocked()
        sql.transaction {
            delete("hop_art_asset", "is_user_override = 0", null)
            delete("hop_album_match", "provider != ?", arrayOf("user"))
        }
        cacheDir.listFiles()?.forEach { runCatching { it.delete() } }
        freed
    }

    /** Removes a user's manual override for [albumKey] (if present). */
    fun clearUserOverride(albumKey: String) = synchronized(lock) {
        val sql = openLocked()
        val files = ArrayList<String>()
        sql.rawQuery(
            "SELECT file_name FROM hop_art_asset WHERE album_key = ? AND is_user_override = 1",
            arrayOf(albumKey),
        ).use { c -> while (c.moveToNext()) files.add(c.getString(0)) }
        sql.delete("hop_art_asset", "album_key = ? AND is_user_override = 1", arrayOf(albumKey))
        for (name in files) deleteIfUnreferencedLocked(sql, overrideDir, name)
    }

    fun providerCacheBytes(): Long = synchronized(lock) { providerCacheBytesLocked() }

    /** Repairs missing DB files and deletes orphaned temp/cache files safely. */
    fun repairOrphans() = synchronized(lock) {
        val sql = openLocked()
        val referenced = HashSet<String>()
        sql.rawQuery("SELECT file_name FROM hop_art_asset WHERE is_user_override = 0", null).use { c ->
            while (c.moveToNext()) referenced.add(c.getString(0))
        }
        cacheDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".tmp") || f.name !in referenced) runCatching { f.delete() }
        }
    }

    private fun providerCacheBytesLocked(): Long =
        cacheDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    private fun evictToCapLocked(sql: SQLiteDatabase, byteCap: Long) {
        val cap = byteCap.coerceAtLeast(1024 * 1024L)
        var total = providerCacheBytesLocked()
        if (total <= cap) return
        val victims = ArrayList<Pair<String, String>>()
        sql.rawQuery(
            "SELECT cache_key, file_name, bytes FROM hop_art_asset WHERE is_user_override = 0 ORDER BY last_accessed ASC",
            null,
        ).use { c ->
            while (c.moveToNext() && total > cap) {
                victims.add(c.getString(0) to c.getString(1))
                total -= c.getLong(2)
            }
        }
        for ((key, fileName) in victims) {
            sql.delete("hop_art_asset", "cache_key = ?", arrayOf(key))
            deleteIfUnreferencedLocked(sql, cacheDir, fileName)
        }
    }

    private fun deleteIfUnreferencedLocked(sql: SQLiteDatabase, dir: File, fileName: String) {
        val refs = sql.rawQuery("SELECT COUNT(*) FROM hop_art_asset WHERE file_name = ?", arrayOf(fileName))
            .use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        if (refs == 0L) runCatching { File(dir, fileName).delete() }
    }

    private fun hasDiskHeadroom(dir: File, incomingBytes: Long): Boolean = runCatching {
        dir.mkdirs()
        val stat = StatFs(dir.absolutePath)
        stat.availableBytes > incomingBytes + MIN_FREE_DISK_BYTES
    }.getOrDefault(true)

    private fun writeAtomic(dest: File, bytes: ByteArray): Boolean = runCatching {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    }.getOrDefault(false)

    override fun close() = synchronized(lock) {
        runCatching { db?.close() }
        db = null
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_BYTE_CAP = 100L * 1024 * 1024 // 100 MB
        const val ART_TYPE_FRONT = "FRONT"
        const val ART_TYPE_BACK = "BACK"
        const val ART_TYPE_LABEL_A = "LABEL_A"
        const val ART_TYPE_LABEL_B = "LABEL_B"
        const val ART_TYPE_CD_DISC = "CD_DISC"
        const val ART_TYPE_CASSETTE_CASE_FRONT = "CASSETTE_CASE_FRONT"
        const val ART_TYPE_CASSETTE_CASE_BACK = "CASSETTE_CASE_BACK"
        const val ART_TYPE_CASSETTE_A = "CASSETTE_A"
        const val ART_TYPE_CASSETTE_B = "CASSETTE_B"
        private const val APPLICATION_ID = 0x47414850 // "GAHP" GoldenAge Hop
        private const val MIN_FREE_DISK_BYTES = 32L * 1024 * 1024 // keep >= 32 MB free headroom

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private val SCHEMA_V1 = listOf(
            "CREATE TABLE hop_meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            "INSERT OR IGNORE INTO hop_meta(key, value) VALUES('generation', '1')",
            """CREATE TABLE hop_album_match(
                album_key TEXT PRIMARY KEY,
                provider TEXT NOT NULL,
                release_mbid TEXT NOT NULL,
                release_group_mbid TEXT NOT NULL,
                match_kind TEXT NOT NULL,
                confidence INTEGER NOT NULL,
                matched_title TEXT NOT NULL,
                matched_artist TEXT NOT NULL,
                original_date TEXT NOT NULL,
                edition_date TEXT NOT NULL,
                format TEXT NOT NULL,
                country TEXT NOT NULL,
                catalog_number TEXT NOT NULL,
                status TEXT NOT NULL,
                generation INTEGER NOT NULL,
                fetched_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            )""",
            """CREATE TABLE hop_art_asset(
                cache_key TEXT PRIMARY KEY,
                album_key TEXT NOT NULL,
                art_type TEXT NOT NULL,
                rendition TEXT NOT NULL,
                file_name TEXT NOT NULL,
                bytes INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                source_url TEXT NOT NULL,
                rights_status TEXT NOT NULL,
                attribution TEXT NOT NULL,
                is_user_override INTEGER NOT NULL DEFAULT 0,
                last_accessed INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            )""",
            "CREATE INDEX idx_hop_art_album ON hop_art_asset(album_key, art_type, is_user_override)",
            "CREATE INDEX idx_hop_art_lru ON hop_art_asset(is_user_override, last_accessed)",
            "CREATE INDEX idx_hop_art_file ON hop_art_asset(file_name)",
        )
    }
}
