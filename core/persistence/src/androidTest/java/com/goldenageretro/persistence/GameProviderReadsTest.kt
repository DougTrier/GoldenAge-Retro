/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Public-store read fixtures; each corruption starts and ends with its own verified healthy baseline. */
@RunWith(AndroidJUnit4::class)
class GameProviderReadsTest {
    @After fun resetProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun coherentTwoPageOrderingIncludes7fffAnd8000() = withStore { store ->
        val ids = ((1L..47L).map { UUID(0, it) } + listOf(UUID(Long.MAX_VALUE, 0), UUID(Long.MIN_VALUE, 0)))
            .sortedBy { it.toString() }
        val revisions = ids.reversed().associateWith { configured(store, it).revision }
        val api = GameProviders.forTesting(store)
        val first = api.instances() as ProviderInstancesRead.Ready
        assertEquals(48, first.items.size)
        val cursor = requireNotNull(first.next)
        assertEquals(ids[47], cursor.afterInstanceId)
        val second = api.instances(cursor) as ProviderInstancesRead.Ready
        assertEquals(1, second.items.size); assertNull(second.next)
        assertEquals(first.stamp, second.stamp)
        val all = first.items + second.items
        assertEquals(ids, all.map { it.instance.instanceId })
        assertEquals(49, all.map { it.instance.instanceId }.toSet().size)
        assertEquals(ids.map { revisions.getValue(it) }, all.map { it.configurationRevision })
        assertTrue(ids.indexOf(UUID(Long.MAX_VALUE, 0)) < ids.indexOf(UUID(Long.MIN_VALUE, 0)))
    }

    @Test fun staleStampReturnsChanged() = withStore { store ->
        val ids = (1L..49L).map { UUID(0, it) }
        val revisions = ids.associateWith { configured(store, it).revision }
        val api = GameProviders.forTesting(store)
        val first = api.instances() as ProviderInstancesRead.Ready
        val cursor = requireNotNull(first.next)
        assertTrue(api.instances(cursor) is ProviderInstancesRead.Ready)
        val changed = write(store, ProviderAction.Configure(instance(ids.first(), "Changed"), revisions.getValue(ids.first())))
        assertTrue(changed.revision > first.stamp.storeRevision)
        assertEquals(ProviderInstancesRead.Changed, api.instances(cursor))
    }

    @Test fun observedUpdatePreservesPreferredTargetAndOwnership() = withStore { store ->
        val setup = setup(store)
        val chosen = write(store, ProviderAction.Choose(setup.game, 1, setup.observation.targetId, 0))
        val updated = write(store, ProviderAction.Observe(setup.source, setup.configuration,
            listOf(setup.observation.copy(observedLabel = "New label", expectedObservationRevision = setup.observed))))
        val api = GameProviders.forTesting(store)
        val target = (api.targets(setup.game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(setup.game, target.target.gameId); assertEquals(setup.source, target.target.instance.instanceId)
        assertEquals(setup.observation.targetId, target.target.targetId); assertEquals(setup.observation.itemId, target.target.itemId)
        assertEquals("New label", target.observedLabel); assertEquals(updated.revision, target.observationRevision)
        assertEquals(setup.configuration, target.configurationRevision)
        val preference = (api.preference(setup.game) as ProviderPreferenceRead.Ready).view
        assertEquals(setup.observation.targetId, preference.targetId); assertEquals(chosen.revision, preference.choiceRevision)
        assertEquals(1L, preference.identityLinkRevision)
    }

    @Test fun explicitUnsetVsAbsence() = withStore { store ->
        configured(store, UUID.randomUUID())
        val game = game(store); val api = GameProviders.forTesting(store)
        assertTrue(api.preference(game) is ProviderPreferenceRead.Absent)
        val unset = write(store, ProviderAction.Choose(game, 1, null, 0))
        val view = (api.preference(game) as ProviderPreferenceRead.Ready).view
        assertNull(view.targetId); assertEquals(unset.revision, view.choiceRevision)
        assertEquals(1L, view.currentIdentityLinkRevision)
    }

    @Test fun identityTruthMissingDirectRelinkedTombstoned() = withStore { store ->
        val setup = setup(store); val api = GameProviders.forTesting(store)
        assertNull((api.preference(UUID.randomUUID()) as ProviderPreferenceRead.Absent).currentIdentityLinkRevision)
        assertEquals(1L, (api.targets(setup.game) as ProviderTargetsRead.Ready).currentIdentityLinkRevision)
        mutate(store, "UPDATE game_identity SET linkRevision=2 WHERE gameId='${setup.game}'")
        assertEquals(2L, (api.targets(setup.game) as ProviderTargetsRead.Ready).currentIdentityLinkRevision)
        mutate(store, "UPDATE game_identity SET tombstoned=1 WHERE gameId='${setup.game}'")
        val dead = api.targets(setup.game) as ProviderTargetsRead.Ready
        assertNull(dead.currentIdentityLinkRevision); assertEquals(setup.observation.targetId, dead.items.single().target.targetId)
        val other = game(store)
        mutate(store, "UPDATE game_identity SET tombstoned=0,canonicalGameId='$other' WHERE gameId='${setup.game}'")
        val alias = api.targets(setup.game) as ProviderTargetsRead.Ready
        assertNull(alias.currentIdentityLinkRevision); assertEquals(1, alias.items.size)
    }

    @Test fun malformedSqlNumericTextBlobWrongDigestRefused() = withStore { store ->
        val setup = setup(store); val api = GameProviders.forTesting(store)
        val chosen = write(store, ProviderAction.Choose(setup.game, 1, setup.observation.targetId, 0))
        val targetId = setup.observation.targetId
        val bytes = requireNotNull(GameProviderLocatorCodec.encode(setup.observation.locator))
        val digest = GameProviderCommands.sha256(bytes)
        suspend fun restore() {
            store.assetTransaction {
                usePrepared("UPDATE game_provider_target SET itemId=?,observedLabel=?,locator=?,locatorDigest=?," +
                    "configurationRevision=?,observationRevision=? WHERE targetId=?") {
                    it.bindText(1, setup.observation.itemId); it.bindText(2, setup.observation.observedLabel)
                    it.bindBlob(3, bytes); it.bindText(4, digest); it.bindLong(5, setup.configuration)
                    it.bindLong(6, setup.observed); it.bindText(7, targetId.toString()); it.step()
                }
                usePrepared("UPDATE game_provider_instance SET kind=?,label=?,configurationRevision=? WHERE instanceId=?") {
                    it.bindUserGenreValues(GameProviderKind.LOCAL.wire, "Local", setup.configuration, setup.source.toString()); it.step()
                }
                usePrepared("UPDATE game_provider_preference SET choiceRevision=? WHERE gameId=?") {
                    it.bindLong(1, chosen.revision); it.bindText(2, setup.game.toString()); it.step()
                }
                usePrepared("UPDATE game_identity SET canonicalGameId=NULL,linkRevision=1,tombstoned=0 WHERE gameId=?") {
                    it.bindText(1, setup.game.toString()); it.step()
                }
            }
            assertEquals(1, (api.targets(setup.game) as ProviderTargetsRead.Ready).items.size)
            assertEquals(chosen.revision, (api.preference(setup.game) as ProviderPreferenceRead.Ready).view.choiceRevision)
        }
        val targetChanges = listOf("observationRevision=1.5", "observationRevision=${chosen.revision + 1}",
            "itemId='${"a".repeat(4097)}'", "itemId='bad' || char(10)",
            "observedLabel='${"a".repeat(257)}'", "locator=zeroblob(4097)", "locator=X'00'",
            "locatorDigest='${"0".repeat(64)}'", "configurationRevision=${chosen.revision + 1}")
        for (change in targetChanges) {
            restore(); mutate(store, "UPDATE game_provider_target SET $change WHERE targetId='$targetId'")
            corrupt { api.targets(setup.game) }; restore()
        }
        for (change in listOf("label='bad' || char(10)", "kind='BAD'", "configurationRevision=1.5")) {
            restore(); mutate(store, "UPDATE game_provider_instance SET $change WHERE instanceId='${setup.source}'")
            corrupt { api.targets(setup.game) }; restore()
        }
        for (change in listOf("tombstoned=2", "canonicalGameId='00000000-0000-0000-0000-00000000000A'")) {
            restore(); mutate(store, "UPDATE game_identity SET $change WHERE gameId='${setup.game}'")
            corrupt { api.targets(setup.game) }; restore()
        }
        restore(); mutate(store, "UPDATE game_provider_preference SET choiceRevision=1.5 WHERE gameId='${setup.game}'")
        corrupt { api.preference(setup.game) }; restore()
    }

    @Test fun retainedTargetAfterUnrelatedLocalStateChanges() = withStore { store ->
        val setup = setup(store); val api = GameProviders.forTesting(store)
        write(store, ProviderAction.Choose(setup.game, 1, setup.observation.targetId, 0))
        val before = (api.targets(setup.game) as ProviderTargetsRead.Ready).items.single()
        val preference = (api.preference(setup.game) as ProviderPreferenceRead.Ready).view
        configured(store, UUID.randomUUID())
        val after = (api.targets(setup.game) as ProviderTargetsRead.Ready).items.single()
        assertEquals(before, after)
        val later = (api.preference(setup.game) as ProviderPreferenceRead.Ready).view
        assertEquals(preference.targetId, later.targetId); assertEquals(preference.choiceRevision, later.choiceRevision)
        assertFalse(preference.stamp == later.stamp)
    }

    @Test fun targetCursorRefusesChangedStoreAndAnotherGameWithoutMixingPages() = withStore { store ->
        val setup = setup(store); val api = GameProviders.forTesting(store)
        val additional = (1..48).map { index ->
            setup.observation.copy(targetId = UUID.randomUUID(), itemId = "extra-$index")
        }
        write(store, ProviderAction.Observe(setup.source, setup.configuration, additional))
        val first = api.targets(setup.game) as ProviderTargetsRead.Ready
        assertEquals(48, first.items.size)
        val cursor = requireNotNull(first.next)
        val last = api.targets(setup.game, cursor) as ProviderTargetsRead.Ready
        assertEquals(1, last.items.size); assertNull(last.next)
        write(store, ProviderAction.Configure(instance(setup.source, "Changed"), setup.configuration))
        assertEquals("stale target cursor must refuse mixed pages", ProviderTargetsRead.Changed,
            api.targets(setup.game, cursor))
        val current = api.targets(setup.game) as ProviderTargetsRead.Ready
        val currentCursor = requireNotNull(current.next)
        assertEquals("a target cursor cannot be reused for another game", ProviderTargetsRead.Changed,
            api.targets(UUID.randomUUID(), currentCursor))
    }

    private data class Setup(val game: UUID, val source: UUID, val configuration: Long,
        val observation: ProviderObservation, val observed: Long)
    private suspend fun setup(store: DurableStore): Setup {
        val source = UUID.randomUUID(); val configured = configured(store, source); val game = game(store)
        val observation = ProviderObservation(UUID.randomUUID(), game, 1, "item", "Label", LocalGameLocator(game), 0)
        val observed = write(store, ProviderAction.Observe(source, configured.revision, listOf(observation)))
        return Setup(game, source, configured.revision, observation, observed.revision)
    }
    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture.store) }
    }
    private suspend fun write(store: DurableStore, action: ProviderAction): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), 7000, action)) as ProviderWrite.Durable
    }
    private fun instance(id: UUID, label: String = "Local") = GameProviderInstance(id, GameProviderKind.LOCAL, label)
    private suspend fun configured(store: DurableStore, id: UUID) = write(store, ProviderAction.Configure(instance(id), 0))
    private suspend fun game(store: DurableStore): UUID {
        val id = UUID.randomUUID()
        store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1, id.toString()); it.step()
        } }
        return id
    }
    private suspend fun mutate(store: DurableStore, sql: String) { store.assetTransaction { execSQL(sql) } }
    private suspend fun corrupt(read: suspend () -> Any) {
        var failed = false
        try { read() } catch (_: IllegalStateException) { failed = true }
        assertTrue("The specific corrupt row must fail explicitly", failed)
    }
}
