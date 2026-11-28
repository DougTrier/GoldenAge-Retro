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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real shared-store command/receipt controls on disposable synthetic identities; no installed app or ROM fixture. */
@RunWith(AndroidJUnit4::class)
class GameProviderWritesTest {
    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun instanceConfigurationUsesItsOwnRevisionAndCannotChangeKind() = withStore { store ->
        val id = UUID.randomUUID()
        val first = configured(store, id)
        val api = GameProviders.forTesting(store)
        val renamed = api.execute(command(store, ProviderAction.Configure(instance(id, "My profile"), first.revision)))
            as ProviderWrite.Durable
        assertEquals(ProviderWrite.Conflict(renamed.revision),
            api.execute(command(store, ProviderAction.Configure(instance(id, "Stale"), first.revision))))
        assertEquals(ProviderWrite.KindChanged, api.execute(command(store, ProviderAction.Configure(
            GameProviderInstance(id, GameProviderKind.MOONLIGHT, "Other kind"), renamed.revision))))
        val current = (api.instances() as ProviderInstancesRead.Ready).items.single()
        assertEquals("My profile", current.instance.label)
        assertEquals(GameProviderKind.ANDROID, current.instance.kind)
        assertEquals(renamed.revision, current.configurationRevision)
    }

    @Test fun observationReusesExactTargetAndRetainsDesiredChoiceAcrossSourceChanges() = withStore { store ->
        val game = identity(store)
        val source = UUID.randomUUID()
        val configured = configured(store, source)
        val observed = observation(game)
        val api = GameProviders.forTesting(store)
        val first = observe(store, source, configured.revision, listOf(observed))
        val chosen = api.execute(command(store, ProviderAction.Choose(game, 1, observed.targetId, 0))) as ProviderWrite.Durable
        val originalChoice = (api.preference(game) as ProviderPreferenceRead.Ready).view
        val sourceChange = api.execute(command(store, ProviderAction.Configure(instance(source, "Renamed source"),
            configured.revision))) as ProviderWrite.Durable
        assertEquals(ProviderWrite.Conflict(sourceChange.revision), api.execute(command(store,
            ProviderAction.Observe(source, configured.revision, listOf(observed.copy(expectedObservationRevision = first.revision))))))
        val updated = observe(store, source, sourceChange.revision,
            listOf(observed.copy(observedLabel = "Observed new label", expectedObservationRevision = first.revision)))
        val target = (api.targets(game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(observed.targetId, target.target.targetId)
        assertEquals(game, target.target.gameId)
        assertEquals(observed.itemId, target.target.itemId)
        assertEquals("Observed new label", target.observedLabel)
        assertEquals(updated.revision, target.observationRevision)
        val choice = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(originalChoice.targetId, choice.targetId)
        assertEquals(chosen.revision, choice.choiceRevision)
        assertEquals(originalChoice.identityLinkRevision, choice.identityLinkRevision)
    }

    @Test fun equalLabelsRemainDistinctAndAnItemCannotMoveToAnotherGame() = withStore { store ->
        val one = identity(store); val two = identity(store)
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val first = observation(one, label = "Same title")
        val second = observation(two, label = "Same title")
        val kept = observe(store, source, configured.revision, listOf(first, second))
        val api = GameProviders.forTesting(store)
        assertEquals(first.targetId, (api.targets(one) as ProviderTargetsRead.Ready).items.single().target.targetId)
        assertEquals(second.targetId, (api.targets(two) as ProviderTargetsRead.Ready).items.single().target.targetId)
        val revision = meta(store).revision
        assertEquals(ProviderWrite.OwnershipChanged, api.execute(command(store, ProviderAction.Observe(source,
            configured.revision, listOf(first.copy(gameId = two, expectedObservationRevision = kept.revision))))))
        assertEquals(ProviderWrite.OwnershipChanged, api.execute(command(store, ProviderAction.Observe(source,
            configured.revision, listOf(first.copy(targetId = UUID.randomUUID()))))))
        assertEquals(revision, meta(store).revision)
    }

    @Test fun oneStaleBatchMemberRefusesBeforeAnyOtherMemberChanges() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val original = listOf(observation(game), observation(game))
        val first = observe(store, source, configured.revision, original)
        val api = GameProviders.forTesting(store)
        val before = (api.targets(game) as ProviderTargetsRead.Ready).items.map { it.target.targetId to it.observedLabel }
        val revision = meta(store).revision
        val change = listOf(original[0].copy(observedLabel = "Should not survive", expectedObservationRevision = first.revision),
            original[1].copy(observedLabel = "Stale", expectedObservationRevision = 0))
        assertEquals(ProviderWrite.Conflict(first.revision), api.execute(command(store,
            ProviderAction.Observe(source, configured.revision, change))))
        assertEquals(before, (api.targets(game) as ProviderTargetsRead.Ready).items.map { it.target.targetId to it.observedLabel })
        assertEquals(revision, meta(store).revision)
    }

    @Test fun originalReceiptSurvivesLaterStateButCannotBeReusedForAnotherCommand() = withStore { store ->
        val api = GameProviders.forTesting(store); val id = UUID.randomUUID()
        val request = command(store, ProviderAction.Configure(instance(id), 0))
        val original = api.execute(request) as ProviderWrite.Durable
        val later = api.execute(command(store, ProviderAction.Configure(instance(id, "Later"), original.revision)))
            as ProviderWrite.Durable
        assertNotEquals(original.revision, later.revision)
        assertEquals(original, api.receipt(request))
        assertEquals(original, api.execute(request))
        assertEquals(ProviderWrite.OperationIdReused,
            api.execute(request.copy(action = ProviderAction.Configure(instance(id, "Different"), 0))))
        assertNull(api.receipt(request.copy(action = ProviderAction.Configure(instance(id, "Different"), 0))))
        assertEquals(ProviderWrite.WrongGeneration, api.execute(request.copy(generation = UUID.randomUUID())))
        assertNull(api.receipt(request.copy(generation = UUID.randomUUID())))
        assertEquals(later.revision, meta(store).revision)
    }

    @Test fun unsetIsRetainedAndCrossGameOrRelinkedChoicesRefuseTruthfully() = withStore { store ->
        val game = identity(store); val other = identity(store)
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val target = observation(game); observe(store, source, configured.revision, listOf(target))
        val api = GameProviders.forTesting(store)
        assertTrue(api.preference(other) is ProviderPreferenceRead.Absent)
        val unset = api.execute(command(store, ProviderAction.Choose(other, 1, null, 0))) as ProviderWrite.Durable
        val cleared = (api.preference(other) as ProviderPreferenceRead.Ready).view
        assertNull(cleared.targetId); assertEquals(unset.revision, cleared.choiceRevision)
        assertEquals(ProviderWrite.OwnershipChanged,
            api.execute(command(store, ProviderAction.Choose(other, 1, target.targetId, unset.revision))))
        val chosen = api.execute(command(store, ProviderAction.Choose(game, 1, target.targetId, 0))) as ProviderWrite.Durable
        store.assetTransaction { usePrepared("UPDATE game_identity SET linkRevision=2 WHERE gameId=?") {
            it.bindText(1, game.toString()); it.step()
        } }
        assertEquals(ProviderWrite.IdentityChanged,
            api.execute(command(store, ProviderAction.Choose(game, 1, null, chosen.revision))))
        val retained = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(target.targetId, retained.targetId)
        assertEquals(1L, retained.identityLinkRevision); assertEquals(2L, retained.currentIdentityLinkRevision)
    }

    @Test fun emptyInvalidAndExpiredObservationsDoNotPublishOrAdmitAnOutcome() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store); val initial = meta(store)
        val observation = observation(game)
        val invalid = listOf(
            ProviderAction.Observe(source, configured.revision, emptyList()),
            ProviderAction.Observe(source, configured.revision, listOf(observation, observation)),
            ProviderAction.Observe(source, configured.revision, listOf(observation.copy(observedLabel = "bad\nlabel"))),
        )
        for (action in invalid) {
            val request = command(store, action)
            assertEquals(ProviderWrite.InvalidCommand, api.execute(request)); assertNull(api.receipt(request))
        }
        val expired = command(store, ProviderAction.Observe(source, configured.revision, listOf(observation)))
            .copy(epoch = initial.epoch + 1)
        assertEquals(ProviderWrite.OutcomeExpired, api.execute(expired)); assertNull(api.receipt(expired))
        assertEquals(initial, meta(store))
        assertTrue((api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
    }

    @Test fun failuresAfterWritesAndReceiptsRollBackWholeBatchAndSharedOutcome() = withStore { store ->
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        for (step in listOf(TransactionStep.AfterFieldWrite, TransactionStep.AfterReceiptWrite, TransactionStep.BeforeCommit)) {
            val game = identity(store)
            val before = meta(store)
            val request = command(store, ProviderAction.Observe(source, configured.revision,
                listOf(observation(game), observation(game))))
            failAt(step)
            var threw = false
            try { api.execute(request) } catch (e: IllegalStateException) { assertEquals("provider fixture failure", e.message); threw = true }
            clearProbe()
            assertTrue("failure must remain a failure at $step", threw)
            assertEquals(before, meta(store)); assertNull(api.receipt(request))
            assertTrue((api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
            assertTrue(api.execute(request) is ProviderWrite.Durable)
        }
    }

    @Test fun lostAcknowledgmentIsRecoveredFromReceiptWithoutReconstructingCurrentState() = withStore { store ->
        val source = UUID.randomUUID(); val api = GameProviders.forTesting(store)
        val request = command(store, ProviderAction.Configure(instance(source), 0))
        failAt(TransactionStep.AfterCommitBeforeReply)
        var threw = false
        try { api.execute(request) } catch (e: IllegalStateException) { assertEquals("provider fixture failure", e.message); threw = true }
        clearProbe(); assertTrue(threw)
        val original = requireNotNull(api.receipt(request))
        assertEquals(original, api.execute(request))
        assertEquals(1, (api.instances() as ProviderInstancesRead.Ready).items.size)
        assertEquals(original.revision, meta(store).revision)
    }

    @Test fun absentRefreshNeverErasesRetainedTargetsPreferencesOrGameOwnedState() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val target = observation(game); observe(store, source, configured.revision, listOf(target))
        val api = GameProviders.forTesting(store)
        val choice = api.execute(command(store, ProviderAction.Choose(game, 1, target.targetId, 0))) as ProviderWrite.Durable
        store.assetTransaction { usePrepared("INSERT INTO library_game_state(gameId,favorite,hidden," +
            "identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision) VALUES (?,1,1,1,?,?,?)") {
            it.bindText(1, game.toString()); it.bindLong(2, choice.revision)
            it.bindLong(3, choice.revision); it.bindLong(4, choice.revision); it.step()
        } }
        val before = state(store, game)
        assertEquals(ProviderWrite.InvalidCommand, api.execute(command(store,
            ProviderAction.Observe(source, configured.revision, emptyList()))))
        assertEquals(before, state(store, game))
        assertEquals(target.targetId, (api.targets(game) as ProviderTargetsRead.Ready).items.single().target.targetId)
        assertEquals(choice.revision, (api.preference(game) as ProviderPreferenceRead.Ready).view.choiceRevision)
        assertFalse((api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
    }

    @Test fun perGameCapacityRefusesNewTargetsButRetainedTargetsCanBeUpdated() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val firstBatch = List(64) { observation(game) }
        val first = observe(store, source, configured.revision, firstBatch)
        observe(store, source, configured.revision, List(64) { observation(game) })
        val api = GameProviders.forTesting(store); val before = meta(store)
        val request = command(store, ProviderAction.Observe(source, configured.revision, listOf(observation(game))))
        assertEquals(ProviderWrite.Capacity, api.execute(request)); assertNull(api.receipt(request))
        assertEquals(before, meta(store))
        val changed = observe(store, source, configured.revision,
            listOf(firstBatch.first().copy(observedLabel = "Retained update", expectedObservationRevision = first.revision)))
        assertTrue(changed.revision > before.revision)
        val pages = mutableListOf<ProviderTargetView>()
        var cursor: ProviderTargetCursor? = null
        do {
            val page = api.targets(game, cursor) as ProviderTargetsRead.Ready
            pages.addAll(page.items); cursor = page.next
        } while (cursor != null)
        assertEquals(128, pages.size)
        assertEquals("Retained update", pages.single { it.target.targetId == firstBatch.first().targetId }.observedLabel)
    }

    @Test fun observationCannotAddressAnAliasTombstoneOrUnsupportedIdentity() = withStore { store ->
        val live = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store)
        for (changed in listOf("canonicalGameId='$live'", "tombstoned=1", "kind='other'")) {
            val game = identity(store)
            store.assetTransaction { usePrepared("UPDATE game_identity SET $changed WHERE gameId=?") {
                it.bindText(1, game.toString()); it.step()
            } }
            val before = meta(store)
            val request = command(store, ProviderAction.Observe(source, configured.revision, listOf(observation(game))))
            assertEquals(ProviderWrite.IdentityChanged, api.execute(request)); assertNull(api.receipt(request))
            assertEquals(before, meta(store))
            assertTrue((api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
        }
    }

    @Test fun staleChoiceCannotOverwriteTheAcknowledgedPreferenceOrCreateAReceipt() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val targets = listOf(observation(game), observation(game))
        observe(store, source, configured.revision, targets)
        val api = GameProviders.forTesting(store)
        val first = api.execute(command(store, ProviderAction.Choose(game, 1, targets[0].targetId, 0)))
            as ProviderWrite.Durable
        val latest = api.execute(command(store, ProviderAction.Choose(game, 1, targets[1].targetId, first.revision)))
            as ProviderWrite.Durable
        val before = meta(store)
        for (stale in listOf(first.revision, 0L)) {
            val request = command(store, ProviderAction.Choose(game, 1, targets[0].targetId, stale))
            assertEquals("a stale choice must report the current revision", ProviderWrite.Conflict(latest.revision),
                api.execute(request))
            assertNull(api.receipt(request)); assertEquals(before, meta(store))
            val retained = (api.preference(game) as ProviderPreferenceRead.Ready).view
            assertEquals(targets[1].targetId, retained.targetId)
            assertEquals(latest.revision, retained.choiceRevision)
        }
    }

    @Test fun changedObservationBytesCannotBeAcknowledgedAndTheSameRequestCanRetry() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val target = observation(game); val observed = observe(store, source, configured.revision, listOf(target))
        val api = GameProviders.forTesting(store)
        api.execute(command(store, ProviderAction.Choose(game, 1, target.targetId, 0))) as ProviderWrite.Durable
        val preference = (api.preference(game) as ProviderPreferenceRead.Ready).view
        store.assetTransaction {
            usePrepared("CREATE TRIGGER provider852_corrupt_observation AFTER UPDATE OF observedLabel " +
                "ON game_provider_target WHEN NEW.observedLabel='Changed by test' BEGIN " +
                "UPDATE game_provider_target SET observedLabel='Fixture corruption' " +
                "WHERE targetId=NEW.targetId; END") { it.step() }
        }
        val before = meta(store)
        val request = command(store, ProviderAction.Observe(source, configured.revision,
            listOf(target.copy(observedLabel = "Changed by test", expectedObservationRevision = observed.revision))))
        val attempt = runCatching { api.execute(request) }
        assertTrue("mismatched observation bytes cannot be acknowledged", attempt.isFailure)
        assertEquals("Provider observation write changed", attempt.exceptionOrNull()?.message)
        assertEquals(before, meta(store)); assertNull(api.receipt(request))
        val rolledBack = (api.targets(game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(target.observedLabel, rolledBack.observedLabel)
        assertEquals(preference, (api.preference(game) as ProviderPreferenceRead.Ready).view)
        store.assetTransaction { usePrepared("DROP TRIGGER provider852_corrupt_observation") { it.step() } }
        val retried = api.execute(request) as ProviderWrite.Durable
        assertEquals(retried, api.receipt(request))
        assertEquals("Changed by test", (api.targets(game) as ProviderTargetsRead.Ready).items.single().observedLabel)
        val afterRetry = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertEquals(preference.targetId, afterRetry.targetId)
        assertEquals(preference.choiceRevision, afterRetry.choiceRevision)
        assertEquals(preference.identityLinkRevision, afterRetry.identityLinkRevision)
    }

    @Test fun refreshingAReferencedTargetMustPreserveItsExactPreference() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val target = observation(game); val observed = observe(store, source, configured.revision, listOf(target))
        val api = GameProviders.forTesting(store)
        api.execute(command(store, ProviderAction.Choose(game, 1, target.targetId, 0))) as ProviderWrite.Durable
        val preference = (api.preference(game) as ProviderPreferenceRead.Ready).view
        val request = command(store, ProviderAction.Observe(source, configured.revision,
            listOf(target.copy(observedLabel = "Updated referenced target",
                expectedObservationRevision = observed.revision))))
        val attempt = runCatching { api.execute(request) }
        assertTrue("a referenced target refresh must be acknowledged", attempt.getOrNull() is ProviderWrite.Durable)
        val refreshedPreference = api.preference(game)
        assertTrue("a refresh cannot erase the preferred target", refreshedPreference is ProviderPreferenceRead.Ready)
        val afterRefresh = (refreshedPreference as ProviderPreferenceRead.Ready).view
        assertEquals(preference.targetId, afterRefresh.targetId)
        assertEquals(preference.choiceRevision, afterRefresh.choiceRevision)
        assertEquals(preference.identityLinkRevision, afterRefresh.identityLinkRevision)
        val retained = (api.targets(game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(target.targetId, retained.target.targetId)
        assertEquals("Updated referenced target", retained.observedLabel)
        assertEquals(attempt.getOrNull(), api.receipt(request))
    }

    @Test fun addressedTargetOwnershipMustRefuseWithoutAnExceptionOrPartialPublication() = withStore { store ->
        val game = identity(store); val other = identity(store)
        val source = UUID.randomUUID(); val configured = configured(store, source)
        val otherSource = UUID.randomUUID(); val otherConfigured = configured(store, otherSource)
        val target = observation(game); val observed = observe(store, source, configured.revision, listOf(target))
        val api = GameProviders.forTesting(store)
        val retained = (api.targets(game) as ProviderTargetsRead.Ready).items
        val before = meta(store)
        val attempts = listOf(
            ProviderAction.Observe(source, configured.revision,
                listOf(target.copy(gameId = other, expectedObservationRevision = observed.revision))),
            ProviderAction.Observe(otherSource, otherConfigured.revision,
                listOf(target.copy(expectedObservationRevision = observed.revision))),
        )
        for (action in attempts) {
            val request = command(store, action)
            val result = runCatching { api.execute(request) }
            assertEquals("addressed target ownership must refuse explicitly", ProviderWrite.OwnershipChanged,
                result.getOrNull())
            assertEquals(before, meta(store)); assertNull(api.receipt(request))
            assertEquals(retained, (api.targets(game) as ProviderTargetsRead.Ready).items)
            assertTrue((api.targets(other) as ProviderTargetsRead.Ready).items.isEmpty())
        }
    }

    @Test fun futureEpochAdmissionMustRefuseBeforeAnyOutcomeOrTargetIsPublished() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val api = GameProviders.forTesting(store); val before = meta(store)
        val request = command(store, ProviderAction.Observe(source, configured.revision, listOf(observation(game))))
            .copy(epoch = before.epoch + 1)
        val result = runCatching { api.execute(request) }
        assertEquals("a future epoch must refuse explicitly", ProviderWrite.OutcomeExpired, result.getOrNull())
        assertEquals(before, meta(store)); assertNull(api.receipt(request))
        assertTrue((api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
    }

    @Test fun aSecondSqlInsertFailureRollsBackTheFirstTargetAndTheSameRequestCanRetry() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val targets = listOf(
            observation(game).copy(targetId = UUID(0, 1), itemId = "first"),
            observation(game).copy(targetId = UUID(0, 2), itemId = "second"),
        )
        store.assetTransaction {
            usePrepared("CREATE TRIGGER provider854_second_insert BEFORE INSERT ON game_provider_target " +
                "WHEN NEW.itemId='second' BEGIN SELECT CASE WHEN NOT EXISTS " +
                "(SELECT 1 FROM game_provider_target WHERE instanceId=NEW.instanceId AND itemId='first') " +
                "THEN RAISE(ABORT,'fixture order wrong') END; " +
                "SELECT RAISE(ABORT,'fixture second target'); END") { it.step() }
        }
        val api = GameProviders.forTesting(store); val before = meta(store)
        val request = command(store, ProviderAction.Observe(source, configured.revision, targets))
        val attempt = runCatching { api.execute(request) }
        assertTrue("a second SQL insert failure must remain a failure", attempt.isFailure)
        assertTrue("the first target must precede the actual second-statement failure",
            attempt.exceptionOrNull()?.message?.contains("fixture second target") == true)
        assertEquals(before, meta(store)); assertNull(api.receipt(request))
        assertTrue("the first SQL insert must roll back too",
            (api.targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
        store.assetTransaction { usePrepared("DROP TRIGGER provider854_second_insert") { it.step() } }
        val retried = api.execute(request) as ProviderWrite.Durable
        assertEquals(retried, api.receipt(request))
        assertEquals(targets.map { it.targetId },
            (api.targets(game) as ProviderTargetsRead.Ready).items.map { it.target.targetId })
    }

    @Test fun aPartialPresenceBatchMustRetainItsOmittedPreferredTargetAndObservation() = withStore { store ->
        val game = identity(store); val source = UUID.randomUUID(); val configured = configured(store, source)
        val present = observation(game, "Still present")
        val omitted = observation(game, "Remembered but omitted")
        val observed = observe(store, source, configured.revision, listOf(present, omitted))
        val api = GameProviders.forTesting(store)
        api.execute(command(store, ProviderAction.Choose(game, 1, omitted.targetId, 0))) as ProviderWrite.Durable
        val preference = (api.preference(game) as ProviderPreferenceRead.Ready).view
        val oldObservation = (api.targets(game) as ProviderTargetsRead.Ready).items
            .single { it.target.targetId == omitted.targetId }
        val request = command(store, ProviderAction.Observe(source, configured.revision,
            listOf(present.copy(observedLabel = "Updated present", expectedObservationRevision = observed.revision))))
        val durable = api.execute(request) as ProviderWrite.Durable
        val retained = api.preference(game)
        assertTrue("a partial batch cannot erase its omitted preferred target",
            retained is ProviderPreferenceRead.Ready)
        val choice = (retained as ProviderPreferenceRead.Ready).view
        assertEquals(omitted.targetId, choice.targetId)
        assertEquals(preference.choiceRevision, choice.choiceRevision)
        assertEquals(preference.identityLinkRevision, choice.identityLinkRevision)
        val rows = (api.targets(game) as ProviderTargetsRead.Ready).items
        assertEquals(2, rows.size)
        assertEquals("the omitted preferred observation must remain exact", oldObservation,
            rows.single { it.target.targetId == omitted.targetId })
        val refreshed = rows.single { it.target.targetId == present.targetId }
        assertEquals("Updated present", refreshed.observedLabel)
        assertEquals(durable.revision, refreshed.observationRevision)
        assertEquals(durable, api.receipt(request))
    }

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture.store) }
    }
    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun command(store: DurableStore, action: ProviderAction): GameProviderCommand {
        val meta = meta(store)
        return GameProviderCommand(UUID.fromString(meta.generation), meta.epoch, UUID.randomUUID(), 1000, action)
    }
    private fun instance(id: UUID, label: String = "Android profile") = GameProviderInstance(id, GameProviderKind.ANDROID, label)
    private suspend fun configured(store: DurableStore, source: UUID): ProviderWrite.Durable =
        GameProviders.forTesting(store).execute(command(store, ProviderAction.Configure(instance(source), 0))) as ProviderWrite.Durable
    private suspend fun observe(store: DurableStore, source: UUID, revision: Long,
        items: List<ProviderObservation>): ProviderWrite.Durable = GameProviders.forTesting(store)
        .execute(command(store, ProviderAction.Observe(source, revision, items))) as ProviderWrite.Durable
    private fun observation(game: UUID, label: String = "Observed game"): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, 1, "item-$target", label,
            AndroidGameLocator("games.sample", "games.sample.Main", 0), 0)
    }
    private suspend fun identity(store: DurableStore): UUID {
        val game = UUID.randomUUID()
        store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1, game.toString()); it.step()
        } }
        return game
    }
    private suspend fun state(store: DurableStore, game: UUID): List<Long> = store.assetTransaction {
        usePrepared("SELECT favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision,stateRevision " +
            "FROM library_game_state WHERE gameId=?") { s ->
            s.bindText(1, game.toString()); check(s.step()); (0..5).map { s.getLong(it) }
        }
    }
    private fun failAt(step: TransactionStep) {
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { reached, _ ->
            if (reached == step && armed.compareAndSet(true, false)) error("provider fixture failure")
        }
    }
}
