/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteStatement

/** One fixed SQL scope for pages, alphabet seek, counts and groups; no excluded-ID allocation (301). */
internal object UnifiedLibraryBrowseSql {
    // Current local membership is independent of the historical presentation origin. Retained provider targets
    // keep a game when its local root is removed; remote discovery omission does not delete a target.
    val tables = "unified_library_entry e " +
        "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
        "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
        "LEFT JOIN library_browse_entry le ON le.gameId=e.gameId AND le.browseId=" +
        "(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library') " +
        "LEFT JOIN scan_generation g ON g.generationId=le.sourceGenerationId " +
        "LEFT JOIN library_root r ON r.rootId=g.rootId "
    val from = " FROM $tables"
    // No copy shown once keeps a removed or unticked original shown in 1.33.0.0 (baseline 622 off, 2026-11-25).
    val localShown = "(le.gameId IS NOT NULL AND (r.availability IS NULL OR r.availability<>'removed') " +
        "AND CASE WHEN EXISTS (SELECT 1 FROM library_root_include) THEN " +
        "le.gameId NOT IN (${LibraryFolderScopeQueries.UNTICKED_GAMES}) ELSE 1 END) " +
        "AND NOT (${LibraryPendingSources1202.localEntry})"
    const val RETAINED = "EXISTS (SELECT 1 FROM game_provider_target t WHERE t.gameId=e.gameId)"
    val member = "i.gameId IS NOT NULL AND i.kind IN ('local_library','provider_library') AND " +
        "i.canonicalGameId IS NULL AND i.tombstoned=0 AND i.linkRevision=e.identityLinkRevision AND " +
        "(($localShown) OR ($RETAINED))"
    private const val NOT_HIDDEN = "(s.hidden IS NULL OR s.hidden=0)"

    /** No unresolved/known-unavailable classification is inferred from a provider's null ROM fields. */
    fun choice(scope: UnifiedLibraryChoiceScope): String = when (scope) {
        UnifiedLibraryChoiceScope.SOURCE_ALL -> "1=1"
        UnifiedLibraryChoiceScope.LIBRARY_VISIBLE -> NOT_HIDDEN
        UnifiedLibraryChoiceScope.FAVORITES -> "s.favorite=1"
        UnifiedLibraryChoiceScope.FAVORITES_VISIBLE -> "s.favorite=1 AND $NOT_HIDDEN"
        UnifiedLibraryChoiceScope.HIDDEN -> "s.hidden=1"
        UnifiedLibraryChoiceScope.UNAVAILABLE -> "$NOT_HIDDEN AND e.origin='local' AND ($localShown) " +
            "AND ${LibraryAliasAvailability.unavailable}"
        UnifiedLibraryChoiceScope.UNRESOLVED -> "$NOT_HIDDEN AND e.origin='local' AND ($localShown) AND e.platformId IS NULL"
    }

    fun selection(selector: UnifiedLibrarySelector): String = when (selector) {
        UnifiedLibrarySelector.All -> "1=1"
        is UnifiedLibrarySelector.RetroPlatform -> "e.origin='local' AND ($localShown) AND e.platformId=?"
        UnifiedLibrarySelector.UnresolvedLocal -> "e.origin='local' AND ($localShown) AND e.platformId IS NULL"
        is UnifiedLibrarySelector.ProviderKind -> "EXISTS (SELECT 1 FROM unified_library_kind k " +
            "WHERE k.indexId=e.indexId AND k.gameId=e.gameId AND k.kind=?)"
    }

    /** Caller binds indexId first. Every occurrence must bind selector then collection, in this order. */
    fun selected(scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector,
        collection: LibraryCollectionSelector?): String = "($member) AND (${choice(scope)}) AND " +
        "(${selection(selector)}) AND (${LibraryCollectionScopeQueries.predicate(collection)})"

    fun bind(statement: SQLiteStatement, start: Int, selector: UnifiedLibrarySelector,
        collection: LibraryCollectionSelector?): Int {
        var next = start
        when (selector) {
            is UnifiedLibrarySelector.RetroPlatform -> statement.bindText(next++, selector.platformId)
            is UnifiedLibrarySelector.ProviderKind -> statement.bindText(next++, selector.kind.wire)
            else -> Unit
        }
        return LibraryCollectionScopeQueries.bind(statement, next, collection)
    }

    /** Damaged choices/canonical links are corruption, not absent choices. Superseded valid identities exclude. */
    val invalid = "i.gameId IS NULL OR typeof(i.linkRevision)!='integer' OR i.linkRevision<=0 OR " +
        "typeof(i.kind)!='text' OR typeof(i.tombstoned)!='integer' OR i.tombstoned NOT IN (0,1) OR " +
        "(s.gameId IS NOT NULL AND (s.gameId!=e.gameId OR i.kind NOT IN ('local_library','provider_library') OR " +
        "i.canonicalGameId IS NOT NULL OR i.tombstoned!=0 OR " +
        "typeof(s.identityLinkRevision)!='integer' OR s.identityLinkRevision!=i.linkRevision OR " +
        "typeof(s.favoriteRevision)!='integer' OR s.favoriteRevision<0 OR " +
        "typeof(s.hiddenRevision)!='integer' OR s.hiddenRevision<0 OR " +
        "typeof(s.stateRevision)!='integer' OR s.stateRevision<=0 OR " +
        "s.favoriteRevision>s.stateRevision OR s.hiddenRevision>s.stateRevision OR " +
        "(s.favorite IS NOT NULL AND (typeof(s.favorite)!='integer' OR s.favorite NOT IN (0,1))) OR " +
        "(s.hidden IS NOT NULL AND (typeof(s.hidden)!='integer' OR s.hidden NOT IN (0,1)))))"
}
