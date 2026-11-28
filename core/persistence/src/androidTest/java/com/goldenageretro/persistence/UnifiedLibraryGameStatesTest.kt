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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store canonical Favorites/Hide/undo across local and provider presentation (baseline 300): a
 * provider-only game keeps explicit true/false/reset choices, exact receipts, replay after newer edits, operation
 * reuse refusal and exact undo inverses in the existing tables; one UUID shown locally and by a provider is one
 * state row; unpublished, staged-only, wrong-generation, wrong-epoch, tombstoned, birthless and broken-guard games
 * refuse without mutation; and the version 3 checked local hide still cannot admit a true provider game under an
 * unrelated local authority. Commands go through the actual store writer; expectations come from the commands
 * written and independent SQL. Synthetic sources only; no installed app, ROM, launch or availability claim.
 * AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryGameStatesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun providerOnlyChoicesKeepExplicitFalseResetExactReceiptsAndReplayAfterNewerEdits() = withStore { f ->
        val store = f.store
        val game = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val link = link(store, game); val snapshot = store.snapshot()
        val sourcesBefore = sources(store); val outputBefore = output(store)
        fun set(field: GameStateField, expected: Long, value: Boolean?) = GameStateSet(snapshot.generation,
            snapshot.epoch, UUID.randomUUID(), game, field, link, expected, value)

        val favorite = set(GameStateField.Favorite, 0, true)
        val first = store.setGameState(favorite) as GameStateWrite.Durable
        assertEquals(snapshot.revision + 1, first.revision)
        assertEquals(first, store.setGameState(favorite))
        val hidden = store.setGameState(set(GameStateField.Hidden, 0, true)) as GameStateWrite.Durable
        val explicitFalse = set(GameStateField.Favorite, first.revision, false)
        val third = store.setGameState(explicitFalse) as GameStateWrite.Durable
        assertEquals("False is an explicit choice, not absence", listOf(game.toString(), "0", "1", link.toString(),
            third.revision.toString(), hidden.revision.toString(), third.revision.toString()), state(store, game))
        val reset = store.setGameState(set(GameStateField.Favorite, third.revision, null)) as GameStateWrite.Durable
        assertEquals(listOf(game.toString(), null, "1", link.toString(), reset.revision.toString(),
            hidden.revision.toString(), reset.revision.toString()), state(store, game))

        assertEquals("The original outcome replays before newer current preconditions", first,
            store.setGameState(favorite))
        assertEquals(GameStateWrite.OperationIdReused, store.setGameState(favorite.copy(value = false)))
        assertEquals(GameStateWrite.Conflict(reset.revision),
            store.setGameState(set(GameStateField.Favorite, first.revision, true)))

        assertEquals(listOf(
            listOf(favorite.operationId.toString(), "favorite", "0", first.revision.toString()),
            listOf(explicitFalse.operationId.toString(), "favorite", first.revision.toString(), third.revision.toString()),
        ).sortedBy { it[0] }, rows(store, "SELECT operationId,fieldKind,expectedFieldRevision,resultFieldRevision " +
            "FROM library_game_state_receipt WHERE gameId=? AND operationId IN (?,?) ORDER BY operationId",
            game.toString(), favorite.operationId.toString(), explicitFalse.operationId.toString()))
        assertEquals(listOf(listOf("4")), rows(store, "SELECT COUNT(*) FROM library_game_state_receipt WHERE gameId=?",
            game.toString()))
        assertEquals(listOf(listOf(favorite.digest(), first.revision.toString())), rows(store,
            "SELECT digest,revision FROM operation_receipt WHERE operationId=?", favorite.operationId.toString()))
        assertEquals(4L, gameStateClock(store))
        assertEquals("Choices never copy provider state into source or birth tables", sourcesBefore, sources(store))
        assertEquals("Choices never rewrite the unified output", outputBefore, output(store))
        assertTrue(rows(store, "SELECT browseId FROM library_browse_head").isEmpty())
    }

    @Test fun providerUndoRestoresOnlyItsFieldAndProtectsTheInverseAgainstANewerEdit() = withStore { f ->
        val store = f.store
        val game = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val link = link(store, game); val snapshot = store.snapshot()
        val favorite = GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Favorite, link, 0, true)
        val first = store.setGameState(favorite) as GameStateWrite.Durable
        val hidden = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Hidden, link, 0, false)) as GameStateWrite.Durable
        val undo = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(), favorite.operationId,
            first.revision, game, GameStateField.Favorite, link)
        val restored = store.undoGameState(undo) as GameStateWrite.Durable
        assertEquals(restored, store.undoGameState(undo))
        assertEquals(listOf(game.toString(), null, "0", link.toString(), restored.revision.toString(),
            hidden.revision.toString(), restored.revision.toString()), state(store, game))
        assertTrue("The consumed inverse is gone", rows(store,
            "SELECT 1 FROM library_game_state_undo WHERE operationId=?", favorite.operationId.toString()).isEmpty())

        val newer = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Favorite, link, restored.revision, false)) as GameStateWrite.Durable
        val stale = GameStateUndo(snapshot.generation, snapshot.epoch, UUID.randomUUID(), undo.operationId,
            restored.revision, game, GameStateField.Favorite, link)
        assertEquals(GameStateWrite.Conflict(newer.revision), store.undoGameState(stale))
        assertEquals(listOf(listOf("1")), rows(store, "SELECT protectedRecovery FROM undo_operation WHERE operationId=?",
            undo.operationId.toString()))
        assertEquals("The newer field survives the refused undo", listOf(game.toString(), "0", "0", link.toString(),
            newer.revision.toString(), hidden.revision.toString(), newer.revision.toString()), state(store, game))
    }

    @Test fun oneUuidShownLocallyAndByAProviderIsOneStateRow() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val game = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val link = link(store, game)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation(game, link))))
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        assertEquals(listOf(listOf(game.toString(), "local", "1")), rows(store, "SELECT e.gameId,e.origin," +
            "e.providerKindCount FROM unified_library_head h JOIN unified_library_entry e ON e.indexId=h.indexId"))
        val snapshot = store.snapshot()
        val favorite = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Favorite, link, 0, true)) as GameStateWrite.Durable
        val hidden = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
            GameStateField.Hidden, link, 0, true)) as GameStateWrite.Durable
        assertEquals(listOf(listOf(game.toString(), "1", "1", link.toString(), favorite.revision.toString(),
            hidden.revision.toString(), hidden.revision.toString())), rows(store, USER_STATE))
    }

    @Test fun unpublishedAndLaterAdmittedProviderGamesRefuseWithoutMutation() = withStore { f ->
        val store = f.store
        val unpublished = providerGames(store, 1).single()
        assertRefused(store, unpublished, GameStateWrite.NotPublished)
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val later = providerGames(store, 1).single()
        assertRefused(store, later, GameStateWrite.NotPublished, "Admitted after the complete head")
        assertTrue(store.setGameState(command(store, unpublished)) is GameStateWrite.Durable)
    }

    @Test fun stagedOnlyCandidateOutputIsNotPublication() = withStore { f ->
        val store = f.store
        providerGames(store, 49)
        assertEquals(UnifiedLibraryPublication.SourceChanged,
            publisher(store) { if (it == 1) configure(store, UUID.randomUUID()) }.publish())
        assertTrue(rows(store, "SELECT 1 FROM unified_library_head").isEmpty())
        val staged = UUID.fromString(rows(store, "SELECT e.gameId FROM unified_library_build b JOIN " +
            "unified_library_entry e ON e.indexId=b.indexId WHERE b.activeSlot IS NOT NULL ORDER BY e.gameId LIMIT 1")
            .single()[0])
        assertRefused(store, staged, GameStateWrite.NotPublished)
    }

    @Test fun wrongGenerationAndWrongOutputGenerationOrEpochRefuseWithoutMutation() = runBlocking {
        withLibraryScanFixture { f ->
            val game = providerGames(f.store, 1).single()
            assertTrue(publisher(f.store).publish() is UnifiedLibraryPublication.Published)
            val before = meta(f.store)
            assertEquals(GameStateWrite.WrongGeneration,
                f.store.setGameState(command(f.store, game).copy(generation = UUID.randomUUID())))
            assertUnchanged(f.store, game, before)
        }
        for (sql in listOf("UPDATE unified_library_build SET sourceEpoch=sourceEpoch+1",
            "UPDATE unified_library_build SET ownerGeneration='${UUID.randomUUID()}'")) withLibraryScanFixture { f ->
            val game = providerGames(f.store, 1).single()
            assertTrue(publisher(f.store).publish() is UnifiedLibraryPublication.Published)
            damage(f, "unified_library_build", sql)
            assertRefused(f.store, game, GameStateWrite.NotPublished, sql)
        }
    }

    @Test fun tombstonedBirthlessAndBrokenGuardProviderGamesRefuseWithoutMutation() = runBlocking {
        // Tombstone: the direct-identity refusal. Missing birth and broken guards: the strict decoder throws, the
        // transaction rolls back and the store reports an unknown outcome; nothing becomes absence.
        val refusals = listOf(GameStateWrite.IdentityChanged, GameStateWrite.OutcomeUnknown,
            GameStateWrite.OutcomeUnknown, GameStateWrite.OutcomeUnknown)
        for ((index, refusal) in refusals.withIndex()) withLibraryScanFixture { f ->
            val game = providerGames(f.store, 1).single()
            assertTrue(publisher(f.store).publish() is UnifiedLibraryPublication.Published)
            val link = link(f.store, game)
            when (index) {
                0 -> damage(f, "game_identity", "UPDATE game_identity SET tombstoned=1 WHERE kind='provider_library'")
                1 -> damage(f, "game_library_birth", "DELETE FROM game_library_birth")
                2 -> dropTrigger(f, "SELECT name FROM sqlite_master WHERE type='trigger' AND " +
                    "name GLOB 'provider_library_guard_*' ORDER BY name LIMIT 1")
                else -> dropTrigger(f, "SELECT name FROM sqlite_master WHERE type='trigger' AND " +
                    "name GLOB 'unified_library_clock_*' ORDER BY name LIMIT 1")
            }
            val before = meta(f.store)
            val snapshot = f.store.snapshot()
            assertEquals("case $index", refusal, f.store.setGameState(GameStateSet(snapshot.generation,
                snapshot.epoch, UUID.randomUUID(), game, GameStateField.Favorite, link, 0, true)))
            assertUnchanged(f.store, game, before)
        }
    }

    @Test fun publishedOutputAheadOfItsGuardedClockRefusesWithoutMutation() = withStore { f ->
        val game = providerGames(f.store, 1).single()
        assertTrue(publisher(f.store).publish() is UnifiedLibraryPublication.Published)
        // A valid old complete output may trail later staging writes. It may never claim a future clock.
        damage(f, "unified_library_build", "UPDATE unified_library_build SET outputRevision=" +
            "(SELECT revision+1 FROM unified_library_epoch WHERE id=1) WHERE phase='published'")
        assertRefused(f.store, game, GameStateWrite.OutcomeUnknown)
    }

    @Test fun checkedLocalHideCannotAdmitAProviderGameUnderAnUnrelatedLocalAuthority() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val store = f.store
        val local = UUID.fromString(rows(store, LOCAL_GAMES).single()[0])
        val provider = providerGames(store, 1).single()
        assertTrue(publisher(store).publish() is UnifiedLibraryPublication.Published)
        val snapshot = store.snapshot()
        val authority = store.assetTransaction {
            (LibraryScopeAuthorities.read(this, snapshot.generation) as LibraryScopeAuthorities.Read.Current).authority
        }
        val before = meta(store)
        val providerHide = CheckedGameStateSet(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
            provider, GameStateField.Hidden, link(store, provider), 0, true), authority)
        assertEquals("The version 3 local proof never becomes provider admission", GameStateWrite.IdentityChanged,
            store.setGameStateChecked(providerHide))
        assertUnchanged(store, provider, before)

        val localHide = CheckedGameStateSet(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
            local, GameStateField.Hidden, link(store, local), 0, true), authority)
        val hidden = store.setGameStateChecked(localHide) as GameStateWrite.Durable
        assertEquals(hidden, store.setGameStateChecked(localHide))
        assertEquals(listOf(listOf(localHide.digest(), hidden.revision.toString())), rows(store,
            "SELECT digest,revision FROM operation_receipt WHERE operationId=?", localHide.set.operationId.toString()))
        assertTrue("The same provider game is still editable through generic admission",
            store.setGameState(providerHide.set.copy(operationId = UUID.randomUUID())) is GameStateWrite.Durable)
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    private suspend fun command(store: DurableStore, game: UUID): GameStateSet {
        val snapshot = store.snapshot()
        return GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game, GameStateField.Favorite,
            link(store, game), 0, true)
    }

    private suspend fun assertRefused(store: DurableStore, game: UUID, refusal: GameStateWrite, label: String = "") {
        val before = meta(store)
        val command = command(store, game)
        assertEquals(label, refusal, store.setGameState(command))
        assertNull(label, store.assetTransaction { OperationReceipts.find(this, command.operationId) })
        assertUnchanged(store, game, before)
    }

    private suspend fun assertUnchanged(store: DurableStore, game: UUID, before: StoreMeta) {
        assertEquals(before.revision, meta(store).revision)
        assertEquals(before.receiptCount, meta(store).receiptCount)
        assertTrue(rows(store, "SELECT 1 FROM library_game_state WHERE gameId=?", game.toString()).isEmpty())
        assertTrue(rows(store, "SELECT 1 FROM library_game_state_receipt WHERE gameId=?", game.toString()).isEmpty())
        assertEquals(0L, gameStateClock(store))
    }

    private fun publisher(store: DurableStore, beforeCommit: suspend (Int) -> Unit = {}) =
        UnifiedLibraryPublicationProgress.forStore(store, "en-US", beforeCommit)

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = meta(store)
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
    private suspend fun state(store: DurableStore, game: UUID) =
        rows(store, "$USER_STATE_COLUMNS WHERE gameId=?", game.toString()).single()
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

    /** A guard deliberately left broken: the write must refuse rather than trust the unguarded owner. */
    private suspend fun dropTrigger(fixture: LibraryScanFixture, select: String) {
        val name = rows(fixture.store, select).single()[0]!!
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            db.execSQL("DROP TRIGGER \"$name\"")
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

    /** Source identity, birth and provider ownership that a choice must never rewrite; compared whole. */
    private suspend fun sources(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        rows(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        rows(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        rows(store, "SELECT gameId,targetId,identityLinkRevision,choiceRevision FROM game_provider_preference ORDER BY gameId"),
    )

    private suspend fun output(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT scopeKind,indexId,revision FROM unified_library_head"),
        rows(store, "SELECT indexId,phase,activeSlot,buildRevision,outputRevision,gameCount FROM unified_library_build " +
            "ORDER BY indexId"),
        rows(store, "SELECT indexId,gameId,identityLinkRevision,origin,providerKindCount FROM unified_library_entry " +
            "ORDER BY indexId,gameId"),
        rows(store, "SELECT revision FROM unified_library_epoch"),
    )

    private companion object {
        const val USER_STATE_COLUMNS = "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision," +
            "hiddenRevision,stateRevision FROM library_game_state"
        const val USER_STATE = "$USER_STATE_COLUMNS ORDER BY gameId"
        const val LOCAL_GAMES = "SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e " +
            "ON e.browseId=h.browseId WHERE h.scopeKind='local_library' ORDER BY e.gameId"
    }
}
