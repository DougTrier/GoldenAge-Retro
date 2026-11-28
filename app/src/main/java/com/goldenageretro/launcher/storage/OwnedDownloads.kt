/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.ContentUris
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns.DISPLAY_NAME as DISPLAY
import android.provider.MediaStore.MediaColumns.OWNER_PACKAGE_NAME as OWNER
import android.provider.MediaStore.MediaColumns.IS_PENDING as PENDING
import androidx.core.net.toUri
import com.goldenageretro.launcher.transfer.SharePendingLedger

/**
 * A new file this app makes in shared storage: inserted pending, written whole, then published (Codex release
 * re-audit 18, finding 18-06, and the sweep for its pattern). Android can lose its acknowledgment of a publication the
 * file went through, and can refuse a cleanup. So publication is decided by the row as it reads when its
 * acknowledgment is lost, and after such an uncertain publication a cleanup removes only a file still pending: never
 * one already visible, which the person has whole (publication is always the last step), and never one whose state
 * cannot be read now. A file this process made and never asked to publish, or whose publication Android answered as
 * changing nothing, is certainly unpublished and is removed as before.
 */
internal object OwnedDownloads {
    /** Files this process made that are certainly not published: never asked, or answered as changing nothing. */
    private val unpublished = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Where an owned file stands. */
    enum class State {
        /** Not yet published: ours to remove. */
        PENDING,

        /** Published and visible: whole, and the person's to keep. */
        VISIBLE,

        /** Not there at all. */
        ABSENT,

        /** Its row cannot be read now. */
        UNKNOWN,
    }

    /**
     * A new pending file in Download for [values], recorded until it is published or gone, so a cleanup a failure
     * owes is never lost: a later save sweeps records left stale (Codex release re-audit 18, the sweep after 18-06).
     * Null when Android made none.
     */
    fun insert(context: Context, values: ContentValues): Uri? {
        sweep(context)
        return insertRecorded(context, values, ledger(context))?.also { unpublished.add(it.toString()) }
    }

    /**
     * Record a unique pending name before asking MediaStore to allocate a row. Once its URI is durable the row
     * receives the requested name. A process stop on either side of that handoff leaves one recoverable identity.
     */
    fun insertRecorded(context: Context, values: ContentValues, records: SharePendingLedger): Uri? {
        val name = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: return null
        val marker = RESERVATION + java.util.UUID.randomUUID()
        if (!records.begin(marker)) return null
        val resolver = context.contentResolver
        try {
            // Some Downloads providers infer the MIME type from the initial filename.
            val extension = name.substringAfterLast('.', "").takeIf { it.matches(SAFE_EXTENSION) }
            val temporary = ContentValues(values).apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, if (extension == null) marker else "$marker.$extension")
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, temporary) ?: return null
            if (!records.identify(marker, uri.toString())) {
                if (settle(resolver, uri) == State.ABSENT) records.finish(marker)
                return null
            }
            var renamed = false
            try {
                // Some Android 11 providers discard a pending row if its backing file is absent during a rename.
                resolver.openOutputStream(uri, "w")?.close() ?: return null
                val requested = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
                renamed = resolver.update(uri, requested, null, null) == 1
                return uri.takeIf { renamed }
            } finally {
                if (!renamed) {
                    val end = settle(resolver, uri)
                    if (end == State.ABSENT || end == State.VISIBLE) records.finish(uri.toString())
                    else records.release(uri.toString())
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return null }
        finally { records.release(marker) }
    }

    private const val RESERVATION = "goldenage-pending-"
    private val SAFE_EXTENSION = Regex("[A-Za-z0-9]{1,16}")
    private val RESERVATION_ID = Regex("goldenage-pending-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    /** [publish] for a file [insert] made; its record goes once it is visible. */
    fun publish(context: Context, uri: Uri): Boolean =
        publish(context.contentResolver, uri).also { if (it) ledger(context).finish(uri.toString()) }

    /** [settle] for a file [insert] made; its record goes once it is visible or gone, and stays while still owed. */
    fun settle(context: Context, uri: Uri): State = settle(context.contentResolver, uri).also { end ->
        if (end == State.VISIBLE || end == State.ABSENT) ledger(context).finish(uri.toString())
        else ledger(context).release(uri.toString())
    }

    /** Removes files [insert] made and a failure left pending, once stale; one not readable now stays recorded. */
    fun sweep(context: Context) { sweep(context, ledger(context)) }

    fun sweep(context: Context, records: SharePendingLedger): Int {
        val resolver = context.contentResolver
        return records.sweepStale(isPending = { key ->
            if (key.startsWith(RESERVATION)) reservation(context, key, delete = false)
            else pending(resolver, key.toUri())
        }, deletePending = { key ->
            if (key.startsWith(RESERVATION)) reservation(context, key, delete = true) == true
            else settle(resolver, key.toUri()) == State.ABSENT
        })
    }

    /** Only the pending row with our random name and package can belong to a lost insert response. */
    private fun reservation(context: Context, marker: String, delete: Boolean): Boolean? {
        val resolver = context.contentResolver
        if (!RESERVATION_ID.matches(marker)) return null
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "($DISPLAY = ? OR $DISPLAY GLOB ?) AND $OWNER = ? AND $PENDING = 1")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(marker, "$marker.*", context.packageName))
        }
        return try {
            resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return delete
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                if (cursor.moveToNext()) return null
                !delete || settle(resolver, uri) == State.ABSENT
            }
        } catch (_: Exception) { null }
    }

    /** For a ledger's sweep: true pending, false published or gone, null not known now. */
    fun pending(resolver: ContentResolver, uri: Uri): Boolean? = when (state(resolver, uri)) {
        State.PENDING -> true
        State.VISIBLE, State.ABSENT -> false
        State.UNKNOWN -> null
    }

    private fun ledger(context: Context) = SharePendingLedger.forContext(context, "owned-downloads-pending.tsv")

    /** [uri]'s row as it reads now, a pending one included. */
    fun state(resolver: ContentResolver, uri: Uri): State = try {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), args, null)?.use { cursor ->
            when {
                !cursor.moveToFirst() -> State.ABSENT
                cursor.getInt(0) == 1 -> State.PENDING
                else -> State.VISIBLE
            }
        } ?: State.UNKNOWN
    } catch (_: Exception) {
        State.UNKNOWN
    }

    /** Publishes [uri]; whether it is visible now: Android's acknowledgment or, when that is lost, the row itself. */
    fun publish(resolver: ContentResolver, uri: Uri): Boolean {
        val key = uri.toString()
        unpublished.remove(key)
        val changed = try {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // A cancelled caller is told so; it settles the file, now uncertain, by the row (18-06).
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val visible = changed == 1 || state(resolver, uri) == State.VISIBLE
        // Android said it changed nothing: still certainly unpublished. A lost or odd answer is not certain.
        if (!visible && changed == 0) unpublished.add(key)
        return visible
    }

    /**
     * After a failure: removes [uri] when it is certainly unpublished or, after an uncertain publication, while it
     * reads as still pending, and says where it stands then. [State.VISIBLE] is a
     * file published whole and kept; [State.ABSENT] is gone; [State.PENDING] or [State.UNKNOWN] is a cleanup still
     * owed.
     */
    fun settle(resolver: ContentResolver, uri: Uri): State {
        if (unpublished.remove(uri.toString())) {
            val deleted = try { resolver.delete(uri, null, null) > 0 } catch (_: Exception) { false }
            return if (deleted) State.ABSENT else state(resolver, uri)
        }
        val now = state(resolver, uri)
        if (now != State.PENDING) return now
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "$PENDING = 1")
        }
        val deleted = try { resolver.delete(uri, args) > 0 } catch (_: Exception) { false }
        return if (deleted) State.ABSENT else state(resolver, uri)
    }
}
