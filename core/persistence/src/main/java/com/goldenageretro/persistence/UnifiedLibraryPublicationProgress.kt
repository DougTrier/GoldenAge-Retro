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
import com.goldenageretro.persistence.providers.AndroidGameLocator
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/**
 * One-shot, bounded-page unified Library publication (baseline 299). Each source page is read in its own pinned store
 * transaction. A separate writer rechecks each page's complete stamp before and after its writes. A scan may
 * commit two intermediate local pages together. Only output rows change. Canonical, source, choice, birth, user-state
 * and store_meta rows are untouched. An incomplete, interrupted or stale candidate never replaces the head. An active
 * candidate is only abandoned by an explicit exact restart.
 */
internal class UnifiedLibraryPublicationProgress private constructor(private val store: DurableStore,
    private val titles: LibraryBrowseTitles, private val beforeCommit: suspend (Int) -> Unit,
    private val leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE,
    private val scan: UnifiedScanPages? = null) {
    private class Rejected(val result: UnifiedLibraryPublication) : RuntimeException()
    private val lifecycle = Any()
    private var started = false
    // One publisher owns the gate until completion. Once empty, there are no older outputs to look for.
    private var checkHistory = true

    /**
     * Startup and resume. An unchanged inventory can still have different exclusions, removed packages,
     * or a previously interrupted publication. Prove the complete provider set against one head.
     * Never call PackageManager while holding a database lease. This grants no read or launch rights.
     */
    suspend fun currentForInventory(): Boolean {
        val (pin, providers) = store.libraryPublicationRead { meta, live ->
            val pin = UnifiedLibraryViewAuthority.read(this, meta, titles) ?: return@libraryPublicationRead null
            val build = pin.build
            if (pin.updatePending || pin.outputClock != build.outputRevision ||
                UnifiedLibraryQueries.active(this) != null)
                return@libraryPublicationRead null
            val games = UnifiedLibrarySourceQueries.providerGames(this, meta, titles, pin.currentSource, live)
                ?: return@libraryPublicationRead null
            val index = UUID.fromString(pin.head.indexId)
            totals(this, index, build.gameCount, build.localCount, build.providerOnlyCount, build.providerKindCount)
            var providerOnly = 0L
            var kinds = 0L
            val rows = games.map { game ->
                live()
                val row = UnifiedLibraryQueries.entry(this, index, game.gameId, titles)
                if (row != null) {
                    val draft = draft(game)
                    verifyEntry(row, expected(index, draft))
                    if (UnifiedLibraryQueries.kinds(this, index, game.gameId) != draft.providerKinds)
                        return@libraryPublicationRead null
                    if (game.local == null) providerOnly++
                    kinds += draft.providerKinds.size
                }
                game to (row != null)
            }
            if (providerOnly != build.providerOnlyCount || kinds != build.providerKindCount)
                return@libraryPublicationRead null
            live()
            pin to rows
        } ?: return false
        for ((game, included) in providers) {
            currentCoroutineContext().ensureActive()
            if (included == passedOver(game)) return false
        }
        return store.libraryPublicationRead { meta, live ->
            UnifiedLibraryViewAuthority.verify(this, meta, titles, pin)
            live()
            UnifiedLibraryQueries.active(this) == null
        }
    }

    suspend fun publish(restart: UnifiedLibraryRestart? = null): UnifiedLibraryPublication {
        synchronized(lifecycle) { if (started) return UnifiedLibraryPublication.Closed; started = true }
        // The durable candidate alone cannot distinguish a live inventory refresh from an interrupted one.
        // Never queue a restart behind a live publisher or take over its next page.
        if (!store.unifiedPublicationGate.tryLock()) return UnifiedLibraryPublication.Changed
        return try {
            publishOwned(restart)
        } finally {
            store.unifiedPublicationGate.unlock()
        }
    }

    private suspend fun publishOwned(restart: UnifiedLibraryRestart?): UnifiedLibraryPublication {
        // The caller's own job: the store transaction runs NonCancellable, so this is the only cancellation signal.
        val caller = currentCoroutineContext()
        val id = UUID.randomUUID()
        var previous: UnifiedLibraryBuildRow? = null
        var after: UnifiedLibrarySourceCursor? = null
        var pageNumber = 0
        var finalAttempted = false
        try {
            while (true) {
                caller.ensureActive()
                val cursor = after
                val read = store.assetTransaction { meta -> sourcePage(this, meta, cursor) }
                if (read !is UnifiedLibrarySourceRead.Page) return UnifiedLibraryPublication.SourceChanged
                val prepared = drafts(read, cursor)
                beforeCommit(pageNumber)
                // Cancellation observed here is genuine and certain: nothing of this page has been attempted.
                caller.ensureActive()
                if (scan != null && scan.canStartPair(previous != null, checkHistory, read.next != null,
                        prepared.count { it.local != null && it.providerKinds.isEmpty() })) {
                    val second = store.assetTransaction { meta ->
                        sourcePage(this, meta, read.next, localContinuationOnly = true)
                    }
                    if (second is UnifiedLibrarySourceRead.Page && second.next != null &&
                        second.games.all { it.local != null && it.providerTargets.isEmpty() }) {
                        val following = drafts(second, read.next)
                        beforeCommit(Math.addExact(pageNumber, 1))
                        previous = ScanTrace.time("unified.paired_txn") {
                            scan.commitPair(store,
                                { meta -> commit(meta, caller, id, read, prepared, previous, cursor, null) },
                                { meta, prior -> commit(meta, caller, id, second, following, prior, read.next, null) })
                        }
                        after = second.next
                        pageNumber = Math.addExact(pageNumber, 2)
                        yield()
                        continue
                    }
                    // Ineligible lookahead is discarded. Read it normally after this page commits.
                    caller.ensureActive()
                    scan.checkRunning()
                }
                val terminal = read.next == null
                if (terminal) finalAttempted = true
                val next = ScanTrace.time(if (terminal) "unified.final_txn" else "unified.page_txn") {
                    store.assetTransaction { meta ->
                        commit(meta, caller, id, read, prepared, previous, cursor,
                            if (pageNumber == 0) restart else null)
                    }
                }
                previous = next
                if (terminal) return UnifiedLibraryPublication.Published(id, read.stamp, next.gameCount)
                // The exact last returned game, never the reader's lookahead row.
                after = read.next
                pageNumber = Math.addExact(pageNumber, 1)
                yield()
            }
        } catch (failure: Rejected) { return failure.result }
        catch (_: ObservedOutcomeInvalid) { return UnifiedLibraryPublication.InvalidSnapshot }
        catch (_: ArithmeticException) { return UnifiedLibraryPublication.LimitReached }
        catch (_: CancellationException) {
            return if (finalAttempted) UnifiedLibraryPublication.PublicationUncertain
                else UnifiedLibraryPublication.Cancelled
        }
        catch (_: android.database.SQLException) { return UnifiedLibraryPublication.PublicationUncertain }
        catch (_: IOException) { return UnifiedLibraryPublication.PublicationUncertain }
    }

    /** Structural source corruption and refused collation are an invalid snapshot; cancellation stays cancellation. */
    private suspend fun sourcePage(db: PooledConnection, meta: StoreMeta,
        after: UnifiedLibrarySourceCursor?, localContinuationOnly: Boolean = false): UnifiedLibrarySourceRead? = try {
        UnifiedLibrarySourceQueries.readPage(db, meta, titles, after, localContinuationOnly)
    } catch (failure: CancellationException) { throw failure }
    catch (_: IllegalStateException) { reject(UnifiedLibraryPublication.InvalidSnapshot) }
    catch (_: IllegalArgumentException) { reject(UnifiedLibraryPublication.InvalidSnapshot) }

    /** The page's own order and continuation, then one reviewed draft per game with independently derived kinds. */
    private fun drafts(page: UnifiedLibrarySourceRead.Page,
        after: UnifiedLibrarySourceCursor?): List<UnifiedLibrarySourceDraft> {
        if (after != null && page.stamp != after.stamp) reject(UnifiedLibraryPublication.SourceChanged)
        val games = page.games
        if (games.size > UnifiedLibrarySourceQueries.PAGE_SIZE || (after != null && games.isEmpty()))
            reject(UnifiedLibraryPublication.InvalidSnapshot)
        var previous = after?.afterGameId?.toString()
        for (game in games) {
            val text = game.gameId.toString()
            if (previous != null && previous >= text) reject(UnifiedLibraryPublication.InvalidSnapshot)
            previous = text
        }
        val next = page.next
        if (next != null && (games.size != UnifiedLibrarySourceQueries.PAGE_SIZE || next.stamp != page.stamp ||
                next.afterGameId != games.last().gameId)) reject(UnifiedLibraryPublication.InvalidSnapshot)
        // Checked over every source game above; only then are left-out provider games passed over (INV-540).
        return try { games.filterNot(::passedOver).map(::draft) }
        catch (_: IllegalArgumentException) { reject(UnifiedLibraryPublication.InvalidSnapshot) }
    }

    /** A provider-only game whose every retained target is a left-out Android app; a local game is never one. */
    private fun passedOver(game: UnifiedLibrarySourceGame): Boolean = game.local == null &&
        game.providerTargets.isNotEmpty() && game.providerTargets.all {
            val locator = it.target.locator
            locator is AndroidGameLocator && leftOut.leftOut(locator)
        }

    private fun draft(game: UnifiedLibrarySourceGame): UnifiedLibrarySourceDraft {
        val draft = UnifiedLibrarySourceTitles.draft(game, titles)
        val kinds = game.providerTargets.map { it.target.locator.kind.wire }.distinct().sorted()
        val local = game.local
        val origin = if (local != null) UnifiedLibrarySourceOrigin.LOCAL else UnifiedLibrarySourceOrigin.PROVIDER
        if (draft.gameId != game.gameId || draft.identityLinkRevision != game.identityLinkRevision ||
            draft.identityLinkRevision <= 0 || draft.origin != origin || draft.local != local ||
            draft.firstSeenMillis != game.firstSeenMillis || (draft.firstSeenMillis ?: 0L) < 0L ||
            draft.providerKinds != kinds || kinds.size > UnifiedLibrarySourceQueries.MAX_TARGETS)
            reject(UnifiedLibraryPublication.InvalidSnapshot)
        val exact = if (local != null) draft.platformId == local.platformId &&
            draft.classification == local.classification && draft.unavailable == local.unavailable
        // A provider entry fabricates no locator, platform or availability. Its birth is proven in the commit: the
        // verified original birth, or null only for a direct legacy local identity without one (Root, 298/INV-07/370).
        else draft.platformId == null && draft.unavailable == null && kinds.isNotEmpty()
        if (!exact) reject(UnifiedLibraryPublication.InvalidSnapshot)
        return draft
    }

    private suspend fun PooledConnection.commit(meta: StoreMeta, caller: CoroutineContext, id: UUID,
        page: UnifiedLibrarySourceRead.Page,
        drafts: List<UnifiedLibrarySourceDraft>, previous: UnifiedLibraryBuildRow?, after: UnifiedLibrarySourceCursor?,
        restart: UnifiedLibraryRestart?): UnifiedLibraryBuildRow {
        caller.ensureActive()
        val stamp = page.stamp
        source(this, meta, stamp)
        if (previous != null && UnifiedLibraryQueries.source(previous) != stamp)
            reject(UnifiedLibraryPublication.SourceChanged)
        val prior = candidate(this, id, stamp, previous, restart)
        // The live source cursor advances even across a wholly excluded prefix. The durable output must
        // keep a null cursor until it has an entry. Only this operation can continue its exact prior build.
        val expectedAfter = if (prior.gameCount == 0L) null else after?.afterGameId?.toString()
        if ((previous == null) != (after == null) || UnifiedLibraryQueries.source(prior) != stamp ||
            prior.afterGameId != expectedAfter)
            reject(UnifiedLibraryPublication.InvalidSnapshot)
        val start = UnifiedLibraryEpoch.current(this) ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
        if (start != prior.outputRevision) reject(UnifiedLibraryPublication.Changed)
        val games = plus(prior.gameCount, drafts.size.toLong())
        val local = plus(prior.localCount, drafts.count { it.origin == UnifiedLibrarySourceOrigin.LOCAL }.toLong())
        val providerOnly = plus(prior.providerOnlyCount,
            drafts.count { it.origin == UnifiedLibrarySourceOrigin.PROVIDER }.toLong())
        var kindRows = 0L
        for (draft in drafts) kindRows = plus(kindRows, draft.providerKinds.size.toLong())
        val kinds = plus(prior.providerKindCount, kindRows)
        if (plus(local, providerOnly) != games) reject(UnifiedLibraryPublication.InvalidSnapshot)
        // Once there is output, retain the source page's own last ID, including a passed-over suffix.
        val last = if (games == 0L) null else {
            page.games.lastOrNull()?.gameId?.toString() ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
        }
        for (draft in drafts) if (draft.origin == UnifiedLibrarySourceOrigin.PROVIDER) birth(this, draft)
        caller.ensureActive()
        val retired = if (checkHistory) UnifiedOutputRetirement.step(this, prior) else 0L
        if (retired == 0L) checkHistory = false
        caller.ensureActive()
        // Never batch a page with skipped games, provider targets or shared identities.
        // At 48 rows this uses 864 parameters. Larger pages fall back to individual statements.
        // Group statements only inside the existing transaction. Epoch and readback checks still cover every row.
        val localPage = drafts.size in 2..(999 / ENTRY_COLUMNS) && drafts.size == page.games.size &&
            kindRows == 0L && drafts.all { it.origin == UnifiedLibrarySourceOrigin.LOCAL && it.local != null }
        if (localPage) insert(this, id, drafts)
        else for (draft in drafts) insert(this, id, listOf(draft))
        // Every entry and kind insert or deletion advances the guarded output clock by exactly one.
        val clock = UnifiedLibraryEpoch.current(this) ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
        val inserted = plus(drafts.size.toLong(), kindRows)
        if (clock != plus(plus(start, retired), inserted)) reject(UnifiedLibraryPublication.InvalidSnapshot)
        readback(this, id, prior.afterGameId, drafts)
        val terminal = page.next == null
        if (terminal) ScanTrace.time("unified.final_totals") { totals(this, id, games, local, providerOnly, kinds) }
        val expected = plus(clock, if (terminal) 2L else 1L)
        val revision = plus(prior.buildRevision, 1L)
        usePrepared("UPDATE unified_library_build SET phase=?,activeSlot=?,afterGameId=?,buildRevision=?," +
            "outputRevision=?,gameCount=?,localCount=?,providerOnlyCount=?,providerKindCount=? WHERE indexId=? " +
            "AND buildRevision=? AND outputRevision=? AND phase='building' AND activeSlot=1") {
            it.bindText(1, if (terminal) "published" else "building")
            if (terminal) it.bindNull(2) else it.bindLong(2, 1)
            if (last == null) it.bindNull(3) else it.bindText(3, last)
            it.bindLong(4, revision); it.bindLong(5, expected)
            it.bindLong(6, games); it.bindLong(7, local); it.bindLong(8, providerOnly); it.bindLong(9, kinds)
            it.bindText(10, id.toString()); it.bindLong(11, prior.buildRevision); it.bindLong(12, prior.outputRevision)
            it.step()
        }
        one(this)
        val expectedRow = prior.copy(phase = if (terminal) "published" else "building",
            activeSlot = if (terminal) null else 1, afterGameId = last, buildRevision = revision,
            outputRevision = expected, gameCount = games, localCount = local, providerOnlyCount = providerOnly,
            providerKindCount = kinds)
        if (UnifiedLibraryQueries.read(this, id) != expectedRow) reject(UnifiedLibraryPublication.InvalidSnapshot)
        if (UnifiedLibraryEpoch.current(this) != plus(clock, 1L)) reject(UnifiedLibraryPublication.InvalidSnapshot)
        // The head moves only here: the complete, verified, final transaction.
        if (terminal) ScanTrace.time("unified.head_write") { publishHead(this, id) }
        if (UnifiedLibraryQueries.active(this) != (if (terminal) null else expectedRow))
            reject(UnifiedLibraryPublication.InvalidSnapshot)
        if (UnifiedLibraryEpoch.current(this) != expected) reject(UnifiedLibraryPublication.InvalidSnapshot)
        source(this, meta, stamp)
        return expectedRow
    }

    /** The page's complete source stamp must still be current; a corrupt authority is never a matching stamp. */
    private suspend fun source(db: PooledConnection, meta: StoreMeta, stamp: UnifiedLibrarySourceStamp) {
        val current = try { UnifiedLibrarySourceAuthority.read(db, meta, titles) }
            catch (failure: CancellationException) { throw failure }
            catch (_: IllegalStateException) { reject(UnifiedLibraryPublication.InvalidSnapshot) }
        if (current != stamp) reject(UnifiedLibraryPublication.SourceChanged)
    }

    /**
     * Provider-origin presentation against the current canonical and birth authority in this pinned transaction. A
     * stored original birth must equal the draft exactly. Unknown birth is kept unknown only when the identity is a
     * direct eligible local_library one with no stored birth; a provider_library identity always needs its birth.
     * Origin is presentation, not identity kind. Nothing is written, invented or dropped here.
     */
    private suspend fun birth(db: PooledConnection, draft: UnifiedLibrarySourceDraft) {
        val proven = try {
            val link = GameProviderStored.canonicalLink(db, draft.gameId)
            val stored = ProviderLibraryStored.birth(db, draft.gameId)
            val exact = if (stored != null) stored.firstSeenMillis == draft.firstSeenMillis
                else draft.firstSeenMillis == null && kind(db, draft.gameId) == "local_library"
            link == draft.identityLinkRevision && exact
        } catch (failure: CancellationException) { throw failure }
        catch (_: IllegalStateException) { reject(UnifiedLibraryPublication.InvalidSnapshot) }
        if (!proven) reject(UnifiedLibraryPublication.InvalidSnapshot)
    }

    /** The direct identity kind, typed and bounded in SQL before it is read; missing or duplicated refuses. */
    private suspend fun kind(db: PooledConnection, gameId: UUID): String = db.usePrepared(
        "SELECT CASE WHEN typeof(kind)='text' AND length(CAST(kind AS BLOB)) BETWEEN 1 AND 64 THEN kind ELSE NULL END " +
            "FROM game_identity WHERE gameId=?") {
        it.bindText(1, gameId.toString())
        if (!it.step() || it.isNull(0)) reject(UnifiedLibraryPublication.InvalidSnapshot)
        val kind = it.getText(0)
        if (it.step()) reject(UnifiedLibraryPublication.InvalidSnapshot)
        kind
    }

    /** Exactly one active candidate; an existing one is abandoned only by an exact explicit restart. */
    private suspend fun candidate(db: PooledConnection, id: UUID, stamp: UnifiedLibrarySourceStamp,
        previous: UnifiedLibraryBuildRow?, restart: UnifiedLibraryRestart?): UnifiedLibraryBuildRow {
        var clock = UnifiedLibraryEpoch.current(db) ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
        val active = UnifiedLibraryQueries.active(db)
        if (previous != null) {
            if (active != previous || active.indexId != id.toString() || active.outputRevision != clock)
                reject(UnifiedLibraryPublication.Changed)
            return active
        }
        if (active != null) {
            if (restart == null)
                reject(UnifiedLibraryPublication.RestartRequired(UUID.fromString(active.indexId), active.buildRevision))
            if (active.indexId != restart.activeId.toString() || active.buildRevision != restart.revision ||
                active.outputRevision != clock) reject(UnifiedLibraryPublication.Changed)
            val abandoned = active.copy(phase = "abandoned", activeSlot = null,
                buildRevision = plus(active.buildRevision, 1L), outputRevision = plus(clock, 1L))
            db.usePrepared("UPDATE unified_library_build SET phase='abandoned',activeSlot=NULL,buildRevision=?," +
                "outputRevision=? WHERE indexId=? AND buildRevision=? AND outputRevision=? AND phase='building' " +
                "AND activeSlot=1") {
                it.bindLong(1, abandoned.buildRevision); it.bindLong(2, abandoned.outputRevision)
                it.bindText(3, active.indexId); it.bindLong(4, active.buildRevision); it.bindLong(5, active.outputRevision)
                it.step()
            }
            one(db)
            if (UnifiedLibraryQueries.read(db, restart.activeId) != abandoned || UnifiedLibraryQueries.active(db) != null)
                reject(UnifiedLibraryPublication.InvalidSnapshot)
            clock = UnifiedLibraryEpoch.current(db) ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
            if (clock != abandoned.outputRevision) reject(UnifiedLibraryPublication.InvalidSnapshot)
        } else if (restart != null) reject(UnifiedLibraryPublication.Changed)
        if (stamp.localeTag != titles.locale.toLanguageTag() || stamp.sortVersion != titles.sortVersion ||
            stamp.normalizerVersion != titles.normalizerVersion || UnifiedLibraryQueries.read(db, id) != null)
            reject(UnifiedLibraryPublication.InvalidSnapshot)
        val provider = stamp.provider
        val seed = UnifiedLibraryBuildRow(id.toString(), provider.generation.toString(), provider.epoch,
            provider.storeRevision, stamp.browseId?.toString(), stamp.browseHeadRevision, stamp.browseClock,
            stamp.membershipRevision, stamp.localeTag, stamp.sortVersion, stamp.normalizerVersion, "building", 1, null,
            1, plus(clock, 1L), 0, 0, 0, 0)
        db.usePrepared("INSERT INTO unified_library_build(indexId,ownerGeneration,sourceEpoch,sourceStoreRevision," +
            "sourceBrowseId,sourceBrowseHeadRevision,sourceBrowseClock,sourceMembershipRevision,localeTag,sortVersion," +
            "normalizerVersion,phase,activeSlot,afterGameId,buildRevision,outputRevision,gameCount,localCount," +
            "providerOnlyCount,providerKindCount) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)") {
            it.bindText(1, seed.indexId); it.bindText(2, seed.ownerGeneration)
            it.bindLong(3, seed.sourceEpoch); it.bindLong(4, seed.sourceStoreRevision)
            val browseId = seed.sourceBrowseId; val browseHead = seed.sourceBrowseHeadRevision
            if (browseId == null) it.bindNull(5) else it.bindText(5, browseId)
            if (browseHead == null) it.bindNull(6) else it.bindLong(6, browseHead)
            it.bindLong(7, seed.sourceBrowseClock); it.bindLong(8, seed.sourceMembershipRevision)
            it.bindText(9, seed.localeTag); it.bindText(10, seed.sortVersion); it.bindLong(11, seed.normalizerVersion)
            it.bindText(12, seed.phase); it.bindLong(13, 1); it.bindNull(14)
            it.bindLong(15, seed.buildRevision); it.bindLong(16, seed.outputRevision)
            for (index in 17..20) it.bindLong(index, 0)
            it.step()
        }
        one(db)
        // The whole seed and the clock, not merely changes().
        if (UnifiedLibraryQueries.read(db, id) != seed || UnifiedLibraryQueries.active(db) != seed ||
            UnifiedLibraryQueries.source(seed) != stamp) reject(UnifiedLibraryPublication.InvalidSnapshot)
        if (UnifiedLibraryEpoch.current(db) != seed.outputRevision) reject(UnifiedLibraryPublication.InvalidSnapshot)
        return seed
    }

    /** Plain inserts only: an existing row is a conflict that aborts, never something to replace or ignore. */
    private suspend fun insert(db: PooledConnection, id: UUID, drafts: List<UnifiedLibrarySourceDraft>) {
        val values = if (drafts.size == 1) ENTRY_VALUES else drafts.joinToString(",") { ENTRY_VALUES }
        db.usePrepared("INSERT INTO unified_library_entry(indexId,gameId,identityLinkRevision,origin,originBuildId," +
            "sourceGenerationId,sourceDocumentId,firstSeenMillis,providerKindCount,platformId,classification," +
            "unavailable,displayTitle,titleOrigin,normalizedTitle,alphaGroup,unknownOrder,sortKey) " +
            "VALUES $values") { statement ->
            for ((index, draft) in drafts.withIndex()) {
                val row = expected(id, draft)
                val base = index * ENTRY_COLUMNS
                fun text(column: Int, value: String?) {
                    if (value == null) statement.bindNull(base + column) else statement.bindText(base + column, value)
                }
                fun long(column: Int, value: Long?) {
                    if (value == null) statement.bindNull(base + column) else statement.bindLong(base + column, value)
                }
                text(1, row.indexId); text(2, row.gameId); long(3, row.identityLinkRevision); text(4, row.origin)
                text(5, row.originBuildId); text(6, row.sourceGenerationId); text(7, row.sourceDocumentId)
                long(8, row.firstSeenMillis); long(9, row.providerKindCount); text(10, row.platformId)
                text(11, row.classification); long(12, row.unavailable); text(13, row.displayTitle)
                text(14, row.titleOrigin); text(15, row.normalizedTitle); text(16, row.alphaGroup)
                long(17, row.unknownOrder)
                val key = row.sortKey
                if (key == null) statement.bindNull(base + 18) else statement.bindBlob(base + 18, key)
            }
            statement.step()
        }
        changes(db, drafts.size.toLong())
        for (draft in drafts) for (kind in draft.providerKinds) {
            db.usePrepared("INSERT INTO unified_library_kind(indexId,gameId,kind) VALUES (?,?,?)") {
                it.bindText(1, id.toString()); it.bindText(2, draft.gameId.toString()); it.bindText(3, kind); it.step()
            }
            one(db)
        }
    }

    private fun expected(id: UUID, draft: UnifiedLibrarySourceDraft): UnifiedLibraryEntryRow {
        val local = draft.local
        return UnifiedLibraryEntryRow(id.toString(), draft.gameId.toString(), draft.identityLinkRevision,
            if (draft.origin == UnifiedLibrarySourceOrigin.LOCAL) "local" else "provider",
            local?.originBuildId?.toString(), local?.sourceGenerationId?.toString(), local?.sourceDocumentId,
            draft.firstSeenMillis, draft.providerKinds.size.toLong(), draft.platformId, draft.classification,
            draft.unavailable?.let { if (it) 1L else 0L }, draft.displayTitle, draft.titleOrigin,
            draft.normalizedTitle, draft.alphaGroup, draft.unknownOrder, draft.sortKey)
    }

    private fun verifyEntry(row: UnifiedLibraryEntryRow, wanted: UnifiedLibraryEntryRow) {
        val key = row.sortKey; val wantedKey = wanted.sortKey
        val sameKey = if (wantedKey == null) key == null else key != null && key.contentEquals(wantedKey)
        if (row.copy(sortKey = null) != wanted.copy(sortKey = null) || !sameKey)
            reject(UnifiedLibraryPublication.InvalidSnapshot)
    }

    /** Exactly the rows just written, in source order, with content-equal sort keys and kind lists. */
    private suspend fun readback(db: PooledConnection, id: UUID, after: String?, drafts: List<UnifiedLibrarySourceDraft>) {
        val rows = UnifiedLibraryQueries.entries(db, id, after?.let(UUID::fromString), titles)
        if (rows.size != drafts.size) reject(UnifiedLibraryPublication.InvalidSnapshot)
        for ((row, draft) in rows.zip(drafts)) {
            verifyEntry(row, expected(id, draft))
        }
        if (scan != null && drafts.all { it.providerKinds.isEmpty() }) {
            if (UnifiedLibraryQueries.hasAnyKinds(db, id, drafts.map { it.gameId }))
                reject(UnifiedLibraryPublication.InvalidSnapshot)
            return
        }
        for (draft in drafts) {
            if (UnifiedLibraryQueries.kinds(db, id, draft.gameId) != draft.providerKinds)
                reject(UnifiedLibraryPublication.InvalidSnapshot)
        }
    }

    /** Independent bounded SQL totals; a missing, extra or miscounted row refuses the whole publication. */
    private suspend fun totals(db: PooledConnection, id: UUID, games: Long, local: Long, providerOnly: Long, kinds: Long) {
        val entry = "SELECT COUNT(*) FROM unified_library_entry WHERE indexId=?"
        val counted = listOf(
            count(db, entry, id) to games,
            count(db, "$entry AND origin='local'", id) to local,
            count(db, "$entry AND origin='provider'", id) to providerOnly,
            count(db, "SELECT COUNT(*) FROM unified_library_kind WHERE indexId=?", id) to kinds,
            count(db, "SELECT COUNT(*) FROM unified_library_entry e WHERE e.indexId=? AND " +
                "(typeof(e.providerKindCount)!='integer' OR e.providerKindCount!=(SELECT COUNT(*) FROM " +
                "unified_library_kind k WHERE k.indexId=e.indexId AND k.gameId=e.gameId))", id) to 0L,
            count(db, "SELECT COUNT(*) FROM unified_library_kind k WHERE k.indexId=? AND NOT EXISTS " +
                "(SELECT 1 FROM unified_library_entry e WHERE e.indexId=k.indexId AND e.gameId=k.gameId)", id) to 0L,
        )
        if (counted.any { (actual, wanted) -> actual != wanted }) reject(UnifiedLibraryPublication.InvalidSnapshot)
    }

    private suspend fun count(db: PooledConnection, sql: String, id: UUID): Long = db.usePrepared(sql) {
        it.bindText(1, id.toString())
        if (!it.step()) reject(UnifiedLibraryPublication.InvalidSnapshot)
        val value = it.getLong(0)
        if (it.step()) reject(UnifiedLibraryPublication.InvalidSnapshot)
        value
    }

    /** The prior head must itself be a published build; its successor revision is explicit, never reset. */
    private suspend fun publishHead(db: PooledConnection, id: UUID) {
        val prior = UnifiedLibraryQueries.head(db)
        if (prior != null) {
            val build = UnifiedLibraryQueries.read(db, UUID.fromString(prior.indexId))
                ?: reject(UnifiedLibraryPublication.InvalidSnapshot)
            if (build.phase != "published" || build.activeSlot != null || prior.indexId == id.toString() ||
                prior.revision <= 0) reject(UnifiedLibraryPublication.InvalidSnapshot)
        }
        val revision = plus(prior?.revision ?: 0L, 1L)
        if (prior == null) db.usePrepared("INSERT INTO unified_library_head(scopeKind,indexId,revision) " +
            "VALUES ('$SCOPE',?,?)") {
            it.bindText(1, id.toString()); it.bindLong(2, revision); it.step()
        } else db.usePrepared("UPDATE unified_library_head SET indexId=?,revision=? WHERE scopeKind='$SCOPE' " +
            "AND indexId=? AND revision=?") {
            it.bindText(1, id.toString()); it.bindLong(2, revision)
            it.bindText(3, prior.indexId); it.bindLong(4, prior.revision); it.step()
        }
        one(db)
        if (UnifiedLibraryQueries.head(db) != UnifiedLibraryHeadRow(SCOPE, id.toString(), revision))
            reject(UnifiedLibraryPublication.InvalidSnapshot)
    }

    private suspend fun one(db: PooledConnection) = changes(db, 1L)

    private suspend fun changes(db: PooledConnection, expected: Long) {
        if (!db.usePrepared("SELECT changes()") { it.step() && it.getLong(0) == expected && !it.step() })
            reject(UnifiedLibraryPublication.InvalidSnapshot)
    }

    private fun plus(a: Long, b: Long): Long = try { Math.addExact(a, b) }
        catch (_: ArithmeticException) { reject(UnifiedLibraryPublication.LimitReached) }
    private fun reject(result: UnifiedLibraryPublication): Nothing = throw Rejected(result)

    companion object {
        private const val SCOPE = "unified_library"
        private const val ENTRY_COLUMNS = 18
        private const val ENTRY_VALUES = "(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"

        fun forStore(store: DurableStore, localeTag: String, beforeCommit: suspend (Int) -> Unit = {}) =
            UnifiedLibraryPublicationProgress(store, LibraryBrowseTitles(localeTag), beforeCommit)

        /** No external hooks. Stop is checked again under writer admission between the two pages. */
        fun forScan(store: DurableStore, localeTag: String, leftOut: UnifiedLibraryLeftOut,
            stopped: AtomicBoolean): UnifiedLibraryPublicationProgress {
            val scan = UnifiedScanPages(stopped)
            return UnifiedLibraryPublicationProgress(
                store, LibraryBrowseTitles.forScan(localeTag), { scan.checkRunning() }, leftOut.forPublication(), scan,
            )
        }

        /** As [forStore], passing over the provider games [leftOut] names (INV-540). */
        fun leavingOut(store: DurableStore, localeTag: String, leftOut: UnifiedLibraryLeftOut,
            beforeCommit: suspend (Int) -> Unit = {}) =
            UnifiedLibraryPublicationProgress(
                store, LibraryBrowseTitles(localeTag), beforeCommit, leftOut.forPublication(),
            )
    }
}
