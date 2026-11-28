/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.room.PooledConnection
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Presentation only; an arrival row and a visible local source never grant external launch authority. */
data class RecentLibraryGame(val gameId: UUID, val title: String?, val platformId: String, val orderKnown: Boolean)

/** Bounded recency over one complete, current visible Library view. Reads never repair or publish a view. */
object LibraryRecentGames {
    private const val MAX_ITEMS = 20
    private const val TEXT = 3

    /** Latest visible retro games. Legacy missing order stays unknown; storage failures propagate. */
    suspend fun read(context: Context, limit: Int = 5): List<RecentLibraryGame> =
        read(DurableStore.open(context.applicationContext, "goldenage-retro.db"),
            Locale.getDefault().toLanguageTag(), limit)

    internal suspend fun read(store: DurableStore, localeTag: String, limit: Int): List<RecentLibraryGame> {
        require(limit in 1..MAX_ITEMS)
        val generation = store.snapshot().generation
        val titles = LibraryBrowseTitles(localeTag)
        val caller = currentCoroutineContext()
        fun live() { caller.ensureActive() }
        return store.assetTransaction { meta ->
            live(); LibraryProjectionQueries.owner(this, generation)
            val changes = LibraryProjectionQueries.totalChanges(this)
            check(GameLibraryArrivalGuards.valid(this)) { "Arrival guards unavailable" }
            validateArrivals(this)
            val pin = UnifiedLibraryViewAuthority.read(this, meta, titles) ?: return@assetTransaction emptyList()
            val totals = UnifiedLibraryBrowseCounts.read(this, pin, UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
                UnifiedLibrarySelector.All, null, ::live)
            val keys = keys(this, pin.head.indexId, limit)
            val result = keys.map { key ->
                live()
                val id = UUID.fromString(key.first)
                check(id.toString() == key.first) { "Noncanonical recent game" }
                val entry = checkNotNull(UnifiedLibraryQueries.entry(this,
                    UUID.fromString(pin.head.indexId), id, titles))
                check(UnifiedLibraryGameAdmission.canonicalLink(this, id) == entry.identityLinkRevision)
                check(UnifiedLibraryGameAdmission.published(this, meta, id))
                check(entry.origin == "local" && entry.unavailable == 0L)
                RecentLibraryGame(id, entry.displayTitle, checkNotNull(entry.platformId), key.second)
            }
            live(); UnifiedLibraryViewAuthority.verify(this, meta, titles, pin)
            check(UnifiedLibraryBrowseCounts.read(this, pin, UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
                UnifiedLibrarySelector.All, null, ::live) == totals)
            check(GameLibraryArrivalGuards.valid(this)) { "Arrival guards changed" }
            check(LibraryProjectionQueries.totalChanges(this) == changes) { "Recent read mutated storage" }
            result
        }
    }

    private suspend fun validateArrivals(db: PooledConnection) {
        val epoch = checkNotNull(ProjectionEvidenceEpoch.current(db)) { "Arrival clock unavailable" }
        db.usePrepared("SELECT 1 FROM game_library_arrival WHERE typeof(gameId)!='text' OR " +
            "length(CAST(gameId AS BLOB))!=36 OR typeof(firstArrivalEpoch)!='integer' OR " +
            "firstArrivalEpoch<=0 OR firstArrivalEpoch>? LIMIT 1") {
            it.bindLong(1, epoch); check(!it.step()) { "Invalid arrival metadata" }
        }
    }

    private suspend fun keys(db: PooledConnection, indexId: String, limit: Int): List<Pair<String, Boolean>> {
        val member = UnifiedLibraryBrowseSql.selected(UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
            UnifiedLibrarySelector.All, null)
        val sql = "WITH ranked AS (SELECT e.gameId,e.unknownOrder,e.sortKey," +
            "CASE WHEN $LEGACY_ANY THEN NULL ELSE $EARLIEST END AS arrival," +
            "CASE WHEN $LEGACY_LOCAL THEN 1 ELSE 0 END AS legacyLocal," +
            "$PROVIDER_TIME AS providerTime" + UnifiedLibraryBrowseSql.from +
            "WHERE e.indexId=? AND ($member) AND e.origin='local' AND e.platformId IS NOT NULL " +
            "AND e.unavailable=0) " +
            "SELECT gameId,CASE WHEN arrival IS NOT NULL OR (legacyLocal=0 AND providerTime IS NOT NULL) " +
            "THEN 1 ELSE 0 END AS known FROM ranked ORDER BY " +
            "CASE WHEN arrival IS NOT NULL THEN 0 WHEN legacyLocal=0 AND providerTime IS NOT NULL THEN 1 ELSE 2 END," +
            "arrival DESC,CASE WHEN legacyLocal=0 THEN providerTime ELSE NULL END DESC," +
            "unknownOrder,sortKey,gameId LIMIT ?"
        return db.usePrepared(sql) { statement ->
            statement.bindText(1, indexId); statement.bindLong(2, limit.toLong())
            buildList {
                while (statement.step()) {
                    check(size < limit && statement.getColumnType(0) == TEXT && statement.getColumnType(1) == 1)
                    val known = statement.getLong(1); check(known in 0..1)
                    add(statement.getText(0) to (known == 1L))
                }
            }
        }
    }

    private const val ALIASES = "(ai.gameId=e.gameId OR ai.canonicalGameId=e.gameId) " +
        "AND ai.kind IN ('local_library','provider_library')"
    private const val LEGACY_ANY = "EXISTS (SELECT 1 FROM game_identity ai LEFT JOIN game_library_arrival a " +
        "ON a.gameId=ai.gameId WHERE $ALIASES AND a.gameId IS NULL)"
    private const val LEGACY_LOCAL = "EXISTS (SELECT 1 FROM game_identity ai LEFT JOIN game_library_arrival a " +
        "ON a.gameId=ai.gameId WHERE $ALIASES AND ai.kind='local_library' AND a.gameId IS NULL)"
    private const val EARLIEST = "(SELECT MIN(a.firstArrivalEpoch) FROM game_library_arrival a " +
        "JOIN game_identity ai ON ai.gameId=a.gameId WHERE $ALIASES)"
    private const val PROVIDER_TIME = "(SELECT MIN(b.firstSeenMillis) FROM game_library_birth b " +
        "JOIN game_identity ai ON ai.gameId=b.gameId WHERE $ALIASES)"
}
