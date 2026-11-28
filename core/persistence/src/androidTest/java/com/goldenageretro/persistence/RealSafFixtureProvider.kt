/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Bundle
import android.os.Binder
import android.os.Process
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Generated-metadata-only DocumentsUI fixture. It is packaged in the instrumentation APK, never
 * the production library. Its fixed tree makes the test obtain a system-issued tree grant rather
 * than treating a locally manufactured activity result as a permission boundary.
 * Provider and client share the test UID: this does not qualify cross-UID permission enforcement.
 */
class RealSafFixtureProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(
        projection ?: ROOT_COLUMNS,
    ).apply {
        addRow(values(projection ?: ROOT_COLUMNS, ROOT_VALUES))
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor = MatrixCursor(
        projection ?: DOCUMENT_COLUMNS,
    ).apply {
        require(documentId == ROOT_DOCUMENT_ID || documentId == CHILD_DOCUMENT_ID)
        addRow(values(projection ?: DOCUMENT_COLUMNS, documentValues(documentId)))
        if (Events.duplicateDocumentRow) addRow(values(projection ?: DOCUMENT_COLUMNS, documentValues(documentId)))
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?,
    ): Cursor? {
        require(parentDocumentId == ROOT_DOCUMENT_ID)
        // DocumentsUI may retain loaders across activity teardown. Its calls can arrive with the
        // test UID, so the exact narrow production projection identifies the fixture client;
        // picker loaders must neither consume fault modes nor contaminate reader evidence.
        val clientQuery = Binder.getCallingUid() == Process.myUid() &&
            projection.contentEquals(SafChildReader.projection())
        val queryEpoch = if (clientQuery) Events.currentEpoch() else null
        val mode = if (clientQuery) Events.mode else Events.Mode.Normal
        if (clientQuery) {
            Events.childQueryCount.incrementAndGet()
            Events.lastChildProjection = (projection ?: DOCUMENT_COLUMNS).toList()
        }
        if (mode == Events.Mode.Null) return null
        if (mode == Events.Mode.Security) throw SecurityException("Fixture injected denial")
        if (mode == Events.Mode.Blocked) {
            // DocumentsProvider's child-query hook has no cancellation signal. Deliberately model
            // an uncooperative query; the reader must observe cancellation after this hook returns.
            Events.noteBlockedQueryStarted()
            check(Events.awaitBlockedQueryRelease()) { "Fixture query release timed out" }
            Events.releasedQueryCount.incrementAndGet()
        }
        val extras = when (mode) {
            Events.Mode.Normal, Events.Mode.Null, Events.Mode.Security, Events.Mode.Blocked -> Bundle.EMPTY
            Events.Mode.Loading -> Bundle().apply { putBoolean(android.provider.DocumentsContract.EXTRA_LOADING, true) }
            Events.Mode.Notice -> Bundle().apply { putString(android.provider.DocumentsContract.EXTRA_INFO, "Fixture notice") }
        }
        return TrackingCursor(projection ?: DOCUMENT_COLUMNS, extras, queryEpoch).apply {
            addRow(values(projection ?: DOCUMENT_COLUMNS, documentValues(CHILD_DOCUMENT_ID)))
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId == ROOT_DOCUMENT_ID &&
            (documentId == ROOT_DOCUMENT_ID || documentId == CHILD_DOCUMENT_ID)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor = throw FileNotFoundException("Fixture exposes metadata only: $documentId")

    private fun documentValues(documentId: String): Map<String, Any?> = when (documentId) {
        ROOT_DOCUMENT_ID -> mapOf(
            Document.COLUMN_DOCUMENT_ID to ROOT_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE to Document.MIME_TYPE_DIR,
            Document.COLUMN_DISPLAY_NAME to "Goldenage SAF Fixture",
            Document.COLUMN_FLAGS to 0,
        )
        CHILD_DOCUMENT_ID -> mapOf(
            Document.COLUMN_DOCUMENT_ID to CHILD_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE to "application/octet-stream",
            Document.COLUMN_DISPLAY_NAME to "fixture.bin",
            Document.COLUMN_SIZE to 1L,
            Document.COLUMN_LAST_MODIFIED to 0L,
            Document.COLUMN_FLAGS to 0,
        )
        else -> throw IllegalArgumentException("Unknown fixture document")
    }

    private fun values(columns: Array<String>, source: Map<String, Any?>): Array<Any?> =
        Array(columns.size) { source[columns[it]] }

    private companion object {
        const val ROOT_DOCUMENT_ID = "goldenage-fixture-root"
        const val CHILD_DOCUMENT_ID = "goldenage-fixture-child"
        val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS,
        )
        val ROOT_VALUES = mapOf(
            Root.COLUMN_ROOT_ID to ROOT_DOCUMENT_ID,
            Root.COLUMN_DOCUMENT_ID to ROOT_DOCUMENT_ID,
            Root.COLUMN_TITLE to "Goldenage SAF Fixture",
            Root.COLUMN_FLAGS to Root.FLAG_SUPPORTS_IS_CHILD,
        )
        val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
    }

    /** Cross-call evidence for the instrumentation test; it is not production telemetry. */
    object Events {
        enum class Mode { Normal, Null, Loading, Notice, Security, Blocked }

        val childQueryCount = AtomicInteger()
        val closeCount = AtomicInteger()
        val releasedQueryCount = AtomicInteger()
        private val epoch = AtomicLong()
        @Volatile var lastChildProjection: List<String> = emptyList()
        @Volatile var mode: Mode = Mode.Normal

        /**
         * Makes a single-document query answer with the same row twice. A real provider that
         * answers ambiguously is the case the reader must refuse, and no existing mode covers
         * it because the child-query modes act on a different call.
         */
        @Volatile var duplicateDocumentRow: Boolean = false
        @Volatile private var startedQuery = CountDownLatch(0)
        @Volatile private var releaseQuery = CountDownLatch(0)

        fun beginBlockedQuery() {
            startedQuery = CountDownLatch(1)
            releaseQuery = CountDownLatch(1)
            mode = Mode.Blocked
        }

        fun awaitQueryStart(timeoutMillis: Long): Boolean = startedQuery.await(timeoutMillis, TimeUnit.MILLISECONDS)

        fun releaseBlockedQuery() = releaseQuery.countDown()

        fun noteBlockedQueryStarted() = startedQuery.countDown()

        fun awaitBlockedQueryRelease() = releaseQuery.await(10, TimeUnit.SECONDS)

        internal fun currentEpoch(): Long = epoch.get()

        @Synchronized internal fun cursorClosed(queryEpoch: Long) {
            if (queryEpoch == epoch.get()) closeCount.incrementAndGet()
        }

        @Synchronized fun reset() {
            epoch.incrementAndGet()
            childQueryCount.set(0)
            closeCount.set(0)
            releasedQueryCount.set(0)
            lastChildProjection = emptyList()
            mode = Mode.Normal
            duplicateDocumentRow = false
            startedQuery = CountDownLatch(0)
            releaseQuery = CountDownLatch(0)
        }
    }

    private class TrackingCursor(columns: Array<String>, private val extras: Bundle, private val queryEpoch: Long?) : MatrixCursor(columns) {
        private val firstClose = AtomicBoolean(true)
        override fun getExtras(): Bundle = extras

        override fun close() {
            // Framework finalization can close a cursor again after the next test resets Events.
            // Record distinct closures for the owning query epoch, not global close invocations.
            try { super.close() } finally {
                if (firstClose.compareAndSet(true, false)) queryEpoch?.let(Events::cursorClosed)
            }
        }
    }
}
