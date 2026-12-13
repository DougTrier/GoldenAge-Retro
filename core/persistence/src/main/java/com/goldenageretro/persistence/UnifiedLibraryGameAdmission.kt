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
import kotlinx.coroutines.ensureActive

/**
 * Admission for durable choices, never launch permission (baseline 300). The canonical link and a complete
 * published membership are separate facts. An old complete view can survive ordinary source revisions, but current
 * folder exclusion applies immediately and independently retained provider targets keep the same game editable.
 * Opening this boundary writes nothing, discovers nothing and never resumes a publication. Corruption throws.
 */
internal object UnifiedLibraryGameAdmission {
    /** Strict direct local/provider identity authority; aliases, tombstones and other kinds return null. */
    suspend fun canonicalLink(db: PooledConnection, gameId: UUID): Long? = GameProviderStored.canonicalLink(db, gameId)

    /**
     * True only for current canonical membership. Before the first unified publication, the original local-only
     * admission remains; once a unified head exists, a missing unified row cannot borrow a legacy local head.
     */
    suspend fun published(db: PooledConnection, meta: StoreMeta, gameId: UUID): Boolean {
        currentCoroutineContext().ensureActive()
        val link = canonicalLink(db, gameId) ?: return false
        val head = UnifiedLibraryQueries.head(db) ?: return legacy(db, meta, gameId)
        val outputClock = checkNotNull(UnifiedLibraryEpoch.current(db)) { "Unified admission clock unavailable" }
        val indexId = UUID.fromString(head.indexId)
        val build = checkNotNull(UnifiedLibraryQueries.read(db, indexId)) { "Unified admission build missing" }
        check(build.phase == "published" && build.activeSlot == null) { "Unified admission head incomplete" }
        check(outputClock >= build.outputRevision) { "Unified admission output revision is ahead of its clock" }
        if (build.ownerGeneration != meta.generation || build.sourceEpoch != meta.epoch) return false
        val titles = LibraryBrowseTitles(build.localeTag)
        check(titles.sortVersion == build.sortVersion && titles.normalizerVersion == build.normalizerVersion) {
            "Unified admission collation changed"
        }
        val entry = UnifiedLibraryQueries.entry(db, indexId, gameId, titles) ?: return false
        if (entry.identityLinkRevision != link) return false
        check(UnifiedLibraryQueries.kinds(db, indexId, gameId).size.toLong() == entry.providerKindCount) {
            "Unified admission kind count mismatch"
        }
        // Current guarded source authority, not equality with the historical ordinary store revision. A choice edit
        // itself advances that revision; it must not make every subsequent edit fail until a full rebuild.
        val source = UnifiedLibrarySourceAuthority.read(db, meta, titles)
        val retained = retained(db, meta, gameId, link)
        val local = source.browseId?.let { shownLocal(db, it, gameId) } ?: false
        currentCoroutineContext().ensureActive()
        check(UnifiedLibrarySourceAuthority.read(db, meta, titles) == source) { "Unified admission source changed" }
        return local || retained
    }

    private suspend fun retained(db: PooledConnection, meta: StoreMeta, gameId: UUID, link: Long): Boolean {
        var cursor: ProviderTargetCursor? = null
        var count = 0
        do {
            currentCoroutineContext().ensureActive()
            val page = GameProviderReader.targets(db, meta, gameId, cursor)
            check(page is ProviderTargetsRead.Ready && page.currentIdentityLinkRevision == link &&
                page.gameId == gameId && page.stamp == ProviderReadStamp(UUID.fromString(meta.generation),
                    meta.epoch, meta.revision)) { "Unified admission targets changed" }
            count = Math.addExact(count, page.items.size)
            check(count <= UnifiedLibrarySourceQueries.MAX_TARGETS) { "Unified admission targets exceed bound" }
            check(page.items.all { it.target.gameId == gameId }) { "Unified admission target belongs elsewhere" }
            cursor = page.next
        } while (cursor != null)
        return count > 0
    }

    private suspend fun shownLocal(db: PooledConnection, browseId: UUID, gameId: UUID): Boolean = db.usePrepared(
        "SELECT 1 FROM library_browse_entry e LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
            "LEFT JOIN library_root r ON r.rootId=g.rootId WHERE e.browseId=? AND e.gameId=? AND (" +
            LibraryFolderScopeQueries.SHOWN_ENTRY + ") LIMIT 1",
    ) { row -> row.bindText(1, browseId.toString()); row.bindText(2, gameId.toString()); row.step() }

    /** Exact legacy publication membership, with its original local-only identity restriction. */
    private suspend fun legacy(db: PooledConnection, meta: StoreMeta, gameId: UUID): Boolean = db.usePrepared(
        "SELECT 1 FROM library_browse_head h JOIN library_browse_build b ON b.browseId=h.browseId " +
            "JOIN library_browse_entry e ON e.browseId=h.browseId JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE h.scopeKind='local_library' AND b.phase='published' AND b.activeSlot IS NULL " +
            "AND b.ownerGeneration=? AND e.gameId=? AND i.kind='local_library' " +
            "AND i.canonicalGameId IS NULL AND i.tombstoned=0 LIMIT 1",
    ) { row -> row.bindText(1, meta.generation); row.bindText(2, gameId.toString()); row.step() }

    internal data class CapturePresence(val shown: Boolean, val unavailable: Long?, val retained: Boolean)

    internal data class BrowseAdmission(val entry: UnifiedLibraryEntryRow, val link: Long, val kinds: List<String>)

    /**
     * [published] for an ordered batch read inside ONE caller-owned transaction call (baseline 449). The caller creates
     * one Batch per read and drops it before the transaction returns; it is never stored, shared or reused.
     * Construction runs no SQL and no validation. Per game, the order is [published]'s exactly: cancellation, then the
     * canonical link (a null link returns false before any shared read), then the shared unified head facts, then
     * entry, link, kinds, the source authority, retained targets, local scope, cancellation and the literal
     * source-after equality. Only SUCCESSFUL values of the game-independent head/clock/build/owner-epoch/collation
     * decision and the first source-before stamp are kept, each first read by the same game that reads it in
     * [published]; a failure is thrown and never kept, so a later call reads again. A missing head keeps the
     * per-game legacy query; an owner/epoch mismatch stays false; every message is [published]'s.
     */
    internal class Batch(private val db: PooledConnection, private val meta: StoreMeta,
        private val fixedSearchSource: UnifiedLibrarySourceStamp? = null,
        private val targetFreeSearchHead: String? = null) {
        private var head: Head? = null
        private var source: UnifiedLibrarySourceStamp? = null
        private var capturePage: Map<UUID, CapturePresence> = emptyMap()
        private var captureIndex: UUID? = null

        /** Only for a fixed capture or search transaction. A missing row falls back to the addressed reads.
         * The shared local predicate matches [shownLocal]. A target hit never substitutes for validation. */
        suspend fun prepareCapturePage(pin: UnifiedLibraryViewPin, ids: List<UUID>) {
            check(fixedSearchSource != null && fixedSearchSource == pin.currentSource)
            check(ids.size <= LibraryCaptureEnumeration.PAGE_SIZE)
            capturePage = emptyMap()
            captureIndex = UUID.fromString(pin.head.indexId)
            if (ids.isEmpty()) return
            val parameters = ids.joinToString(",") { "?" }
            val sql = "SELECT e.gameId,CASE WHEN (${UnifiedLibraryBrowseSql.localShown}) THEN 1 ELSE 0 END," +
                "${LibraryAliasAvailability.effective},${UnifiedLibraryBrowseSql.RETAINED},le.browseId" +
                UnifiedLibraryBrowseSql.from + "WHERE e.indexId=? AND e.gameId IN ($parameters) LIMIT ${ids.size + 1}"
            val expected = ids.toHashSet()
            check(expected.size == ids.size)
            capturePage = db.usePrepared(sql) { row ->
                row.bindText(1, pin.head.indexId)
                ids.forEachIndexed { i, id -> row.bindText(i + 2, id.toString()) }
                val page = HashMap<UUID, CapturePresence>(ids.size)
                while (row.step()) {
                    check(page.size < ids.size && row.getColumnType(0) == 3)
                    val key = row.getText(0)
                    val id = UUID.fromString(key)
                    check(id.toString() == key && expected.remove(id))
                    val unavailable = if (row.isNull(2)) null else {
                        check(row.getColumnType(2) == 1)
                        row.getLong(2).also { check(it in 0..1) }
                    }
                    if (!row.isNull(4)) check(row.getText(4) == fixedSearchSource.browseId?.toString())
                    page[id] = CapturePresence(row.getLong(1) == 1L, unavailable, row.getLong(3) == 1L)
                }
                page
            }
        }

        fun capturePresence(index: UUID, id: UUID): CapturePresence? =
            if (captureIndex == index) capturePage[id] else null

        suspend fun published(gameId: UUID): Boolean {
            currentCoroutineContext().ensureActive()
            val link = UnifiedLibraryGameAdmission.canonicalLink(db, gameId) ?: return false
            val current = when (val shared = head ?: sharedHead().also { head = it }) {
                Head.Legacy -> return UnifiedLibraryGameAdmission.legacy(db, meta, gameId)
                Head.NotCurrent -> return false
                is Head.Current -> shared
            }
            val entry = UnifiedLibraryQueries.entry(db, current.indexId, gameId, current.titles) ?: return false
            return admittedKinds(current, gameId, link, entry) != null
        }

        /**
         * The browse reader has a pinned head in this same transaction. Decode the strict entry once, check the
         * cursor key before reading canonical membership, then reuse it only under that exact admission head.
         */
        suspend fun browse(indexId: UUID, gameId: UUID, titles: LibraryBrowseTitles,
            expectedKey: (UnifiedLibraryEntryRow) -> Boolean): BrowseAdmission? {
            val entry = OdinSearchProfile.time("card.entry") { UnifiedLibraryQueries.entry(db, indexId, gameId, titles) } ?: return null
            if (!expectedKey(entry)) return null
            val link = OdinSearchProfile.time("card.canonical-link") { UnifiedLibraryGameAdmission.canonicalLink(db, gameId) } ?: return null
            if (entry.identityLinkRevision != link) return null
            currentCoroutineContext().ensureActive()
            val current = head ?: sharedHead().also { head = it }
            if (current !is Head.Current) return null
            check(current.indexId == indexId && current.titles.locale == titles.locale &&
                current.titles.sortVersion == titles.sortVersion &&
                current.titles.normalizerVersion == titles.normalizerVersion) { "Unified admission browse pin changed" }
            val kinds = admittedKinds(current, gameId, link, entry) ?: return null
            return BrowseAdmission(entry, link, kinds)
        }

        private suspend fun admittedKinds(current: Head.Current, gameId: UUID, link: Long,
            entry: UnifiedLibraryEntryRow): List<String>? {
            if (entry.identityLinkRevision != link) return null
            val kinds = OdinSearchProfile.time("card.kinds") { UnifiedLibraryQueries.kinds(db, current.indexId, gameId) }
            check(kinds.size.toLong() == entry.providerKindCount) { "Unified admission kind count mismatch" }
            val before = fixedSearchSource ?: source ?: UnifiedLibrarySourceAuthority.read(db, meta, current.titles).also { source = it }
            // Search proves absence over this exact index on this same pinned SQLite connection.
            val presence = capturePresence(current.indexId, gameId)
            val absent = presence?.retained == false || targetFreeSearchHead == current.indexId.toString()
            val retained = if (absent) false else {
                OdinSearchProfile.time("card.provider-targets") { UnifiedLibraryGameAdmission.retained(db, meta, gameId, link) }
            }
            val local = presence?.shown ?: OdinSearchProfile.time("card.local-source") {
                before.browseId?.let { UnifiedLibraryGameAdmission.shownLocal(db, it, gameId) } ?: false
            }
            currentCoroutineContext().ensureActive()
            if (fixedSearchSource == null) {
                check(OdinSearchProfile.time("card.source-after") { UnifiedLibrarySourceAuthority.read(db, meta, current.titles) } == before) { "Unified admission source changed" }
            }
            return if (local || retained) kinds else null
        }

        /** [published]'s head through collation steps, in its order and with its messages; nothing kept on failure. */
        private suspend fun sharedHead(): Head {
            val row = UnifiedLibraryQueries.head(db) ?: return Head.Legacy
            val outputClock = checkNotNull(UnifiedLibraryEpoch.current(db)) { "Unified admission clock unavailable" }
            val indexId = UUID.fromString(row.indexId)
            val build = checkNotNull(UnifiedLibraryQueries.read(db, indexId)) { "Unified admission build missing" }
            check(build.phase == "published" && build.activeSlot == null) { "Unified admission head incomplete" }
            check(outputClock >= build.outputRevision) { "Unified admission output revision is ahead of its clock" }
            if (build.ownerGeneration != meta.generation || build.sourceEpoch != meta.epoch) return Head.NotCurrent
            val titles = LibraryBrowseTitles(build.localeTag)
            check(titles.sortVersion == build.sortVersion && titles.normalizerVersion == build.normalizerVersion) {
                "Unified admission collation changed"
            }
            return Head.Current(indexId, titles)
        }

        private sealed interface Head {
            data object Legacy : Head
            data object NotCurrent : Head
            class Current(val indexId: UUID, val titles: LibraryBrowseTitles) : Head
        }
    }
}
