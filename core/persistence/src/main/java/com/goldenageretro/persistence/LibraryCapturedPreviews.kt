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
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text

/** Null preview means this original target is no longer eligible; it never substitutes a newly linked release. */
data class LibraryCapturedPreview(val target: LibraryCapturedTarget, val preview: LibraryGamePreview?)
/** One page of a captured selection's games as their cards read now. */
data class LibraryCapturedPreviewPage(val snapshot: LibraryCapturedSnapshot, val games: List<LibraryCapturedPreview>,
    val next: LibraryCaptureCursor?)

/** Read-only current presentation for one sealed48-target page; no source I/O or implicit action. */
internal object LibraryCapturedPreviews {
    suspend fun page(db: PooledConnection, meta: StoreMeta, snapshot: LibraryCapturedSnapshot,
        after: LibraryCaptureCursor?): LibraryCapturedPreviewPage {
        val captured = LibraryCaptureRows.page(db, meta, snapshot, after)
        if (LibraryGameQuery.isUnifiedSpecification(snapshot.context.specification)) {
            val pin = unifiedPin(db, meta)
            return LibraryCapturedPreviewPage(snapshot, captured.targets.map { target ->
                LibraryCapturedPreview(target, if (target.eligibleAtCapture) LibraryUnifiedCapture.preview(db, meta,
                    pin, target.gameId, target.identityLinkRevision) else null)
            }, captured.next)
        }
        val head = checkNotNull(LibraryBrowseQueries.head(db))
        val browse = checkNotNull(LibraryBrowseQueries.read(db, canonical(head.browseId)))
        check(browse.ownerGeneration == meta.generation && browse.phase == "published" && browse.activeSlot == null)
        val games = captured.targets.map { target ->
            LibraryCapturedPreview(target, if (target.eligibleAtCapture) preview(db, head.browseId, target) else null)
        }
        return LibraryCapturedPreviewPage(snapshot, games, captured.next)
    }

    /** Same current-source checks as paged presentation, applied to one admitted original claim. */
    internal suspend fun one(db: PooledConnection, meta: StoreMeta, target: LibraryCapturedTarget):
        LibraryGamePreview? {
        if (UnifiedLibraryQueries.head(db) != null) return if (target.eligibleAtCapture)
            LibraryUnifiedCapture.preview(db, meta, unifiedPin(db, meta), target.gameId, target.identityLinkRevision) else null
        val head = checkNotNull(LibraryBrowseQueries.head(db))
        val browse = checkNotNull(LibraryBrowseQueries.read(db, canonical(head.browseId)))
        check(browse.ownerGeneration == meta.generation && browse.phase == "published" && browse.activeSlot == null)
        return if (target.eligibleAtCapture) preview(db, head.browseId, target) else null
    }

    private suspend fun unifiedPin(db: PooledConnection, meta: StoreMeta): UnifiedLibraryViewPin {
        val head = checkNotNull(UnifiedLibraryQueries.head(db))
        val build = checkNotNull(UnifiedLibraryQueries.read(db, canonical(head.indexId)))
        return checkNotNull(UnifiedLibraryViewAuthority.read(db, meta, LibraryBrowseTitles(build.localeTag)))
    }

    private suspend fun preview(db: PooledConnection, browse: String, target: LibraryCapturedTarget): LibraryGamePreview? {
        val columns = listOf(text("e.gameId",36), text("e.platformId",256,true), text("e.displayTitle",4096,true),
            text("e.titleOrigin",64), number("e.unavailable"), number("s.favorite",true), number("s.hidden",true),
            number("s.favoriteRevision",true), number("s.hiddenRevision",true), number("i.linkRevision",true),
            number("s.identityLinkRevision",true), number("s.stateRevision",true),text("i.gameId",36,true),
            text("i.kind",64,true),text("i.canonicalGameId",36,true),number("i.tombstoned",true))
        val rows = ObservedOutcomeRows(db, currentCoroutineContext()).read(
            "library_browse_entry e LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "LEFT JOIN library_root r ON r.rootId=g.rootId", columns,
            "e.browseId=? AND e.gameId=? " +
            "AND (${LibraryFolderScopeQueries.SHOWN_ENTRY})", listOf(browse,target.gameId.toString()),1)
        val row = rows.singleOrNull() ?: return null
        check(canonical(row.text(0)) == target.gameId)
        val identity=row.optionalText(12)
        if(identity==null) { check((13..14).all { row.optionalText(it)==null } &&
            row.optionalNumber(9)==null && row.optionalNumber(15)==null); return null }
        check(canonical(identity)==target.gameId && checkNotNull(row.optionalNumber(9))>0 &&
            checkNotNull(row.optionalNumber(15)) in 0..1)
        val kind=checkNotNull(row.optionalText(13))
        row.optionalText(14)?.let(::canonical)
        if(kind!="local_library" || row.optionalText(14)!=null || row.number(15)!=0L ||
            row.number(9)!=target.identityLinkRevision) return null
        fun bool(index:Int):Boolean? = row.optionalNumber(index)?.let { check(it in 0..1); it == 1L }
        val favorite = bool(5); val hidden = bool(6)
        val link = row.optionalNumber(10)
        if (link == null) check((5..8).all { row.optionalNumber(it) == null } && row.optionalNumber(11) == null)
        else {
            val revision = checkNotNull(row.optionalNumber(11))
            check(link == target.identityLinkRevision && revision > 0)
            check(checkNotNull(row.optionalNumber(7)) in 0..revision && checkNotNull(row.optionalNumber(8)) in 0..revision)
        }
        check(row.number(4) in 0..1 && row.text(3) in listOf("source-label","unknown"))
        return LibraryGamePreview(target.gameId,row.optionalText(1),row.optionalText(2),
            if(row.text(3)=="source-label") LibraryTitleSource.SOURCE_LABEL else LibraryTitleSource.UNKNOWN,
            row.number(4)==1L,favorite,hidden,row.optionalNumber(7)?:0,row.optionalNumber(8)?:0,row.number(9),true)
    }

    private fun canonical(value:String):UUID = UUID.fromString(value).also { check(it.toString()==value) }
}
