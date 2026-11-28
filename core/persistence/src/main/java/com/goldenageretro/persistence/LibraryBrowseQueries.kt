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
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext

/** Typed bounded reads for candidate and published browse ownership. */
internal object LibraryBrowseQueries {
    private val buildColumns=listOf(text("browseId",36),text("ownerGeneration",36),text("sourceBuildId",36),
        number("sourceHeadRevision"),text("localeTag",64),text("sortVersion",128),number("normalizerVersion"),
        text("phase",32),number("activeSlot",true),text("afterGameId",36,true),number("buildRevision"),
        number("outputRevision"),number("scannedCount"),number("visibleCount"),number("unavailableCount"),
        number("unclassifiedCount"))
    private val headColumns=listOf(text("scopeKind",32),text("browseId",36),number("revision"))

    suspend fun active(db: PooledConnection): LibraryBrowseBuildRow? =
        builds(db,"activeSlot IS NOT NULL",emptyList()).singleOrNull()

    suspend fun read(db: PooledConnection, id: UUID): LibraryBrowseBuildRow? =
        builds(db,"browseId=?",listOf(id.toString())).singleOrNull()

    suspend fun head(db: PooledConnection): LibraryBrowseHeadRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_browse_head",headColumns,
            "scopeKind='local_library'",emptyList(),1).singleOrNull()?.let { row ->
            LibraryBrowseHeadRow(row.text(0),row.text(1),row.number(2)).also {
                if(it.scopeKind!="local_library" || it.revision<=0) ObservedOutcomeRows.invalid()
                uuid(it.browseId)
            }
        }

    private suspend fun builds(db: PooledConnection, where: String, args: List<String>): List<LibraryBrowseBuildRow> =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_browse_build",buildColumns,where,args,1).map { r ->
            LibraryBrowseBuildRow(r.text(0),r.text(1),r.text(2),r.number(3),r.text(4),r.text(5),r.number(6),
                r.text(7),r.optionalNumber(8)?.let { if(it!=1L) ObservedOutcomeRows.invalid(); 1 },
                r.optionalText(9),r.number(10),r.number(11),r.number(12),r.number(13),r.number(14),
                r.number(15)).also(::validate)
        }

    private fun validate(row: LibraryBrowseBuildRow) {
        uuid(row.browseId); uuid(row.ownerGeneration); uuid(row.sourceBuildId)
        row.afterGameId?.let(::uuid)
        val revisions=row.sourceHeadRevision>0 && row.buildRevision>0 && row.outputRevision>=0 &&
            row.normalizerVersion>0
        val counts=listOf(row.scannedCount,row.visibleCount,row.unavailableCount,row.unclassifiedCount)
        val validCounts=counts.none { it<0 } && row.visibleCount<=row.scannedCount &&
            row.unavailableCount<=row.visibleCount && row.unclassifiedCount<=row.visibleCount
        val validCursor=(row.afterGameId==null)==(row.scannedCount==0L)
        val validPhase=(row.activeSlot==null)==(row.phase in setOf("published","abandoned"))
        if(!revisions || !validCounts || !validCursor || !validPhase ||
            row.localeTag.isEmpty() || row.sortVersion.isEmpty()) ObservedOutcomeRows.invalid()
        if(row.phase !in setOf("building","published","abandoned")) ObservedOutcomeRows.invalid()
    }

    private fun uuid(value: String) {
        try { if(UUID.fromString(value).toString()!=value) ObservedOutcomeRows.invalid() }
        catch(_: IllegalArgumentException) { ObservedOutcomeRows.invalid() }
    }
}
