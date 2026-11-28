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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline449 Task 3: the ORIGINAL single-game [UnifiedLibraryGameAdmission.published] and the candidate
 * transaction-owned [UnifiedLibraryGameAdmission.Batch] over identical ordered requests in the SAME store-owned
 * transaction, on real disposable stores built only through the accepted scan, browse, provider and unified
 * publishers (the recipes of UnifiedLibraryGameStatesTest and UnifiedLibrarySourceQueriesTest), with corruption only
 * through the same named disposable damage helper. Each expected outcome — every Boolean, then the first failure's
 * index, class and message — is written down from the fixture commands BEFORE either route runs; both routes must
 * equal it, so agreement between two implementations alone never certifies them. Existing source/user corruption and
 * final-fence tests are reused intact rather than duplicated. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedAdmissionBatchEquivalenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** One route's observation: Booleans in request order, then its first failure, if any. */
    private data class Outcome(val results: List<Boolean>, val failureIndex: Int? = null,
        val failureClass: String? = null, val failureMessage: String? = null)

    @Test fun mixedLocalProviderFolderExcludedAndUnpublishedGamesMatchTheirCommands() = withStore { f ->
        val mixed = mixed(f)
        val games = listOf(mixed.retainedLocal, mixed.localOnly, mixed.providerOnly, mixed.unpublished, UUID.randomUUID())
        compare(f.store, games, Outcome(listOf(true, true, true, false, false)))

        // Folder exclusion applies immediately: the local-only game leaves, the retained target keeps its game.
        val root = rootId(f.store, "root-0")
        LibraryFolderScopes(f.store, FlowNoSubfolders).remove(root)
        assertEquals(listOf(listOf("removed")),
            rows(f.store, "SELECT availability FROM library_root WHERE rootId=?", root))
        compare(f.store, games, Outcome(listOf(true, false, true, false, false)))
    }

    @Test fun legacyHeadAbsentAndOwnerOrEpochMismatchMatchTheirCommands() = runBlocking {
        withLibraryScanFixture { f ->
            // No unified publication: the per-game legacy local-only query decides every canonical game.
            f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
            val locals = localGames(f.store)
            assertEquals(2, locals.size)
            val provider = providerGame(f.store)
            assertTrue(rows(f.store, "SELECT 1 FROM unified_library_head").isEmpty())
            compare(f.store, locals + provider + UUID.randomUUID(), Outcome(listOf(true, true, false, false)))
        }
        for (sql in listOf("UPDATE unified_library_build SET sourceEpoch=sourceEpoch+1",
            "UPDATE unified_library_build SET ownerGeneration='${UUID.randomUUID()}'")) withLibraryScanFixture { f ->
            val mixed = mixed(f)
            damage(f, "unified_library_build", sql)
            compare(f.store, listOf(mixed.retainedLocal, mixed.localOnly, mixed.providerOnly, UUID.randomUUID()),
                Outcome(listOf(false, false, false, false)))
        }
    }

    @Test fun sharedHeadFailuresOccurOnlyAtTheFirstEligibleCanonicalGame() = runBlocking {
        // Collation: absent, tombstoned and alias identities return false before any shared read.
        withLibraryScanFixture { f ->
            val ineligible = ineligibleGames(f.store)
            val eligible = providerGame(f.store)
            assertPublished(f.store)
            retire(f, ineligible)
            damage(f, "unified_library_build", "UPDATE unified_library_build SET sortVersion='changed-collation'")
            compare(f.store, ineligible.requests + eligible, Outcome(listOf(false, false, false), 3, ISE,
                "Unified admission collation changed"))
        }
        // Malformed head: the same ineligible prefix stays false; the first eligible game reaches the head.
        withLibraryScanFixture { f ->
            val ineligible = ineligibleGames(f.store)
            val eligible = providerGame(f.store)
            assertPublished(f.store)
            retire(f, ineligible)
            damage(f, "unified_library_head", "UPDATE unified_library_head SET revision=0")
            compare(f.store, ineligible.requests + eligible, Outcome(listOf(false, false, false), 3,
                ObservedOutcomeInvalid::class.java.name, null))
        }
        // Identity corruption precedes the malformed shared head.
        withLibraryScanFixture { f ->
            val corrupt = providerGame(f.store)
            val eligible = providerGame(f.store)
            assertPublished(f.store)
            damage(f, "game_identity", "UPDATE game_identity SET tombstoned='yes' WHERE gameId='$corrupt'")
            damage(f, "unified_library_head", "UPDATE unified_library_head SET revision=0")
            compare(f.store, listOf(corrupt, eligible), Outcome(emptyList(), 0, ISE,
                "Corrupt numerics or boolean flag in game_identity"))
        }
    }

    @Test fun aRetainedTargetBeyondItsBoundRefusesInBothRoutes() = withStore { f ->
        val mixed = mixed(f)
        val store = f.store
        val link = link(store, mixed.retainedLocal)
        val source = UUID.randomUUID(); val configured = configure(store, source)
        // One target already observed in mixed(); 127 more reach the 128 bound through the real writer.
        (1 until UnifiedLibrarySourceQueries.MAX_TARGETS)
            .map { observation(mixed.retainedLocal, link, "games.local.B$it") }
            .chunked(ProviderStoreLimits.MAX_OBSERVATIONS)
            .forEach { write(store, ProviderAction.Observe(source, configured.revision, it)) }
        assertEquals(listOf(listOf(UnifiedLibrarySourceQueries.MAX_TARGETS.toString())), rows(store,
            "SELECT COUNT(*) FROM game_provider_target WHERE gameId=?", mixed.retainedLocal.toString()))
        compare(store, listOf(mixed.retainedLocal), Outcome(listOf(true)))
        val copied = rows(store, "SELECT targetId FROM game_provider_target WHERE gameId=? ORDER BY targetId LIMIT 1",
            mixed.retainedLocal.toString()).single()[0]!!
        damage(f, "game_provider_target", "INSERT INTO game_provider_target(targetId,gameId,instanceId,itemId," +
            "observedLabel,locator,locatorDigest,configurationRevision,observationRevision) SELECT " +
            "'${UUID.randomUUID()}',gameId,instanceId,itemId||'-extra',observedLabel,locator,locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target WHERE targetId='$copied'")
        compare(store, listOf(mixed.localOnly, mixed.retainedLocal), Outcome(listOf(true), 1, ISE,
            "Unified admission targets exceed bound"))
    }

    @Test fun aFreshContextPerCallReadsAPublicationChangeBetweenBatches() = withStore { f ->
        val mixed = mixed(f)
        val store = f.store
        val game = mixed.unpublished
        val link = link(store, game)
        compare(store, listOf(game), Outcome(listOf(false)))
        val lookups = listOf(UserGenreLookup(game, link))
        val before = EffectiveGenreSearch.batch(store, checkNotNull(EffectiveGenreSearch.stamp(store)), lookups)
        assertEquals(EffectiveGenreBatch.Ready(mapOf(game to GenreProvenance.Resolution.None)), before)

        assertPublished(store)
        compare(store, listOf(game), Outcome(listOf(true)))
        val snapshot = store.snapshot()
        val written = UserGameGenres.forTesting(store).set(UserGenreRequest(snapshot.generation, snapshot.epoch,
            UUID.randomUUID(), game, link, 0, GenreWords.VERSION, listOf("puzzle"), 1_000))
        assertTrue("the user choice for the newly published game is durable: $written",
            written is UserGenreWrite.Durable)
        val after = EffectiveGenreSearch.batch(store, checkNotNull(EffectiveGenreSearch.stamp(store)), lookups)
        assertTrue("a fresh batch reads the new head: $after", after is EffectiveGenreBatch.Ready)
        val resolved = (after as EffectiveGenreBatch.Ready).resolutions.getValue(game)
        assertTrue("the user choice resolves: $resolved", resolved is GenreProvenance.Resolution.Resolved)
        resolved as GenreProvenance.Resolution.Resolved
        assertEquals(setOf("puzzle"), resolved.genreIds)
        assertTrue(resolved.provenance is GenreProvenance.Provenance.User)
    }

    @Test fun cancellationRemainsCancellationInBothRoutes() = withStore { f ->
        val mixed = mixed(f)
        for ((label, route) in listOf("original" to ORIGINAL, "candidate" to CANDIDATE)) {
            var before = false
            try {
                f.store.assetTransaction { meta ->
                    val admit = route(this, meta)
                    coroutineScope { cancel(); admit(mixed.providerOnly) }
                }
            } catch (_: CancellationException) { before = true }
            assertTrue("$label: cancelled before the first game", before)

            val answered = ArrayList<Boolean>()
            var between = false
            try {
                f.store.assetTransaction { meta ->
                    val admit = route(this, meta)
                    coroutineScope {
                        answered += admit(mixed.providerOnly)
                        cancel()
                        answered += admit(mixed.retainedLocal)
                    }
                }
            } catch (_: CancellationException) { between = true }
            assertTrue("$label: cancelled between games", between)
            assertEquals("$label: only the game before cancellation was answered", listOf(true), answered)
        }
    }

    /**
     * Root C1 (baseline449 E2): with a deliberately malformed unified head, (1) absent, tombstoned and alias IDs ONLY
     * give the independently expected all-false list in both routes without reading the head, and (2) the real
     * same-connection effective batch with exact-successor stale requested links for current canonical games is Ready
     * with every game None, because its `link != requested ||` short-circuit precedes admission. Neither half claims
     * an eligible success: eligible admission under this head is shown to fail before the damage is relied upon.
     */
    @Test fun allIneligibleAndStaleRequestedLinksNeverReachAMalformedHead() = runBlocking {
        withLibraryScanFixture { f ->
            val store = f.store
            val ineligible = ineligibleGames(store)
            val eligible = listOf(providerGame(store), providerGame(store))
            assertPublished(store)
            retire(f, ineligible)
            val links = eligible.map { link(store, it) }
            assertTrue("prerequisite: positive current links $links", links.all { it > 0 })
            assertEquals("prerequisite: canonical links equal the stored links", links, store.assetTransaction { _ ->
                eligible.map { UnifiedLibraryGameAdmission.canonicalLink(this, it) }
            })
            compare(store, eligible, Outcome(listOf(true, true)))

            damage(f, "unified_library_head", "UPDATE unified_library_head SET revision=0")
            assertEquals("prerequisite: the raw head damage is in place", listOf(listOf("0")),
                rows(store, "SELECT revision FROM unified_library_head"))
            compare(store, listOf(eligible.first()), Outcome(emptyList(), 0, ObservedOutcomeInvalid::class.java.name,
                null))

            // (1) All ineligible: no request reaches the shared head in either route.
            compare(store, ineligible.requests, Outcome(listOf(false, false, false)))

            // (2) Stale requested links (exact successors) through the real same-connection effective batch.
            val stale = eligible.zip(links) { game, link -> UserGenreLookup(game, link + 1) }
            val read = store.assetTransaction { meta ->
                val authority = checkNotNull(LibraryEffectiveGenreAuthorities.read(this, meta)) {
                    "prerequisite: a current effective authority"
                }
                EffectiveGenreSearch.batch(this, meta, authority, stale)
            }
            assertTrue("stale requests never reach the malformed head: $read", read is EffectiveGenreBatch.Ready)
            read as EffectiveGenreBatch.Ready
            assertEquals("exact requested IDs in request order", eligible, read.resolutions.keys.toList())
            eligible.forEach { assertEquals("$it is unknown", GenreProvenance.Resolution.None, read.resolutions[it]) }
            assertEquals("the links stay current; only the requests were stale", links, eligible.map { link(store, it) })
            assertEquals("the damaged head is untouched", listOf(listOf("0")),
                rows(store, "SELECT revision FROM unified_library_head"))
        }
    }

    /** Both routes in ONE store-owned transaction, original first, each against the independent expectation. */
    private suspend fun compare(store: DurableStore, games: List<UUID>, expected: Outcome) {
        val (original, candidate) = store.assetTransaction { meta ->
            observe(games, ORIGINAL(this, meta)) to observe(games, CANDIDATE(this, meta))
        }
        assertEquals("original single-game route", expected, original)
        assertEquals("candidate batch route", expected, candidate)
    }

    private suspend fun observe(games: List<UUID>, route: suspend (UUID) -> Boolean): Outcome {
        val results = ArrayList<Boolean>()
        for ((index, game) in games.withIndex()) {
            try {
                results += route(game)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return Outcome(results, index, failure::class.java.name, failure.message)
            }
        }
        return Outcome(results)
    }

    /** Two local games (one with a retained provider target), a published provider-only game and a later one. */
    private class Mixed(val retainedLocal: UUID, val localOnly: UUID, val providerOnly: UUID, val unpublished: UUID)

    private suspend fun mixed(f: LibraryScanFixture): Mixed {
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val locals = localGames(store)
        assertEquals("prerequisite: two published local games", 2, locals.size)
        val (retained, localOnly) = locals
        val source = UUID.randomUUID(); val configured = configure(store, source)
        write(store, ProviderAction.Observe(source, configured.revision,
            listOf(observation(retained, link(store, retained), "games.local.Main"))))
        val provider = providerGame(store)
        assertPublished(store)
        return Mixed(retained, localOnly, provider, providerGame(store))
    }

    /** An absent ID plus provider games later made tombstoned and an alias of [canonical]. */
    private class Ineligible(val tombstoned: UUID, val alias: UUID, val canonical: UUID) {
        val requests: List<UUID> = listOf(UUID.randomUUID(), tombstoned, alias)
    }

    private suspend fun ineligibleGames(store: DurableStore) =
        Ineligible(providerGame(store), providerGame(store), providerGame(store))

    /** After publication: tombstone and alias through controlled damage; every request then has no canonical link. */
    private suspend fun retire(f: LibraryScanFixture, games: Ineligible) {
        damage(f, "game_identity", "UPDATE game_identity SET tombstoned=1 WHERE gameId='${games.tombstoned}'")
        damage(f, "game_identity",
            "UPDATE game_identity SET canonicalGameId='${games.canonical}' WHERE gameId='${games.alias}'")
        f.store.assetTransaction { _ ->
            games.requests.forEach { assertEquals("prerequisite: $it is not canonical", null,
                UnifiedLibraryGameAdmission.canonicalLink(this, it)) }
        }
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    private suspend fun assertPublished(store: DurableStore) {
        val published = UnifiedLibraryPublicationProgress.forStore(store, "en-US").publish()
        assertTrue("prerequisite: unified publication ($published)", published is UnifiedLibraryPublication.Published)
    }

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = meta(store)
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))

    private fun observation(game: UUID, link: Long, activity: String): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title",
            AndroidGameLocator("games.local", activity, 0), 0)
    }

    /** One provider-born game through the actual provider command writer, with its own source and group. */
    private suspend fun providerGame(store: DurableStore): UUID {
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val game = UUID.randomUUID(); val target = UUID.randomUUID()
        write(store, ProviderAction.Admit(source, configured.revision, game, "group-$game", 0, 0,
            listOf(ProviderBirthTarget(target, "item-$target", "Game $game",
                AndroidGameLocator("games.sample", "games.sample.Main", 0), 0))))
        return game
    }

    /** The actual source publication, as UnifiedLibraryGameStatesTest and UnifiedLibrarySourceQueriesTest use it. */
    private suspend fun publishSource(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    private suspend fun localGames(store: DurableStore): List<UUID> = rows(store, "SELECT e.gameId FROM " +
        "library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId WHERE h.scopeKind='local_library' " +
        "ORDER BY e.gameId").map { UUID.fromString(it[0]) }

    private suspend fun rootId(store: DurableStore, tree: String): String =
        rows(store, "SELECT rootId FROM library_root WHERE treeDocumentId=?", tree).single()[0]!!

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()

    /** Controlled damage only in this disposable database; every exact trigger is restored before the read. */
    private fun damage(fixture: LibraryScanFixture, table: String, sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND tbl_name=?").use {
                it.bindText(1, table)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
            db.execSQL("PRAGMA foreign_keys=OFF")
            try {
                guards.forEach { (name, _) -> db.execSQL("DROP TRIGGER \"$name\"") }
                db.execSQL(sql)
            } finally {
                // The live store may already have put a missing guard back (found October 15, 2026: "trigger ... already
                // exists"); the exact original replaces whatever stands there.
                guards.forEach { (name, definition) -> db.execSQL("DROP TRIGGER IF EXISTS \"$name\""); db.execSQL(definition) }
            }
        }
    }

    private suspend fun rows(store: DurableStore, sql: String, vararg args: String): List<List<String?>> =
        store.assetTransaction {
            usePrepared(sql) { s ->
                args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
                buildList {
                    while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
                }
            }
        }

    private companion object {
        val ISE: String = IllegalStateException::class.java.name

        /** The original single-game route, unchanged, called once per game. */
        val ORIGINAL: (PooledConnection, StoreMeta) -> (suspend (UUID) -> Boolean) = { db, meta ->
            val admit: suspend (UUID) -> Boolean = { game -> UnifiedLibraryGameAdmission.published(db, meta, game) }
            admit
        }

        /** The candidate route: ONE fresh Batch per transaction call, shared by that call's ordered games only. */
        val CANDIDATE: (PooledConnection, StoreMeta) -> (suspend (UUID) -> Boolean) = { db, meta ->
            val batch = UnifiedLibraryGameAdmission.Batch(db, meta)
            val admit: suspend (UUID) -> Boolean = { game -> batch.published(game) }
            admit
        }
    }
}
