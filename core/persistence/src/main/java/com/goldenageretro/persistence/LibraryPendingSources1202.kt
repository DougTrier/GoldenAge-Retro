/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection

/** Read-time fence for retained pre1201 entries. Never rewrites an immutable head or durable user choice. */
internal object LibraryPendingSources1202 {
    val entry = observed("e")
    val localEntry = observed("le")
    val publishedAliasSources = "NOT (${pendingName("ao.displayName")}) AND NOT (${pendingName("ko.displayName")})"

    /** Head-first and indexed like the existing bounded removed-folder read (INV-608). */
    val games = "SELECT e.gameId FROM library_browse_head h CROSS JOIN library_browse_entry e " +
        "INDEXED BY index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
        "WHERE e.browseId=h.browseId AND ($entry)"

    /** Pending originals are excluded in both existing reader forms (no copy rescues one in 1.33.0.0). */
    fun exclusions(bounded: Boolean): List<String> = listOf(
        LibraryBrowseReader.withoutAvailableCopy(if (bounded) LibraryBrowseReader.BOUNDED_REMOVED_GAMES
            else LibraryBrowseReader.REMOVED_GAMES),
        LibraryBrowseReader.withoutAvailableCopy(LibraryFolderScopeQueries.UNTICKED_GAMES), games)

    suspend fun outOfView(db: PooledConnection): Set<String> = buildSet {
        for (sql in exclusions(bounded = false)) db.usePrepared(sql) { row ->
            while (row.step()) add(row.getText(0))
        }
    }

    /** Aliases/columns below are fixed program text; no provider value or document ID becomes SQL. */
    private fun observed(alias: String) = "EXISTS (SELECT 1 FROM scan_observation po " +
        "WHERE po.generationId=$alias.sourceGenerationId AND po.documentId=$alias.sourceDocumentId " +
        "AND ${pendingName("po.displayName")})"

    /** Same ASCII syntax as NonGameFiles.unpublished; NULL and ordinary lookalikes are false, never unknown. */
    private fun pendingName(column: String): String {
        val dash = "instr(substr($column,10),'-')"
        val digits = "substr($column,10,$dash-1)"
        return "(typeof($column)='text' AND lower(substr($column,1,9))='.pending-' AND $dash>1 " +
            "AND $digits NOT GLOB '*[^0-9]*' AND length(CAST($column AS BLOB))>9+$dash AND instr($column,'/')=0)"
    }
}
