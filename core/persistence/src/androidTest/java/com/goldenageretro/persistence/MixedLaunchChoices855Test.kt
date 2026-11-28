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
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** One generated cartridge per isolated store. Tests choice persistence, not emulator dispatch or scan scale. */
@RunWith(AndroidJUnit4::class)
class MixedLaunchChoices855Test {
    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun localChoiceAndCanonicalTargetCommitTogetherAndResolveWithoutAnotherWrite() = withGame { store, game, system ->
        val command = local(store, game, system)
        val api = MixedLaunchChoices.forTesting(store)
        val saved = api.choose(command)
        assertTrue("$saved", saved is MixedLaunchChoiceWrite.Durable)
        val durable = saved as MixedLaunchChoiceWrite.Durable
        assertEquals("owned.route", durable.local?.snapshot?.game?.routeId)
        val providers = GameProviders.forTesting(store)
        val choice = providers.preference(game) as ProviderPreferenceRead.Ready
        assertEquals(MixedLaunchChoices.localTarget(game), choice.view.targetId)
        val target = (providers.targets(game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(LocalGameLocator(game), target.target.locator)
        val before = store.assetTransaction { it }
        assertEquals(saved, api.resolve(command))
        assertEquals(saved, api.choose(command))
        assertEquals("receipt replay must not advance either clock", before, store.assetTransaction { it })
        assertEquals(1L, preferences(store).read(game.toString(), system).game.revision)
    }

    @Test fun aProviderPromptCannotOverwriteAnIndependentLaterLocalEdit() = withGame { store, game, system ->
        val target = providerTarget(store, game)
        val old = provider(store, game, system, target)
        val prefs = preferences(store)
        val changed = prefs.choose(LaunchChoiceCommand(UUID.randomUUID(), old.localExpected,
            LaunchChoiceScope.Game, "new.local", "b".repeat(64), false))
        assertTrue(changed is LaunchChoiceResult.Durable)
        assertEquals(MixedLaunchChoiceWrite.Changed, MixedLaunchChoices.forTesting(store).choose(old))
        assertEquals("new.local", prefs.read(game.toString(), system).game.routeId)
        assertTrue(GameProviders.forTesting(store).preference(game) is ProviderPreferenceRead.Absent)
    }

    @Test fun aLocalPromptCannotOverwriteALaterCanonicalProviderChoice() = withGame { store, game, system ->
        val target = providerTarget(store, game)
        val old = local(store, game, system)
        val fresh = provider(store, game, system, target).provider
        assertTrue(GameProviders.forTesting(store).execute(fresh) is ProviderWrite.Durable)
        assertEquals(MixedLaunchChoiceWrite.Changed, MixedLaunchChoices.forTesting(store).choose(old))
        assertNull(preferences(store).read(game.toString(), system).game.routeId)
        assertEquals(target, (GameProviders.forTesting(store).preference(game) as ProviderPreferenceRead.Ready).view.targetId)
    }

    @Test fun sqlFailureAfterLocalWriteRollsBackPreferencesReceiptsAndHelperRowsThenExactRetryWorks() =
        withGame { store, game, system ->
            val command = local(store, game, system)
            val before = store.assetTransaction { it }
            store.assetTransaction { usePrepared("CREATE TRIGGER mixed855_refuse BEFORE INSERT ON game_provider_preference " +
                "BEGIN SELECT RAISE(ABORT,'mixed fixture refused'); END") { it.step() } }
            val api = MixedLaunchChoices.forTesting(store)
            assertEquals(MixedLaunchChoiceWrite.Unknown(command.provider.operationId), api.choose(command))
            assertEquals(before, store.assetTransaction { it })
            assertEquals(command.localExpected, preferences(store).read(game.toString(), system))
            assertEquals(LaunchChoiceResult.Unknown(command.provider.operationId),
                preferences(store).resolve(checkNotNull(command.local)))
            assertNull(store.assetTransaction { OperationReceipts.find(this, command.provider.operationId) })
            assertTrue((GameProviders.forTesting(store).instances() as ProviderInstancesRead.Ready).items.isEmpty())
            assertTrue((GameProviders.forTesting(store).targets(game) as ProviderTargetsRead.Ready).items.isEmpty())
            store.assetTransaction { usePrepared("DROP TRIGGER mixed855_refuse") { it.step() } }
            assertTrue(api.choose(command) is MixedLaunchChoiceWrite.Durable)
        }

    @Test fun aLostReplyResolvesBothOriginalAcknowledgmentsWithoutReplayingEitherSave() = withGame { store, game, system ->
        val command = local(store, game, system)
        val api = MixedLaunchChoices.forTesting(store)
        val once = AtomicBoolean(false)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.AfterCommitBeforeReply && once.compareAndSet(false, true))
                error("mixed reply lost")
        }
        assertEquals(MixedLaunchChoiceWrite.Unknown(command.provider.operationId), api.choose(command))
        clearProbe()
        val committed = store.assetTransaction { it }
        val original = api.resolve(command)
        assertTrue("$original", original is MixedLaunchChoiceWrite.Durable)
        assertEquals(original, api.resolve(command))
        assertEquals(committed, store.assetTransaction { it })
        assertEquals(1L, preferences(store).read(game.toString(), system).game.revision)
    }

    @Test fun changingOnlyTheLocalPayloadUnderTheSameOperationCannotReuseTheCanonicalReceipt() =
        withGame { store, game, system ->
            val command = local(store, game, system)
            val api = MixedLaunchChoices.forTesting(store)
            assertTrue(api.choose(command) is MixedLaunchChoiceWrite.Durable)
            val changed = command.copy(local = checkNotNull(command.local).copy(routeId = "different.route"))
            assertEquals(MixedLaunchChoiceWrite.OperationIdReused, api.choose(changed))
            assertEquals(MixedLaunchChoiceWrite.OperationIdReused, api.resolve(changed))
            assertEquals("owned.route", preferences(store).read(game.toString(), system).game.routeId)
        }

    @Test fun choosingAProviderPreservesLocalSettingsAndSupersedesThePreviousLocalAuthorization() =
        withGame { store, game, system ->
            val target = providerTarget(store, game)
            val api = MixedLaunchChoices.forTesting(store)
            val local = local(store, game, system)
            assertTrue(api.choose(local) is MixedLaunchChoiceWrite.Durable)
            val retained = preferences(store).read(game.toString(), system)
            val command = provider(store, game, system, target)
            val saved = api.choose(command)
            assertTrue("$saved", saved is MixedLaunchChoiceWrite.Durable)
            assertEquals(retained, preferences(store).read(game.toString(), system))
            assertEquals(saved, api.resolve(command))
            assertEquals(MixedLaunchChoiceWrite.Changed, api.resolve(local))
            assertEquals(target, (GameProviders.forTesting(store).preference(game) as ProviderPreferenceRead.Ready).view.targetId)
        }

    @Test fun anUnavailableLocalReceiptNeverAllowsTheCanonicalReceiptToRecreateTheLocalWrite() =
        withGame { store, game, system ->
            val command = local(store, game, system)
            val api = MixedLaunchChoices.forTesting(store)
            assertTrue(api.choose(command) is MixedLaunchChoiceWrite.Durable)
            store.assetTransaction { usePrepared("DELETE FROM launch_choice_receipt WHERE operationId=?") {
                it.bindText(1, command.provider.operationId.toString()); it.step()
            } }
            val before = preferences(store).read(game.toString(), system)
            assertEquals(MixedLaunchChoiceWrite.Changed, api.resolve(command))
            assertEquals(MixedLaunchChoiceWrite.Changed, api.choose(command))
            assertEquals(before, preferences(store).read(game.toString(), system))
        }

    @Test fun changedDisplayedValuesWithEqualRevisionsCannotReuseTheCombinedAcknowledgment() =
        withGame { store, game, system ->
            val prefs = preferences(store)
            val first = prefs.read(game.toString(), system)
            assertTrue(prefs.choose(LaunchChoiceCommand(UUID.randomUUID(), first, LaunchChoiceScope.Game,
                "before.route", "b".repeat(64), false)) is LaunchChoiceResult.Durable)
            val command = local(store, game, system)
            val api = MixedLaunchChoices.forTesting(store)
            assertTrue(api.choose(command) is MixedLaunchChoiceWrite.Durable)
            val fabricated = command.localExpected.copy(game = command.localExpected.game.copy(routeId = "other.before"))
            val changed = command.copy(localExpected = fabricated,
                local = checkNotNull(command.local).copy(expected = fabricated))
            assertEquals(MixedLaunchChoiceWrite.OperationIdReused, api.resolve(changed))
            assertEquals(MixedLaunchChoiceWrite.OperationIdReused, api.choose(changed))
            assertEquals("owned.route", prefs.read(game.toString(), system).game.routeId)
        }

    @Test fun systemScopeAndAskRetainTheirOriginalMeaningAlongsideTheCanonicalChoice() {
        for (ask in listOf(false, true)) withGame { store, game, system ->
            val shown = preferences(store).read(game.toString(), system)
            val id = UUID.randomUUID()
            val local = LaunchChoiceCommand(id, shown, LaunchChoiceScope.System, "system.route", "c".repeat(64), ask)
            val target = if (ask) null else MixedLaunchChoices.localTarget(game)
            val command = MixedLaunchChoiceCommand(choice(store, game, target, id), shown, local)
            val api = MixedLaunchChoices.forTesting(store)
            val saved = api.choose(command)
            assertTrue("$saved", saved is MixedLaunchChoiceWrite.Durable)
            val now = preferences(store).read(game.toString(), system)
            assertNull("System scope still clears the game's override", now.game.routeId)
            assertEquals("system.route", now.system.routeId)
            assertEquals(ask, now.askEveryTime)
            assertEquals(target, (GameProviders.forTesting(store).preference(game) as ProviderPreferenceRead.Ready).view.targetId)
            assertEquals(saved, api.resolve(command))
        }
    }

    private suspend fun local(store: DurableStore, game: UUID, system: String): MixedLaunchChoiceCommand {
        val shown = preferences(store).read(game.toString(), system)
        val id = UUID.randomUUID()
        val local = LaunchChoiceCommand(id, shown, LaunchChoiceScope.Game, "owned.route", "a".repeat(64), false)
        return MixedLaunchChoiceCommand(choice(store, game, MixedLaunchChoices.localTarget(game), id), shown, local)
    }

    private suspend fun provider(store: DurableStore, game: UUID, system: String, target: UUID): MixedLaunchChoiceCommand =
        MixedLaunchChoiceCommand(choice(store, game, target, UUID.randomUUID()),
            preferences(store).read(game.toString(), system))

    private suspend fun choice(store: DurableStore, game: UUID, target: UUID?, operation: UUID): GameProviderCommand {
        val providers = GameProviders.forTesting(store)
        val page = providers.targets(game) as ProviderTargetsRead.Ready
        val preference = providers.preference(game)
        val revision = (preference as? ProviderPreferenceRead.Ready)?.view?.choiceRevision ?: 0
        return GameProviderCommand(page.stamp.generation, page.stamp.epoch, operation, 1000,
            ProviderAction.Choose(game, checkNotNull(page.currentIdentityLinkRevision), target, revision))
    }

    private suspend fun providerTarget(store: DurableStore, game: UUID): UUID {
        val providers = GameProviders.forTesting(store)
        val stamp = (providers.instances() as ProviderInstancesRead.Ready).stamp
        val source = GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "Own fixture")
        val configured = providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 1,
            ProviderAction.Configure(source, 0))) as ProviderWrite.Durable
        val link = checkNotNull((providers.targets(game) as ProviderTargetsRead.Ready).currentIdentityLinkRevision)
        val target = UUID.randomUUID()
        assertTrue(providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 2,
            ProviderAction.Observe(source.instanceId, configured.revision, listOf(ProviderObservation(target, game, link,
                "owned-item", "Owned game", AndroidGameLocator("games.owned", "games.owned.Main", 0), 0)))))
            is ProviderWrite.Durable)
        return target
    }

    private fun preferences(store: DurableStore) = GameLaunches.forTesting(store).preferences()

    private fun withGame(test: suspend (DurableStore, UUID, String) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            val bytes = ByteArray(32 * 1024)
            "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
            bytes[0x143] = 0xC0.toByte()
            bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
            fixture.treeFiles = mapOf("root-0" to mapOf("Game Boy/Test.gbc" to bytes))
            fixture.roots(1)
            val single = RootScopeProofVerifier { _, _ -> error("single folder") }
            val status = fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(fixture.store) }, formatEvidence = true,
                fastPath = true).scanGames()
            assertTrue("$status", status is LibraryScanStatus.Published)
            val identity = fixture.store.assetTransaction {
                usePrepared("SELECT gameId,platformId FROM library_browse_entry LIMIT 2") {
                    check(it.step()); (UUID.fromString(it.getText(0)) to it.getText(1)).also { _ -> check(!it.step()) }
                }
            }
            test(fixture.store, identity.first, SearchLibrary.canonicalSystem(identity.second))
        }
    }
}
