/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.provider.DocumentsContract.Document

/** One ordinary relevant child, opened only after the whole listing completed. */
internal data class SteamExportCandidate(val documentId: String, val displayName: String)

/**
 * SafChildReader sink for one attempt's immediate children. Every row is counted and its document ID checked against
 * all earlier rows (at most 4096 IDs) before any filtering. Foreign names are then ignored and relevant directories
 * skipped. Bounds, duplicate IDs, unproven or virtual relevant documents and hostile names refuse the whole attempt.
 * It never opens a document.
 */
internal class SteamExportCandidates(private val parentDocumentId: String) {
    private var rows = 0
    private val identities = HashSet<String>()
    private val candidates = ArrayList<SteamExportCandidate>()

    fun accept(batch: List<ScanObservation>) {
        for (row in batch) {
            rows++
            refuseSteamExportIf(rows > MAX_ROWS, SteamExportRefusal.TooManyRows)
            refuseSteamExportIf(!identities.add(row.documentId), SteamExportRefusal.DuplicateDocument)
            val name = row.displayName
            if (name != null && SteamMarkerPayload.relevant(name)) admit(row, name)
        }
    }

    /** Admission order; the parser batch later sorts and deduplicates by App ID. */
    fun candidates(): List<SteamExportCandidate> = candidates.toList()

    private fun admit(row: ScanObservation, name: String) {
        val mimeType = row.mimeType
        val flags = row.flags
        refuseSteamExportIf(mimeType == null || flags == null, SteamExportRefusal.UnprovenDocument)
        if (mimeType == Document.MIME_TYPE_DIR) return
        val virtual = ((flags ?: 0L) and Document.FLAG_VIRTUAL_DOCUMENT.toLong()) != 0L
        refuseSteamExportIf(virtual, SteamExportRefusal.UnprovenDocument)
        refuseSteamExportIf(row.parentDocumentId != parentDocumentId, SteamExportRefusal.UnexpectedParent)
        refuseSteamExportIf(!SteamMarkerPayload.boundedName(name), SteamExportRefusal.MalformedMarker)
        refuseSteamExportIf(candidates.size >= MAX_CANDIDATES, SteamExportRefusal.TooManyCandidates)
        candidates.add(SteamExportCandidate(row.documentId, name))
    }

    internal companion object {
        const val MAX_ROWS = 4_096
        const val MAX_CANDIDATES = 256
    }
}
