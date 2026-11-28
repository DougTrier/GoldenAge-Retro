/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One query's outcome, never permission to publish a root or reconcile absent documents. */
internal enum class SafChildReadResult { Complete, Loading, Unavailable, ProviderNotice }

/**
 * Read-only Android child-query boundary; no grant, traversal, retry or publication authority.
 * The caller admits the exact grant/root/attempt and invokes this OUTSIDE a database transaction.
 * [read] awaits each sink: the sink commits its bounded batch before returning and must not queue
 * unbounded retained batches. Provider calls and sink calls never overlap on this reader.
 *
 * All provider/security/validation/consumer/close exceptions propagate: none means Complete.
 * Already delivered rows are partial staging only until the job owner proves completeness.
 * The owner must signal [CancellationSignal] and fence its attempt when stopping. Coroutine
 * checks cannot interrupt a blocked provider, so permits stay occupied until actual quiescence.
 */
internal class SafChildReader(
    /** Single-document metadata query for the picked folder's own name; null means names are not read. */
    private val documentQuery: ((Uri, Array<String>, CancellationSignal) -> Cursor?)? = null,
    /** Exact application-owned provider only; arbitrary provider error metadata is never our diagnostic protocol. */
    private val ownedAuthority: String? = null,
    /** Children query; last, so a trailing lambda is always this one. */
    private val query: (Uri, Array<String>, CancellationSignal) -> Cursor?,
) {
    constructor(resolver: ContentResolver, ownedAuthority: String? = null) : this(
        documentQuery = { uri, projection, cancellation -> resolver.query(uri, projection, null, null, null, cancellation) },
        ownedAuthority = ownedAuthority,
        query = { uri, projection, cancellation -> resolver.query(uri, projection, null, null, null, cancellation) },
    )

    /** Delivers immutable bounded metadata batches off the UI thread, closing every acquired cursor. */
    suspend fun read(
        treeUri: Uri,
        parentDocumentId: String,
        cancellation: CancellationSignal,
        profileWalk: Boolean = false,
        accept: suspend (List<ScanObservation>) -> Unit,
    ): SafChildReadResult = withContext(Dispatchers.IO) {
        require(treeUri.scheme == ContentResolver.SCHEME_CONTENT && !treeUri.authority.isNullOrBlank())
        require(treeUri.pathSegments.size == 2 && treeUri.pathSegments.first() == "tree")
        val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        require(treeDocumentId.isNotBlank() && treeDocumentId.length <= MAX_DOCUMENT_ID_LENGTH)
        require(parentDocumentId.isNotBlank() && parentDocumentId.length <= MAX_DOCUMENT_ID_LENGTH)
        checkCancellation(cancellation)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val cursor = walkTime(profileWalk, "walk.children_request") { query(children, projection(), cancellation) } ?: run {
            checkCancellation(cancellation)
            return@withContext SafChildReadResult.Unavailable
        }
        val result = cursor.use {
            checkCancellation(cancellation)
            val extras = walkTime(profileWalk, "walk.cursor_extras") { it.extras }
            if (ownedAuthority != null && treeUri.authority == ownedAuthority) {
                OwnedEntryFailure.read(extras)?.let { failure -> throw failure }
            }
            incompleteResult(extras) ?: consume(it, parentDocumentId, cancellation, profileWalk, accept)
        }
        checkCancellation(cancellation)
        result
    }

    private suspend fun consume(
        cursor: Cursor,
        parentDocumentId: String,
        cancellation: CancellationSignal,
        profileWalk: Boolean,
        accept: suspend (List<ScanObservation>) -> Unit,
    ): SafChildReadResult {
        val columns = walkTime(profileWalk, "walk.cursor_columns") { projection().map(cursor::getColumnIndexOrThrow) }
        val batch = ArrayList<ScanObservation>(MAX_BATCH_ROWS)
        var payloadBytes = 0
        while (true) {
            checkCancellation(cancellation)
            if (!walkTime(profileWalk, "walk.cursor_next") { cursor.moveToNext() }) break
            val row = walkTime(profileWalk, "walk.cursor_decode") { observation(cursor, columns, parentDocumentId) }
            if (profileWalk) {
                ScanTrace.detail("walk.rows")
                if (row.mimeType == Document.MIME_TYPE_DIR) ScanTrace.detail("walk.directory_rows")
            }
            val rowBytes = payloadBytes(row)
            if (batch.isNotEmpty() && payloadBytes + rowBytes > MAX_BATCH_PAYLOAD_BYTES) {
                walkTime(profileWalk, "walk.cursor_sink_bytes") { deliver(batch, cancellation, accept) }
                payloadBytes = 0
            }
            batch.add(row)
            payloadBytes += rowBytes
            if (batch.size == MAX_BATCH_ROWS) {
                walkTime(profileWalk, "walk.cursor_sink_full") { deliver(batch, cancellation, accept) }
                payloadBytes = 0
            }
        }
        checkCancellation(cancellation)
        incompleteResult(walkTime(profileWalk, "walk.cursor_extras") { cursor.extras })?.let { return it }
        if (batch.isNotEmpty()) walkTime(profileWalk, "walk.cursor_sink_final") { deliver(batch, cancellation, accept) }
        // A provider may change extras while the final sink is working; do not upgrade loading.
        return incompleteResult(walkTime(profileWalk, "walk.cursor_extras") { cursor.extras }) ?: SafChildReadResult.Complete
    }

    private suspend fun deliver(
        batch: ArrayList<ScanObservation>,
        cancellation: CancellationSignal,
        accept: suspend (List<ScanObservation>) -> Unit,
    ) {
        checkCancellation(cancellation)
        accept(Collections.unmodifiableList(ArrayList(batch)))
        batch.clear()
        checkCancellation(cancellation)
    }

    private fun observation(cursor: Cursor, columns: List<Int>, parent: String): ScanObservation = ScanObservation(
        documentId = requireNotNull(string(cursor, columns[DOCUMENT_ID], MAX_DOCUMENT_ID_LENGTH)),
        parentDocumentId = parent,
        mimeType = string(cursor, columns[MIME_TYPE], MAX_MIME_LENGTH),
        displayName = string(cursor, columns[DISPLAY_NAME], MAX_NAME_LENGTH),
        sizeBytes = number(cursor, columns[SIZE]),
        lastModifiedMillis = number(cursor, columns[LAST_MODIFIED]),
        flags = number(cursor, columns[FLAGS]),
    )

    private fun string(cursor: Cursor, column: Int, maxLength: Int): String? {
        if (cursor.isNull(column)) return null
        require(cursor.getType(column) == Cursor.FIELD_TYPE_STRING) { "Invalid provider string type" }
        return cursor.getString(column).also { require(it.length <= maxLength) { "Provider string exceeds bound" } }
    }

    private fun number(cursor: Cursor, column: Int): Long? {
        if (cursor.isNull(column)) return null
        require(cursor.getType(column) == Cursor.FIELD_TYPE_INTEGER) { "Invalid provider integer type" }
        return cursor.getLong(column).also { require(it >= 0) { "Invalid provider integer value" } }
    }

    private fun incompleteResult(extras: Bundle): SafChildReadResult? {
        check(!extras.containsKey(DocumentsContract.EXTRA_ERROR)) { "Provider reported directory error" }
        val loading = extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
        if (extras.containsKey(DocumentsContract.EXTRA_LOADING)) {
            // Wrong-type Bundle reads return the supplied default. Opposite defaults must agree.
            require(loading == extras.getBoolean(DocumentsContract.EXTRA_LOADING, true)) {
                "Invalid provider loading flag"
            }
        }
        return when {
            loading -> SafChildReadResult.Loading
            extras.containsKey(DocumentsContract.EXTRA_INFO) -> SafChildReadResult.ProviderNotice
            else -> null
        }
    }

    /**
     * The provider's display name for one document in the tree (the picked folder itself), or null. Cancellation
     * propagates like a children query; every other provider failure is absent evidence (IMPLEMENTATION-BASELINE-21).
     */
    suspend fun rootName(treeUri: Uri, documentId: String, cancellation: CancellationSignal): String? = withContext(Dispatchers.IO) {
        val documentQuery = documentQuery ?: return@withContext null
        checkCancellation(cancellation)
        val name = try {
            documentQuery(DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId), arrayOf(Document.COLUMN_DISPLAY_NAME), cancellation)?.use {
                val column = it.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                if (column < 0 || !it.moveToFirst() || it.isNull(column) || it.getType(column) != Cursor.FIELD_TYPE_STRING) null
                else it.getString(column)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
        } catch (cancelled: android.os.OperationCanceledException) { throw cancelled
        } catch (_: RuntimeException) { null }
        checkCancellation(cancellation)
        name?.takeIf { it.isNotEmpty() && it.length <= ScanRootLabels.MAX_LENGTH }
    }

    private inline fun <T> walkTime(enabled: Boolean, label: String, block: () -> T): T =
        if (enabled) ScanTrace.time(label, block) else block()

    private suspend fun checkCancellation(signal: CancellationSignal) {
        currentCoroutineContext().ensureActive()
        signal.throwIfCanceled()
    }

    internal companion object {
        const val MAX_BATCH_ROWS = 200
        const val MAX_BATCH_PAYLOAD_BYTES = 1_048_576
        private const val MAX_DOCUMENT_ID_LENGTH = 4_096
        private const val MAX_NAME_LENGTH = 4_096
        private const val MAX_MIME_LENGTH = 512
        private const val UTF16_BYTES = 2
        private const val DOCUMENT_ID = 0
        private const val MIME_TYPE = 1
        private const val DISPLAY_NAME = 2
        private const val SIZE = 3
        private const val LAST_MODIFIED = 4
        private const val FLAGS = 5

        fun projection(): Array<String> = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )

        /** Conservative string-payload accounting, not an object/heap or provider CursorWindow measurement. */
        fun payloadBytes(row: ScanObservation): Int = UTF16_BYTES * (
            row.documentId.length + (row.parentDocumentId?.length ?: 0) +
                (row.mimeType?.length ?: 0) + (row.displayName?.length ?: 0)
            )
    }
}
