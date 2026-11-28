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
import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameKeys
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real shared-store native import controls (baseline 297): read-only preparation from one coherent source stamp,
 * exact execution through the existing writer, original receipts, retained birth/choice/omitted and other-source
 * targets, profile/package separation despite equal titles, refusals without writes, and propagated corruption and
 * cancellation. Disposable synthetic sources only; no installed app, ROM, availability or launch claim. Stored rows
 * are read back with independent SQL rather than the facade under review.
 */
@RunWith(AndroidJUnit4::class)
class NativeGameImportsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun birthPreparesWithoutWritesThenStoresOnceWithTheOriginalReceipt() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val request = request(source, group(SAMPLE, 0, "Puzzle Quest", MAIN, EDITOR), at = 1_700_000_000_000)
        val before = meta(store); val state = everything(store)
        val ready = imports.prepare(request) as NativeGameImportPreparation.Ready
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
        assertTrue(ready.newGame)
        assertEquals(GameProviderCommand(UUID.fromString(before.generation), before.epoch, request.operationId,
            1_700_000_000_000, ready.command.action), ready.command)
        val admit = ready.command.action as ProviderAction.Admit
        assertEquals("android-group-v1:0:12:games.sample", admit.gameItemId)
        assertEquals("android-target-v1:0:12:games.sample:17:games.sample.Main", AndroidGameKeys.target(MAIN))
        assertEquals(ProviderAction.Admit(source, configured.revision, request.proposedGameId, admit.gameItemId, 0, 0,
            listOf(MAIN, EDITOR).map {
                ProviderBirthTarget(request.proposedTargetIds.getValue(it), AndroidGameKeys.target(it)!!,
                    "Puzzle Quest", it, 0)
            }), admit)
        var immutable = false
        try { (admit.targets as MutableList<ProviderBirthTarget>).clear() } catch (_: UnsupportedOperationException) {
            immutable = true
        }
        assertTrue("Prepared observations must be immutable", immutable && admit.targets.size == 2)
        assertNull(imports.receipt(ready))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))

        val stored = imports.execute(ready) as ProviderWrite.Durable
        assertEquals(ProviderWrite.Durable(request.operationId, before.revision + 1, ProviderActionKind.ADMIT), stored)
        assertEquals(stored, imports.receipt(ready))
        val game = request.proposedGameId.toString(); val revision = stored.revision.toString()
        assertEquals(listOf(listOf(game, "1700000000000", revision)), birthOf(store, request.proposedGameId))
        assertEquals(listOf(listOf(source.toString(), admit.gameItemId, game, revision)),
            bindingsOf(store, request.proposedGameId))
        assertEquals(listOf(MAIN, EDITOR).map {
            listOf(request.proposedTargetIds.getValue(it).toString(), game, source.toString(),
                AndroidGameKeys.target(it), "Puzzle Quest", configured.revision.toString(), revision)
        }.sortedBy { it[0] }, targetsOf(store, request.proposedGameId))

        // Exact replay returns the original outcome and publishes nothing new.
        val after = meta(store); val stateAfter = everything(store)
        assertEquals(stored, imports.execute(ready)); assertEquals(stored, imports.receipt(ready))
        assertEquals(after, meta(store)); assertEquals(stateAfter, everything(store))
        assertNoProviderPreference(store, request.proposedGameId)
    }

    @Test fun reaffirmationKeepsBirthIdentityChoiceAndOmittedActivity() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val born = request(source, group(SAMPLE, 0, "Puzzle Quest", MAIN, EDITOR), at = 1000)
        val first = imports.execute(imports.prepare(born) as NativeGameImportPreparation.Ready) as ProviderWrite.Durable
        val game = born.proposedGameId
        val mainTarget = born.proposedTargetIds.getValue(MAIN)
        val choice = write(store, ProviderAction.Choose(game, first.revision, mainTarget, 0))
        val identity = identityOf(store, game); val birth = birthOf(store, game); val binding = bindingsOf(store, game)
        val preferences = table(store, PREFERENCES)
        val editorRow = targetsOf(store, game).single { it[0] == born.proposedTargetIds.getValue(EDITOR).toString() }

        val again = request(source, group(SAMPLE, 0, "Puzzle Quest Deluxe", MAIN, SECOND), at = 9000)
        val before = meta(store); val state = everything(store)
        val ready = imports.prepare(again) as NativeGameImportPreparation.Ready
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
        assertFalse(ready.newGame)
        val admit = ready.command.action as ProviderAction.Admit
        assertEquals(ProviderAction.Admit(source, configured.revision, game, AndroidGameKeys.group(SAMPLE, 0)!!,
            first.revision, first.revision, listOf(
                ProviderBirthTarget(mainTarget, AndroidGameKeys.target(MAIN)!!, "Puzzle Quest Deluxe", MAIN,
                    first.revision),
                ProviderBirthTarget(again.proposedTargetIds.getValue(SECOND), AndroidGameKeys.target(SECOND)!!,
                    "Puzzle Quest Deluxe", SECOND, 0))), admit)
        assertNotEquals(again.proposedGameId, admit.gameId)

        val second = imports.execute(ready) as ProviderWrite.Durable
        assertEquals(ProviderWrite.Durable(again.operationId, before.revision + 1, ProviderActionKind.ADMIT), second)
        assertTrue(second.revision > choice.revision)
        assertEquals(second, imports.receipt(ready))
        assertEquals(identity, identityOf(store, game)); assertEquals(birth, birthOf(store, game))
        assertEquals(listOf(listOf(game.toString(), "1000", first.revision.toString())), birthOf(store, game))
        assertEquals(binding, bindingsOf(store, game))
        assertEquals(preferences, table(store, PREFERENCES))
        assertTrue(identityOf(store, again.proposedGameId).isEmpty() && birthOf(store, again.proposedGameId).isEmpty())
        assertEquals(listOf(
            listOf(mainTarget.toString(), game.toString(), source.toString(), AndroidGameKeys.target(MAIN),
                "Puzzle Quest Deluxe", configured.revision.toString(), second.revision.toString()),
            editorRow,
            listOf(again.proposedTargetIds.getValue(SECOND).toString(), game.toString(), source.toString(),
                AndroidGameKeys.target(SECOND), "Puzzle Quest Deluxe", configured.revision.toString(),
                second.revision.toString()),
        ).sortedBy { it[0] }, targetsOf(store, game))
        val kept = (GameProviders.forTesting(store).preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(mainTarget, kept.targetId); assertEquals(choice.revision, kept.choiceRevision)
    }

    @Test fun equalTitlesInOtherProfilesOrPackagesStaySeparateGames() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val work = AndroidGameLocator(SAMPLE, "games.sample.Main", 10)
        val other = AndroidGameLocator("games.other", "games.other.Main", 0)
        val requests = listOf(request(source, group(SAMPLE, 0, "Same Title", MAIN)),
            request(source, group(SAMPLE, 10, "Same Title", work)),
            request(source, group("games.other", 0, "Same Title", other)))
        val keys = ArrayList<String>()
        for (request in requests) {
            val ready = imports.prepare(request) as NativeGameImportPreparation.Ready
            assertTrue(ready.newGame)
            keys += (ready.command.action as ProviderAction.Admit).gameItemId
            assertTrue(imports.execute(ready) is ProviderWrite.Durable)
        }
        assertEquals(3, keys.toSet().size)
        assertEquals(3, requests.map { it.proposedGameId }.toSet().size)
        for ((request, key) in requests.zip(keys)) {
            assertEquals(listOf(listOf(source.toString(), key, request.proposedGameId.toString())),
                bindingsOf(store, request.proposedGameId).map { it.take(3) })
            assertEquals(1, targetsOf(store, request.proposedGameId).size)
        }

        // A later work-profile observation resolves only the work-profile game, never the equal-titled personal one.
        val again = request(source, group(SAMPLE, 10, "Same Title", work))
        val ready = imports.prepare(again) as NativeGameImportPreparation.Ready
        assertFalse(ready.newGame)
        assertEquals(requests[1].proposedGameId, (ready.command.action as ProviderAction.Admit).gameId)
        assertEquals(listOf(requests[1].proposedTargetIds.getValue(work)),
            ready.command.action.targets.map { it.targetId })
    }

    @Test fun anotherSourcesTargetOnTheSameGameIsRetained() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val otherSource = UUID.randomUUID(); val otherConfigured = configure(store, otherSource)
        val imports = NativeGameImports.forTesting(store)
        val born = request(source, group(SAMPLE, 0, "Shared Game", MAIN))
        val first = imports.execute(imports.prepare(born) as NativeGameImportPreparation.Ready) as ProviderWrite.Durable
        val game = born.proposedGameId
        val foreign = UUID.randomUUID()
        write(store, ProviderAction.Observe(otherSource, otherConfigured.revision, listOf(ProviderObservation(foreign,
            game, first.revision, "other-source-item", "Other source title", MAIN, 0))))
        val foreignRow = targetsOf(store, game).single { it[0] == foreign.toString() }

        val ready = imports.prepare(request(source, group(SAMPLE, 0, "Shared Game", MAIN))) as
            NativeGameImportPreparation.Ready
        val admit = ready.command.action as ProviderAction.Admit
        assertEquals(listOf(ProviderBirthTarget(born.proposedTargetIds.getValue(MAIN), AndroidGameKeys.target(MAIN)!!,
            "Shared Game", MAIN, first.revision)), admit.targets)
        assertEquals(configured.revision, admit.configurationRevision)
        assertTrue(imports.execute(ready) is ProviderWrite.Durable)
        assertEquals(foreignRow, targetsOf(store, game).single { it[0] == foreign.toString() })
        assertEquals(2, targetsOf(store, game).size)
    }

    @Test fun invalidGroupsAndUnusableSourcesRefuseWithoutWrites() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val invalid = listOf(
            request(source, group(SAMPLE, 0, "Title")),
            request(source, group(SAMPLE, 0, "Title", AndroidGameLocator("games.other", "games.other.Main", 0))),
            request(source, group(SAMPLE, 0, "Title", AndroidGameLocator(SAMPLE, "games.sample.Main", 10))),
            request(source, group(SAMPLE, 0, "Title", MAIN, MAIN)),
            request(source, group(SAMPLE, 0, "Title", MAIN, EDITOR), proposals = mapOf(MAIN to UUID.randomUUID())),
            request(source, group(SAMPLE, 0, "Title", MAIN),
                proposals = mapOf(MAIN to UUID.randomUUID(), EDITOR to UUID.randomUUID())),
            UUID.randomUUID().let { same ->
                request(source, group(SAMPLE, 0, "Title", MAIN, EDITOR),
                    proposals = mapOf(MAIN to same, EDITOR to same))
            },
            request(source, group(SAMPLE, 0, "Title", MAIN), at = -1),
            request(source, group(SAMPLE, 0, "   ", MAIN)),
            request(source, group(SAMPLE, 0, "Line\nbreak", MAIN)),
            request(source, group(SAMPLE, 0, "\uD800", MAIN)),
        )
        for (request in invalid) assertRefused(store, imports, request, NativeGameImportRefusal.INVALID_GROUP)
        var bounded = false
        val oversized = Array(65) { AndroidGameLocator(SAMPLE, "games.sample.A$it", 0) }
        try {
            request(source, group(SAMPLE, 0, "Title", *oversized))
        } catch (_: IllegalArgumentException) { bounded = true }
        assertTrue("Requests above 64 targets are refused at construction", bounded)

        val missing = UUID.randomUUID()
        assertRefused(store, imports, request(missing, group(SAMPLE, 0, "Title", MAIN)),
            NativeGameImportRefusal.SOURCE_MISSING)
        assertTrue(rows(store, "SELECT instanceId FROM game_provider_instance WHERE instanceId=?",
            missing.toString()).isEmpty())
        val streaming = UUID.randomUUID()
        write(store, ProviderAction.Configure(GameProviderInstance(streaming, GameProviderKind.MOONLIGHT, "Host"), 0))
        assertRefused(store, imports, request(streaming, group(SAMPLE, 0, "Title", MAIN)),
            NativeGameImportRefusal.SOURCE_KIND)
    }

    @Test fun retainedTargetsWithAnotherComponentOrItemAreNeverReassigned() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        // The source item key of one exact component, retained with a different component's locator.
        val mismatched = AndroidGameLocator(MISMATCH, "games.mismatch.Main", 0)
        val stored = AndroidGameLocator(MISMATCH, "games.mismatch.Other", 0)
        write(store, ProviderAction.Admit(source, configured.revision, UUID.randomUUID(),
            AndroidGameKeys.group(MISMATCH, 0)!!, 0, 0, listOf(ProviderBirthTarget(UUID.randomUUID(),
                AndroidGameKeys.target(mismatched)!!, "Mismatch", stored, 0))))
        assertRefused(store, imports, request(source, group(MISMATCH, 0, "Mismatch", mismatched)),
            NativeGameImportRefusal.INELIGIBLE_BINDING)
        // The exact component retained under another item key of the same source.
        val legacy = AndroidGameLocator(LEGACY, "games.legacy.Main", 0)
        write(store, ProviderAction.Admit(source, configured.revision, UUID.randomUUID(),
            AndroidGameKeys.group(LEGACY, 0)!!, 0, 0,
            listOf(ProviderBirthTarget(UUID.randomUUID(), "legacy-item", "Legacy", legacy, 0))))
        assertRefused(store, imports, request(source, group(LEGACY, 0, "Legacy", legacy)),
            NativeGameImportRefusal.INELIGIBLE_BINDING)
    }

    @Test fun stalePreparationsKeepWriterRefusalsAndNeverRebirth() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val race = { request(source, group(SAMPLE, 0, "Race", MAIN)) }
        val winner = imports.prepare(race()) as NativeGameImportPreparation.Ready
        val loser = imports.prepare(race()) as NativeGameImportPreparation.Ready
        val born = imports.execute(winner) as ProviderWrite.Durable
        val winnerGame = (winner.command.action as ProviderAction.Admit).gameId
        val loserGame = (loser.command.action as ProviderAction.Admit).gameId
        var before = meta(store); var state = everything(store)
        assertEquals(ProviderWrite.OwnershipChanged, imports.execute(loser))
        assertNull(imports.receipt(loser))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
        assertTrue(identityOf(store, loserGame).isEmpty())

        val stale = imports.prepare(race()) as NativeGameImportPreparation.Ready
        val renamed = write(store, ProviderAction.Configure(
            GameProviderInstance(source, GameProviderKind.ANDROID, "Renamed profile"), configured.revision))
        before = meta(store); state = everything(store)
        assertEquals(ProviderWrite.Conflict(renamed.revision), imports.execute(stale))
        assertNull(imports.receipt(stale))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))

        val fresh = imports.prepare(request(source, group(SAMPLE, 0, "Race", MAIN), at = 5000)) as
            NativeGameImportPreparation.Ready
        assertEquals(renamed.revision, (fresh.command.action as ProviderAction.Admit).configurationRevision)
        assertTrue(imports.execute(fresh) is ProviderWrite.Durable)
        assertEquals(listOf(listOf(winnerGame.toString(), "1000", born.revision.toString())), birthOf(store, winnerGame))
    }

    @Test fun ineligibleCurrentLinkRefusesWithoutRebirth() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val born = request(source, group(SAMPLE, 0, "Retired", MAIN))
        assertTrue(imports.execute(imports.prepare(born) as NativeGameImportPreparation.Ready) is ProviderWrite.Durable)
        damage(fixture, "game_identity", "UPDATE game_identity SET tombstoned=1 WHERE gameId='${born.proposedGameId}'")
        val again = request(source, group(SAMPLE, 0, "Retired", MAIN))
        assertRefused(store, imports, again, NativeGameImportRefusal.INELIGIBLE_BINDING)
        assertTrue(identityOf(store, again.proposedGameId).isEmpty() && birthOf(store, again.proposedGameId).isEmpty())
    }

    @Test fun corruptRetainedBindingIsAnErrorNotARefusal() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val born = request(source, group(SAMPLE, 0, "Damaged", MAIN))
        assertTrue(imports.execute(imports.prepare(born) as NativeGameImportPreparation.Ready) is ProviderWrite.Durable)
        damage(fixture, "game_provider_library_binding", "UPDATE game_provider_library_binding SET bindingRevision=-1")
        val before = meta(store)
        var failed = false
        try { imports.prepare(request(source, group(SAMPLE, 0, "Damaged", MAIN))) } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("Corrupt retained membership must remain a failure", failed)
        assertEquals(before, meta(store))
    }

    @Test fun cancellationPropagatesFromPreparationAndReceipt() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); configure(store, source)
        val imports = NativeGameImports.forTesting(store)
        val request = request(source, group(SAMPLE, 0, "Cancelled", MAIN))
        val ready = imports.prepare(request) as NativeGameImportPreparation.Ready
        val before = meta(store); val state = everything(store)
        var prepareCancelled = false
        try { coroutineScope { cancel(); imports.prepare(request) } } catch (_: CancellationException) {
            prepareCancelled = true
        }
        var receiptCancelled = false
        try { coroutineScope { cancel(); imports.receipt(ready) } } catch (_: CancellationException) {
            receiptCancelled = true
        }
        assertTrue("Preparation cancellation must propagate", prepareCancelled)
        assertTrue("Receipt cancellation must propagate", receiptCancelled)
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }
    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = meta(store)
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }
    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))
    private fun group(packageName: String, userSerial: Long, title: String, vararg targets: AndroidGameLocator) =
        AndroidGameGroup(packageName, userSerial, title, targets.toList())
    private fun request(source: UUID, group: AndroidGameGroup, at: Long = 1000,
        proposals: Map<AndroidGameLocator, UUID> = group.targets.associateWith { UUID.randomUUID() }) =
        NativeGameImportRequest(source, group, UUID.randomUUID(), at, UUID.randomUUID(), proposals)

    private suspend fun assertRefused(store: DurableStore, imports: NativeGameImports,
        request: NativeGameImportRequest, reason: NativeGameImportRefusal) {
        val before = meta(store); val state = everything(store)
        assertEquals(NativeGameImportPreparation.Refused(reason), imports.prepare(request))
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
    }

    /** Controlled damage only in this disposable database; every exact trigger is restored before the facade read. */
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
    private suspend fun table(store: DurableStore, sql: String) = rows(store, sql)
    private suspend fun identityOf(store: DurableStore, game: UUID) = rows(store,
        "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity WHERE gameId=?", game.toString())
    private suspend fun birthOf(store: DurableStore, game: UUID) = rows(store,
        "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth WHERE gameId=?", game.toString())
    private suspend fun bindingsOf(store: DurableStore, game: UUID) = rows(store,
        "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding WHERE gameId=? " +
            "ORDER BY instanceId,gameItemId", game.toString())
    private suspend fun targetsOf(store: DurableStore, game: UUID) = rows(store,
        "SELECT targetId,gameId,instanceId,itemId,observedLabel,configurationRevision,observationRevision " +
            "FROM game_provider_target WHERE gameId=? ORDER BY targetId", game.toString())

    /** Every owner an import may touch or must leave alone; compared whole so a partial publication cannot hide. */
    private suspend fun everything(store: DurableStore): List<List<List<String?>>> = listOf(
        table(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        table(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        table(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        table(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        table(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
        table(store, PREFERENCES),
        table(store, "SELECT operationId,kind,gameId,instanceId,targetId,resultRevision,committedAtMillis " +
            "FROM game_provider_receipt ORDER BY operationId"),
        table(store, "SELECT operationId,digest,epoch,revision,encodedBytes FROM operation_receipt ORDER BY operationId"),
    )

    /** Import never creates or resets a remembered provider choice; only an explicit Choose does. */
    private suspend fun assertNoProviderPreference(store: DurableStore, game: UUID) {
        assertEquals("provider preference after import", listOf(listOf("0")),
            rows(store, "SELECT COUNT(*) FROM game_provider_preference WHERE gameId=?", game.toString()))
    }

    private companion object {
        const val SAMPLE = "games.sample"
        const val MISMATCH = "games.mismatch"
        const val LEGACY = "games.legacy"
        val MAIN = AndroidGameLocator(SAMPLE, "games.sample.Main", 0)
        val EDITOR = AndroidGameLocator(SAMPLE, "games.sample.Editor", 0)
        val SECOND = AndroidGameLocator(SAMPLE, "games.sample.Second", 0)
        const val PREFERENCES = "SELECT gameId,targetId,identityLinkRevision,choiceRevision FROM game_provider_preference " +
            "ORDER BY gameId"
    }
}
