/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import com.goldenageretro.persistence.DescriptorMembers
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest

/** A received file's state (CONNECTIVITY.md "Item states"): only Published is visible to the Library. */
internal enum class ItemState { Pending, Receiving, Received, Verified, Published, Failed }

/** One file of a batch, as the journal keeps it. */
internal data class TransferItem(val id: String, val path: String, val size: Long, val modified: Long, val uri: String?,
    val offset: Long, val state: ItemState, val reason: String? = null,
    val sourceSha256: String? = null, val prefixSha256: String? = null,
    val folderId: String? = null, val destination: String? = null)

/** Why a file was not taken. */
internal enum class ItemRefusal {
    BadName, TooLarge, NoRoom, Unwritable, UnverifiedSource, InvalidIntent, NameConflict,
    Ambiguous, HistoryUnavailable, MissingFolderIntent,
}

/**
 * The receiving journal (IMP-16.02, IMP-16.03): one line per change, appended and synced, so a crash or a killed
 * process loses nothing that was acknowledged, and compacted when it grows. Memory stays flat with the batch's size
 * except for this map of items, bounded by [MAX_ITEMS]. Files are created only as new pending entries under
 * Download/Goldenage/Received (INV-158): Android names a collision anew, so an existing file is never replaced, and a
 * file stays hidden until it is whole and verified (Published).
 */
internal class TransferStore(
    context: Context,
    /** The journal; a device test gives its own, so the installed app's journal is never written by a test. */
    private val file: File = File(context.applicationContext.filesDir, "transfer-journal.jsonl"),
    /** Default is the platform snapshot; device tests can simulate capacity loss without filling shared storage. */
    private val availableSpace: () -> Long = {
        android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    },
) {
    // The default capacity reader captures no Context; the process-wide store keeps only application-owned state.
    private val resolver = context.applicationContext.contentResolver
    private val hashes = TransferFileHashes(resolver)
    private val media = TransferMedia1200(resolver)
    private val writer = Any()
    private val items = LinkedHashMap<String, TransferItem>()
    private var reserved = BigInteger.ZERO
    private var lines = 0
    val folderIntents = TransferFolderAccess1200(File(file.path + ".folders.db"), writer,
        existingHistory = { items.values.any { it.folderId != null } }) { bytes ->
        reserved.add(BigInteger.valueOf(bytes)) <= BigInteger.valueOf(free()).subtract(BigInteger.valueOf(HEADROOM))
    }
    private val folderFiles = TransferFolderFiles1200(resolver, folderIntents, hashes)
    private val completion = TransferCompletion1200(folderIntents, folderFiles, { items.values }, ::get)
    val publication = TransferPublication1200(hashes, folderFiles, completion, ::get, ::record)
    private val localCopies = TransferLocalCopy1200(resolver, hashes, folderFiles, completion)
    private val checkpoints = TransferCheckpoint1200(hashes, folderIntents, folderFiles)

    init {
        load()
        reserved = items.values.fold(BigInteger.ZERO) { total, item -> total.add(remaining(item)) }
    }

    @Synchronized fun all(): List<TransferItem> = items.values.toList()

    @Synchronized fun get(id: String): TransferItem? = items[id]

    /**
     * Plans [path] with its whole-source identity: reuse requires matching metadata and verified retained bytes.
     * A different source or unverifiable prefix starts a separate pending entry; published content is preserved.
     */
    fun plan(path: String, size: Long, modified: Long, sourceSha256: String? = null,
        activity: () -> Unit = {}): Pair<TransferItem?, ItemRefusal?> =
        if (DescriptorMembers.handles(path)) null to ItemRefusal.MissingFolderIntent
        else planItem(TransferSource1200(path, size, modified, sourceSha256.orEmpty()), null, activity)

    fun planDeclared(intent: String, source: TransferSource1200, activity: () -> Unit = {}):
        Pair<TransferItem?, ItemRefusal?> = synchronized(writer) {
        val invalid = TransferManifest1200.sourceRefusal(source)
        val (declared, refusal) = if (invalid == null) {
            folderIntents.resolve(intent, source.path, source.size, source.sha256.lowercase())
        } else null to invalid
        if (declared == null) null to itemRefusal1200(refusal)
        else planItem(source, declared.folder, activity)
    }

    private fun planItem(declaration: TransferSource1200, folder: ReceivingFolder1200?, activity: () -> Unit):
        Pair<TransferItem?, ItemRefusal?> {
        val path = declaration.path
        val size = declaration.size
        val modified = declaration.modified
        val sourceSha256 = declaration.sha256
        synchronized(writer) {
            val clean = TransferNames.clean(path) ?: return null to ItemRefusal.BadName
            if (size < 0 || size > MAX_FILE) return null to ItemRefusal.TooLarge
            if (Thread.currentThread().isInterrupted) return null to ItemRefusal.Unwritable
            val source = sourceSha256.takeIf { CHECKSUM.matches(it) }?.lowercase()
                ?: return null to ItemRefusal.UnverifiedSource
            val existing = items.values.lastOrNull {
                it.path == clean && it.size == size && (folder != null || it.modified == modified) &&
                    it.folderId == folder?.id
            }
            val reuse = checkpoints.inspect(existing, source, activity, ::stillPending)
            val reused = reuse.item
            if (reused != null) {
                return if (reused == existing || record(reused)) reused to null else null to ItemRefusal.Unwritable
            }
            if (reuse.refusal != null) return null to reuse.refusal
            val restart = reuse.reason
            if (Thread.currentThread().isInterrupted) return null to ItemRefusal.Unwritable
            if (items.size >= MAX_ITEMS) return null to ItemRefusal.TooLarge
            val available = BigInteger.valueOf(free()).subtract(BigInteger.valueOf(HEADROOM))
            if (reserved.add(BigInteger.valueOf(size)) > available) return null to ItemRefusal.NoRoom
            val uri = media.create(folder?.let { "${it.destination}/$clean" } ?: clean, size)
                ?: return null to ItemRefusal.Unwritable
            val id = sha256("$clean|$size|$modified|${System.nanoTime()}".toByteArray()).take(24)
            val item = TransferItem(id, clean, size, modified, uri.toString(), 0,
                if (size == 0L) ItemState.Received else ItemState.Pending, restart, source, sha256(byteArrayOf()),
                folder?.id, folder?.destination)
            if (!record(item)) {
                runCatching { resolver.delete(uri, null, null) }
                return null to ItemRefusal.Unwritable
            }
            return if (folder == null) item to null else localCopies.adopt(item, items.values,
                { offset, bytes, length, sha -> write(item.id, offset, bytes, length, sha, activity) }, ::get, activity)
        }
    }

    /**
     * Writes [bytes] at [offset] of item [id] after checking them against [chunkSha256]; only the verified offset is
     * kept with its prefix checksum; a restored digest must verify those retained bytes before appending.
     */
    fun write(id: String, offset: Long, bytes: ByteArray, length: Int, chunkSha256: String,
        activity: () -> Unit = {}): String? {
        synchronized(writer) {
            val item = items[id] ?: return "unknown"
            if (item.state == ItemState.Published) return null
            val problem = TransferChunk1200.problem(item, offset, bytes, length, chunkSha256)
            if (problem != null) return problem
            if (!folderFiles.writable(item)) return "name_conflict"
            if (!stillPending(item)) return "unwritable"
            val running = hashes.take(item, activity) ?: return "unverified"
            if (Thread.currentThread().isInterrupted) return "unwritable"
            val available = free()
            if (available < HEADROOM || available - HEADROOM < length.toLong()) {
                hashes.remember(item, running)
                return "no_room"
            }
            running.update(bytes, 0, length)
            val uri = (item.uri ?: return "unwritable").toUri()
            try {
                resolver.openFileDescriptor(uri, "rw")?.use { pfd -> media.append(pfd, offset, bytes, length) }
                    ?: return "unwritable"
            } catch (_: IOException) { return "unwritable" } catch (_: SecurityException) { return "unwritable" }
                catch (_: IllegalArgumentException) { return "unwritable" }
            val next = offset + length
            val proof = hashes.snapshot(running) ?: if (next == item.size) running.digest().hex() else null
            val checkpoint = item.copy(offset = next,
                state = if (next == item.size) ItemState.Verified else ItemState.Receiving, prefixSha256 = proof)
            if (!record(checkpoint)) return "unwritable"
            hashes.remember(checkpoint, running)
            return completion.writeProblem(checkpoint, activity)
        }
    }

    /** Publishes a verified item: it becomes visible and eligible for the Library, atomically. */
    fun publish(id: String, activity: () -> Unit = {}): Boolean = synchronized(writer) {
        val item = items[id]
        // A failed entry whose file is visible is checked and recovered, never left failed (18-05).
        if (item != null && item.state == ItemState.Failed && row(item) == Row.VISIBLE) {
            publication.recoverVisible(id, activity)
        } else {
            publication.publish(id, activity)
        }
    }

    fun fail(id: String, reason: String) {
        synchronized(writer) { items[id]?.let { record(it.copy(state = ItemState.Failed, reason = reason)) } }
    }

    /**
     * Removes unfinished entries the person chose to discard; published files and the journal of them stay. An entry
     * whose file is no longer there at all (removed by an earlier discard stopped before its journal was rewritten, or
     * never made) is dropped too, so it never stays unfinished for good; one whose file became visible before its
     * receipt was written is published now, never discarded (the inventory sweep after Codex's seventeenth re-audit).
     */
    fun discardUnfinished(): Int {
        synchronized(writer) {
            var n = 0
            items.values.filter { it.state != ItemState.Published }.forEach { item ->
                val gone = when (row(item)) {
                    Row.PENDING -> item.uri?.let { uri ->
                        runCatching { resolver.delete(uri.toUri(), null, null) > 0 }.getOrDefault(false)
                    } ?: false
                    Row.ABSENT -> true
                    // Publication succeeded before its journal receipt failed. Never discard that visible file.
                    Row.VISIBLE -> { runCatching { publish(item.id) }; false }
                    Row.UNKNOWN -> false
                }
                if (gone) {
                    synchronized(this) {
                        reserved = reserved.subtract(remaining(items.remove(item.id)))
                    }
                    n++
                }
            }
            if (n > 0) compact()
            return n
        }
    }

    private enum class Row { PENDING, VISIBLE, ABSENT, UNKNOWN }

    private fun stillPending(item: TransferItem): Boolean = row(item) == Row.PENDING

    /** Where [item]'s file is: pending, visible, not there at all, or not known now. */
    private fun row(item: TransferItem): Row {
        val uri = item.uri ?: return Row.ABSENT
        val args = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return runCatching {
            resolver.query(uri.toUri(), arrayOf(MediaStore.Downloads.IS_PENDING), args, null)?.use { cursor ->
                when {
                    !cursor.moveToFirst() -> Row.ABSENT
                    cursor.getInt(0) == 1 -> Row.PENDING
                    else -> Row.VISIBLE
                }
            } ?: Row.UNKNOWN
        }.getOrDefault(Row.UNKNOWN)
    }

    /** Space Android reports for shared storage. */
    fun free(): Long = runCatching {
        availableSpace()
    }.getOrDefault(0L)

    private fun record(item: TransferItem): Boolean {
        try {
            FileOutputStream(file, true).use { output ->
                // Separate an interrupted last line from this complete record before acknowledging it.
                output.write(("\n" + TransferJournalItem1200.line(item) + "\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        } catch (_: IOException) {
            return false
        } catch (_: SecurityException) {
            return false
        }
        synchronized(this) {
            val previous = items.put(item.id, item)
            reserved = reserved.subtract(remaining(previous)).add(remaining(item))
        }
        lines += 2
        if (lines > items.size * 4 + 1_000) compact()
        return true
    }

    /** Physical free space already accounts for retained bytes; only unfinished future bytes are reserved. */
    private fun remaining(item: TransferItem?): BigInteger =
        if (item == null || item.state == ItemState.Published || item.state == ItemState.Failed) BigInteger.ZERO
        else BigInteger.valueOf(item.size).subtract(BigInteger.valueOf(item.offset)).max(BigInteger.ZERO)

    private fun load() {
        if (!file.isFile) return
        try {
            file.forEachLine { text ->
                lines++
                try {
                    val o = JSONObject(text)
                    val item = TransferJournalItem1200.read(o) ?: return@forEachLine
                    // Inspection metadata only: plan/write must revalidate retained bytes before accepting a restored prefix.
                    items[item.id] = item
                } catch (_: JSONException) {
                    // A torn last line after a crash is skipped.
                }
            }
        } catch (_: IOException) { }
    }

    /** Writes only the current items, beside and renamed over. */
    private fun compact() {
        val temp = File(file.path + ".next")
        try {
            FileOutputStream(temp).use { output ->
                val writer = output.bufferedWriter(Charsets.UTF_8)
                items.values.forEach { writer.write(TransferJournalItem1200.line(it)); writer.newLine() }
                writer.flush()
                output.fd.sync()
            }
            if (temp.renameTo(file)) lines = items.size
        } catch (_: IOException) { temp.delete() }
            catch (_: SecurityException) { /* Keep the already-synced append journal. */ }
    }

    companion object {
        private val CHECKSUM = Regex("[0-9a-fA-F]{64}")
        const val MAX_ITEMS = 60_000
        /** 256 GiB: far above any game; 64-bit offsets throughout. */
        const val MAX_FILE = 256L * 1024 * 1024 * 1024
        /** Admission headroom for the device/databases; external writers can still change physical free space. */
        const val HEADROOM = 512L * 1024 * 1024

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}

/** Received names (CONNECTIVITY.md "Destination and safety boundary"). */
internal object TransferNames {
    private const val MAX_DEPTH = 16
    private const val MAX_SEGMENT = 200
    private val RESERVED = setOf("con", "prn", "aux", "nul", "com1", "com2", "com3", "lpt1", "lpt2", "lpt3")

    /**
     * A relative path made safe, or null: no absolute path, no `.` or `..`, no backslash, control or reserved character,
     * no hidden first character, at most 16 folders deep and 200 bytes a segment. The path is never trusted to name
     * anything outside Download/Goldenage/Received.
     */
    fun clean(path: String): String? {
        if (path.isEmpty() || path.length > 2_048 || path.startsWith("/") || '\\' in path) return null
        val parts = path.split('/')
        if (parts.size > MAX_DEPTH) return null
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == ".." || part.startsWith(".")) return null
            if (part.toByteArray().size > MAX_SEGMENT) return null
            if (part.any { it.isISOControl() || it in "<>:\"|?*" }) return null
            if (part.substringBefore('.').lowercase() in RESERVED) return null
        }
        return parts.joinToString("/")
    }
}
