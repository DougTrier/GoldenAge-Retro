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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Single-use indexed title pages over the one complete unified head (baseline 301). Every read pins the head, its
 * output/choice clocks, current source and any collection proof in one store transaction, selects at most 48 cards
 * plus one lookahead through the fixed Root predicate, then decodes each returned game through the strict entry,
 * identity, admission, kind and choice boundaries with no statement open. A card is presentation only: it grants no
 * launch, availability or ROM locator, and provider null ROM fields stay null. Reads write, repair, import and
 * publish nothing. Root consumer candidate; not yet wired to public Library/search/capture/launch.
 */
internal class UnifiedLibraryBrowseReader private constructor(private val store: DurableStore,
    private val generation: UUID, private val titles: LibraryBrowseTitles,
    private val beforeRead: suspend () -> Unit, private val genreStamp: EffectiveGenreStamp? = null,
    private val rankAllPlatforms: Boolean = false) {
    private class Rejected(val result: UnifiedLibraryBrowseRead) : RuntimeException()

    /** Exact title tuple: unknownOrder, literal sortKey bytes (unsigned lexical), canonical gameId (binary). */
    private class Key(val unknownOrder: Long, val sortKey: ByteArray?, val gameId: String)

    /** Accumulated returned cards, checked against the pinned selected totals. */
    private data class Seen(val games: Long = 0, val unavailable: Long = 0, val unresolvedLocal: Long = 0)

    /** The private continuation: exact pin/scope/selector/collection/totals and the last RETURNED key only. */
    private class Progress(val pin: UnifiedLibraryViewPin, val scope: UnifiedLibraryChoiceScope,
        val selector: UnifiedLibrarySelector, val collection: LibraryCollectionSelector?,
        val totals: UnifiedLibraryBrowseTotals, val after: Key, val token: UUID, val seen: Seen,
        val wholeView: Boolean, val played: PlayedOrder?)

    private class Read(val page: UnifiedLibraryBrowseRead.Page, val next: Progress?)

    private val lifecycle = Any()
    private var started = false
    private var running = false
    private var closed = false
    private var progress: Progress? = null

    suspend fun begin(scope: UnifiedLibraryChoiceScope = UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
        selector: UnifiedLibrarySelector = UnifiedLibrarySelector.All, letter: String? = null,
        collection: LibraryCollectionSelector? = null): UnifiedLibraryBrowseRead {
        if (letter != null) require(letter == "#" || letter.length == 1 &&
            (letter[0] in 'A'..'Z' || letter[0] in '0'..'9'))
        return read(null, scope, selector, letter, collection)
    }

    /** Publication readback retains the exact browse proof on a pinned, read-only WAL snapshot. */
    suspend fun verifyPublished(afterSnapshot: suspend () -> Unit = {}): UnifiedLibraryBrowseRead =
        read(null, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null, null, true, afterSnapshot)

    suspend fun next(token: UUID): UnifiedLibraryBrowseRead =
        read(token, UnifiedLibraryChoiceScope.SOURCE_ALL, UnifiedLibrarySelector.All, null, null)

    /**
     * Seed the default search index with the same admitted cards in one SQLite read snapshot.
     * The caller discards every page if this read or its subsequent current-authority check fails.
     */
    suspend fun searchSeed(expected: UnifiedLibraryViewPin, expectedTotals: UnifiedLibraryBrowseTotals,
        shareSource: Boolean = true, setBased: Boolean = false, proveNoTargets: Boolean = false,
        accept: (UnifiedLibraryBrowseRead.Page) -> Unit): Boolean {
        val stamp = checkNotNull(genreStamp)
        return store.librarySearchRead { meta, live ->
            LibraryProjectionQueries.owner(this, generation)
            val changes = LibraryProjectionQueries.totalChanges(this)
            val pin = UnifiedLibraryViewAuthority.read(this, meta, titles) ?: return@librarySearchRead false
            if (pin != expected || OdinSearchProfile.time("seed.global-totals") { searchIndexTotals(this, pin, live) } != expectedTotals) return@librarySearchRead false
            val scope = UnifiedLibraryChoiceScope.LIBRARY_VISIBLE
            val selector = UnifiedLibrarySelector.All
            val noTargets = proveNoTargets && OdinSearchProfile.time("seed.no-targets") {
                !hasPinnedProviderTargets(this, pin)
            }
            val admission = if (shareSource) {
                UnifiedLibraryGameAdmission.Batch(this, meta, pin.currentSource,
                    pin.head.indexId.takeIf { noTargets })
            } else null
            val selected = if (setBased) OdinSearchProfile.time("seed.set-pick") {
                seedKeys(this, pin, scope, selector, expectedTotals.games, live)
            } else null
            if (selected != null) {
                val batch = admission ?: UnifiedLibraryGameAdmission.Batch(this, meta)
                var seen = Seen()
                for (keys in selected.chunked(PAGE_SIZE)) {
                    live()
                    val cards = OdinSearchProfile.time("seed.set-cards") {
                        // Only a fixed source can reuse membership in this snapshot. An actual target
                        // still goes through the full provider reader, even for a game also shown locally.
                        admission?.prepareCapturePage(pin, keys.map { uuid(it.first.gameId) })
                        keys.map { (key, presence) ->
                            live()
                            card(this, batch, pin, scope, selector, null, key, presence)
                        }
                    }
                    seen = accumulate(seen, cards)
                    val read = Read(UnifiedLibraryBrowseRead.Page(pin, selector, scope, expectedTotals,
                        cards, null, true), null)
                    val complete = OdinSearchProfile.time("seed.genres") {
                        genrePage(this, meta, stamp, read, live).page
                    }
                    OdinSearchProfile.time("seed.convert") { accept(complete) }
                }
                if (seen != Seen(expectedTotals.games, expectedTotals.unavailable, expectedTotals.unresolvedLocal)) invalid()
            } else {
                seedPaged(this, meta, stamp, pin, scope, selector, expectedTotals, admission, live, accept)
            }
            live()
            OdinSearchProfile.time("seed.verify-pin") { UnifiedLibraryViewAuthority.verify(this, meta, titles, pin) }
            LibraryProjectionQueries.totalChanges(this) == changes
        }
    }

    private suspend fun seedPaged(db: PooledConnection, meta: StoreMeta, stamp: EffectiveGenreStamp,
        pin: UnifiedLibraryViewPin, scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector,
        totals: UnifiedLibraryBrowseTotals, admission: UnifiedLibraryGameAdmission.Batch?, live: () -> Unit,
        accept: (UnifiedLibraryBrowseRead.Page) -> Unit) {
        var prior: Progress? = null
        do {
                live()
            val read = OdinSearchProfile.time("seed.page") {
                page(db, meta, pin, scope, selector, null, totals, prior, null, false, live,
                    fixedAdmission = admission, batchPresence = true)
            }
            val complete = OdinSearchProfile.time("seed.genres") { genrePage(db, meta, stamp, read, live).page }
            OdinSearchProfile.time("seed.convert") { accept(complete) }
            prior = read.next
        } while (prior != null)
    }

    /** Bound the ordered key buffer before decoding any card. Oversized keys use the existing paged path. */
    private suspend fun seedKeys(db: PooledConnection, pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector, count: Long,
        live: () -> Unit): List<Pair<Key, Presence>>? {
        check(count in 1..LibrarySearchIndex.MAX_ENTRIES.toLong())
        val sql = "SELECT $KEY_COLUMNS,$presenceFields" + UnifiedLibraryBrowseSql.from +
            "WHERE e.indexId=? AND (${UnifiedLibraryBrowseSql.selected(scope, selector, null)}) " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT ?"
        OdinSearchProfile.plan(db, "seed.ordered-keys-and-presence", sql)
        return db.usePrepared(sql) { row ->
            row.bindText(1, pin.head.indexId)
            val next = UnifiedLibraryBrowseSql.bind(row, 2, selector, null)
            row.bindLong(next, count + 1)
            val keys = ArrayList<Pair<Key, Presence>>(count.toInt())
            var sortBytes = 0
            while (row.step()) {
                live()
                if (keys.size.toLong() >= count) invalid()
                val key = key(row)
                if (keys.lastOrNull()?.first?.let { compare(it, key) >= 0 } == true) invalid()
                sortBytes += key.sortKey?.size ?: 0
                if (sortBytes > MAX_SEED_SORT_BYTES) return@usePrepared null
                keys += key to presence(row, 6)
            }
            if (keys.size.toLong() != count) invalid()
            keys
        }
    }

    /** Ends this session only; the process-shared store is never closed here. */
    fun close() = synchronized(lifecycle) { closed = true; progress = null }

    private fun claim(token: UUID?): Progress? = synchronized(lifecycle) {
        if (closed) reject(UnifiedLibraryBrowseRead.Closed)
        if (running) reject(UnifiedLibraryBrowseRead.Busy)
        val prior = if (token == null) {
            if (started) reject(UnifiedLibraryBrowseRead.Closed)
            started = true; null
        } else progress?.takeIf { it.token == token } ?: reject(UnifiedLibraryBrowseRead.Changed)
        running = true
        prior
    }

    private suspend fun read(token: UUID?, requestedScope: UnifiedLibraryChoiceScope,
        requestedSelector: UnifiedLibrarySelector, letter: String?,
        requestedCollection: LibraryCollectionSelector?, verifyPublication: Boolean = false,
        afterSnapshot: suspend () -> Unit = {}): UnifiedLibraryBrowseRead {
        var admitted = false
        try {
            val prior = claim(token)
            admitted = true
            val caller = currentCoroutineContext()
            fun live() {
                caller.ensureActive()
                if (synchronized(lifecycle) { closed }) throw CancellationException("Unified browse reader closed")
            }
            live(); beforeRead(); live()
            suspend fun checked(db: PooledConnection, meta: StoreMeta, running: () -> Unit): Read = try {
                session(db, meta, prior, requestedScope, requestedSelector, letter, requestedCollection, running)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                // Strict current authorities refuse with check(); corruption is never an empty page.
                invalid()
            }
            val result = if (verifyPublication) {
                val snapshot = ScanTrace.time("unified.verify_reader") {
                    store.libraryPublicationRead { meta, withinBudget ->
                        checked(this, meta) { live(); withinBudget() }
                    }
                }
                afterSnapshot()
                live()
                // The first pin is historical after the reader releases its snapshot. Check the complete
                // current generation, head, edit, alias and source authority before accepting it.
                ScanTrace.time("unified.verify_current") {
                    store.assetTransaction { meta ->
                        live()
                        LibraryProjectionQueries.owner(this, generation)
                        UnifiedLibraryViewAuthority.verify(this, meta, titles, snapshot.page.pin)
                        live()
                    }
                }
                snapshot
            } else store.assetTransaction { meta -> checked(this, meta, ::live) }
            synchronized(lifecycle) {
                live(); progress = result.next
                if (result.next == null) closed = true
            }
            return result.page
        } catch (failure: Rejected) {
            if (admitted) close()
            return failure.result
        } catch (_: UnifiedLibraryViewAuthority.StoreChanged) {
            close(); return UnifiedLibraryBrowseRead.StoreChanged
        } catch (_: UnifiedLibraryViewAuthority.LocaleChanged) {
            close(); return UnifiedLibraryBrowseRead.LocaleChanged
        } catch (_: UnifiedLibraryViewAuthority.Changed) {
            close(); return UnifiedLibraryBrowseRead.Changed
        } catch (failure: LibraryProjectionRejected) {
            close()
            return if (failure.result == LibraryProjectionResult.StoreChanged) UnifiedLibraryBrowseRead.StoreChanged
                else UnifiedLibraryBrowseRead.InvalidView
        } catch (_: LibraryCollectionScopeQueries.Changed) {
            // A missing, inactive or changed collection is a refusal, never an empty successful page.
            close(); return UnifiedLibraryBrowseRead.Changed
        } catch (_: LibraryCollectionScopeQueries.Invalid) {
            close(); return UnifiedLibraryBrowseRead.InvalidView
        } catch (_: LibraryCollectionScopeQueries.Unavailable) {
            close(); return UnifiedLibraryBrowseRead.Unavailable
        } catch (_: ObservedOutcomeInvalid) {
            close(); return UnifiedLibraryBrowseRead.InvalidView
        } catch (_: LibraryBrowseTitles.LimitReached) {
            close(); return UnifiedLibraryBrowseRead.InvalidView
        } catch (_: CancellationException) {
            close(); return UnifiedLibraryBrowseRead.Cancelled
        } catch (_: android.database.SQLException) {
            close(); return UnifiedLibraryBrowseRead.Unavailable
        } catch (_: IOException) {
            close(); return UnifiedLibraryBrowseRead.Unavailable
        } catch (unexpected: Throwable) {
            // Never an empty or successful page: the session ends and the failure stays visible to the caller.
            if (admitted) close()
            throw unexpected
        } finally {
            if (admitted) synchronized(lifecycle) { running = false }
        }
    }

    /** One pinned transaction: owner, read-only fence and strict view checked before and after the page. */
    private suspend fun session(db: PooledConnection, meta: StoreMeta, prior: Progress?,
        requestedScope: UnifiedLibraryChoiceScope, requestedSelector: UnifiedLibrarySelector, letter: String?,
        requestedCollection: LibraryCollectionSelector?, live: () -> Unit): Read {
        live(); LibraryProjectionQueries.owner(db, generation)
        val changes = LibraryProjectionQueries.totalChanges(db)
        val scope = prior?.scope ?: requestedScope
        val selector = prior?.selector ?: requestedSelector
        val collection = if (prior != null) prior.collection else requestedCollection
        val pin = if (prior == null) {
            UnifiedLibraryViewAuthority.read(db, meta, titles, collection) ?: reject(UnifiedLibraryBrowseRead.NoView)
        } else {
            // Any source, choice, output clock, head or collection change refuses; pages are never mixed or restarted.
            UnifiedLibraryViewAuthority.verify(db, meta, titles, prior.pin)
            prior.pin
        }
        live()
        val totals = counts(db, pin, scope, selector, collection, live)
        if (prior != null && totals != prior.totals) reject(UnifiedLibraryBrowseRead.Changed)
        val seek = if (letter == null) null else letterKey(db, pin, scope, selector, collection, letter)
        val read = if (letter != null && seek == null) {
            Read(UnifiedLibraryBrowseRead.Page(pin, selector, scope, totals, emptyList(), null, false), null)
        } else page(db, meta, pin, scope, selector, collection, totals, prior, seek, letter != null, live)
        live(); LibraryProjectionQueries.owner(db, generation)
        try {
            UnifiedLibraryViewAuthority.verify(db, meta, titles, pin)
        } catch (_: UnifiedLibraryViewAuthority.Changed) {
            invalid() // The same transaction cannot legitimately move its own pin.
        }
        // This pinned snapshot cannot observe a concurrent commit. The authority check above and
        // total_changes below reject a moved pin or local write. Each next transaction recounts afresh.
        val result = if (genreStamp == null) read else genrePage(db, meta, genreStamp, read, live)
        live()
        if (LibraryProjectionQueries.totalChanges(db) != changes) invalid()
        return result
    }

    private suspend fun genrePage(db: PooledConnection, meta: StoreMeta, stamp: EffectiveGenreStamp, read: Read,
        live: () -> Unit): Read =
        when (val batch = EffectiveGenreSearch.admittedBrowseBatch(db, meta, stamp, read.page.cards, live)) {
            is EffectiveGenreBatch.Ready -> Read(read.page.copy(effectiveGenres = batch.resolutions), read.next)
            EffectiveGenreBatch.Changed -> reject(UnifiedLibraryBrowseRead.Changed)
            else -> invalid()
        }

    /** Gemini's fixed aggregate over the same pin and Root predicate; malformed totals are refused, never trusted. */
    private suspend fun counts(db: PooledConnection, pin: UnifiedLibraryViewPin, scope: UnifiedLibraryChoiceScope,
        selector: UnifiedLibrarySelector, collection: LibraryCollectionSelector?,
        live: () -> Unit): UnifiedLibraryBrowseTotals {
        val totals = UnifiedLibraryBrowseCounts.read(db, pin, scope, selector, collection, live)
        if (totals.games < 0 || totals.unavailable < 0 || totals.unresolvedLocal < 0 ||
            totals.unavailable > totals.games || totals.unresolvedLocal > totals.games ||
            totals.games > pin.build.gameCount) invalid()
        return totals
    }

    /** Damaged choices or canonical links anywhere in the pinned head refuse the whole read, filtered or not. */
    private suspend fun page(db: PooledConnection, meta: StoreMeta, pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector, collection: LibraryCollectionSelector?,
        totals: UnifiedLibraryBrowseTotals, prior: Progress?, seek: Key?, letterRequested: Boolean,
        live: () -> Unit, fixedAdmission: UnifiedLibraryGameAdmission.Batch? = null,
        batchPresence: Boolean = false): Read {
        // Freeze the order for this browse. A newly closed session must never move a card across
        // the continuation boundary, even when there was no history at all on the first page.
        val played = if (prior != null) prior.played else if (rankAllPlatforms && !letterRequested &&
            scope == UnifiedLibraryChoiceScope.LIBRARY_VISIBLE && selector == UnifiedLibrarySelector.All &&
            collection == null) playedOrder(db, pin, totals, live) else null
        val keys = OdinSearchProfile.time("page.select-keys") {
            if (played != null) rankedCandidates(db, pin, played, prior, totals, live)
            else candidates(db, pin, scope, selector, collection, prior?.after ?: seek,
                seek != null && prior == null, live)
        }
        val returned = keys.take(PAGE_SIZE)
        val cards = ArrayList<UnifiedLibraryBrowseCard>(returned.size)
        // Reuse the successful shared admission checks only within this page's transaction.
        val admission = fixedAdmission ?: UnifiedLibraryGameAdmission.Batch(db, meta)
        val presences = if (batchPresence) OdinSearchProfile.time("page.batch-presence") { readPresences(db, pin, returned) } else null
        for (key in returned) {
            live()
            cards += card(db, admission, pin, scope, selector, collection, key, presences?.getValue(key.gameId))
        }
        val finished = keys.size <= PAGE_SIZE
        val wholeView = prior?.wholeView ?: !letterRequested
        val seen = accumulate(prior?.seen ?: Seen(), cards)
        if (seen.games > totals.games || seen.unavailable > totals.unavailable ||
            seen.unresolvedLocal > totals.unresolvedLocal) invalid()
        if (wholeView && finished && (seen.games != totals.games || seen.unavailable != totals.unavailable ||
                seen.unresolvedLocal != totals.unresolvedLocal)) invalid()
        val token = if (finished) null else UUID.randomUUID()
        // The lookahead only proves another page exists; the cursor is the last card actually returned.
        val next = token?.let {
            Progress(pin, scope, selector, collection, totals, returned.last(), it, seen, wholeView, played)
        }
        return Read(UnifiedLibraryBrowseRead.Page(pin, selector, scope, totals, cards, token, true), next)
    }

    private fun accumulate(prior: Seen, cards: List<UnifiedLibraryBrowseCard>): Seen {
        fun local(card: UnifiedLibraryBrowseCard) = card.entry.origin == "local" && card.localShown
        return Seen(LibraryProjectionQueries.sum(prior.games, cards.size.toLong()),
            LibraryProjectionQueries.sum(prior.unavailable,
                cards.count { local(it) && it.effectiveUnavailable == 1L }.toLong()),
            LibraryProjectionQueries.sum(prior.unresolvedLocal,
                cards.count { local(it) && it.entry.platformId == null }.toLong()))
    }

    /**
     * The first exact key of one alphabet group over the entire selected scope, unloaded pages included. The same
     * Root predicate owns pages, counts and this seek; the group is bound after its selector and collection.
     */
    private suspend fun letterKey(db: PooledConnection, pin: UnifiedLibraryViewPin, scope: UnifiedLibraryChoiceScope,
        selector: UnifiedLibrarySelector, collection: LibraryCollectionSelector?, letter: String): Key? {
        val sql = "SELECT $KEY_COLUMNS${UnifiedLibraryBrowseSql.from}WHERE e.indexId=? AND " +
            "(${UnifiedLibraryBrowseSql.selected(scope, selector, collection)}) AND e.alphaGroup=? " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 1"
        return db.usePrepared(sql) { statement ->
            statement.bindText(1, pin.head.indexId)
            val next = UnifiedLibraryBrowseSql.bind(statement, 2, selector, collection)
            statement.bindText(next, letter)
            if (!statement.step()) null else key(statement).also { found ->
                if (found.unknownOrder != 0L) invalid() // An alphabet group is only ever a known source label.
            }
        }
    }

    /** Retain only the IDs of visible games with recorded time, never the full library or its artwork. */
    private class PlayedOrder(val ids: List<String>) {
        val membership = ids.toHashSet()
    }

    private suspend fun playedOrder(db: PooledConnection, pin: UnifiedLibraryViewPin,
        totals: UnifiedLibraryBrowseTotals, live: () -> Unit): PlayedOrder? {
        val enabled = db.usePrepared("SELECT recording FROM history_meta WHERE id=1") {
            !it.step() || it.getLong(0) == 1L
        }
        if (!enabled || totals.games == 0L) return null
        // Match PlayHistory.mostPlayed. Drive the join from history so an empty history costs no library scan.
        val selected = UnifiedLibraryBrowseSql.selected(UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
            UnifiedLibrarySelector.All, null)
        val sql = "WITH played AS (SELECT gameId, sum(activeMillis) AS active FROM history_session " +
            "WHERE state='closed' GROUP BY gameId HAVING active>0) " +
            "SELECT CASE WHEN typeof(e.gameId)='text' AND length(CAST(e.gameId AS BLOB))=36 THEN e.gameId END " +
            "FROM played CROSS JOIN " + UnifiedLibraryBrowseSql.tables +
            "WHERE e.indexId=? AND e.gameId=played.gameId AND ($selected) " +
            "ORDER BY played.active DESC,e.unknownOrder,e.sortKey,e.gameId"
        val ids = db.usePrepared(sql) { row ->
            row.bindText(1, pin.head.indexId)
            buildList {
                while (row.step()) {
                    live()
                    if (row.isNull(0) || size.toLong() >= totals.games) invalid()
                    add(row.getText(0).also { uuid(it) })
                }
            }
        }
        if (ids.isEmpty()) return null
        return PlayedOrder(ids).also { if (it.membership.size != ids.size) invalid() }
    }

    /** Read only this page's played keys. Resume the indexed A-Z cursor after the last unplayed key. */
    private suspend fun rankedCandidates(db: PooledConnection, pin: UnifiedLibraryViewPin,
        played: PlayedOrder, prior: Progress?, totals: UnifiedLibraryBrowseTotals, live: () -> Unit): List<Key> {
        val scope = UnifiedLibraryChoiceScope.LIBRARY_VISIBLE
        val selector = UnifiedLibrarySelector.All
        val seen = prior?.seen?.games ?: 0L
        val keys = ArrayList<Key>(PAGE_SIZE + 1)
        if (seen < played.ids.size) {
            val start = seen.toInt()
            val ids = played.ids.subList(start, minOf(played.ids.size, start + PAGE_SIZE + 1))
            val placeholders = ids.joinToString(",") { "?" }
            val byId = db.usePrepared("SELECT $KEY_COLUMNS FROM unified_library_entry e " +
                "WHERE e.indexId=? AND e.gameId IN ($placeholders)") { row ->
                row.bindText(1, pin.head.indexId)
                ids.forEachIndexed { index, id -> row.bindText(index + 2, id) }
                buildMap<String, Key> {
                    while (row.step()) {
                        live()
                        val key = key(row)
                        if (put(key.gameId, key) != null) invalid()
                    }
                }
            }
            for (id in ids) keys += byId[id] ?: invalid()
        }
        var cursor = prior?.after?.takeIf { seen > played.ids.size }
        while (keys.size <= PAGE_SIZE && seen + keys.size < totals.games) {
            val batch = candidates(db, pin, scope, selector, null, cursor, false, live)
            for (key in batch) {
                if (key.gameId !in played.membership) keys += key
                if (keys.size > PAGE_SIZE) break
            }
            if (batch.size <= PAGE_SIZE) break
            cursor = batch.last()
        }
        return keys
    }

    /** At most 48 + 1 bounded keys, the statement closed before any card is decoded. */
    private suspend fun candidates(db: PooledConnection, pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector, collection: LibraryCollectionSelector?,
        after: Key?, inclusive: Boolean, live: () -> Unit): List<Key> {
        val condition = when {
            after == null -> ""
            after.unknownOrder == 0L ->
                " AND (e.unknownOrder,e.sortKey,e.gameId) ${if (inclusive) ">=" else ">"} (0,?,?)"
            inclusive -> " AND e.unknownOrder=1 AND e.sortKey IS NULL AND e.gameId>=?"
            else -> " AND e.unknownOrder=1 AND e.sortKey IS NULL AND e.gameId>?"
        }
        val sql = "SELECT $KEY_COLUMNS${UnifiedLibraryBrowseSql.from}WHERE e.indexId=? AND " +
            "(${UnifiedLibraryBrowseSql.selected(scope, selector, collection)})$condition " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT ${PAGE_SIZE + 1}"
        OdinSearchProfile.plan(db, if (after == null) "browse.first" else "browse.next", sql)
        val keys = db.usePrepared(sql) { statement ->
            statement.bindText(1, pin.head.indexId)
            // The selected predicate precedes the keyset condition in the statement text, so it binds first.
            val next = UnifiedLibraryBrowseSql.bind(statement, 2, selector, collection)
            if (after != null) {
                if (after.unknownOrder == 0L) {
                    statement.bindBlob(next, requireNotNull(after.sortKey)); statement.bindText(next + 1, after.gameId)
                } else statement.bindText(next, after.gameId)
            }
            val rows = ArrayList<Key>(PAGE_SIZE + 1)
            while (statement.step()) {
                live()
                if (rows.size > PAGE_SIZE) invalid()
                rows += key(statement)
            }
            rows
        }
        if (keys.zipWithNext().any { (a, b) -> compare(a, b) >= 0 }) invalid()
        val first = keys.firstOrNull()
        if (after != null && first != null && compare(after, first).let { if (inclusive) it > 0 else it >= 0 }) invalid()
        return keys
    }

    /**
     * One returned card through the addressed strict boundaries: the publication decoder (origin, nullability, title
     * and blob bounds, provider link and birth), the direct canonical link, current admission (shown locally or by
     * retained targets), the exact registered kind rows, typed current choices and current local presence.
     */
    private suspend fun card(db: PooledConnection, admission: UnifiedLibraryGameAdmission.Batch,
        pin: UnifiedLibraryViewPin,
        scope: UnifiedLibraryChoiceScope, selector: UnifiedLibrarySelector, collection: LibraryCollectionSelector?,
        key: Key, selectedPresence: Presence?): UnifiedLibraryBrowseCard {
        val gameId = uuid(key.gameId)
        val indexId = uuid(pin.head.indexId)
        val admitted = OdinSearchProfile.time("card.admission") { admission.browse(indexId, gameId, titles) { entry ->
            entry.unknownOrder == key.unknownOrder && sameBytes(entry.sortKey, key.sortKey)
        } } ?: invalid()
        val state = OdinSearchProfile.time("card.choices") { choices(db, gameId, admitted.link) }
        val presence = selectedPresence ?: OdinSearchProfile.time("card.presence") { localPresence(db, indexId, gameId) }
        val card = UnifiedLibraryBrowseCard(admitted.entry, state.favorite, state.hidden, state.favoriteRevision,
            state.hiddenRevision, admitted.kinds, presence.shown, presence.unavailable)
        if (!selected(card, scope, selector)) invalid()
        if (collection != null && !member(db, collection, gameId, admitted.link)) invalid()
        return card
    }

    /** Independent re-statement of the Root scope/selector meaning over the decoded card. */
    private fun selected(card: UnifiedLibraryBrowseCard, scope: UnifiedLibraryChoiceScope,
        selector: UnifiedLibrarySelector): Boolean {
        val entry = card.entry
        val local = entry.origin == "local" && card.localShown
        val visible = card.hidden != true
        val chosen = when (scope) {
            UnifiedLibraryChoiceScope.SOURCE_ALL -> true
            UnifiedLibraryChoiceScope.LIBRARY_VISIBLE -> visible
            UnifiedLibraryChoiceScope.FAVORITES -> card.favorite == true
            UnifiedLibraryChoiceScope.FAVORITES_VISIBLE -> card.favorite == true && visible
            UnifiedLibraryChoiceScope.HIDDEN -> card.hidden == true
            UnifiedLibraryChoiceScope.UNAVAILABLE -> visible && local && card.effectiveUnavailable == 1L
            UnifiedLibraryChoiceScope.UNRESOLVED -> visible && local && entry.platformId == null
        }
        val exact = when (selector) {
            UnifiedLibrarySelector.All -> true
            is UnifiedLibrarySelector.RetroPlatform -> local && entry.platformId == selector.platformId
            is UnifiedLibrarySelector.ProviderKind -> selector.kind.wire in card.providerKinds
            UnifiedLibrarySelector.UnresolvedLocal -> local && entry.platformId == null
        }
        return chosen && exact
    }

    private class Choices(val favorite: Boolean?, val hidden: Boolean?, val favoriteRevision: Long,
        val hiddenRevision: Long)

    /** Typed current choice row, measured in SQL before any value is read; absence is no choice, damage refuses. */
    private suspend fun choices(db: PooledConnection, gameId: UUID, link: Long): Choices = db.usePrepared(
        "SELECT typeof(gameId),CASE WHEN typeof(gameId)='text' AND length(CAST(gameId AS BLOB))=36 THEN gameId END," +
            "typeof(favorite),CASE WHEN typeof(favorite)='integer' THEN favorite END," +
            "typeof(hidden),CASE WHEN typeof(hidden)='integer' THEN hidden END," +
            "typeof(identityLinkRevision),CASE WHEN typeof(identityLinkRevision)='integer' THEN identityLinkRevision END," +
            "typeof(favoriteRevision),CASE WHEN typeof(favoriteRevision)='integer' THEN favoriteRevision END," +
            "typeof(hiddenRevision),CASE WHEN typeof(hiddenRevision)='integer' THEN hiddenRevision END," +
            "typeof(stateRevision),CASE WHEN typeof(stateRevision)='integer' THEN stateRevision END " +
            "FROM library_game_state WHERE gameId=? LIMIT 2",
    ) { row ->
        row.bindText(1, gameId.toString())
        if (!row.step()) Choices(null, null, 0, 0) else {
            fun type(index: Int): String = row.getText(index * 2)
            fun number(index: Int): Long {
                if (type(index) != "integer" || row.isNull(index * 2 + 1)) invalid()
                return row.getLong(index * 2 + 1)
            }
            fun choice(index: Int): Boolean? = when (type(index)) {
                "null" -> null
                "integer" -> when (number(index)) { 0L -> false; 1L -> true; else -> invalid() }
                else -> invalid()
            }
            if (type(0) != "text" || row.isNull(1) || row.getText(1) != gameId.toString()) invalid()
            val favorite = choice(1); val hidden = choice(2)
            val stateLink = number(3); val favoriteRevision = number(4); val hiddenRevision = number(5)
            val stateRevision = number(6)
            if (stateLink != link || favoriteRevision < 0 || hiddenRevision < 0 || stateRevision <= 0 ||
                favoriteRevision > stateRevision || hiddenRevision > stateRevision || row.step()) invalid()
            Choices(favorite, hidden, favoriteRevision, hiddenRevision)
        }
    }

    private data class Presence(val shown: Boolean, val unavailable: Long?)

    private val presenceFields = "CASE WHEN (${UnifiedLibraryBrowseSql.localShown}) THEN 1 ELSE 0 END," +
        LibraryAliasAvailability.effective

    /** Same predicate as per-card presence. One bounded statement lets SQLite reuse its uncorrelated subqueries. */
    private suspend fun readPresences(db: PooledConnection, pin: UnifiedLibraryViewPin,
        keys: List<Key>): Map<String, Presence> {
        if (keys.isEmpty()) return emptyMap()
        val bind = keys.joinToString(",") { "?" }
        val sql = "SELECT e.gameId,$presenceFields${UnifiedLibraryBrowseSql.from}" +
            "WHERE e.indexId=? AND e.gameId IN ($bind) LIMIT ${keys.size + 1}"
        OdinSearchProfile.plan(db, "presence.batch", sql)
        OdinSearchProfile.plan(db, "presence.per-card", "SELECT $presenceFields${UnifiedLibraryBrowseSql.from}" +
            "WHERE e.indexId=? AND e.gameId=? LIMIT 2")
        return db.usePrepared(sql) { row ->
            row.bindText(1, pin.head.indexId)
            keys.forEachIndexed { position, key -> row.bindText(position + 2, key.gameId) }
            val result = HashMap<String, Presence>(keys.size)
            while (row.step()) {
                if (result.size >= keys.size || row.getColumnType(0) != 3) invalid()
                val id = row.getText(0)
                if (result.put(id, presence(row, 1)) != null) invalid()
            }
            if (result.size != keys.size || keys.any { !result.containsKey(it.gameId) }) invalid()
            result
        }
    }

    /** Current local folder presence through the fixed Root predicate; exactly one joined row per pinned entry. */
    private suspend fun localPresence(db: PooledConnection, indexId: UUID, gameId: UUID): Presence =
        db.usePrepared("SELECT $presenceFields${UnifiedLibraryBrowseSql.from}" +
            "WHERE e.indexId=? AND e.gameId=? LIMIT 2") { row ->
            row.bindText(1, indexId.toString()); row.bindText(2, gameId.toString())
            if (!row.step()) invalid()
            val record = presence(row, 0)
            if (row.step()) invalid()
            record
        }

    private fun presence(row: SQLiteStatement, offset: Int): Presence {
        val shown = row.getLong(offset) == 1L
        val availability = if (row.isNull(offset + 1)) null else {
            if (row.getColumnType(offset + 1) != 1) invalid()
            row.getLong(offset + 1).also { if (it !in 0..1) invalid() }
        }
        return Presence(shown, availability)
    }

    /** The exact selected collection member at the game's current link (288). */
    private suspend fun member(db: PooledConnection, collection: LibraryCollectionSelector, gameId: UUID,
        link: Long): Boolean = db.usePrepared("SELECT 1 FROM library_collection_member WHERE collectionId=? AND " +
        "gameId=? AND present=1 AND identityLinkRevision=? LIMIT 1") { row ->
        row.bindText(1, collection.collectionId.toString()); row.bindText(2, gameId.toString())
        row.bindLong(3, link); row.step()
    }

    /** One measured key row: types and byte bounds are checked in SQL before any text or blob is allocated. */
    private fun key(row: SQLiteStatement): Key {
        if (row.getText(1) != "text" || row.isNull(0) || row.getText(3) != "integer" || row.isNull(2)) invalid()
        val unknown = row.getLong(2)
        val bytes = when (row.getText(5)) {
            "null" -> null
            "blob" -> if (row.isNull(4)) invalid() else row.getBlob(4)
            else -> invalid()
        }
        val game = row.getText(0)
        if (unknown !in 0..1 || (unknown == 0L) != (bytes != null)) invalid()
        uuid(game)
        return Key(unknown, bytes, game)
    }

    /** SQLite BLOB order: unsigned bytes, then length; equal keys fall back to the binary UUID text. */
    private fun compare(a: Key, b: Key): Int {
        if (a.unknownOrder != b.unknownOrder) return a.unknownOrder.compareTo(b.unknownOrder)
        if (a.sortKey != null && b.sortKey != null) {
            for (index in 0 until minOf(a.sortKey.size, b.sortKey.size)) {
                val difference = (a.sortKey[index].toInt() and 255) - (b.sortKey[index].toInt() and 255)
                if (difference != 0) return difference
            }
            if (a.sortKey.size != b.sortKey.size) return a.sortKey.size.compareTo(b.sortKey.size)
        }
        return a.gameId.compareTo(b.gameId)
    }

    private fun sameBytes(a: ByteArray?, b: ByteArray?): Boolean =
        if (a == null || b == null) a == null && b == null else a.contentEquals(b)

    private fun uuid(value: String): UUID = try {
        UUID.fromString(value).also { if (it.toString() != value) invalid() }
    } catch (_: IllegalArgumentException) { invalid() }

    private fun invalid(): Nothing = reject(UnifiedLibraryBrowseRead.InvalidView)
    private fun reject(result: UnifiedLibraryBrowseRead): Nothing = throw Rejected(result)

    companion object {
        internal const val PAGE_SIZE = 48
        private const val MAX_SEED_SORT_BYTES = 4 * 1024 * 1024

        internal suspend fun hasPinnedProviderTargets(db: PooledConnection, pin: UnifiedLibraryViewPin): Boolean =
            db.usePrepared("SELECT 1 FROM game_provider_target t JOIN unified_library_entry e ON e.gameId=t.gameId " +
                "WHERE e.indexId=? LIMIT 1") { row ->
                row.bindText(1, pin.head.indexId)
                row.step()
            }

        /** Check the same complete head and default scope before consulting its persisted search input. */
        internal suspend fun searchIndexTotals(db: PooledConnection, pin: UnifiedLibraryViewPin,
            live: () -> Unit): UnifiedLibraryBrowseTotals? {
            return UnifiedLibraryBrowseCounts.read(db, pin, UnifiedLibraryChoiceScope.LIBRARY_VISIBLE,
                UnifiedLibrarySelector.All, null, live)
        }

        /** Key columns with SQL-side type and byte bounds; values are NULL unless already within bounds. */
        private const val KEY_COLUMNS =
            "CASE WHEN typeof(e.gameId)='text' AND length(CAST(e.gameId AS BLOB))=36 THEN e.gameId END," +
            "typeof(e.gameId)," +
            "CASE WHEN typeof(e.unknownOrder)='integer' THEN e.unknownOrder END,typeof(e.unknownOrder)," +
            "CASE WHEN typeof(e.sortKey)='blob' AND length(e.sortKey)<=16384 THEN e.sortKey END,typeof(e.sortKey)"

        suspend fun forStore(store: DurableStore, localeTag: String,
            genreStamp: EffectiveGenreStamp? = null, rankAllPlatforms: Boolean = false): UnifiedLibraryBrowseReader =
            UnifiedLibraryBrowseReader(store, store.snapshot().generation, LibraryBrowseTitles(localeTag), {},
                genreStamp, rankAllPlatforms)

        suspend fun forTesting(store: DurableStore, localeTag: String,
            beforeRead: suspend () -> Unit): UnifiedLibraryBrowseReader =
            UnifiedLibraryBrowseReader(store, store.snapshot().generation, LibraryBrowseTitles(localeTag), beforeRead)
    }
}
