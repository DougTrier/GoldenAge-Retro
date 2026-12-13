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

/** A semantic/resource refusal is distinct from a runner/database exception. */
internal class LibraryCaptureRejected(val reason: LibraryCaptureFailure) : RuntimeException()

/** Runs only inside the capture owner's single fixed reader transaction, never through the live paged catalog. */
internal object LibraryCaptureEnumeration {
    const val PAGE_SIZE = 200L
    data class Frame(val targets: List<LibraryCapturedTarget>, val visited: Long, val afterGameId: UUID?,
        val complete: Boolean)
    private data class Candidate(val target: LibraryCapturedTarget, val title: String?, val platform: String?,
        val hidden: Boolean)

    suspend fun read(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand, live: () -> Unit,
        send: suspend (Frame) -> Unit) {
        live()
        if (command.unified != null) {
            unified(db, meta, command, live, send)
            return
        }

        command.query.genres?.let { if (LibraryUserGenreAuthority.read(db, meta) != it) changed() }
        // 438: the exact effective authority, read only on this same fixed reader; it never initializes markers.
        command.query.effectiveGenres?.let { if (LibraryEffectiveGenreAuthorities.read(db, meta) != it) changed() }

        val proof = command.query.collection
        if (proof != null) {
            val expectedProof = command.displayed.collection
            if (expectedProof == null) changed()
            try {
                LibraryCollectionScopeQueries.verify(db, meta, expectedProof)
            } catch (_: LibraryCollectionScopeQueries.Changed) {
                changed()
            } catch (_: LibraryCollectionScopeQueries.Invalid) {
                invalid()
            } catch (_: LibraryCollectionScopeQueries.Unavailable) {
                throw LibraryCaptureRejected(LibraryCaptureFailure.Unavailable)
            }
        }

        if (meta.generation != command.expected.generation.toString() || meta.epoch != command.expected.epoch ||
            LibrarySelectionRows.snapshot(db, meta, command.expected.context) != command.expected) changed()
        val change = (LibraryChangeStamps.read(db, meta) as? LibraryChangeRead.Current)?.stamp ?: changed()
        if (change.against(command.displayed.change) == LibraryChange.Changed) changed()
        val head = LibraryBrowseQueries.head(db) ?: changed()
        val browseId = canonical(head.browseId)
        val build = LibraryBrowseQueries.read(db, browseId) ?: invalid()
        val source = LibraryProjectionQueries.read(db, canonical(build.sourceBuildId)) ?: invalid()
        val counts = LibraryProjectionCounts.read(db, source.buildId, "all") ?: invalid()
        val authority = (LibraryScopeAuthorities.read(db, command.expected.generation)
            as? LibraryScopeAuthorities.Read.Current)?.authority ?: invalid()
        if (build.ownerGeneration != meta.generation || build.phase != "published" || build.activeSlot != null ||
            source.ownerGeneration != meta.generation || source.phase != "published" ||
            command.mode == LibraryCaptureMode.AllMatches && source.completeScope != 1L ||
            build.sourceHeadRevision != LibraryProjectionQueries.sum(source.priorHeadRevision, 1) ||
            build.scannedCount != source.entryCount || build.visibleCount != counts.entryCount ||
            build.unavailableCount != counts.unavailableCount || build.unclassifiedCount != counts.unclassifiedCount ||
            authority.browseId != browseId || authority.browseHeadRevision != head.revision) invalid()
        if (build.localeTag != command.query.localeTag || build.sortVersion != command.query.collationVersion ||
            build.normalizerVersion != 1L || command.displayed.summary.browseId != browseId ||
            command.displayed.summary.sourceBuildId.toString() != build.sourceBuildId ||
            command.displayed.summary.userStateEpoch != change.gameState ||
            command.displayed.summary.completeScope != (source.completeScope == 1L)) changed()
        val groups = LibraryPlatformGroups.read(db, head.browseId, command.query.scope, command.query.filter, live, command.query.collection)
        val totals = groups.totals
        if (totals.source != build.visibleCount || totals.unavailable != build.unavailableCount ||
            totals.unclassified != build.unclassifiedCount) invalid()
        val shown = command.displayed.summary
        if (totals.selected != shown.visibleCount || totals.selectedUnavailable != shown.unavailableCount ||
            totals.selectedUnclassified != shown.unclassifiedCount) changed()
        val expectedVisited = if (command.mode == LibraryCaptureMode.Selected) command.expected.selectedCount
            else totals.selected
        var after: UUID? = null
        var visited = 0L
        while (true) {
            live()
            val candidates = if (command.mode == LibraryCaptureMode.Selected)
                selected(db, meta, command, head.browseId, after, live)
                else all(db, command, head.browseId, after, live)
            if (candidates.isEmpty()) break
            var previous = after?.toString()
            candidates.forEach { candidate ->
                val id = candidate.target.gameId.toString()
                if (previous != null && id <= previous) invalid()
                previous = id
            }
            visited = Math.addExact(visited, candidates.size.toLong())
            if (visited > expectedVisited) invalid()
            after = candidates.last().target.gameId
            val targets = if (command.mode == LibraryCaptureMode.Selected) candidates.map { it.target }
                else matches(db, meta, command.query, candidates, live)
            live()
            send(Frame(targets, visited, after, complete = false))
        }
        if (visited != expectedVisited) invalid()
        live()
        send(Frame(emptyList(), visited, after, complete = true))
    }

    /** The complete unified selection is pinned once; page candidates, not filtered targets, own the cursor. */
    private suspend fun unified(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        live: () -> Unit, send: suspend (Frame) -> Unit) {
        val shown = checkNotNull(command.unified)
        val pin = LibraryUnifiedCapture.verify(db, meta, command, ownedWrites = 1)
        if (LibrarySelectionRows.snapshot(db, meta, command.expected.context) != command.expected) changed()
        command.query.genres?.let { if (LibraryUserGenreAuthority.read(db, meta) != it) changed() }
        command.query.effectiveGenres?.let { if (LibraryEffectiveGenreAuthorities.read(db, meta) != it) changed() }
        val selector = UnifiedLibraryPresentation.selector(shown.selection)
        val scope = UnifiedLibraryPresentation.scope(shown.scope)
        val totals = UnifiedLibraryBrowseCounts.read(db, pin, scope, selector, command.query.collection, live)
        if (UnifiedLibraryPresentation.totals(totals) != shown.totals) changed()
        val expectedVisited = if (command.mode == LibraryCaptureMode.Selected) command.expected.selectedCount else totals.games
        val previews = LibraryUnifiedCapture.pinnedPreviews(db, meta, pin)
        var after: UUID? = null
        var visited = 0L
        while (true) {
            live()
            val claims = LibraryUnifiedCapture.claims(db, command, pin, after)
            if (claims.isEmpty()) break
            previews.prepare(claims.map { it.first })
            val candidates = claims.map { (id, link) ->
                live()
                val preview = if (LibraryUnifiedCapture.member(db, command.query.collection, id, link))
                    previews.read(id, link) else null
                if (command.mode == LibraryCaptureMode.AllMatches && preview == null) invalid()
                Candidate(LibraryCapturedTarget(id, link, preview != null, preview?.favorite,
                    preview?.favoriteRevision ?: 0), preview?.title, preview?.platformId, preview?.hidden == true)
            }
            var previous = after?.toString()
            candidates.forEach { candidate ->
                val id = candidate.target.gameId.toString()
                if (previous != null && id <= previous) invalid()
                previous = id
            }
            visited = Math.addExact(visited, candidates.size.toLong())
            if (visited > expectedVisited) invalid()
            after = candidates.last().target.gameId
            val targets = unifiedTargets(db, meta, command, candidates, live)
            send(Frame(targets, visited, after, complete = false))
        }
        if (visited != expectedVisited) invalid()
        previews.verify()
        live(); send(Frame(emptyList(), visited, after, complete = true))
    }

    private suspend fun unifiedTargets(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        candidates: List<Candidate>, live: () -> Unit): List<LibraryCapturedTarget> {
        val displayed = command.matches
        if (displayed == null) {
            return if (command.mode == LibraryCaptureMode.Selected) candidates.map { it.target }
                else matches(db, meta, command.query, candidates, live)
        }
        // The preview already applied the shared resolver, including current offline genre evidence. Read the
        // pinned candidate's exact identity and link here. Never substitute a DB-only genre result.
        return buildList {
            for (candidate in candidates) {
                live()
                val target = candidate.target
                val link = displayed[target.gameId]
                val matchesSearch = target.eligibleAtCapture && command.query.matchesPreview(
                    target.gameId, candidate.title, candidate.platform, candidate.hidden)
                if ((command.query.effectiveGenres == null || command.query.categoryTitleFallback) &&
                    matchesSearch != (link != null)
                ) changed()
                if (link == null) {
                    if (command.mode == LibraryCaptureMode.Selected) changed()
                    continue
                }
                if (link != target.identityLinkRevision || !matchesSearch) changed()
                add(target)
            }
        }
    }

    private suspend fun matches(db: PooledConnection, meta: StoreMeta, query: LibraryGameQuery,
        candidates: List<Candidate>, live: () -> Unit): List<LibraryCapturedTarget> {
        query.effectiveGenres?.let { return effectiveMatches(db, meta, query, it, candidates, live) }
        if (query.genres == null) return candidates.filter {
            query.matches(it.target.gameId, it.title, it.platform, it.hidden)
        }.map { it.target }
        val targets = ArrayList<LibraryCapturedTarget>()
        for (page in candidates.chunked(UserGenreSearch.MAX_GAMES)) {
            live()
            val lookups = page.map { UserGenreLookup(it.target.gameId, it.target.identityLinkRevision) }
            val batch = UserGenreSearch.batch(db, lookups)
                as? UserGenreBatch.Ready ?: invalid()
            for (candidate in page) {
                val genres = batch.genres[candidate.target.gameId] ?: invalid()
                if (query.matches(candidate.target.gameId, candidate.title, candidate.platform,
                        candidate.hidden, genres))
                    targets += candidate.target
            }
        }
        return targets
    }

    /**
     * Query4 membership (438): 436's same-connection effective reader in batches of at most
     * [EffectiveGenreSearch.MAX_GAMES], checked against the query's exact authority on this fixed reader. Each batch
     * must cover exactly its page. Unknown (None) and a Resolved deliberate empty set both match no genre. A changed
     * authority is Changed; malformed, invalid or uncovered results are Invalid; nothing becomes an empty success.
     */
    private suspend fun effectiveMatches(db: PooledConnection, meta: StoreMeta, query: LibraryGameQuery,
        authority: LibraryEffectiveGenreAuthority, candidates: List<Candidate>,
        live: () -> Unit): List<LibraryCapturedTarget> {
        val targets = ArrayList<LibraryCapturedTarget>()
        for (page in candidates.chunked(EffectiveGenreSearch.MAX_GAMES)) {
            live()
            val lookups = page.map { UserGenreLookup(it.target.gameId, it.target.identityLinkRevision) }
            val batch = when (val read = EffectiveGenreSearch.batch(db, meta, authority, lookups)) {
                is EffectiveGenreBatch.Ready -> read
                EffectiveGenreBatch.Changed -> changed()
                EffectiveGenreBatch.Malformed, EffectiveGenreBatch.Invalid -> invalid()
            }
            if (batch.resolutions.keys != lookups.map { it.gameId }.toSet()) invalid()
            for (candidate in page) {
                val genres = when (val resolution = batch.resolutions[candidate.target.gameId]) {
                    is GenreProvenance.Resolution.Resolved -> resolution.genreIds
                    GenreProvenance.Resolution.None -> emptySet()
                    is GenreProvenance.Resolution.Unavailable, null -> invalid()
                }
                if (query.matches(candidate.target.gameId, candidate.title, candidate.platform, candidate.hidden, genres))
                    targets += candidate.target
            }
        }
        return targets
    }

    private const val FROM = " FROM library_browse_entry e " +
        "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
        "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
        "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
        "LEFT JOIN library_root r ON r.rootId=g.rootId "

    private suspend fun all(db: PooledConnection, command: LibraryCaptureCommand, browseId: String,
        after: UUID?, live: () -> Unit): List<Candidate> {
        val filter = command.query.filter
        val platform = when {
            filter == null -> "1=1"
            filter.platformId == null -> "e.platformId IS NULL"
            else -> "e.platformId=?"
        }
        val collectionPred = LibraryCollectionScopeQueries.predicate(command.query.collection)
        val bad = "(${LibraryBrowseFilteredCounts.invalidPredicate()}) OR " +
            "typeof(i.kind)!='text' OR i.kind!='local_library' OR i.canonicalGameId IS NOT NULL OR i.tombstoned!=0 OR " +
            "${badText("e.gameId", 36, nullable = false)} OR " +
            "${badText("e.displayTitle", 4096, nullable = true)} OR ${badText("e.platformId", 256, nullable = true)}"
        val sql = "SELECT ${bounded("e.gameId", 36)},i.linkRevision,COALESCE(s.favoriteRevision,0),s.favorite," +
            "${bounded("e.displayTitle", 4096)},${bounded("e.platformId", 256)},s.hidden," +
            "CASE WHEN $bad THEN 1 ELSE 0 END" + FROM +
            "WHERE e.browseId=? " + (if (after == null) "" else "AND e.gameId>? ") +
            "AND (${LibraryFolderScopeQueries.SHOWN_ENTRY}) AND (${LibraryBrowseFilteredCounts.predicate(command.query.scope)}) " +
            "AND ($platform) AND ($collectionPred) ORDER BY e.gameId LIMIT $PAGE_SIZE"
        return db.usePrepared(sql) { row ->
            var argument = 1
            row.bindText(argument++, browseId)
            if (after != null) row.bindText(argument++, after.toString())
            if (filter?.platformId != null) row.bindText(argument++, filter.platformId)
            LibraryCollectionScopeQueries.bind(row, argument, command.query.collection)
            buildList {
                while (row.step()) {
                    live()
                    if (number(row, 7) != 0L) invalid()
                    val id = canonical(text(row, 0))
                    val link = number(row, 1).also { if (it <= 0) invalid() }
                    val revision = number(row, 2)
                    val favorite = boolean(row, 3)
                    add(Candidate(LibraryCapturedTarget(id, link, true, favorite, revision),
                        optionalText(row, 4), optionalText(row, 5), boolean(row, 6) == true))
                }
            }
        }
    }

    private const val BAD_STATE = "s.gameId IS NOT NULL AND (" +
        "typeof(s.identityLinkRevision)!='integer' OR s.identityLinkRevision<=0 OR " +
        "typeof(s.favoriteRevision)!='integer' OR s.favoriteRevision<0 OR " +
        "typeof(s.hiddenRevision)!='integer' OR s.hiddenRevision<0 OR " +
        "typeof(s.stateRevision)!='integer' OR s.stateRevision<=0 OR " +
        "s.favoriteRevision>s.stateRevision OR s.hiddenRevision>s.stateRevision OR " +
        "(s.favorite IS NOT NULL AND (typeof(s.favorite)!='integer' OR s.favorite NOT IN (0,1))) OR " +
        "(s.hidden IS NOT NULL AND (typeof(s.hidden)!='integer' OR s.hidden NOT IN (0,1))))"

    private suspend fun selected(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        browseId: String, after: UUID?, live: () -> Unit): List<Candidate> {
        val collectionPred = LibraryCollectionScopeQueries.predicate(command.query.collection)
        val eligible = "i.gameId IS NOT NULL AND i.kind='local_library' AND i.canonicalGameId IS NULL AND " +
            "i.tombstoned=0 AND i.linkRevision=t.identityLinkRevision AND " +
            "(s.gameId IS NULL OR s.identityLinkRevision=t.identityLinkRevision) AND EXISTS(" +
            "SELECT 1 FROM library_browse_entry e WHERE e.browseId=? AND e.gameId=t.gameId AND ($collectionPred))"
        val badIdentity = "i.gameId IS NOT NULL AND (typeof(i.kind)!='text' OR length(CAST(i.kind AS BLOB)) NOT BETWEEN 1 AND 64 " +
            "OR typeof(i.linkRevision)!='integer' OR i.linkRevision<=0 OR typeof(i.tombstoned)!='integer' " +
            "OR i.tombstoned NOT IN (0,1) OR (i.canonicalGameId IS NOT NULL AND " +
            "(${badText("i.canonicalGameId", 36, nullable = false)} OR length(CAST(i.canonicalGameId AS BLOB))!=36)))"
        val bad = "${badText("t.gameId", 36, nullable = false)} OR typeof(t.identityLinkRevision)!='integer' " +
            "OR t.identityLinkRevision<=0 OR ($badIdentity) OR ($BAD_STATE)"
        // Bound/validate the original target even if its identity no longer exists. A relink never substitutes i's ID.
        val sql = "SELECT ${bounded("t.gameId", 36)},t.identityLinkRevision," +
            "CASE WHEN $eligible THEN 1 ELSE 0 END," +
            "CASE WHEN $eligible THEN s.favorite ELSE NULL END," +
            "CASE WHEN $eligible THEN COALESCE(s.favoriteRevision,0) ELSE 0 END," +
            "CASE WHEN $bad THEN 1 ELSE 0 END FROM library_selection_target t " +
            "LEFT JOIN game_identity i ON i.gameId=t.gameId LEFT JOIN library_game_state s ON s.gameId=t.gameId " +
            "WHERE t.contextId=? " + (if (after == null) "" else "AND t.gameId>? ") +
            "ORDER BY t.gameId LIMIT $PAGE_SIZE"
        check(meta.generation == command.expected.generation.toString())
        return db.usePrepared(sql) { row ->
            var argument = 1
            repeat(3) {
                row.bindText(argument++, browseId)
                argument = LibraryCollectionScopeQueries.bind(row, argument, command.query.collection)
            }
            row.bindText(argument++, command.expected.context.id.toString())
            if (after != null) row.bindText(argument++, after.toString())
            buildList {
                while (row.step()) {
                    live()
                    if (number(row, 5) != 0L) invalid()
                    val id = canonical(text(row, 0))
                    val link = number(row, 1).also { if (it <= 0) invalid() }
                    val eligibleNow = number(row, 2) == 1L
                    add(Candidate(LibraryCapturedTarget(id, link, eligibleNow, boolean(row, 3), number(row, 4)),
                        null, null, false))
                }
            }
        }
    }

    private fun badText(column: String, max: Int, nullable: Boolean): String =
        (if (nullable) "$column IS NOT NULL AND " else "") +
            "(typeof($column)!='text' OR length(CAST($column AS BLOB))>${max})"

    /** SQL measures import/browse text before the driver can allocate a returned Java String. */
    private fun bounded(column: String, max: Int): String = "CASE WHEN typeof($column)='text' AND " +
        "length(CAST($column AS BLOB))<=${max} THEN $column ELSE NULL END"

    private fun text(row: SQLiteStatement, index: Int): String {
        if (row.getColumnType(index) != 3) invalid()
        return row.getText(index)
    }

    private fun optionalText(row: SQLiteStatement, index: Int): String? = if (row.isNull(index)) null else text(row, index)

    private fun number(row: SQLiteStatement, index: Int): Long {
        if (row.getColumnType(index) != 1) invalid()
        return row.getLong(index).also { if (it < 0) invalid() }
    }

    private fun boolean(row: SQLiteStatement, index: Int): Boolean? = if (row.isNull(index)) null
        else number(row, index).also { if (it !in 0..1) invalid() } == 1L

    private fun canonical(value: String): UUID = try {
        UUID.fromString(value).also { if (value != it.toString()) invalid() }
    } catch (_: IllegalArgumentException) { invalid() }

    private fun changed(): Nothing = throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
    private fun invalid(): Nothing = throw LibraryCaptureRejected(LibraryCaptureFailure.Invalid)
}

/** Shared strict current-card and displayed-pin checks for capture, seal and read-only inspection. */
internal object LibraryUnifiedCapture {
    suspend fun verify(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        ownedWrites: Long): UnifiedLibraryViewPin {
        val expected = checkNotNull(command.unified).stamp.pin
        if (ownedWrites < 0 || meta.revision != Math.addExact(expected.currentSource.provider.storeRevision, ownedWrites)) changed()
        val current = UnifiedLibraryViewAuthority.read(db, meta, LibraryBrowseTitles(command.query.localeTag), command.query.collection)
            ?: changed()
        // Only these proven capture journal increments are normalized. Any other source, provider, choice,
        // generation/epoch, head, output, collection or alias change refuses; no latest pin becomes display proof.
        val normalized = current.copy(currentSource = current.currentSource.copy(provider =
            current.currentSource.provider.copy(storeRevision = expected.currentSource.provider.storeRevision)))
        if (normalized != expected) changed()
        return current
    }

    suspend fun claims(db: PooledConnection, command: LibraryCaptureCommand, pin: UnifiedLibraryViewPin,
        after: UUID?): List<Pair<UUID, Long>> {
        val selected = command.mode == LibraryCaptureMode.Selected
        val summary = checkNotNull(command.unified)
        val selector = UnifiedLibraryPresentation.selector(summary.selection)
        val collection = command.query.collection
        val sql = if (selected) "SELECT gameId,typeof(gameId),identityLinkRevision,typeof(identityLinkRevision) " +
            "FROM library_selection_target WHERE contextId=? " +
            (if (after == null) "" else "AND gameId>? ") + "ORDER BY gameId LIMIT 200"
        else "SELECT e.gameId,typeof(e.gameId),e.identityLinkRevision,typeof(e.identityLinkRevision)" +
            UnifiedLibraryBrowseSql.from + "WHERE e.indexId=? AND (" +
            UnifiedLibraryBrowseSql.selected(UnifiedLibraryPresentation.scope(summary.scope), selector, collection) + ") " +
            (if (after == null) "" else "AND e.gameId>? ") + "ORDER BY e.gameId LIMIT 200"
        // The CASE measures IDs before allocation, even for an invalid stored target.
        val bounded = sql.replace(if (selected) "SELECT gameId," else "SELECT e.gameId,",
            if (selected) "SELECT CASE WHEN typeof(gameId)='text' AND length(CAST(gameId AS BLOB))=36 THEN gameId END,"
            else "SELECT CASE WHEN typeof(e.gameId)='text' AND length(CAST(e.gameId AS BLOB))=36 THEN e.gameId END,")
        return db.usePrepared(bounded) { row ->
            row.bindText(1, if (selected) command.expected.context.id.toString() else pin.head.indexId)
            var next = if (selected) 2 else UnifiedLibraryBrowseSql.bind(row, 2, selector, collection)
            if (after != null) row.bindText(next++, after.toString())
            buildList {
                while (row.step()) {
                    check(size < 200 && row.getText(1) == "text" && !row.isNull(0) && row.getText(3) == "integer")
                    val text = row.getText(0); val id = UUID.fromString(text).also { check(it.toString() == text) }
                    val link = row.getLong(2).also { check(it > 0) }
                    add(id to link)
                }
            }
        }
    }

    suspend fun member(db: PooledConnection, collection: LibraryCollectionSelector?, id: UUID, link: Long): Boolean {
        if (collection == null) return true
        return db.usePrepared("SELECT 1 FROM library_collection_member WHERE collectionId=? AND gameId=? " +
            "AND present=1 AND identityLinkRevision=? LIMIT 1") {
            it.bindText(1, collection.collectionId.toString()); it.bindText(2, id.toString()); it.bindLong(3, link); it.step()
        }
    }

    /** One independent check for each fixed reader or seal transaction. No reusable launch authority. */
    suspend fun pinnedPreviews(db: PooledConnection, meta: StoreMeta, pin: UnifiedLibraryViewPin): PinnedPreviews {
        val changes = LibraryProjectionQueries.totalChanges(db)
        return PinnedPreviews(db, meta, pin, changes)
    }

    internal class PinnedPreviews(
        private val db: PooledConnection,
        private val meta: StoreMeta,
        private val pin: UnifiedLibraryViewPin,
        private val changes: Long,
    ) {
        private val titles = LibraryBrowseTitles(pin.build.localeTag)
        private val index = UUID.fromString(pin.head.indexId)
        private val admission = UnifiedLibraryGameAdmission.Batch(db, meta, pin.currentSource)

        suspend fun prepare(ids: List<UUID>) = admission.prepareCapturePage(pin, ids)

        suspend fun read(id: UUID, link: Long): LibraryGamePreview? {
            // A selected game can have disappeared or been relinked. Preserve its exact ineligible result.
            if (UnifiedLibraryGameAdmission.canonicalLink(db, id) != link) return null
            val admitted = admission.browse(index, id, titles) { it.identityLinkRevision == link } ?: return null
            return decodePreview(db, pin, id, link, admitted.entry, admitted.kinds,
                admission.capturePresence(index, id))
        }

        suspend fun verify() {
            UnifiedLibraryViewAuthority.verify(db, meta, titles, pin)
            if (LibraryProjectionQueries.totalChanges(db) != changes) changed()
        }
    }

    suspend fun preview(db: PooledConnection, meta: StoreMeta, pin: UnifiedLibraryViewPin, id: UUID,
        link: Long): LibraryGamePreview? {
        if (UnifiedLibraryGameAdmission.canonicalLink(db, id) != link ||
            !UnifiedLibraryGameAdmission.published(db, meta, id)) return null
        val entry = UnifiedLibraryQueries.entry(db, UUID.fromString(pin.head.indexId), id,
            LibraryBrowseTitles(pin.build.localeTag)) ?: return null
        if (entry.identityLinkRevision != link) return null
        val kinds = UnifiedLibraryQueries.kinds(db, UUID.fromString(pin.head.indexId), id)
        check(kinds.size.toLong() == entry.providerKindCount)
        return decodePreview(db, pin, id, link, entry, kinds)
    }

    private suspend fun decodePreview(db: PooledConnection, pin: UnifiedLibraryViewPin, id: UUID,
        link: Long, entry: UnifiedLibraryEntryRow, kinds: List<String>,
        cached: UnifiedLibraryGameAdmission.CapturePresence? = null): LibraryGamePreview {
        val rows = ObservedOutcomeRows(db, kotlinx.coroutines.currentCoroutineContext()).read("library_game_state",
            listOf(ObservedOutcomeRows.number("favorite", true), ObservedOutcomeRows.number("hidden", true),
                ObservedOutcomeRows.number("identityLinkRevision"), ObservedOutcomeRows.number("favoriteRevision"),
                ObservedOutcomeRows.number("hiddenRevision"), ObservedOutcomeRows.number("stateRevision")),
            "gameId=?", listOf(id.toString()), 1)
        val state = rows.singleOrNull()
        fun choice(index: Int): Boolean? = state?.optionalNumber(index)?.let { check(it in 0..1); it == 1L }
        if (state != null) check(state.number(2) == link && state.number(5) > 0 &&
            state.number(3) in 0..state.number(5) && state.number(4) in 0..state.number(5))
        val presence = cached?.let { it.shown to it.unavailable } ?: db.usePrepared(
            "SELECT CASE WHEN (${UnifiedLibraryBrowseSql.localShown}) THEN 1 ELSE 0 END," +
                "${LibraryAliasAvailability.effective}${UnifiedLibraryBrowseSql.from} " +
                "WHERE e.indexId=? AND e.gameId=? LIMIT 2",
        ) {
            it.bindText(1, pin.head.indexId); it.bindText(2, id.toString()); check(it.step())
            val shown = it.getLong(0) == 1L
            val unavailable = if (it.isNull(1)) null else {
                check(it.getColumnType(1) == 1); it.getLong(1).also { number -> check(number in 0..1) }
            }
            check(!it.step()); shown to unavailable
        }
        val local = entry.origin == "local" && presence.first
        return LibraryGamePreview(id, entry.platformId.takeIf { local }, entry.displayTitle,
            if (entry.titleOrigin == "unknown") LibraryTitleSource.UNKNOWN else LibraryTitleSource.SOURCE_LABEL,
            local && presence.second == 1L, choice(0), choice(1), state?.number(3) ?: 0,
            state?.number(4) ?: 0, link, local, local,
            kinds.map { com.goldenageretro.persistence.providers.GameProviderKind(it) })
    }

    private fun changed(): Nothing = throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
}
