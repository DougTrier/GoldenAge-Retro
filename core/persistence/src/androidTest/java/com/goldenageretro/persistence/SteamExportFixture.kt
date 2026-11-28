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
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.goldenageretro.persistence.providers.SteamMarker
import com.goldenageretro.persistence.providers.SteamMarkerBatch
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** Owned synthetic SAF export fixtures: no real provider, file, grant, network or GameNative data. */
internal object SteamExportFixture {
    const val SERIAL = 7L
    const val TREE_ID = "exports"
    const val ORDINARY_MIME = "application/octet-stream"
    val tree: Uri = Uri.parse("content://fixture.steam.exports/tree/$TREE_ID")
    val children: Uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, TREE_ID)
    private val instance = UUID(232L, 1L)

    fun source(revision: Long = 1L, serial: Long = SERIAL, treeUri: Uri = tree): SteamExportSource =
        SteamExportSource(instance, serial, treeUri, 1L, revision)

    /** Size is deliberately wrong: provider metadata size is advisory and never trusted. */
    fun row(id: String, name: String?, mime: String? = ORDINARY_MIME, flags: Long? = 0L): Array<Any?> =
        arrayOf(id, mime, name, 1L, null, flags)

    fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    fun bytes(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    fun loading(): Bundle = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }

    fun notice(): Bundle = Bundle().apply { putString(DocumentsContract.EXTRA_INFO, "fixture notice") }

    fun discovered(vararg markers: SteamMarker): SteamExportOutcome =
        SteamExportOutcome.Discovered(source(), SteamMarkerBatch(markers.toList()))

    fun refused(reason: SteamExportRefusal): SteamExportOutcome = SteamExportOutcome.Refused(reason)

    /** One relevant ordinary marker document, the shape most ownership tests need. */
    fun single(stream: () -> InputStream?): SteamHarness =
        SteamHarness(SteamQuery { SteamListing(listOf(row("doc-a", "A.steam"))) }, SteamDocuments { stream() })
}

/** A listing whose extras may change while rows are consumed; records close. */
internal class SteamListing(
    rows: List<Array<Any?>>,
    private val extrasNow: (Int) -> Bundle = { Bundle.EMPTY },
) : MatrixCursor(SafChildReader.projection()) {
    var closed = false
        private set

    init {
        for (row in rows) addRow(row)
    }

    override fun getExtras(): Bundle = extrasNow(position)

    override fun close() {
        closed = true
        super.close()
    }
}

/** Synthetic listing query: records every children URI, projection and signal, returns the scripted cursor. */
internal class SteamQuery(private val respond: () -> Cursor?) {
    val queried = mutableListOf<Uri>()
    val projections = mutableListOf<List<String>>()
    val signals = mutableListOf<CancellationSignal>()

    fun answer(uri: Uri, projection: Array<String>, cancellation: CancellationSignal): Cursor? {
        queried.add(uri)
        projections.add(projection.toList())
        signals.add(cancellation)
        return respond()
    }
}

/** Exact persisted-read answer; taking or releasing a grant is a test failure. */
internal class SteamGrants(var granted: Boolean = true) : PersistedSafGrants {
    val checked = mutableListOf<Uri>()

    override fun hasPersistedRead(uri: Uri): Boolean {
        checked.add(uri)
        return granted
    }

    override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean =
        throw AssertionError("Export discovery must never take a grant")
}

/** A finite owned stream: each step is a ByteArray, an Int count or an IOException; close may fail. */
internal class SteamStream(
    vararg steps: Any,
    private val onRead: () -> Unit = {},
    private val closeFailure: IOException? = null,
) : InputStream() {
    private val pending = ArrayDeque(steps.toList())
    var closed = false
        private set
    var reads = 0
        private set

    override fun read(): Int = throw AssertionError("single-byte reads are never used")

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        check(!closed) { "read after close" }
        reads++
        onRead()
        return when (val step = pending.removeFirstOrNull()) {
            null -> -1
            is ByteArray -> step.copyInto(b, off).let { step.size }
            is Int -> step
            is IOException -> throw step
            else -> throw AssertionError("unknown stream step")
        }
    }

    override fun available(): Int = throw AssertionError("available() is never trusted")

    override fun close() {
        closed = true
        if (closeFailure != null) throw closeFailure
    }
}

/** Records every opened document; [streams] decides each answer, null meaning the provider returned nothing. */
internal class SteamDocuments(private val streams: (String) -> InputStream?) : SteamExportDocuments {
    val opened = mutableListOf<String>()
    val uris = mutableListOf<Uri>()
    val returned = mutableListOf<InputStream>()
    val signals = mutableListOf<CancellationSignal>()

    override fun open(document: Uri, cancellation: CancellationSignal): InputStream? {
        uris.add(document)
        signals.add(cancellation)
        opened.add(DocumentsContract.getDocumentId(document))
        return streams(DocumentsContract.getDocumentId(document))?.also { returned.add(it) }
    }

    companion object {
        /** Each known document ID answers its payload text; unknown IDs answer null without failing the open. */
        fun of(payloads: Map<String, String>): SteamDocuments =
            SteamDocuments { id -> payloads[id]?.let { SteamStream(SteamExportFixture.bytes(it)) } }
    }
}

/** A complete owner over synthetic boundaries. */
internal class SteamHarness(
    val query: SteamQuery,
    val documents: SteamDocuments,
    val grants: SteamGrants = SteamGrants(),
    serial: () -> Long = { SteamExportFixture.SERIAL },
    dispatchCancel: (CancellationSignal) -> Unit = { it.cancel() },
) {
    val owner = SteamExportDiscovery(SafChildReader(query = query::answer), documents, grants, dispatchCancel, serial)

    suspend fun discover(live: suspend () -> SteamExportSource? = { SteamExportFixture.source() }): SteamExportOutcome =
        owner.discover(SteamExportFixture.source(), live)

    companion object {
        fun of(rows: List<Array<Any?>>, payloads: Map<String, String>): SteamHarness =
            SteamHarness(SteamQuery { SteamListing(rows) }, SteamDocuments.of(payloads))
    }
}
