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
import androidx.sqlite.SQLiteStatement
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Read-only source pages for the unified Library projection (baseline 298), in the caller's one pinned store
 * transaction. One canonical UUID appears once, whether it is shown by the current local browse view, retained by a
 * provider catalog, or both; labels never take part in identity. Nothing here writes, probes a package or host,
 * infers availability or confers launch authority. Corrupt selected rows, guards and clocks are errors, never
 * absence; [UnifiedLibrarySourceRead.Changed] is only an exact valid stamp mismatch.
 */
internal object UnifiedLibrarySourceQueries {
    internal const val PAGE_SIZE = 48
    internal const val MAX_TARGETS = 128

    /** All distinct provider games, including those with a local copy. Never accept a truncated list. */
    suspend fun providerGames(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        stamp: UnifiedLibrarySourceStamp, live: () -> Unit): List<UnifiedLibrarySourceGame>? {
        val caller = currentCoroutineContext()
        // Omit the local arm only when enumerating IDs. Decode each game with its real browse head.
        val providers = ids(db, null, null, caller)
        if (providers.size > PAGE_SIZE) return null
        return providers.map { id ->
            live()
            game(db, meta, titles, stamp, id, caller)
        }
    }

    suspend fun page(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        after: UnifiedLibrarySourceCursor?): UnifiedLibrarySourceRead =
        checkNotNull(readPage(db, meta, titles, after, localContinuationOnly = false))

    /** Scan lookahead can decline a page before loading any mixed target lists or terminal drafts. */
    suspend fun readPage(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        after: UnifiedLibrarySourceCursor?, localContinuationOnly: Boolean): UnifiedLibrarySourceRead? {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val stamp = UnifiedLibrarySourceAuthority.read(db, meta, titles)
        // Every continuation is fenced by the whole stamp, including an unrelated store revision.
        if (after != null && after.stamp != stamp) return UnifiedLibrarySourceRead.Changed
        val ids = ids(db, stamp.browseId, after?.afterGameId, caller)
        if (localContinuationOnly && (after == null || ids.size <= PAGE_SIZE)) return null
        val selected = ids.take(PAGE_SIZE)
        val noTargets = noProviderTargets(db, selected)
        val batch = if (noTargets && stamp.browseId != null && selected.isNotEmpty()) {
            localPage(db, titles, stamp.browseId, selected, caller)
        } else null
        if (localContinuationOnly && batch == null) return null
        val games = batch ?: selected.map { id ->
            caller.ensureActive()
            game(db, meta, titles, stamp, id, caller, noTargets)
        }
        caller.ensureActive()
        check(UnifiedLibrarySourceAuthority.read(db, meta, titles) == stamp) { "Unified source changed in pinned read" }
        // The next page starts after the last returned game, never after the lookahead row.
        val next = if (ids.size > PAGE_SIZE) UnifiedLibrarySourceCursor(stamp, selected.last()) else null
        return UnifiedLibrarySourceRead.Page(stamp, games, next)
    }

    /**
     * The same gameId predicate as GameProviderReader, on the exact IDs in this pinned page.
     * One hit keeps every target check for the whole page, including shared local identities.
     * The lookahead is checked on its own page. No proof is carried across transactions.
     */
    private suspend fun noProviderTargets(db: PooledConnection, selected: List<UUID>): Boolean {
        if (selected.isEmpty()) return true
        require(selected.size <= PAGE_SIZE)
        val parameters = selected.joinToString(",") { "?" }
        return db.usePrepared("SELECT 1 FROM game_provider_target WHERE gameId IN ($parameters) LIMIT 1") { row ->
            selected.forEachIndexed { index, gameId -> row.bindText(index + 1, gameId.toString()) }
            !row.step()
        }
    }

    /**
     * Only after proving this exact page has no targets. Each direct local identity owns its positive
     * link independently of store_meta. Any stored birth or other identity needs the full game decoder.
     * Keep every folder, title, projection and observation check in [decodeLocal].
     */
    private suspend fun localPage(db: PooledConnection, titles: LibraryBrowseTitles, browseId: UUID,
        selected: List<UUID>, caller: CoroutineContext): List<UnifiedLibrarySourceGame>? {
        require(selected.size in 1..PAGE_SIZE)
        val parameters = selected.joinToString(",") { "?" }
        val sql = LOCAL_SELECT +
            ",CASE WHEN typeof(gi.kind)='text' AND gi.kind='local_library' AND gi.canonicalGameId IS NULL " +
            "AND typeof(gi.tombstoned)='integer' AND gi.tombstoned=0 " +
            "AND typeof(gi.linkRevision)='integer' AND gi.linkRevision>0 AND b.gameId IS NULL " +
            "THEN gi.linkRevision END" + LOCAL_FROM +
            "LEFT JOIN game_identity gi ON gi.gameId=e.gameId " +
            "LEFT JOIN game_library_birth b ON b.gameId=e.gameId " +
            "WHERE e.browseId=? AND e.gameId IN ($parameters) ORDER BY e.gameId LIMIT ${PAGE_SIZE + 1}"
        return db.usePrepared(sql) { row ->
            row.bindText(1, browseId.toString())
            selected.forEachIndexed { index, id -> row.bindText(index + 2, id.toString()) }
            val games = ArrayList<UnifiedLibrarySourceGame>(selected.size)
            for (id in selected) {
                caller.ensureActive()
                if (!row.step() || row.isNull(21)) return@usePrepared null
                val local = decodeLocal(row, titles, id) ?: return@usePrepared null
                games += UnifiedLibrarySourceGame(id, row.getLong(21), local, emptyList(), null)
            }
            check(!row.step()) { "Unified local entry duplicated" }
            games
        }
    }

    /**
     * At most [PAGE_SIZE]+1 canonical IDs from the union of the stamped browse view's shown entries and the retained
     * provider targets' games, in SQLite BINARY UUID-text order. The statement is closed before any addressed read.
     */
    private suspend fun ids(db: PooledConnection, browseId: UUID?, after: UUID?,
        caller: CoroutineContext): List<UUID> = db.usePrepared(idSql(browseId != null, after != null)) { statement ->
        var index = 1
        if (browseId != null) {
            statement.bindText(index++, browseId.toString())
            if (after != null) statement.bindText(index++, after.toString())
        }
        if (after != null) statement.bindText(index++, after.toString())
        statement.bindLong(index, (PAGE_SIZE + 1).toLong())
        val ids = ArrayList<UUID>(PAGE_SIZE + 1)
        var previous = after?.toString()
        while (statement.step()) {
            caller.ensureActive()
            check(ids.size <= PAGE_SIZE) { "Unified source page exceeded its bound" }
            check(statement.getText(0) == "text" && statement.getLong(1) == UUID_BYTES && !statement.isNull(2)) {
                "Unified source ID type/bounds corrupt"
            }
            val text = statement.getText(2)
            check(GameProviderCommands.canonicalUuid(text)) { "Unified source ID format corrupt" }
            check(previous == null || previous < text) { "Unified source IDs not ordered/unique" }
            previous = text
            ids += UUID.fromString(text)
        }
        ids
    }

    private suspend fun game(db: PooledConnection, meta: StoreMeta, titles: LibraryBrowseTitles,
        stamp: UnifiedLibrarySourceStamp, gameId: UUID, caller: CoroutineContext,
        noTargets: Boolean = false): UnifiedLibrarySourceGame {
        val link = checkNotNull(GameProviderStored.canonicalLink(db, gameId)) { "Unified source member ineligible" }
        val kind = kind(db, gameId)
        // Scanning owns local links independently of user-state/store revision; provider links use that receipt clock.
        check(link > 0 && (kind == "local_library" || link <= meta.revision)) { "Unified source link ahead of its owner clock" }
        val local = stamp.browseId?.let { local(db, titles, it, gameId) }
        caller.ensureActive()
        val targets = if (noTargets && local != null) emptyList() else targets(db, meta, stamp, gameId, link, caller)
        check(local != null || targets.isNotEmpty()) { "Unified source member has no shown or retained evidence" }
        if (kind == "provider_library") binding(db, gameId)
        // The strict decoder bounds the original milliseconds and birth revision in SQL before reading them.
        val firstSeen = ProviderLibraryStored.birth(db, gameId)?.firstSeenMillis
        check(firstSeen == null || firstSeen >= 0) { "Unified source birth invalid" }
        // Unknown first-seen stays unknown for a legacy local identity; it is never derived from scan or clock.
        check(firstSeen != null || kind == "local_library") { "Provider identity without original birth" }
        return UnifiedLibrarySourceGame(gameId, link, local, targets, firstSeen)
    }

    /** The current direct identity kind; [GameProviderStored.canonicalLink] has already validated the whole row. */
    private suspend fun kind(db: PooledConnection, gameId: UUID): String = db.usePrepared(
        "SELECT CASE WHEN typeof(kind)='text' AND length(CAST(kind AS BLOB)) BETWEEN 1 AND 64 THEN kind ELSE NULL END " +
            "FROM game_identity WHERE gameId=?") { statement ->
        statement.bindText(1, gameId.toString())
        check(statement.step() && !statement.isNull(0)) { "Unified source identity missing" }
        val kind = statement.getText(0)
        check(kind == "local_library" || kind == "provider_library") { "Unified source identity kind invalid" }
        check(!statement.step()) { "Unified source identity duplicated" }
        kind
    }

    /** A provider-born game's retained source/group binding, read by its bounded exact key, must name this game. */
    private suspend fun binding(db: PooledConnection, gameId: UUID) {
        val key = db.usePrepared(
            "SELECT CASE WHEN typeof(instanceId)='text' AND length(CAST(instanceId AS BLOB))=36 THEN instanceId " +
                "ELSE NULL END, CASE WHEN typeof(gameItemId)='text' AND length(CAST(gameItemId AS BLOB)) " +
                "BETWEEN 1 AND ${ProviderStoreLimits.MAX_ITEM_BYTES} THEN gameItemId ELSE NULL END " +
                "FROM game_provider_library_binding WHERE gameId=? ORDER BY instanceId,gameItemId LIMIT 1") { statement ->
            statement.bindText(1, gameId.toString())
            check(statement.step()) { "Provider identity has no retained binding" }
            check(!statement.isNull(0) && !statement.isNull(1)) { "Retained binding key type/bounds corrupt" }
            val instance = statement.getText(0)
            check(GameProviderCommands.canonicalUuid(instance)) { "Retained binding source format corrupt" }
            UUID.fromString(instance) to statement.getText(1)
        }
        val retained = checkNotNull(ProviderLibraryStored.binding(db, key.first, key.second)) {
            "Retained binding vanished in pinned read"
        }
        check(retained.gameId == gameId.toString()) { "Retained binding belongs to another game" }
    }

    /**
     * The stamped browse entry of [gameId] when the current folder choices show it, else null. Every column is typed
     * and measured in SQL before it is read; the derived title tuple, referenced projection entry and scan
     * observation must match exactly.
     */
    private suspend fun local(db: PooledConnection, titles: LibraryBrowseTitles, browseId: UUID,
        gameId: UUID): UnifiedLibraryLocalSource? = db.usePrepared(LOCAL_SQL) { row ->
        row.bindText(1, browseId.toString()); row.bindText(2, gameId.toString())
        if (!row.step()) return@usePrepared null
        val decoded = decodeLocal(row, titles, gameId)
        check(!row.step()) { "Unified local entry duplicated" }
        decoded
    }

    private fun decodeLocal(row: SQLiteStatement, titles: LibraryBrowseTitles, gameId: UUID): UnifiedLibraryLocalSource? {
        fun required(index: Int): String {
            check(!row.isNull(index)) { "Unified local entry type/bounds corrupt" }
            return row.getText(index)
        }
        fun optional(state: Int, value: Int): String? = when (row.getLong(state)) {
            0L -> null
            1L -> required(value)
            else -> error("Unified local entry type/bounds corrupt")
        }
        check(required(0) == gameId.toString()) { "Unified local entry belongs to another game" }
        val origin = canonical(required(1)); val generation = canonical(required(2))
        val document = required(3); val platform = optional(4, 5); val classification = required(6)
        val unavailable = row.getLong(7); val display = optional(8, 9); val titleOrigin = required(10)
        val normalized = optional(11, 12); val alpha = optional(13, 14); val unknownOrder = row.getLong(15)
        val sortKey = when (row.getLong(16)) {
            0L -> null
            1L -> { check(!row.isNull(17)) { "Unified local sort key corrupt" }; row.getBlob(17) }
            else -> error("Unified local sort key corrupt")
        }
        check(unavailable in 0..1 && unknownOrder in 0..1) { "Unified local entry numerics corrupt" }
        val known = titleOrigin == "source-label" && unknownOrder == 0L && display != null && normalized != null &&
            alpha != null && sortKey != null
        val unknown = titleOrigin == "unknown" && unknownOrder == 1L && display == null && normalized == null &&
            alpha == null && sortKey == null
        check(known || unknown) { "Unified local title tuple corrupt" }
        val derived = titles.source(display)
        check(derived.origin == titleOrigin && derived.normalized == normalized && derived.alphaGroup == alpha &&
            derived.unknownOrder == unknownOrder && (derived.sortKey?.contentEquals(sortKey ?: byteArrayOf())
                ?: (sortKey == null))) { "Unified local title tuple does not match its collation" }
        check(row.getLong(19) == 1L && row.getLong(20) == 1L) { "Unified local entry evidence missing" }
        // A stored entry the current folder choices hide is not local evidence; a retained target may still keep it.
        return when (row.getLong(18)) {
            1L -> UnifiedLibraryLocalSource(origin, generation, document, platform, classification,
                unavailable == 1L, display)
            0L -> null
            else -> error("Unified local folder predicate corrupt")
        }
    }

    /**
     * Up to [MAX_TARGETS] retained targets through the existing reader's bounded pages at the exact provider stamp. A
     * target is retained regardless of package/host state or discovery omission; a 129th is refused, never truncated.
     */
    private suspend fun targets(db: PooledConnection, meta: StoreMeta, stamp: UnifiedLibrarySourceStamp,
        gameId: UUID, link: Long, caller: CoroutineContext): List<ProviderTargetView> {
        val targets = ArrayList<ProviderTargetView>()
        var cursor: ProviderTargetCursor? = null
        var previous: UUID? = null
        do {
            caller.ensureActive()
            val read = GameProviderReader.targets(db, meta, gameId, cursor)
            check(read is ProviderTargetsRead.Ready) { "Retained targets changed in pinned read" }
            check(read.stamp == stamp.provider && read.gameId == gameId && read.currentIdentityLinkRevision == link) {
                "Retained targets stamp/identity mismatch"
            }
            check(targets.size + read.items.size <= MAX_TARGETS) { "Retained targets exceed the per-game bound" }
            for (view in read.items) {
                val id = view.target.targetId
                check(view.target.gameId == gameId) { "Retained target belongs to another game" }
                check(previous == null || previous.toString() < id.toString()) { "Retained targets not ordered/unique" }
                previous = id
                targets += view
            }
            val next = read.next
            if (next != null) check(next.stamp == stamp.provider && next.gameId == gameId &&
                next.afterTargetId == previous) { "Retained target cursor invalid" }
            cursor = next
        } while (cursor != null)
        return targets
    }

    private fun canonical(value: String): UUID {
        check(GameProviderCommands.canonicalUuid(value)) { "Unified local reference format corrupt" }
        return UUID.fromString(value)
    }

    private const val UUID_BYTES = 36L

    /** The browse reader's exact folder joins (LibraryBrowseReader.FOLDER_JOINS), so [SHOWN] means the same thing. */
    private const val FOLDER_JOINS = "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
        "LEFT JOIN library_root r ON r.rootId=g.rootId "
    private val SHOWN = LibraryFolderScopeQueries.SHOWN_ENTRY

    /**
     * Exactly [GameProviderCommands.canonicalUuid]'s accepted text: 36 ASCII bytes of lower-case hex in 8-4-4-4-12
     * groups, which is precisely what `UUID.toString()` produces and round-trips. GLOB is case-sensitive.
     */
    private val CANONICAL_UUID_GLOB = listOf(8, 4, 4, 4, 12).joinToString("-") { "[0-9a-f]".repeat(it) }

    /**
     * Only exactly typed retired identities are left out: a tombstone or a redirect to a canonical UUID. Anything else,
     * including a same-length non-canonical redirect, is kept so the strict canonical-link decoder fails on it instead
     * of the game disappearing.
     */
    private val INELIGIBLE = "(typeof(gi.tombstoned)='integer' AND gi.tombstoned=1) OR " +
        "(typeof(gi.canonicalGameId)='text' AND length(CAST(gi.canonicalGameId AS BLOB))=36 AND " +
        "gi.canonicalGameId GLOB '$CANONICAL_UUID_GLOB')"

    private fun idSql(local: Boolean, after: Boolean): String {
        val keyset = { column: String -> if (after) " AND $column>?" else "" }
        val localArm = "SELECT e.gameId AS id FROM library_browse_entry e " + FOLDER_JOINS +
            "LEFT JOIN game_identity gi ON gi.gameId=e.gameId WHERE e.browseId=? AND ($SHOWN) " +
            "AND NOT ($INELIGIBLE)" + keyset("e.gameId")
        val providerArm = "SELECT DISTINCT pt.gameId AS id FROM game_provider_target pt " +
            "LEFT JOIN game_identity gi ON gi.gameId=pt.gameId WHERE NOT ($INELIGIBLE)" + keyset("pt.gameId")
        // UNION deduplicates in BINARY order: one shared UUID is one source game, whatever its sources.
        val union = if (local) "$localArm UNION $providerArm" else providerArm
        return "SELECT typeof(u.id),length(CAST(u.id AS BLOB)),CASE WHEN typeof(u.id)='text' AND " +
            "length(CAST(u.id AS BLOB))=36 THEN u.id ELSE NULL END FROM ($union) u ORDER BY u.id LIMIT ?"
    }

    private fun text(column: String, min: Int, max: Int) = "CASE WHEN typeof($column)='text' AND " +
        "length(CAST($column AS BLOB)) BETWEEN $min AND $max THEN $column ELSE NULL END"
    private fun state(column: String, type: String, min: Int, max: Int) = "CASE WHEN $column IS NULL THEN 0 " +
        "WHEN typeof($column)='$type' AND length(CAST($column AS BLOB)) BETWEEN $min AND $max THEN 1 ELSE 2 END"
    private fun integer(column: String) =
        "CASE WHEN typeof($column)='integer' AND $column IN (0,1) THEN $column ELSE -1 END"

    private val LOCAL_SELECT = "SELECT " + listOf(
        text("e.gameId", 36, 36), text("e.originBuildId", 36, 36), text("e.sourceGenerationId", 36, 36),
        text("e.sourceDocumentId", 1, 4_096),
        state("e.platformId", "text", 1, 256), text("e.platformId", 1, 256),
        text("e.classification", 1, 64), integer("e.unavailable"),
        state("e.displayTitle", "text", 1, 4_096), text("e.displayTitle", 1, 4_096),
        text("e.titleOrigin", 1, 32),
        state("e.normalizedTitle", "text", 0, 8_192), text("e.normalizedTitle", 0, 8_192),
        state("e.alphaGroup", "text", 1, 1), text("e.alphaGroup", 1, 1),
        integer("e.unknownOrder"),
        state("e.sortKey", "blob", 1, 16_384),
        "CASE WHEN typeof(e.sortKey)='blob' AND length(e.sortKey) BETWEEN 1 AND 16384 THEN e.sortKey ELSE NULL END",
        "CASE WHEN ($SHOWN) THEN 1 ELSE 0 END",
        // The browse publisher copies these exact base-entry fields (LibraryBrowseProgress insert/readback).
        "CASE WHEN EXISTS (SELECT 1 FROM library_projection_entry p WHERE p.buildId=e.originBuildId " +
            "AND p.gameId=e.gameId AND p.generationId=e.sourceGenerationId AND p.documentId=e.sourceDocumentId " +
            "AND p.classification=e.classification AND p.platformId IS e.platformId) THEN 1 ELSE 0 END",
        "CASE WHEN EXISTS (SELECT 1 FROM scan_observation o WHERE o.generationId=e.sourceGenerationId " +
            "AND o.documentId=e.sourceDocumentId) THEN 1 ELSE 0 END",
    ).joinToString(",")
    private val LOCAL_FROM = " FROM library_browse_entry e " + FOLDER_JOINS
    private val LOCAL_SQL = LOCAL_SELECT + LOCAL_FROM + "WHERE e.browseId=? AND e.gameId=?"
}
