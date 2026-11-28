/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real shared-store ADMIT controls (baseline296): canonical provider birth, retained reaffirmation, exact replay,
 * ownership/CAS refusal and rollback. Disposable synthetic sources only; no installed app, ROM or launch claim.
 * Stored rows are read back with independent SQL rather than the reader under review.
 */
@RunWith(AndroidJUnit4::class)
class ProviderLibraryWritesTest {
    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun admissionCreatesProviderOnlyBirthBindingAndTargetsAtTheCommittedRevision() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        val targets = listOf(birthTarget("Puzzle Quest"), birthTarget("Puzzle Quest Editor", "games.sample.Editor"))
        val before = meta(store)
        val request = command(store, admit(source, configured.revision, game, group, 0, 0, targets), at = 1_700_000_000_000)
        val first = api.execute(request) as ProviderWrite.Durable
        assertEquals(ProviderWrite.Durable(request.operationId, before.revision + 1, ProviderActionKind.ADMIT), first)
        val after = meta(store)
        assertEquals(first.revision, after.revision)
        assertEquals(before.generation, after.generation); assertEquals(before.epoch, after.epoch)
        val revision = first.revision.toString(); val id = game.toString()
        assertEquals(listOf(listOf(id, "provider_library", null, revision, "0")), identityOf(store, game))
        assertEquals(listOf(listOf(id, "1700000000000", revision)), birthOf(store, game))
        assertEquals(listOf(listOf(source.toString(), group, id, revision)), bindingsOf(store, game))
        assertEquals(targets.sortedBy { it.targetId.toString() }.map {
            listOf(it.targetId.toString(), id, source.toString(), it.itemId, it.observedLabel,
                configured.revision.toString(), revision)
        }, targetsOf(store, game))
        for (target in targets) assertEquals(target.locator, storedLocator(store, target.targetId))
        assertEquals(listOf(listOf("admit", id, source.toString(), null, revision, "1700000000000")),
            typedReceipt(store, request.operationId))
        // Shared receipt124 plus provider payload256, independently expected rather than read from the writer.
        assertEquals(before.receiptCount + 1, after.receiptCount)
        assertEquals(before.receiptBytes + 380L, after.receiptBytes)
        assertEquals(listOf(listOf(before.epoch.toString(), revision, "380")),
            sharedReceipt(store, request.operationId))
        assertEquals(first, api.receipt(request))
        assertNoLocalLibraryOrUserRows(store, game)
        assertNoProviderPreference(store, game)
    }

    @Test fun repeatedSameSourceImportKeepsOriginalBirthIdentityAndBindingWhileTargetsRefresh() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        val kept = birthTarget("Kept label"); val relabelled = birthTarget("Original label")
        val first = api.execute(command(store, admit(source, configured.revision, game, group, 0, 0,
            listOf(kept, relabelled)), at = 1000)) as ProviderWrite.Durable
        val identity = identityOf(store, game); val birth = birthOf(store, game); val binding = bindingsOf(store, game)
        val added = birthTarget("Added activity", "games.sample.Second")
        val before = meta(store)
        val request = command(store, admit(source, configured.revision, game, group, first.revision, first.revision,
            listOf(relabelled.copy(observedLabel = "Refreshed label", expectedObservationRevision = first.revision), added)),
            at = 9000)
        val second = api.execute(request) as ProviderWrite.Durable
        assertEquals(ProviderWrite.Durable(request.operationId, before.revision + 1, ProviderActionKind.ADMIT), second)
        assertEquals(identity, identityOf(store, game))
        assertEquals(birth, birthOf(store, game))
        assertEquals(listOf(listOf(game.toString(), "1000", first.revision.toString())), birthOf(store, game))
        assertEquals(binding, bindingsOf(store, game))
        val expected = listOf(
            listOf(kept.targetId.toString(), game.toString(), source.toString(), kept.itemId, "Kept label",
                configured.revision.toString(), first.revision.toString()),
            listOf(relabelled.targetId.toString(), game.toString(), source.toString(), relabelled.itemId,
                "Refreshed label", configured.revision.toString(), second.revision.toString()),
            listOf(added.targetId.toString(), game.toString(), source.toString(), added.itemId, "Added activity",
                configured.revision.toString(), second.revision.toString()),
        ).sortedBy { it[0] }
        assertEquals(expected, targetsOf(store, game))
        assertEquals(listOf(listOf("admit", game.toString(), source.toString(), null, second.revision.toString(), "9000")),
            typedReceipt(store, request.operationId))
        assertNoLocalLibraryOrUserRows(store, game)
        assertNoProviderPreference(store, game)
    }

    @Test fun exactReplayReturnsTheOriginalReceiptAndAChangedDigestIsRefused() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        val target = birthTarget("Replay title")
        val request = command(store, admit(source, configured.revision, game, group, 0, 0, listOf(target)))
        val original = api.execute(request) as ProviderWrite.Durable
        val later = api.execute(command(store, admit(source, configured.revision, game, group, original.revision,
            original.revision, listOf(target.copy(observedLabel = "Later", expectedObservationRevision = original.revision)))))
            as ProviderWrite.Durable
        assertNotEquals(original.revision, later.revision)
        val state = everything(store); val current = meta(store)
        assertEquals(original, api.execute(request))
        assertEquals(original, api.receipt(request))
        assertEquals(current, meta(store)); assertEquals(state, everything(store))
        val changed = listOf(
            admit(source, configured.revision, game, group, 0, 0, listOf(target.copy(observedLabel = "Different"))),
            admit(source, configured.revision, game, "$group-other", 0, 0, listOf(target)),
            admit(source, configured.revision, UUID.randomUUID(), group, 0, 0, listOf(target)),
            admit(source, configured.revision, game, group, 0, 0, listOf(target, birthTarget("Extra"))),
        )
        for (action in changed) {
            val reused = request.copy(action = action)
            assertEquals(ProviderWrite.OperationIdReused, api.execute(reused))
            assertNull(api.receipt(reused))
            assertEquals(current, meta(store)); assertEquals(state, everything(store))
        }
        assertEquals(ProviderWrite.WrongGeneration, api.execute(request.copy(generation = UUID.randomUUID())))
        assertEquals(current, meta(store)); assertEquals(state, everything(store))
        assertEquals(listOf(listOf("admit", game.toString(), source.toString(), null, original.revision.toString(), "1000")),
            typedReceipt(store, request.operationId))
    }

    @Test fun competingIdentityForTheSameGroupFailsWithoutOverwriteOrIdentityReuse() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        api.execute(command(store, admit(source, configured.revision, game, group, 0, 0,
            listOf(birthTarget("Winner"))))) as ProviderWrite.Durable
        val local = localIdentity(store)
        val competitor = UUID.randomUUID()
        val refused = listOf(
            admit(source, configured.revision, competitor, group, 0, 0, listOf(birthTarget("Competitor"))),
            admit(source, configured.revision, local, "group-${UUID.randomUUID()}", 0, 0, listOf(birthTarget("Local reuse"))),
            admit(source, configured.revision, game, "group-${UUID.randomUUID()}", 0, 0, listOf(birthTarget("Birth reuse"))),
        )
        for (action in refused) {
            val before = meta(store); val state = everything(store)
            val request = command(store, action)
            assertEquals(ProviderWrite.OwnershipChanged, api.execute(request))
            assertNull(api.receipt(request))
            assertEquals(before, meta(store)); assertEquals(state, everything(store))
        }
        assertTrue(identityOf(store, competitor).isEmpty())
        assertTrue(birthOf(store, competitor).isEmpty() && birthOf(store, local).isEmpty())
        assertEquals(listOf(listOf(source.toString(), group, game.toString())),
            bindingsOf(store, game).map { it.take(3) })
        assertEquals(listOf(listOf(local.toString(), "local_library", null, "1", "0")), identityOf(store, local))
    }

    @Test fun reaffirmationLeavesRememberedPreferenceAndUnrelatedUserStateUnchanged() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val local = localIdentity(store)
        val localTarget = observation(local)
        observe(store, source, configured.revision, listOf(localTarget))
        val choice = api.execute(command(store, ProviderAction.Choose(local, 1, localTarget.targetId, 0))) as ProviderWrite.Durable
        store.assetTransaction { usePrepared("INSERT INTO library_game_state(gameId,favorite,hidden," +
            "identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision) VALUES (?,1,0,1,?,?,?)") {
            it.bindText(1, local.toString()); it.bindLong(2, choice.revision)
            it.bindLong(3, choice.revision); it.bindLong(4, choice.revision); it.step()
        } }
        val preference = (api.preference(local) as ProviderPreferenceRead.Ready).view
        val localRows = targetsOf(store, local)
        val userState = table(store, USER_STATE)
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        val target = birthTarget("Provider title"); val alternate = birthTarget("Provider tools", "games.sample.Tools")
        val first = api.execute(command(store, admit(source, configured.revision, game, group, 0, 0,
            listOf(target, alternate)))) as ProviderWrite.Durable
        assertNoProviderPreference(store, game)
        val birth = birthOf(store, game); val binding = bindingsOf(store, game); val identity = identityOf(store, game)

        // The newly born provider game's own remembered target, chosen through the actual Choose command.
        val providerChoice = api.execute(command(store, ProviderAction.Choose(game, first.revision, target.targetId, 0)))
            as ProviderWrite.Durable
        val chosen = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(game, chosen.gameId); assertEquals(target.targetId, chosen.targetId)
        assertEquals(providerChoice.revision, chosen.choiceRevision)
        assertEquals(first.revision, chosen.identityLinkRevision)
        assertEquals(first.revision, chosen.currentIdentityLinkRevision)
        assertEquals(listOf(listOf(game.toString(), target.targetId.toString(), first.revision.toString(),
            providerChoice.revision.toString())), rows(store, "SELECT gameId,targetId,identityLinkRevision,choiceRevision " +
            "FROM game_provider_preference WHERE gameId=?", game.toString()))
        val preferences = table(store, PREFERENCES)

        val reaffirmed = api.execute(command(store, admit(source, configured.revision, game, group, first.revision,
            first.revision, listOf(target.copy(observedLabel = "Provider title refreshed",
                expectedObservationRevision = first.revision))))) as ProviderWrite.Durable
        assertTrue(reaffirmed.revision > providerChoice.revision)
        val kept = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(chosen.targetId, kept.targetId)
        assertEquals(chosen.choiceRevision, kept.choiceRevision)
        assertEquals(chosen.identityLinkRevision, kept.identityLinkRevision)
        assertEquals(first.revision, kept.currentIdentityLinkRevision)
        assertEquals(preferences, table(store, PREFERENCES))
        assertEquals(identity, identityOf(store, game)); assertEquals(birth, birthOf(store, game))
        assertEquals(binding, bindingsOf(store, game))
        assertEquals(listOf(
            listOf(target.targetId.toString(), game.toString(), source.toString(), target.itemId,
                "Provider title refreshed", configured.revision.toString(), reaffirmed.revision.toString()),
            listOf(alternate.targetId.toString(), game.toString(), source.toString(), alternate.itemId,
                "Provider tools", configured.revision.toString(), first.revision.toString()),
        ).sortedBy { it[0] }, targetsOf(store, game))

        // Unrelated pre-existing local choice, target and user state stay exactly as they were.
        val retained = (api.preference(local) as ProviderPreferenceRead.Ready).view
        assertEquals(preference.targetId, retained.targetId)
        assertEquals(preference.choiceRevision, retained.choiceRevision)
        assertEquals(preference.identityLinkRevision, retained.identityLinkRevision)
        assertEquals(localTarget.targetId, retained.targetId)
        assertEquals(localRows, targetsOf(store, local))
        assertEquals(userState, table(store, USER_STATE))
        // Provider local user-state eligibility is deferred: the preference above is its only user-owned row.
        assertNoLocalLibraryOrUserRows(store, game)
    }

    @Test fun kindRevisionSourceAndTargetOwnershipRefusalsPublishNothing() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        val local = localIdentity(store)
        val localTarget = observation(local)
        val localObserved = observe(store, source, configured.revision, listOf(localTarget))
        val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
        val owned = birthTarget("Owned")
        val first = api.execute(command(store, admit(source, configured.revision, game, group, 0, 0, listOf(owned))))
            as ProviderWrite.Durable
        val moonlight = UUID.randomUUID()
        val moonlightConfigured = api.execute(command(store, ProviderAction.Configure(
            GameProviderInstance(moonlight, GameProviderKind.MOONLIGHT, "Streaming host"), 0))) as ProviderWrite.Durable
        val renamed = api.execute(command(store, ProviderAction.Configure(instance(source, "Renamed profile"),
            configured.revision))) as ProviderWrite.Durable
        val current = renamed.revision
        val fresh = { "group-${UUID.randomUUID()}" }
        val localAsBirth = ProviderBirthTarget(localTarget.targetId, localTarget.itemId, "Adopted",
            localTarget.locator, localObserved.revision)
        val refusals = listOf(
            admit(UUID.randomUUID(), 1, UUID.randomUUID(), fresh(), 0, 0, listOf(birthTarget())) to
                ProviderWrite.NotFound,
            admit(moonlight, moonlightConfigured.revision, UUID.randomUUID(), fresh(), 0, 0, listOf(birthTarget())) to
                ProviderWrite.KindChanged,
            admit(source, configured.revision, UUID.randomUUID(), fresh(), 0, 0, listOf(birthTarget())) to
                ProviderWrite.Conflict(current),
            admit(source, current, UUID.randomUUID(), fresh(), first.revision, first.revision, listOf(birthTarget())) to
                ProviderWrite.Conflict(0),
            admit(source, current, game, group, first.revision + 5, first.revision,
                listOf(owned.copy(expectedObservationRevision = first.revision))) to ProviderWrite.Conflict(first.revision),
            admit(source, current, game, group, first.revision, first.revision + 5,
                listOf(owned.copy(expectedObservationRevision = first.revision))) to ProviderWrite.IdentityChanged,
            admit(source, current, game, group, first.revision, first.revision, listOf(owned)) to
                ProviderWrite.Conflict(first.revision),
            admit(source, current, game, group, first.revision, first.revision, listOf(localAsBirth)) to
                ProviderWrite.OwnershipChanged,
            admit(source, current, game, group, first.revision, first.revision,
                listOf(birthTarget().copy(itemId = owned.itemId))) to ProviderWrite.OwnershipChanged,
            admit(source, current, UUID.randomUUID(), fresh(), 0, 0,
                listOf(owned.copy(expectedObservationRevision = first.revision))) to ProviderWrite.OwnershipChanged,
            admit(source, current, UUID.randomUUID(), fresh(), 0, 0, listOf(owned)) to ProviderWrite.OwnershipChanged,
            admit(source, current, UUID.randomUUID(), fresh(), 0, 0, listOf(localAsBirth)) to
                ProviderWrite.OwnershipChanged,
        )
        for ((action, expected) in refusals) {
            val before = meta(store); val state = everything(store)
            val request = command(store, action)
            assertEquals("refusal for $action", expected, api.execute(request))
            assertNull(api.receipt(request))
            assertEquals(before, meta(store)); assertEquals(state, everything(store))
        }
        assertTrue(identityOf(store, game).isNotEmpty())
        assertEquals(listOf(listOf(game.toString(), "1000", first.revision.toString())), birthOf(store, game))
        val accepted = api.execute(command(store, admit(source, current, game, group, first.revision, first.revision,
            listOf(owned.copy(observedLabel = "Accepted", expectedObservationRevision = first.revision))))) as ProviderWrite.Durable
        assertEquals(listOf(listOf(owned.targetId.toString(), game.toString(), source.toString(), owned.itemId, "Accepted",
            current.toString(), accepted.revision.toString())), targetsOf(store, game))
        assertEquals(listOf(listOf(game.toString(), "1000", first.revision.toString())), birthOf(store, game))
    }

    @Test fun failuresAfterWritesAndReceiptsRollBackWholeBirthAndReaffirmation() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        for (step in listOf(TransactionStep.AfterFieldWrite, TransactionStep.AfterReceiptWrite)) {
            val game = UUID.randomUUID(); val group = "group-${UUID.randomUUID()}"
            val target = birthTarget("Rollback title")
            val before = meta(store); val state = everything(store)
            val birth = command(store, admit(source, configured.revision, game, group, 0, 0,
                listOf(target, birthTarget("Second activity", "games.sample.Second"))), at = 4242)
            assertFailsAt(step) { api.execute(birth) }
            assertEquals(before, meta(store)); assertEquals(state, everything(store)); assertNull(api.receipt(birth))
            assertTrue(identityOf(store, game).isEmpty() && birthOf(store, game).isEmpty())
            assertTrue(bindingsOf(store, game).isEmpty() && targetsOf(store, game).isEmpty())
            assertTrue(typedReceipt(store, birth.operationId).isEmpty() && sharedReceipt(store, birth.operationId).isEmpty())
            val born = api.execute(birth) as ProviderWrite.Durable
            assertEquals(before.revision + 1, born.revision)
            assertEquals(listOf(listOf(game.toString(), "4242", born.revision.toString())), birthOf(store, game))

            val retainedMeta = meta(store); val retained = everything(store)
            val reaffirm = command(store, admit(source, configured.revision, game, group, born.revision, born.revision,
                listOf(target.copy(observedLabel = "Must not survive", expectedObservationRevision = born.revision),
                    birthTarget("Must not appear"))), at = 9999)
            assertFailsAt(step) { api.execute(reaffirm) }
            assertEquals(retainedMeta, meta(store)); assertEquals(retained, everything(store)); assertNull(api.receipt(reaffirm))
            val reaffirmed = api.execute(reaffirm) as ProviderWrite.Durable
            assertEquals(retainedMeta.revision + 1, reaffirmed.revision)
            assertEquals(listOf(listOf(game.toString(), "4242", born.revision.toString())), birthOf(store, game))
            assertEquals(3, targetsOf(store, game).size)
        }
    }

    @Test fun providerAdmissionCannotChangeAnAlreadyPublishedLocalProjectionHead() = runBlocking {
        withLibraryScanFixture { fixture ->
            val store = fixture.store
            fixture.roots(1)
            val verifier = RootScopeProofVerifier { _, _ -> error("a single-root fixture needs no overlap proof") }
            val controller = fixture.controller(preparation = {
                LibraryPreparationCoordinator.forStore(store, verifier)
            })
            assertEquals(LibraryScanStatus.PreparationFinished, controller.scanGames())
            val action = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
            val projection = LibraryProjectionProgress.forStore(store)
            try {
                var state = (projection.begin(action.actionId) as LibraryProjectionResult.Found).state
                repeat(40) {
                    if (state.phase != "published") {
                        state = (projection.advance(UUID.fromString(state.buildId), state.buildRevision)
                            as LibraryProjectionResult.Found).state
                    }
                }
                assertEquals("published", state.phase)
                val head = store.assetTransaction { LibraryProjectionQueries.head(this) }
                assertTrue("the local fixture must have a published head", head != null)
                val localEntries = fixture.count("library_projection_entry")
                assertTrue(localEntries > 0)
                val source = UUID.randomUUID(); val configured = configured(store, source)
                val game = UUID.randomUUID()
                val request = command(store, admit(source, configured.revision, game, "provider-group", 0, 0,
                    listOf(birthTarget("Provider title"))))
                val durable = GameProviders.forTesting(store).execute(request) as ProviderWrite.Durable
                assertEquals(durable, GameProviders.forTesting(store).receipt(request))
                assertEquals("provider admission must preserve the published local head", head,
                    store.assetTransaction { LibraryProjectionQueries.head(this) })
                assertEquals(localEntries, fixture.count("library_projection_entry"))
                assertNoLocalLibraryOrUserRows(store, game)
            } finally { projection.close() }
        }
    }

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture.store) }
    }
    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun command(store: DurableStore, action: ProviderAction, at: Long = 1000): GameProviderCommand {
        val meta = meta(store)
        return GameProviderCommand(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(), at, action)
    }
    private fun admit(source: UUID, configuration: Long, game: UUID, group: String, binding: Long, link: Long,
        targets: List<ProviderBirthTarget>) = ProviderAction.Admit(source, configuration, game, group, binding, link, targets)
    private fun birthTarget(label: String = "Observed game", activity: String = "games.sample.Main"): ProviderBirthTarget {
        val target = UUID.randomUUID()
        return ProviderBirthTarget(target, "item-$target", label, AndroidGameLocator("games.sample", activity, 0), 0)
    }
    private fun observation(game: UUID): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, 1, "item-$target", "Local title",
            AndroidGameLocator("games.local", "games.local.Main", 0), 0)
    }
    private fun instance(id: UUID, label: String = "Android profile") = GameProviderInstance(id, GameProviderKind.ANDROID, label)
    private suspend fun configured(store: DurableStore, source: UUID): ProviderWrite.Durable =
        GameProviders.forTesting(store).execute(command(store, ProviderAction.Configure(instance(source), 0))) as ProviderWrite.Durable
    private suspend fun observe(store: DurableStore, source: UUID, revision: Long,
        items: List<ProviderObservation>): ProviderWrite.Durable = GameProviders.forTesting(store)
        .execute(command(store, ProviderAction.Observe(source, revision, items))) as ProviderWrite.Durable
    /** A pre-existing local identity, seeded the way the existing provider fixtures seed one. */
    private suspend fun localIdentity(store: DurableStore): UUID {
        val game = UUID.randomUUID()
        store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1, game.toString()); it.step()
        } }
        return game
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
    private suspend fun typedReceipt(store: DurableStore, operation: UUID) = rows(store,
        "SELECT kind,gameId,instanceId,targetId,resultRevision,committedAtMillis FROM game_provider_receipt " +
            "WHERE operationId=?", operation.toString())
    private suspend fun sharedReceipt(store: DurableStore, operation: UUID) = rows(store,
        "SELECT epoch,revision,encodedBytes FROM operation_receipt WHERE operationId=?", operation.toString())
    private suspend fun storedLocator(store: DurableStore, target: UUID) = store.assetTransaction {
        usePrepared("SELECT locator FROM game_provider_target WHERE targetId=?") {
            it.bindText(1, target.toString()); check(it.step())
            GameProviderLocatorCodec.decode(it.getBlob(0))
        }
    }

    /** Every owner an ADMIT may touch or must leave alone; compared whole so a partial publication cannot hide. */
    private suspend fun everything(store: DurableStore): List<List<List<String?>>> = listOf(
        table(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        table(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        table(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        table(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        table(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
        table(store, PREFERENCES), table(store, USER_STATE),
        table(store, "SELECT operationId,kind,gameId,instanceId,targetId,resultRevision,committedAtMillis " +
            "FROM game_provider_receipt ORDER BY operationId"),
        table(store, "SELECT operationId,digest,epoch,revision,encodedBytes FROM operation_receipt ORDER BY operationId"),
    )

    /** Provider birth fabricates no ROM/scan/browse row and no local user-state row (that eligibility is deferred). */
    private suspend fun assertNoLocalLibraryOrUserRows(store: DurableStore, game: UUID) {
        for (owner in listOf("content_set", "local_library_identity", "local_library_source_identity",
            "library_projection_entry", "library_browse_entry", "library_game_state")) {
            assertEquals("$owner for provider game", listOf(listOf("0")),
                rows(store, "SELECT COUNT(*) FROM $owner WHERE gameId=?", game.toString()))
        }
    }

    /** ADMIT itself never creates or resets a remembered provider choice; only an explicit Choose does. */
    private suspend fun assertNoProviderPreference(store: DurableStore, game: UUID) {
        assertEquals("provider preference after admission", listOf(listOf("0")),
            rows(store, "SELECT COUNT(*) FROM game_provider_preference WHERE gameId=?", game.toString()))
    }

    private suspend fun assertFailsAt(step: TransactionStep, block: suspend () -> Unit) {
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { reached, _ ->
            if (reached == step && armed.compareAndSet(true, false)) error("provider fixture failure")
        }
        var threw = false
        try { block() } catch (e: IllegalStateException) { assertEquals("provider fixture failure", e.message); threw = true }
        clearProbe()
        assertTrue("failure must remain a failure at $step", threw)
    }

    private companion object {
        const val PREFERENCES = "SELECT gameId,targetId,identityLinkRevision,choiceRevision FROM game_provider_preference " +
            "ORDER BY gameId"
        const val USER_STATE = "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision," +
            "stateRevision FROM library_game_state ORDER BY gameId"
    }
}
