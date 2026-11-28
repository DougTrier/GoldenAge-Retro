/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * What a small list kept whole in one file holds (INV-854). A file that is there but cannot be read or decoded is
 * [Unreadable], never mistaken for [Missing]: an empty list written over it would lose everything it held.
 */
internal sealed interface StoredList<out T> {
    /** No file yet: an empty list, as on a fresh install. */
    data object Missing : StoredList<Nothing>

    /** The file's rows, every one decoded. */
    data class Read<out T>(override val rows: List<T>) : StoredList<T>

    /** The file is there but could not be read or decoded; it is left exactly as it is. */
    data class Unreadable(val cause: IOException) : StoredList<Nothing>

    /** The rows to show: those read, or none. */
    val rows: List<T> get() = emptyList()
}

/** How an edit of a [StoredListFile] ended. */
internal enum class ListEdit {
    /** The new list is on storage. */
    SAVED,

    /** The change itself declined (for example, the list is full); nothing was written. */
    REFUSED,

    /** The new list could not be written; the file keeps what it had. */
    NOT_SAVED,

    /** The stored list could not be read, so it was not changed (INV-854). */
    UNREADABLE,

    /**
     * The new list was written, but the file could not then be read: it may hold the new list or the old one (Codex
     * release re-audit 16, finding 16-05, and 17, findings 17-06 and 17-07). Never reported as kept or as not kept.
     */
    UNCONFIRMED,
}

/**
 * A small list kept whole in one file, edited only as a read-modify-write of what is on storage now (INV-854).
 *
 * [load] returns the file's bytes, or null when there is no file, and throws [IOException] when there is a file it
 * cannot read. [decode] throws [IOException] for any malformed content, including a single bad row: a list with a
 * row dropped would lose that row on the next save. [lock] is shared by every editor of the same file.
 */
internal class StoredListFile<T>(
    private val lock: Any,
    private val load: () -> ByteArray?,
    private val store: (ByteArray) -> Boolean,
    private val decode: (ByteArray) -> List<T>,
    private val encode: (List<T>) -> ByteArray,
) {
    /**
     * The list on storage now. Read under [lock], as every edit is, so a read never sees an edit half done; the
     * KeptAtomicFile every list is kept through never deletes a write in progress when the file is read.
     */
    fun read(): StoredList<T> = synchronized(lock) {
        try {
            load()?.let { StoredList.Read(decode(it)) } ?: StoredList.Missing
        } catch (error: IOException) {
            StoredList.Unreadable(error)
        }
    }

    /**
     * Applies [change] to the list on storage and writes the result. [change] returns null to decline. An unreadable
     * list is never changed: the edit is refused and the file is left for recovery. A write [store] did not confirm
     * (its own read-back may have failed after the rename) is decided by the list as it reads now: the new list is
     * [ListEdit.SAVED], any other is [ListEdit.NOT_SAVED], and a file that still cannot be read is
     * [ListEdit.UNCONFIRMED], so no caller acts on "not saved" over a change that may be on storage.
     */
    fun edit(change: (List<T>) -> List<T>?): ListEdit = synchronized(lock) {
        val current = when (val stored = read()) {
            is StoredList.Read -> stored.rows
            StoredList.Missing -> emptyList()
            is StoredList.Unreadable -> return@synchronized ListEdit.UNREADABLE
        }
        val next = change(current) ?: return@synchronized ListEdit.REFUSED
        if (store(encode(next))) return@synchronized ListEdit.SAVED
        when (val now = read()) {
            is StoredList.Read -> if (now.rows == next) ListEdit.SAVED else ListEdit.NOT_SAVED
            // No file reads as no rows, as everywhere else.
            StoredList.Missing -> if (next.isEmpty()) ListEdit.SAVED else ListEdit.NOT_SAVED
            is StoredList.Unreadable -> ListEdit.UNCONFIRMED
        }
    }
}

/**
 * JSON the app keeps, or a person brings in a backup, read as one complete value (Codex release re-audit 15, finding
 * 15-07): Android's JSONObject(String) and JSONArray(String) read the first value and ignore anything after it, so a
 * file with text after its JSON read as readable and the next change rewrote it without that text. Here anything but
 * white space after the value, a comment included (read a raw character at a time), refuses the whole text with the
 * same JSONException a malformed value gives, so every reader's own unreadable handling applies.
 */
internal object WholeJson {
    fun value(text: String): Any {
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        while (tokener.more()) if (!tokener.next().isWhitespace()) throw JSONException("text after the JSON")
        return value
    }

    fun obj(text: String): JSONObject = value(text) as? JSONObject ?: throw JSONException("not a JSON object")

    fun array(text: String): JSONArray = value(text) as? JSONArray ?: throw JSONException("not a JSON list")
}

/** Reading within a bound: what was actually received counts, never a size reported in advance (INV-857). */
internal object BoundedRead {
    /** More bytes arrived than the bound allows. */
    class TooLarge(val max: Long) : IOException("More than $max bytes")

    /** All of [input], or [TooLarge] once more than [max] bytes have arrived. */
    fun within(input: InputStream, max: Int): ByteArray {
        require(max >= 0)
        val out = ByteArrayOutputStream()
        copy(input, out, max.toLong()) ?: throw TooLarge(max.toLong())
        return out.toByteArray()
    }

    /**
     * Copies [input] to [output] while the total stays within [max]: the byte count, or null as soon as a read would
     * pass [max], with nothing past [max] written. [onChunk] sees each chunk written, in order.
     */
    fun copy(input: InputStream, output: OutputStream, max: Long, bufferSize: Int = BUFFER,
        onChunk: (ByteArray, Int) -> Unit = { _, _ -> }): Long? {
        require(max >= 0 && bufferSize > 0)
        val buffer = ByteArray(bufferSize)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return total
            if (total + read > max) return null
            output.write(buffer, 0, read)
            onChunk(buffer, read)
            total += read
        }
    }

    /** Discards what is written: for reading back a copy only to count and hash it (API 30 has no null stream). */
    val DISCARD: OutputStream = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    /**
     * [file]'s bytes within [max]; null when there is no file at all. A file that exists but cannot be opened, or a
     * backup left by an interrupted write, is an [IOException], never "no file". A lone ".new" beside no file is a
     * first write that never finished (Android's AtomicFile, API 30 and later): nothing was ever kept, so it is no
     * file, and the next write replaces it rather than the list staying unreadable for good (the pre-audit sweep before
     * Codex's fourteenth re-audit).
     */
    fun atomic(file: AtomicFile, max: Int): ByteArray? {
        val stream = try {
            file.openRead()
        } catch (missing: FileNotFoundException) {
            val base = file.baseFile
            if (listOf(base, File(base.path + ".bak")).none { it.exists() }) return null
            throw missing
        }
        return stream.use { within(it, max) }
    }

    /** Replaces [file] with [bytes] through Android's atomic write; false when it could not. */
    fun replace(file: AtomicFile, bytes: ByteArray): Boolean {
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            stream.write(bytes)
            file.finishWrite(stream)
            true
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    /**
     * [replace], then [file] read back: Android's AtomicFile only logs a rename that failed, so a write is kept only
     * when what is on storage is [bytes] (the pre-audit sweep before Codex's fourteenth re-audit).
     */
    fun replaceChecked(file: AtomicFile, bytes: ByteArray, max: Int): Boolean =
        replaceVerified(file, bytes, max) == Replaced.SAVED

    /** How a [replaceVerified] ended. */
    enum class Replaced {
        /** What is on storage is the bytes written. */
        SAVED,

        /** Nothing was replaced: refused, the write failed, or what reads back is not the bytes. */
        NOT_SAVED,

        /** Written, but the file could not then be read back: it may or may not hold them (re-audit 16, 16-05). */
        UNCONFIRMED,
    }

    /** [replaceChecked], telling a write not kept from one whose read-back failed. */
    fun replaceVerified(file: AtomicFile, bytes: ByteArray, max: Int): Replaced {
        // More than the reader takes is refused before anything is written: published, it would make the whole list
        // unreadable (Codex release re-audit 14, finding 14-04).
        if (bytes.size > max || !replace(file, bytes)) return Replaced.NOT_SAVED
        return try {
            if (atomic(file, max)?.contentEquals(bytes) == true) Replaced.SAVED else Replaced.NOT_SAVED
        } catch (_: IOException) {
            Replaced.UNCONFIRMED
        }
    }

    private const val BUFFER = 8192
}
