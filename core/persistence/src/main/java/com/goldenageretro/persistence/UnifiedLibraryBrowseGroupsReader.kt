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
import com.goldenageretro.persistence.providers.GameProviderKind
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Exact aggregate group reader over the unified complete head (baseline 301).
 * Executes only in caller's pinned transaction; never opens store, changes pin, or swallows errors.
 */
internal object UnifiedLibraryBrowseGroupsReader {

    private const val INTEGER = 1
    private const val MAX_GROUPS = 512
    private val REGISTERED_PROVIDER_KINDS = setOf("local-emulator", "android-game", "moonlight", "steam", "app-shortcut")

    suspend fun read(
        db: PooledConnection,
        pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope,
        selector: UnifiedLibrarySelector,
        collection: LibraryCollectionSelector?,
        live: () -> Unit
    ): UnifiedLibraryBrowseGroups {
        currentCoroutineContext().ensureActive()
        live()

        // 1. Totals must equal Counts.read's exact result; source structural integrity validated first
        val totals = UnifiedLibraryBrowseCounts.read(db, pin, scope, selector, collection, live)

        val groups = ArrayList<UnifiedLibraryBrowseGroup>()
        val selectedCondition = UnifiedLibraryBrowseSql.selected(scope, selector, collection)

        // 2. Query retro platform groups and UnresolvedLocal
        val platformSql = "SELECT " +
            "typeof(e.platformId), " +
            "length(CAST(e.platformId AS BLOB)), " +
            "CASE WHEN typeof(e.platformId)='text' AND length(CAST(e.platformId AS BLOB)) BETWEEN 1 AND 256 THEN e.platformId ELSE NULL END, " +
            "COUNT(*), " +
            "COALESCE(SUM(CASE WHEN ${LibraryAliasAvailability.unavailable} THEN 1 ELSE 0 END), 0) " +
            UnifiedLibraryBrowseSql.from +
            "WHERE e.indexId=? AND e.origin='local' AND (${UnifiedLibraryBrowseSql.localShown}) AND ($selectedCondition) " +
            "GROUP BY e.platformId " +
            "LIMIT ${MAX_GROUPS + 1}"

        val platformKeys = HashSet<String?>()
        db.usePrepared(platformSql) { stmt ->
            stmt.bindText(1, pin.build.indexId)
            UnifiedLibraryBrowseSql.bind(stmt, 2, selector, collection)
            while (stmt.step()) {
                live()
                val typeCol = stmt.getText(0)
                val platformId: String? = when (typeCol) {
                    "null" -> {
                        if (!stmt.isNull(1) || !stmt.isNull(2)) throw ObservedOutcomeInvalid()
                        null
                    }
                    "text" -> {
                        if (stmt.getColumnType(1) != INTEGER) throw ObservedOutcomeInvalid()
                        val len = stmt.getLong(1)
                        if (len !in 1..256L || stmt.isNull(2)) throw ObservedOutcomeInvalid()
                        val text = stmt.getText(2)
                        if (text.isEmpty() || text.any { it.isISOControl() } || text.toByteArray(Charsets.UTF_8).size.toLong() != len) {
                            throw ObservedOutcomeInvalid()
                        }
                        text
                    }
                    else -> throw ObservedOutcomeInvalid()
                }

                if (!platformKeys.add(platformId)) throw ObservedOutcomeInvalid()
                if (stmt.getColumnType(3) != INTEGER || stmt.getColumnType(4) != INTEGER) throw ObservedOutcomeInvalid()
                val games = stmt.getLong(3)
                val unavailable = stmt.getLong(4)
                if (games <= 0L || unavailable < 0L || unavailable > games) throw ObservedOutcomeInvalid()

                val groupSelector = if (platformId != null) {
                    UnifiedLibrarySelector.RetroPlatform(platformId)
                } else {
                    UnifiedLibrarySelector.UnresolvedLocal
                }
                groups.add(UnifiedLibraryBrowseGroup(groupSelector, games, unavailable))
                if (groups.size > MAX_GROUPS) throw ObservedOutcomeInvalid()
            }
        }

        live()
        currentCoroutineContext().ensureActive()

        // 3. Query registered provider-kind groups
        val providerSql = "SELECT " +
            "typeof(k.kind), " +
            "length(CAST(k.kind AS BLOB)), " +
            "CASE WHEN typeof(k.kind)='text' AND length(CAST(k.kind AS BLOB)) BETWEEN 1 AND 64 THEN k.kind ELSE NULL END, " +
            "COUNT(*), " +
            "COALESCE(SUM(CASE WHEN e.origin='local' AND (${UnifiedLibraryBrowseSql.localShown}) " +
            "AND ${LibraryAliasAvailability.unavailable} THEN 1 ELSE 0 END), 0) " +
            "FROM unified_library_kind k " +
            "JOIN unified_library_entry e ON e.indexId=k.indexId AND e.gameId=k.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN library_browse_entry le ON le.gameId=e.gameId AND le.browseId=(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library') " +
            "LEFT JOIN scan_generation g ON g.generationId=le.sourceGenerationId " +
            "LEFT JOIN library_root r ON r.rootId=g.rootId " +
            "WHERE k.indexId=? AND ($selectedCondition) " +
            "GROUP BY k.kind " +
            "LIMIT ${MAX_GROUPS + 1}"

        val providerKinds = HashSet<String>()
        db.usePrepared(providerSql) { stmt ->
            stmt.bindText(1, pin.build.indexId)
            UnifiedLibraryBrowseSql.bind(stmt, 2, selector, collection)
            while (stmt.step()) {
                live()
                if (stmt.getText(0) != "text" || stmt.getColumnType(1) != INTEGER || stmt.isNull(2)) {
                    throw ObservedOutcomeInvalid()
                }
                val len = stmt.getLong(1)
                if (len !in 1..64L) throw ObservedOutcomeInvalid()
                val kindWire = stmt.getText(2)
                if (kindWire !in REGISTERED_PROVIDER_KINDS || kindWire.toByteArray(Charsets.UTF_8).size.toLong() != len) {
                    throw ObservedOutcomeInvalid()
                }
                if (!providerKinds.add(kindWire)) throw ObservedOutcomeInvalid()
                if (stmt.getColumnType(3) != INTEGER || stmt.getColumnType(4) != INTEGER) throw ObservedOutcomeInvalid()
                val games = stmt.getLong(3)
                val unavailable = stmt.getLong(4)
                if (games <= 0L || unavailable < 0L || unavailable > games) throw ObservedOutcomeInvalid()

                val groupSelector = UnifiedLibrarySelector.ProviderKind(GameProviderKind(kindWire))
                groups.add(UnifiedLibraryBrowseGroup(groupSelector, games, unavailable))
                if (groups.size > MAX_GROUPS) throw ObservedOutcomeInvalid()
            }
        }

        if (groups.size > MAX_GROUPS) throw ObservedOutcomeInvalid()

        // 4. Deterministic sorting: games DESC, then category (RetroPlatform=1, ProviderKind=2, UnresolvedLocal=3),
        //    then exact wire unsigned BINARY within category.
        val sortedGroups = groups.sortedWith { a, b ->
            val gamesCmp = b.games.compareTo(a.games)
            if (gamesCmp != 0) return@sortedWith gamesCmp

            val catA = category(a.selector)
            val catB = category(b.selector)
            val catCmp = catA.compareTo(catB)
            if (catCmp != 0) return@sortedWith catCmp

            when (a.selector) {
                is UnifiedLibrarySelector.RetroPlatform -> {
                    val pA = a.selector.platformId
                    val pB = (b.selector as UnifiedLibrarySelector.RetroPlatform).platformId
                    compareUnsignedBinary(pA, pB)
                }
                is UnifiedLibrarySelector.ProviderKind -> {
                    val kA = a.selector.kind.wire
                    val kB = (b.selector as UnifiedLibrarySelector.ProviderKind).kind.wire
                    compareUnsignedBinary(kA, kB)
                }
                UnifiedLibrarySelector.UnresolvedLocal -> 0
                UnifiedLibrarySelector.All -> 0
            }
        }

        live()
        currentCoroutineContext().ensureActive()
        return UnifiedLibraryBrowseGroups(totals, sortedGroups)
    }

    private fun category(selector: UnifiedLibrarySelector): Int = when (selector) {
        UnifiedLibrarySelector.All -> 0
        is UnifiedLibrarySelector.RetroPlatform -> 1
        is UnifiedLibrarySelector.ProviderKind -> 2
        UnifiedLibrarySelector.UnresolvedLocal -> 3
    }

    private fun compareUnsignedBinary(s1: String, s2: String): Int {
        val b1 = s1.toByteArray(Charsets.UTF_8)
        val b2 = s2.toByteArray(Charsets.UTF_8)
        val minLen = minOf(b1.size, b2.size)
        for (i in 0 until minLen) {
            val u1 = b1[i].toInt() and 0xFF
            val u2 = b2[i].toInt() and 0xFF
            if (u1 != u2) return u1.compareTo(u2)
        }
        return b1.size.compareTo(b2.size)
    }
}
