/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store local choice-count maintenance beside provider-only choices (baseline 300): under a complete
 * local head a provider-only choice changes no local subtotal, advances only the all-scope epoch once and leaves
 * platform rows at their epoch, and the following local edit still updates its exact deltas; a UUID shown locally
 * and by a provider changes the local count once; no local head writes no count row; the old no-meta caller and an
 * unproven game still fail closed; stale or malformed counts keep their refusal and are never cleared. Expected
 * rows are derived from the rows read before the edit and independent joined SQL, never from the maintainer under
 * review. Synthetic sources only. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryChoiceCountsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun providerOnlyChoicesKeepEveryLocalSubtotalAndTheNextLocalEditStillCounts() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val local = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val provider = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val browseId = rows(store, LOCAL_HEAD).single()[0]!!
        val start = counts(store, browseId)
        val startAll = start.single { it[1] == "all" }
        val startPlatforms = start.filter { it[1] == "platform" }
        assertEquals("0", startAll[EPOCH])

        assertTrue(store.setGameState(command(store, provider, GameStateField.Favorite)) is GameStateWrite.Durable)
        assertTrue(store.setGameState(command(store, provider, GameStateField.Hidden)) is GameStateWrite.Durable)
        val afterProvider = counts(store, browseId)
        assertEquals("Only the all-scope epoch follows the guarded clock, once per choice",
            startAll.toMutableList().also { it[EPOCH] = "2" }, afterProvider.single { it[1] == "all" })
        assertEquals("Platform rows keep their original epoch and subtotals", startPlatforms,
            afterProvider.filter { it[1] == "platform" })
        assertEquals(2L, gameStateClock(store))
        assertEquals(listOf(listOf("0", "0")), joined(store, browseId))

        val entry = rows(store, "SELECT platformId,unavailable FROM library_browse_entry WHERE browseId=? AND gameId=?",
            browseId, local.toString()).single()
        val unavailable = if (entry[1] == "1") 1L else 0L
        val unclassified = if (entry[0] == null) 1L else 0L
        assertTrue(store.setGameState(command(store, local, GameStateField.Favorite)) is GameStateWrite.Durable)
        val afterLocal = counts(store, browseId)
        assertEquals("The following local edit applies its exact delta to the advanced all-scope row",
            bump(startAll, "3", unavailable, unclassified), afterLocal.single { it[1] == "all" })
        val platform = entry[0]
        if (platform != null) {
            assertEquals("A platform row skipped by provider-only edits advances with the local delta",
                bump(startPlatforms.single { it[2] == platform }, "3", unavailable, 0),
                afterLocal.single { it[1] == "platform" && it[2] == platform })
        }
        assertEquals(listOf(listOf("1", "0")), joined(store, browseId))
        assertEquals(3L, gameStateClock(store))
    }

    @Test fun oneUuidShownLocallyAndByAProviderChangesTheLocalCountOnce() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val game = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val source = UUID.randomUUID(); val configured = configure(store, source)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation(game, link(store, game)))))
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val browseId = rows(store, LOCAL_HEAD).single()[0]!!
        val startAll = counts(store, browseId).single { it[1] == "all" }
        val entry = rows(store, "SELECT platformId,unavailable FROM library_browse_entry WHERE browseId=? AND gameId=?",
            browseId, game.toString()).single()
        assertTrue(store.setGameState(command(store, game, GameStateField.Favorite)) is GameStateWrite.Durable)
        assertEquals(bump(startAll, "1", if (entry[1] == "1") 1L else 0L, if (entry[0] == null) 1L else 0L),
            counts(store, browseId).single { it[1] == "all" })
        assertEquals(listOf(listOf("1", "0")), joined(store, browseId))
    }

    @Test fun providerOnlyChoiceWithoutALocalHeadWritesNoCountRow() = withStore { f ->
        val store = f.store
        val game = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        assertTrue(rows(store, LOCAL_HEAD).isEmpty())
        assertTrue(store.setGameState(command(store, game, GameStateField.Favorite)) is GameStateWrite.Durable)
        assertTrue(store.setGameState(command(store, game, GameStateField.Hidden)) is GameStateWrite.Durable)
        assertEquals(listOf(listOf("0")), rows(store, "SELECT COUNT(*) FROM library_browse_choice_count"))
        assertEquals(2L, gameStateClock(store))
    }

    @Test fun oldCallersAndUnprovenGamesStillFailClosedWithoutALocalHead() = withStore { f ->
        val store = f.store
        val published = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        assertEquals(listOf(listOf(published.toString())), rows(store, "SELECT e.gameId FROM unified_library_head h " +
            "JOIN unified_library_entry e ON e.indexId=h.indexId"))
        val late = providerGames(store, 1).single()
        assertTrue(rows(store, LOCAL_HEAD).isEmpty())
        // The guarded clock cannot be advanced by hand, so each direct call names the current clock as its after-epoch.
        val clock = gameStateClock(store)!!
        suspend fun outcome(game: UUID, withMeta: Boolean): Throwable? = runCatching {
            store.assetTransaction { meta ->
                LibraryBrowseChoiceCounts.choice(this, game.toString(), clock - 1, null, null, true, null,
                    if (withMeta) meta else null)
            }
        }.exceptionOrNull()
        assertTrue("The original no-meta caller keeps its refusal", outcome(published, false) is ObservedOutcomeInvalid)
        assertTrue("No unified proof for a game outside the head", outcome(late, true) is ObservedOutcomeInvalid)
        assertEquals("The exact unified proof is accepted and writes no local row", null, outcome(published, true))
        assertEquals(listOf(listOf("0")), rows(store, "SELECT COUNT(*) FROM library_browse_choice_count"))
        assertEquals(clock, gameStateClock(store))
    }

    @Test fun staleOrMalformedLocalCountsKeepTheirRefusalAndAreNeverCleared() = runBlocking {
        for (sql in listOf("UPDATE library_browse_choice_count SET choiceEpoch=choiceEpoch+5 WHERE scopeKind='all'",
            "UPDATE library_browse_choice_count SET favoriteCount=sourceCount+1 WHERE scopeKind='all'"))
            withLibraryScanFixture { f ->
                f.roots(1); publishSource(f); publishBrowse(f)
                val store = f.store
                val provider = providerGames(store, 1).single()
                assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
                val browseId = rows(store, LOCAL_HEAD).single()[0]!!
                damage(f, "library_browse_choice_count", sql)
                val damaged = counts(store, browseId)
                val before = store.assetTransaction { it }
                val command = command(store, provider, GameStateField.Favorite)
                assertEquals(sql, GameStateWrite.OutcomeUnknown, store.setGameState(command))
                assertEquals(sql, damaged, counts(store, browseId))
                assertEquals(before.revision, store.assetTransaction { it }.revision)
                assertTrue(rows(store, "SELECT 1 FROM library_game_state WHERE gameId=?", provider.toString()).isEmpty())
                assertTrue(rows(store, "SELECT 1 FROM operation_receipt WHERE operationId=?",
                    command.operationId.toString()).isEmpty())
                assertEquals(0L, gameStateClock(store))
            }
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    private suspend fun command(store: DurableStore, game: UUID, field: GameStateField): GameStateSet {
        val snapshot = store.snapshot()
        return GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game, field, link(store, game),
            0, true)
    }

    /** One true choice added to [row]: count, unavailable and unclassified subtotals, at [epoch]. */
    private fun bump(row: List<String?>, epoch: String, unavailable: Long, unclassified: Long): List<String?> =
        row.toMutableList().also {
            it[EPOCH] = epoch
            it[FAVORITE] = (it[FAVORITE]!!.toLong() + 1).toString()
            it[FAVORITE + 1] = (it[FAVORITE + 1]!!.toLong() + unavailable).toString()
            it[FAVORITE + 2] = (it[FAVORITE + 2]!!.toLong() + unclassified).toString()
        }

    private suspend fun counts(store: DurableStore, browseId: String) = rows(store, "SELECT browseId,scopeKind," +
        "scopeId,choiceEpoch,sourceCount,sourceUnavailable,sourceUnclassified,favoriteCount,favoriteUnavailable," +
        "favoriteUnclassified,hiddenCount,hiddenUnavailable,hiddenUnclassified,favoriteHiddenCount," +
        "favoriteHiddenUnavailable,favoriteHiddenUnclassified FROM library_browse_choice_count WHERE browseId=? " +
        "ORDER BY scopeKind,scopeId", browseId)

    /** Independent joined favorite and hidden totals over the local head's own entries. */
    private suspend fun joined(store: DurableStore, browseId: String) = rows(store,
        "SELECT COALESCE(SUM(s.favorite=1),0),COALESCE(SUM(s.hidden=1),0) FROM library_browse_entry e " +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId WHERE e.browseId=?", browseId)

    private fun publisher(store: DurableStore) = UnifiedLibraryPublicationProgress.forStore(store, "en-US") {}

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }
    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))
    private fun observation(game: UUID, link: Long): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title",
            AndroidGameLocator("games.local", "games.local.Main", 0), 0)
    }

    /** Provider-born games through the actual provider command writer, one source and group per game. */
    private suspend fun providerGames(store: DurableStore, count: Int): List<UUID> {
        val source = UUID.randomUUID(); val configured = configure(store, source)
        return (1..count).map { index ->
            UUID.randomUUID().also { game ->
                val target = UUID.randomUUID()
                write(store, ProviderAction.Admit(source, configured.revision, game, "group-$index", 0, 0,
                    listOf(ProviderBirthTarget(target, "item-$target", "Game $index",
                        AndroidGameLocator("games.sample", "games.sample.Main", 0), 0))), at = 1000L + index)
            }
        }
    }

    /** The actual source publication, as UnifiedLibraryPublicationProgressTest and LibraryBrowseReaderTest use it. */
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

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()
    private suspend fun gameStateClock(store: DurableStore): Long? =
        store.assetTransaction { LibraryGameStateEpoch.current(this) }

    /** Controlled damage only in this disposable database; every exact trigger is restored before the write. */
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
        const val EPOCH = 3
        const val FAVORITE = 7
        const val LOCAL_HEAD = "SELECT browseId FROM library_browse_head WHERE scopeKind='local_library'"
        const val LOCAL_GAMES = "SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e " +
            "ON e.browseId=h.browseId WHERE h.scopeKind='local_library' ORDER BY e.gameId"
    }
}
