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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Exact aggregate browse counts over the unified complete head (baseline 301).
 * Executes only in caller's pinned transaction; never opens store, changes pin, or swallows errors.
 */
internal object UnifiedLibraryBrowseCounts {

    private const val INTEGER = 1

    private val UUID_PATTERN = listOf(8, 4, 4, 4, 12).joinToString("-") { size ->
        "[0-9a-f]".repeat(size)
    }

    private fun uuid(column: String) = "typeof($column)='text' AND length(CAST($column AS BLOB))=36 AND $column GLOB '$UUID_PATTERN'"

    private val INVALID_TITLE = "typeof(e.titleOrigin)!='text' OR e.titleOrigin NOT IN ('source-label','unknown') OR " +
        "(e.titleOrigin='source-label' AND (e.unknownOrder!=0 OR e.displayTitle IS NULL OR typeof(e.displayTitle)!='text' OR " +
        "length(CAST(e.displayTitle AS BLOB)) NOT BETWEEN 1 AND 4096 OR e.normalizedTitle IS NULL OR typeof(e.normalizedTitle)!='text' OR " +
        "length(CAST(e.normalizedTitle AS BLOB)) NOT BETWEEN 1 AND 8192 OR e.alphaGroup IS NULL OR typeof(e.alphaGroup)!='text' OR " +
        "length(CAST(e.alphaGroup AS BLOB)) NOT BETWEEN 1 AND 4 OR e.alphaGroup NOT GLOB '[0-9A-Z#]' OR " +
        "e.sortKey IS NULL OR typeof(e.sortKey)!='blob' OR length(e.sortKey) NOT BETWEEN 1 AND 16384)) OR " +
        "(e.titleOrigin='unknown' AND (e.unknownOrder!=1 OR e.displayTitle IS NOT NULL OR e.normalizedTitle IS NOT NULL OR " +
        "e.alphaGroup IS NOT NULL OR e.sortKey IS NOT NULL))"

    private val INVALID_BIRTH = "(b.gameId IS NOT NULL AND (" +
        "b.gameId!=e.gameId OR " +
        "typeof(b.firstSeenMillis)!='integer' OR b.firstSeenMillis<0 OR " +
        "typeof(b.birthRevision)!='integer' OR b.birthRevision<=0 OR " +
        "e.firstSeenMillis IS NULL OR e.firstSeenMillis!=b.firstSeenMillis)) OR " +
        "(b.gameId IS NULL AND (e.firstSeenMillis IS NOT NULL OR i.kind='provider_library'))"

    private val INVALID_ENTRY = "NOT (${uuid("e.gameId")}) OR " +
        "typeof(e.identityLinkRevision)!='integer' OR e.identityLinkRevision<=0 OR " +
        "i.linkRevision!=e.identityLinkRevision OR " +
        "typeof(e.origin)!='text' OR e.origin NOT IN ('local','provider') OR " +
        "typeof(e.providerKindCount)!='integer' OR e.providerKindCount<0 OR e.providerKindCount>128 OR " +
        "(SELECT COUNT(*) FROM unified_library_kind k WHERE k.indexId=e.indexId AND k.gameId=e.gameId)!=e.providerKindCount OR " +
        "typeof(e.classification)!='text' OR length(CAST(e.classification AS BLOB)) NOT BETWEEN 1 AND 64 OR " +
        "typeof(e.unknownOrder)!='integer' OR e.unknownOrder NOT IN (0,1) OR " +
        "($INVALID_TITLE) OR " +
        "(e.origin='local' AND (e.originBuildId IS NULL OR NOT (${uuid("e.originBuildId")}) OR " +
        "e.sourceGenerationId IS NULL OR NOT (${uuid("e.sourceGenerationId")}) OR " +
        "e.sourceDocumentId IS NULL OR typeof(e.sourceDocumentId)!='text' OR length(CAST(e.sourceDocumentId AS BLOB)) NOT BETWEEN 1 AND 4096 OR " +
        "typeof(e.unavailable)!='integer' OR e.unavailable NOT IN (0,1) OR " +
        "i.kind!='local_library' OR i.canonicalGameId IS NOT NULL OR i.tombstoned!=0 OR " +
        "(e.platformId IS NOT NULL AND (typeof(e.platformId)!='text' OR length(CAST(e.platformId AS BLOB)) NOT BETWEEN 1 AND 256)))) OR " +
        "(e.origin='provider' AND (e.originBuildId IS NOT NULL OR e.sourceGenerationId IS NOT NULL OR " +
        "e.sourceDocumentId IS NOT NULL OR e.platformId IS NOT NULL OR e.unavailable IS NOT NULL OR e.providerKindCount<=0 OR " +
        "i.kind NOT IN ('local_library','provider_library') OR i.canonicalGameId IS NOT NULL OR i.tombstoned!=0 OR " +
        "NOT (${UnifiedLibraryBrowseSql.RETAINED}))) OR " +
        "(e.firstSeenMillis IS NOT NULL AND (typeof(e.firstSeenMillis)!='integer' OR e.firstSeenMillis<0)) OR " +
        "($INVALID_BIRTH)"

    suspend fun read(
        db: PooledConnection,
        pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope,
        selector: UnifiedLibrarySelector,
        collection: LibraryCollectionSelector?,
        live: () -> Unit
    ): UnifiedLibraryBrowseTotals {
        currentCoroutineContext().ensureActive()
        live()

        val build = pin.build
        if (build.gameCount < 0L || build.localCount < 0L || build.providerOnlyCount < 0L || build.providerKindCount < 0L) {
            throw ObservedOutcomeInvalid()
        }
        val expectedTotal = try {
            Math.addExact(build.localCount, build.providerOnlyCount)
        } catch (_: ArithmeticException) {
            throw ObservedOutcomeInvalid()
        }
        if (expectedTotal != build.gameCount) throw ObservedOutcomeInvalid()
        if (build.phase != "published" || build.activeSlot != null) throw ObservedOutcomeInvalid()

        // 1. Check every entry, including rows outside the requested scope. The identity and choice
        // predicate uses only e, i and s. One aggregate validates it alongside the structural checks.
        val invalidRow = "(${UnifiedLibraryBrowseSql.invalid}) OR ($INVALID_ENTRY)"
        val sourceCheckSql = "SELECT " +
            "COUNT(*), " +
            "COALESCE(SUM(CASE WHEN e.origin='local' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN e.origin='provider' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(e.providerKindCount), 0), " +
            "COALESCE(SUM(CASE WHEN $invalidRow THEN 1 ELSE 0 END), 0) " +
            "FROM unified_library_entry e " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_library_birth b ON b.gameId=e.gameId " +
            "WHERE e.indexId=?"

        OdinSearchProfile.plan(db, "counts.source", sourceCheckSql)
        db.usePrepared(sourceCheckSql) { stmt ->
            stmt.bindText(1, build.indexId)
            if (!stmt.step()) throw ObservedOutcomeInvalid()
            for (i in 0 until 5) {
                if (stmt.getColumnType(i) != INTEGER) throw ObservedOutcomeInvalid()
            }
            val gameCount = stmt.getLong(0)
            val localCount = stmt.getLong(1)
            val providerOnlyCount = stmt.getLong(2)
            val providerKindCount = stmt.getLong(3)
            val invalidCount = stmt.getLong(4)

            if (gameCount < 0L || localCount < 0L || providerOnlyCount < 0L || providerKindCount < 0L || invalidCount != 0L) {
                throw ObservedOutcomeInvalid()
            }
            if (gameCount != build.gameCount || localCount != build.localCount ||
                providerOnlyCount != build.providerOnlyCount || providerKindCount != build.providerKindCount) {
                throw ObservedOutcomeInvalid()
            }
            if (stmt.step()) throw ObservedOutcomeInvalid()
        }

        // 2. Validate unified_library_kind table consistency
        val kindCheckSql = "SELECT COUNT(*), " +
            "COALESCE(SUM(CASE WHEN typeof(kind)!='text' OR length(CAST(kind AS BLOB)) NOT BETWEEN 1 AND 64 OR " +
            "kind NOT IN ('local-emulator', 'android-game', 'moonlight', 'steam', 'app-shortcut') OR " +
            "NOT (${uuid("gameId")}) THEN 1 ELSE 0 END), 0) " +
            "FROM unified_library_kind WHERE indexId=?"

        db.usePrepared(kindCheckSql) { stmt ->
            stmt.bindText(1, build.indexId)
            if (!stmt.step()) throw ObservedOutcomeInvalid()
            if (stmt.getColumnType(0) != INTEGER || stmt.getColumnType(1) != INTEGER) throw ObservedOutcomeInvalid()
            val kindCount = stmt.getLong(0)
            val badKinds = stmt.getLong(1)
            if (kindCount != build.providerKindCount || badKinds != 0L) throw ObservedOutcomeInvalid()
            if (stmt.step()) throw ObservedOutcomeInvalid()
        }

        live()
        currentCoroutineContext().ensureActive()

        // 3. Compute selected totals
        val selectedCondition = UnifiedLibraryBrowseSql.selected(scope, selector, collection)
        // A retained provider target can keep a row even when its local source is excluded.
        // Check the source again only for rows that could contribute to the respective sum.
        val countShown = "CASE WHEN (${UnifiedLibraryBrowseSql.localShown}) THEN 1 ELSE 0 END"
        val selectedSql = "SELECT " +
            "COUNT(*), " +
            "COALESCE(SUM(CASE WHEN e.origin='local' AND ${LibraryAliasAvailability.unavailable} " +
            "THEN $countShown ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN e.origin='local' AND e.platformId IS NULL THEN $countShown ELSE 0 END), 0) " +
            UnifiedLibraryBrowseSql.from +
            "WHERE e.indexId=? AND ($selectedCondition)"

        OdinSearchProfile.plan(db, "counts.selected", selectedSql)
        val totals = db.usePrepared(selectedSql) { stmt ->
            stmt.bindText(1, build.indexId)
            UnifiedLibraryBrowseSql.bind(stmt, 2, selector, collection)
            if (!stmt.step()) throw ObservedOutcomeInvalid()
            for (i in 0 until 3) {
                if (stmt.getColumnType(i) != INTEGER) throw ObservedOutcomeInvalid()
            }
            val games = stmt.getLong(0)
            val unavailable = stmt.getLong(1)
            val unresolvedLocal = stmt.getLong(2)
            if (games < 0L || unavailable < 0L || unresolvedLocal < 0L) throw ObservedOutcomeInvalid()
            if (unavailable > games || unresolvedLocal > games) throw ObservedOutcomeInvalid()
            if (stmt.step()) throw ObservedOutcomeInvalid()
            UnifiedLibraryBrowseTotals(games, unavailable, unresolvedLocal)
        }

        live()
        currentCoroutineContext().ensureActive()
        return totals
    }
}
