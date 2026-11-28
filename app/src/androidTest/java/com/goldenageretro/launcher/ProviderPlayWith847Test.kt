/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Process
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.ProviderAction
import com.goldenageretro.persistence.ProviderBirthTarget
import com.goldenageretro.persistence.ProviderInstancesRead
import com.goldenageretro.persistence.ProviderPreferenceRead
import com.goldenageretro.persistence.ProviderTargetsRead
import com.goldenageretro.persistence.ProviderWrite
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Own proof-store rows and nonexistent components only: never launches another application. */
@RunWith(AndroidJUnit4::class)
class ProviderPlayWith847Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    internal suspend fun seed(count: Int, available: Boolean = false,
        title: String = "Provider fixture"): Pair<GameProviders, UUID> {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val providers = GameProviders.open(context)
        val stamp = (providers.instances() as ProviderInstancesRead.Ready).stamp
        val source = GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "Fixture source")
        val configured = providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 1,
            ProviderAction.Configure(source, 0))) as ProviderWrite.Durable
        val game = UUID.randomUUID()
        val serial = context.getSystemService(UserManager::class.java).getSerialNumberForUser(Process.myUserHandle())
        val targets = (0 until count).map { index ->
            val component = if (available) checkNotNull(context.packageManager
                .getLaunchIntentForPackage(context.packageName)?.component)
                else android.content.ComponentName("com.example.nonexistent847",
                    "com.example.nonexistent847.Missing$index")
            ProviderBirthTarget(UUID.randomUUID(), "item-$index", title,
                AndroidGameLocator(component.packageName, component.className, serial), 0)
        }
        val admitted = providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 2,
            ProviderAction.Admit(source.instanceId, configured.revision, game, "game", 0, 0, targets)))
        assertTrue("$admitted", admitted is ProviderWrite.Durable)
        return providers to game
    }

    @Test fun ambiguousPlayReturnsAChooserInsteadOfSendingTheUserElsewhere() = runBlocking {
        val (_, game) = seed(2)
        val result = UnifiedProviderPlay(context) { true }.start(game)
        assertEquals("ambiguous Play must open its chooser", "NeedsChoice", result.javaClass.simpleName)
    }

    @Test fun explicitAskPolicyWithOneTargetStillReturnsAChooser() = runBlocking {
        val (providers, game) = seed(1)
        val page = providers.targets(game) as ProviderTargetsRead.Ready
        val saved = providers.execute(GameProviderCommand(page.stamp.generation, page.stamp.epoch, UUID.randomUUID(), 3,
            ProviderAction.Choose(game, checkNotNull(page.currentIdentityLinkRevision), null, 0)))
        assertTrue("$saved", saved is ProviderWrite.Durable)
        val result = UnifiedProviderPlay(context) { true }.start(game)
        assertEquals("explicit Ask must survive one remaining target", "NeedsChoice", result.javaClass.simpleName)
    }

    @Test fun aCallerWithoutInputCannotContinueTheProviderPlay() = runBlocking {
        val (_, game) = seed(2)
        assertEquals(UnifiedProviderStart.NotInFront, UnifiedProviderPlay(context) { false }.start(game))
    }
    @Test fun allFortyNineTargetsAreReadRatherThanJustTheFirstPage() = runBlocking {
        val (_, game) = seed(49)
        val choices = checkNotNull(ProviderPlayWithStore(context).read(game))
        assertEquals(49, choices.options.size)
        assertEquals(49, choices.options.map { it.view.target.targetId }.distinct().size)
    }

    @Test fun askPolicyIsAcknowledgedAndResolvedWithoutReexecutingItsWrite() = runBlocking {
        val (providers, game) = seed(1, available = true)
        val store = ProviderPlayWithStore(context)
        val shown = checkNotNull(store.read(game))
        val option = shown.options.single()
        assertTrue("owned MainActivity fixture is launchable", option.available)
        val command = checkNotNull(shown.command(option, ask = true))
        val saved = store.choose(shown, option, command) as ProviderPlaySave.Saved
        val after = checkNotNull(store.read(game))
        assertTrue(after.ask)
        assertEquals(saved.value.receipt.revision, after.revision)
        assertEquals(ProviderPlaySave.SavedNotSent, store.resolve(shown, option, command))
        assertEquals(after.revision, checkNotNull(store.read(game)).revision)
        assertEquals("NeedsChoice", UnifiedProviderPlay(context) { true }.start(game).javaClass.simpleName)
        assertEquals(saved.value.receipt, providers.receipt(command))
    }

    @Test fun aNewerChoicePreventsTheOldPromptFromWriting() = runBlocking {
        val (providers, game) = seed(1, available = true)
        val store = ProviderPlayWithStore(context)
        val shown = checkNotNull(store.read(game))
        val option = shown.options.single()
        val old = checkNotNull(shown.command(option, ask = false))
        val newer = checkNotNull(shown.command(option, ask = true))
        val durable = providers.execute(newer) as ProviderWrite.Durable
        assertEquals(ProviderPlaySave.Changed, store.choose(shown, option, old))
        assertEquals(null, providers.receipt(old))
        assertEquals(durable.revision, checkNotNull(store.read(game)).revision)
        assertTrue(checkNotNull(store.read(game)).ask)
    }

    @Test fun aChangedTargetObservationCannotUseAnAlreadySavedLaunchAuthorization() = runBlocking {
        val (providers, game) = seed(1, available = true)
        val store = ProviderPlayWithStore(context)
        val shown = checkNotNull(store.read(game))
        val option = shown.options.single()
        val command = checkNotNull(shown.command(option, ask = false))
        val saved = (store.choose(shown, option, command) as ProviderPlaySave.Saved).value
        val view = option.view
        val action = com.goldenageretro.persistence.ProviderAction.Observe(view.target.instance.instanceId,
            view.configurationRevision, listOf(com.goldenageretro.persistence.ProviderObservation(view.target.targetId,
                game, checkNotNull(shown.identity), view.target.itemId, "Changed fixture",
                AndroidGameLocator("com.example.nonexistent847", "com.example.nonexistent847.Changed", 0),
                view.observationRevision)))
        val changed = providers.execute(GameProviderCommand(shown.stamp.generation, shown.stamp.epoch,
            UUID.randomUUID(), 4, action))
        assertTrue("$changed", changed is ProviderWrite.Durable)
        val play = UnifiedProviderPlay(context) { true }
        assertEquals(UnifiedProviderStart.Unavailable, play.startSelected(saved) { true })
        assertEquals(UnifiedProviderStart.NotInFront, play.startSelected(saved) { true })
        assertEquals(saved.receipt, providers.receipt(command))
    }

    @Test fun aRetainedOldIdentityShowsItsChoiceButRequiresFreshExplicitAuthority() {
        val game = UUID.randomUUID()
        val target = UUID.randomUUID()
        val stamp = com.goldenageretro.persistence.ProviderReadStamp(UUID.randomUUID(), 1, 5)
        val old = com.goldenageretro.persistence.ProviderPreferenceView(stamp, game, target, 1, 2, 4)
        val policy = checkNotNull(providerPlayPolicy(ProviderPreferenceRead.Ready(old), stamp, 2))
        assertEquals(target, policy.target)
        assertEquals(4L, policy.revision)
        assertTrue(policy.outdated)
        assertEquals(null, providerPlayPolicy(ProviderPreferenceRead.Ready(old), stamp.copy(storeRevision = 6), 2))
    }

    @Test fun anUnavailableRememberedAppAsksInsteadOfSelectingAnAvailableAlternative() = runBlocking {
        val (providers, game) = seed(2)
        val page = providers.targets(game) as ProviderTargetsRead.Ready
        val alternative = page.items.first()
        val desired = page.items.last()
        val component = checkNotNull(context.packageManager
            .getLaunchIntentForPackage(context.packageName)?.component)
        val original = alternative.target.locator as AndroidGameLocator
        val observed = com.goldenageretro.persistence.ProviderObservation(alternative.target.targetId, game,
            checkNotNull(page.currentIdentityLinkRevision), alternative.target.itemId, "Available alternative",
            AndroidGameLocator(component.packageName, component.className, original.userSerial),
            alternative.observationRevision)
        val changed = providers.execute(GameProviderCommand(page.stamp.generation, page.stamp.epoch,
            UUID.randomUUID(), 4, ProviderAction.Observe(alternative.target.instance.instanceId,
                alternative.configurationRevision, listOf(observed))))
        assertTrue("$changed", changed is ProviderWrite.Durable)
        val chosen = providers.execute(GameProviderCommand(page.stamp.generation, page.stamp.epoch,
            UUID.randomUUID(), 5, ProviderAction.Choose(game, checkNotNull(page.currentIdentityLinkRevision),
                desired.target.targetId, 0))) as ProviderWrite.Durable
        val result = UnifiedProviderPlay(context) { true }.start(game)
        assertTrue("$result", result is UnifiedProviderStart.NeedsChoice)
        val choices = (result as UnifiedProviderStart.NeedsChoice).choices
        assertTrue("there is a currently launchable alternative", choices.options.any { it.available })
        assertEquals(desired.target.targetId, choices.preferred)
        val after = providers.preference(game) as ProviderPreferenceRead.Ready
        assertEquals(desired.target.targetId, after.view.targetId)
        assertEquals("no automatic preference rewrite", chosen.revision, after.view.choiceRevision)
    }

}
