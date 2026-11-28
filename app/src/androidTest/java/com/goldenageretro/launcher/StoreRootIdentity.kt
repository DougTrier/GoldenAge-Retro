/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID

/** One stored library root as the app's own store holds it: its id, provider authority, tree, grant and state. */
internal data class StoredRoot(val rootId: String, val providerAuthority: String?, val treeDocumentId: String?,
    val grantUri: String?, val availability: String)

/** The store's published generation pointer, as its exact GARDB2 record names it. */
internal data class StorePointer(val active: UUID, val previous: UUID?, val fence: UUID)

/**
 * A test-only, read-only observation of the app's own live store (baselines 181C1 and 181C2): the stored identity of
 * every library root, so a fixture can prove which exact root owns a recorded authority, tree and grant before it
 * changes anything. It mirrors the store's own authoritative reads (DatabaseGenerations `readManifest` and
 * `readOnly`): the generation pointer is opened without following links and read through a bounded 257-byte buffer, a
 * regular file of at most 256 bytes; it must be exactly the six-element GARDB2 record (format, active, previous or
 * "-", fence, the body's SHA-256, and an empty element after the final newline) with every id canonical. The store
 * directory, the generation directory and the database are each checked as plain, unlinked entries, and the database
 * is opened without following links and its SQLite header checked, all before the trusted Android data alias is
 * resolved for the bundled driver, which then opens it read-only, not following links, and query-only. It never
 * writes. Every refusal is an [IllegalStateException]; a caller treats it as unknown identity, never as permission.
 */
internal object StoreRootIdentity {
    private const val STORE = "goldenage-retro.db"
    private const val FORMAT = "GARDB2"
    private const val NONE = "-"
    private const val HASHED = 32
    private const val LIMIT = 256
    private const val BODY = 4
    private const val ELEMENTS = BODY + 2
    private val HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun roots(context: Context): Map<String, StoredRoot> = rootsIn(File(context.applicationContext.noBackupFilesDir,
        "database-" + sha256(STORE.toByteArray(Charsets.US_ASCII)).take(HASHED)))

    /** The roots of the store whose generations live in [directory] (the app's own, or a test-owned copy). */
    fun rootsIn(directory: File): Map<String, StoredRoot> {
        val file = generationFile(directory, readPointer(File(directory, "active.record")))
        return BundledSQLiteDriver().open(file.canonicalPath, SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW).use { db ->
            db.execSQL("PRAGMA query_only=1")
            db.execSQL("PRAGMA busy_timeout=250")
            db.prepare("SELECT rootId, providerAuthority, treeDocumentId, grantUri, availability FROM library_root")
                .use { row ->
                    val found = linkedMapOf<String, StoredRoot>()
                    while (row.step()) {
                        val text = { index: Int -> if (row.isNull(index)) null else row.getText(index) }
                        found[row.getText(0)] = StoredRoot(row.getText(0), text(1), text(2), text(3), row.getText(4))
                    }
                    found
                }
        }
    }

    /** The exact GARDB2 pointer in [file] (see the class); anything else is refused. */
    fun readPointer(file: File): StorePointer {
        val bytes = bounded(file)
        val lines = String(bytes, Charsets.US_ASCII).split('\n')
        check(lines[0] == FORMAT) { "unknown generation pointer format" }
        check(lines.size == ELEMENTS) { "the generation pointer is not exactly six elements (${lines.size})" }
        check(lines.last().isEmpty()) { "the generation pointer has no trailing newline" }
        val body = lines.take(BODY).joinToString("\n", postfix = "\n")
        check(sha256(body.toByteArray(Charsets.US_ASCII)) == lines[BODY]) { "generation pointer checksum mismatch" }
        return StorePointer(canonical(lines[1]), lines[2].takeUnless { it == NONE }?.let(::canonical),
            canonical(lines[3]))
    }

    /** At most [LIMIT] bytes of [file], opened without following a link and proven a regular file. */
    private fun bounded(file: File): ByteArray = refusing("generation pointer") {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or
            OsConstants.O_NONBLOCK, 0)
        try {
            check(OsConstants.S_ISREG(Os.fstat(fd).st_mode)) { "the generation pointer is not a regular file" }
            FileInputStream(fd).use { input ->
                val buffer = ByteArray(LIMIT + 1)
                var total = 0
                while (total < buffer.size) {
                    val count = input.read(buffer, total, buffer.size - total)
                    if (count < 0) break
                    total += count
                }
                check(total <= LIMIT) { "oversized generation pointer" }
                buffer.copyOf(total)
            }
        } finally {
            Os.close(fd)
        }
    }

    /**
     * The active generation's database under [directory]: every entry checked unlinked (the store and generation
     * directories plain directories, the database a plain non-empty regular file opened without following a link,
     * with a SQLite header) before any path is resolved.
     */
    fun generationFile(directory: File, pointer: StorePointer): File = refusing("generation") {
        check(OsConstants.S_ISDIR(Os.lstat(directory.path).st_mode)) { "the store directory is not a plain directory" }
        val generation = File(directory, "g-${pointer.active}")
        check(OsConstants.S_ISDIR(Os.lstat(generation.path).st_mode)) {
            "the generation directory is not a plain directory"
        }
        val file = File(generation, "database.db")
        val stat = Os.lstat(file.path)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0) { "the database is not a plain regular file" }
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        try {
            check(OsConstants.S_ISREG(Os.fstat(fd).st_mode)) { "the database is not a regular file" }
            FileInputStream(fd).use { input ->
                val header = ByteArray(HEADER.size)
                var size = 0
                while (size < header.size) {
                    val count = input.read(header, size, header.size - size)
                    if (count < 0) break
                    size += count
                }
                check(size == header.size && header.contentEquals(HEADER)) { "the database has no SQLite header" }
            }
        } finally {
            Os.close(fd)
        }
        file
    }

    /** [value] as a UUID only when it is written exactly as the UUID writes itself. */
    private fun canonical(value: String): UUID {
        val parsed = runCatching { UUID.fromString(value) }.getOrNull()
        check(parsed != null && parsed.toString() == value) { "the generation id '$value' is not canonical" }
        return parsed
    }

    /** Runs [block], turning an OS refusal (a link refused by O_NOFOLLOW, a missing entry) into a refusal of [what]. */
    private inline fun <T> refusing(what: String, block: () -> T): T = try {
        block()
    } catch (error: ErrnoException) {
        throw IllegalStateException("$what refused: ${error.message}", error)
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
