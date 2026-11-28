/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.ProviderTargetsRead
import android.os.Process
import android.os.ParcelFileDescriptor
import android.os.UserManager
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.ProviderAction
import com.goldenageretro.persistence.ProviderInstancesRead
import com.goldenageretro.persistence.ProviderObservation
import com.goldenageretro.persistence.ProviderPreferenceRead
import com.goldenageretro.persistence.ProviderWrite
import com.goldenageretro.persistence.UnifiedLibraryCatalog
import com.goldenageretro.persistence.UnifiedLibraryView
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** One owned fictional game, actual public catalog and Library UI; never dispatches or scans personal content. */
@RunWith(AndroidJUnit4::class)
class MixedLibrary855Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var fixture: GenreEditorFixture? = null

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
    }

    @Test fun mixedCanonicalCardKeepsItsProviderOptionInPlayWith() {
        val owned = GenreEditorFixture(1).also { fixture = it }
        val game = owned.games.single()
        owned.database().use { db ->
            db.execSQL("INSERT INTO platform VALUES ('gameboy-color',1)")
            db.execSQL("UPDATE library_projection_entry SET platformId='gameboy-color',classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_browse_entry SET platformId='gameboy-color',classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_projection_count SET unclassifiedCount=0")
            db.execSQL("UPDATE library_browse_build SET unclassifiedCount=0")
            db.execSQL("INSERT INTO library_projection_count SELECT buildId,'platform','gameboy-color',1,0,0,0 " +
                "FROM library_projection_count WHERE scopeKind='all'")
        }
        val providers = runBlocking { GameProviders.open(owned.context) }
        runBlocking {
            val stamp = (providers.instances() as ProviderInstancesRead.Ready).stamp
            val source = GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "Mixed fixture")
            val configured = providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(),
                1, ProviderAction.Configure(source, 0))) as ProviderWrite.Durable
            val serial = owned.context.getSystemService(UserManager::class.java)
                .getSerialNumberForUser(Process.myUserHandle())
            val locator = AndroidGameLocator(PROVIDER, "$PROVIDER.Missing", serial)
            assertTrue(providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 2,
                ProviderAction.Observe(source.instanceId, configured.revision, listOf(ProviderObservation(
                    UUID.randomUUID(), game.gameId, 1, "same-canonical-game", "Same game", locator, 0)))))
                is ProviderWrite.Durable)
        }
        owned.publishUnified()
        runBlocking {
            val catalog = UnifiedLibraryCatalog.open(owned.context)
            try {
                val page = catalog.first() as UnifiedLibraryView.Page
                assertEquals("one canonical card, not a card per source", 1, page.games.size)
                val mixed = page.games.single()
                assertEquals(game.gameId, mixed.gameId)
                assertEquals("gameboy-color", mixed.platformId)
                assertTrue(mixed.hasCurrentLocalSource)
                assertTrue(mixed.providerKinds.contains(GameProviderKind.ANDROID))
            } finally { catalog.close() }
        }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context,
                LocalActivityResultRegistryOwner provides ui.activity) {
                val companion = rememberCompanionSurface()
                CompositionLocalProvider(LocalCompanionSurface provides companion) {
                    LibraryBrowser(theme, onOpenFolders = {})
                }
            }
        } }
        val title = checkNotNull(game.title)
        ui.waitUntil(30_000) { ui.onAllNodes(hasContentDescription(title, substring = true))
            .fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasContentDescription(title, substring = true)).onFirst().performClick()
        val playWith = owned.context.getString(R.string.card_play_with)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(playWith) and hasClickAction())
            .fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(playWith) and hasClickAction()).performScrollTo().performClick()
        val heading = owned.context.getString(R.string.play_with_title, title)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(heading)).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        val loading = owned.context.getString(R.string.play_with_loading)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(loading)).fetchSemanticsNodes().isEmpty() }
        assertTrue("a mixed canonical card must retain its provider option in Play with",
            ui.onAllNodes(hasText(PROVIDER)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("opening the mixed chooser cannot write a desired target",
            runBlocking { providers.preference(game.gameId) } is ProviderPreferenceRead.Absent)
    }

    @Test fun normalLibraryPlayRetainsAnUnavailableProviderInsteadOfFallingBackToLocal() {
        val scene = routingScene(available = false, remember = true)
        showLibrary(scene)
        clickPlay(scene)
        awaitProvider(scene)
        assertPreferred(scene)
    }

    @Test fun normalVoicePlayRetainsAnUnavailableProviderInsteadOfFallingBackToLocal() {
        val scene = routingScene(available = false, remember = true)
        showVoice(scene)
        clickVoicePlay(scene)
        awaitProvider(scene)
        assertPreferred(scene)
    }

    @Test fun libraryProviderConfirmationAndTheNextPlayUseOnlyTheAcknowledgedTarget() {
        val scene = routingScene(available = true, remember = false)
        showLibrary(scene)
        clickPlay(scene)
        chooseProvider(scene)
        awaitSettings()
        assertPreferred(scene)
        resumeProofWindow()
        clickPlay(scene)
        awaitSettings()
        assertPreferred(scene)
        resumeProofWindow()
    }

    @Test fun voiceProviderConfirmationAndTheNextPlayUseOnlyTheAcknowledgedTarget() {
        val scene = routingScene(available = true, remember = false)
        showVoice(scene)
        clickVoicePlay(scene)
        chooseProvider(scene)
        awaitSettings()
        assertPreferred(scene)
        resumeProofWindow()
        clickVoicePlay(scene)
        awaitSettings()
        assertPreferred(scene)
        resumeProofWindow()
    }

    private data class Scene(val owned: GenreEditorFixture, val providers: GameProviders,
        val game: LibraryGamePreview, val target: UUID, val label: String)

    private fun routingScene(available: Boolean, remember: Boolean): Scene {
        val owned = GenreEditorFixture(1).also { fixture = it }
        assertEquals("com.goldenageretro.launcher.proof", owned.context.packageName)
        val game = owned.games.single()
        owned.database().use { db ->
            db.execSQL("INSERT INTO platform VALUES ('gameboy-color',1)")
            db.execSQL("UPDATE library_projection_entry SET platformId='gameboy-color',classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_browse_entry SET platformId='gameboy-color',classification='SingleSystemExtension'")
            db.execSQL("UPDATE library_projection_count SET unclassifiedCount=0")
            db.execSQL("UPDATE library_browse_build SET unclassifiedCount=0")
            db.execSQL("INSERT INTO library_projection_count SELECT buildId,'platform','gameboy-color',1,0,0,0 " +
                "FROM library_projection_count WHERE scopeKind='all'")
        }
        val providers = runBlocking { GameProviders.open(owned.context) }
        val target = UUID.randomUUID()
        runBlocking {
            val stamp = (providers.instances() as ProviderInstancesRead.Ready).stamp
            val source = GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "Mixed routing fixture")
            val configured = providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 1,
                ProviderAction.Configure(source, 0))) as ProviderWrite.Durable
            val serial = owned.context.getSystemService(UserManager::class.java)
                .getSerialNumberForUser(Process.myUserHandle())
            val component = if (available) checkNotNull(owned.context.packageManager
                .getLaunchIntentForPackage(SETTINGS)?.component)
                else android.content.ComponentName(PROVIDER, "$PROVIDER.Missing")
            val locator = AndroidGameLocator(component.packageName, component.className, serial)
            assertTrue(providers.execute(GameProviderCommand(stamp.generation, stamp.epoch, UUID.randomUUID(), 2,
                ProviderAction.Observe(source.instanceId, configured.revision, listOf(ProviderObservation(target,
                    game.gameId, 1, "same-canonical-game", "Same game", locator, 0))))) is ProviderWrite.Durable)
            if (remember) {
                val page = providers.targets(game.gameId) as ProviderTargetsRead.Ready
                assertTrue(providers.execute(GameProviderCommand(page.stamp.generation, page.stamp.epoch,
                    UUID.randomUUID(), 3, ProviderAction.Choose(game.gameId, 1, target, 0))) is ProviderWrite.Durable)
            }
        }
        owned.publishUnified()
        val label = runBlocking { checkNotNull(ProviderPlayWithStore(owned.context).read(game.gameId)).options.single().label }
        return Scene(owned, providers, game, target, label)
    }

    private fun showLibrary(scene: Scene) {
        showOwned(scene) { LibraryBrowser(it, onOpenFolders = {}) }
        val title = checkNotNull(scene.game.title)
        ui.waitUntil(30_000) { ui.onAllNodes(hasContentDescription(title, substring = true))
            .fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasContentDescription(title, substring = true)).onFirst().performClick()
    }

    private fun showVoice(scene: Scene) {
        showOwned(scene) { VoiceScreen(it, restoreQuery = "Cloud Harbor", permittedCheck = { true },
            recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available }, effects = {}) }
        val play = scene.owned.context.getString(R.string.card_play_game, scene.game.title)
        ui.waitUntil(30_000) { ui.onAllNodes(hasContentDescription(play)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun showOwned(scene: Scene, content: @androidx.compose.runtime.Composable (com.goldenageretro.theme.Theme) -> Unit) {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.owned.context,
                LocalActivityResultRegistryOwner provides ui.activity) {
                val companion = rememberCompanionSurface()
                CompositionLocalProvider(LocalCompanionSurface provides companion) { content(theme) }
            }
        } }
    }

    private fun clickPlay(scene: Scene) {
        val play = scene.owned.context.getString(R.string.view_play)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(play) and hasClickAction()).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(play) and hasClickAction()).performClick()
    }

    private fun clickVoicePlay(scene: Scene) {
        val play = scene.owned.context.getString(R.string.card_play_game, scene.game.title)
        ui.onNode(hasContentDescription(play)).performClick()
    }

    private fun awaitProvider(scene: Scene) {
        val heading = scene.owned.context.getString(R.string.play_with_title, scene.game.title)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(heading)).fetchSemanticsNodes().isNotEmpty() &&
            ui.onAllNodes(hasText(scene.label)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun chooseProvider(scene: Scene) {
        awaitProvider(scene)
        // INV-874: the option inside the Play with sheet itself, the dialog that carries its heading. The fixture's
        // provider is Android's Settings app, and the game view's own Settings button (baseline 1133) has that text.
        val heading = scene.owned.context.getString(R.string.play_with_title, scene.game.title)
        val sheet = isDialog() and hasAnyDescendant(hasText(heading))
        ui.onNode(hasText(scene.label) and hasClickAction() and hasAnyAncestor(sheet))
            .performScrollTo().performClick()
        val confirm = scene.owned.context.getString(R.string.provider847_confirm)
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(confirm) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(confirm) and hasClickAction()).performScrollTo().performClick()
    }

    private fun assertPreferred(scene: Scene) {
        val choice = runBlocking { scene.providers.preference(scene.game.gameId) } as ProviderPreferenceRead.Ready
        assertEquals("the desired provider is retained", scene.target, choice.view.targetId)
    }

    /** Observe the real LauncherApps handoff; never change any Settings value. */
    private fun awaitSettings() {
        val component = checkNotNull(ui.activity.packageManager.getLaunchIntentForPackage(SETTINGS)?.component)
        // Settings forwards its launcher entry to its registered homepage on Thor Android 13.
        val homepage = android.content.ComponentName(SETTINGS, "$SETTINGS.homepage.SettingsHomepageActivity")
        ui.waitUntil(20_000) { resumed(component) || resumed(homepage) }
    }

    private fun resumeProofWindow() {
        val display = checkNotNull(ui.activity.display).displayId
        val component = android.content.ComponentName(ui.activity, MainActivity::class.java)
        // Fixture return to the same owned singleTask window; OEM Settings Back is outside this routing case.
        shell("am start -W --display $display -n ${component.flattenToString()}")
        ui.waitUntil(20_000) { resumed(component) }
        // ActivityManager resumes before the window can receive the next real input.
        ui.waitUntil(20_000) {
            // Library Details owns a dialog window; Activity.hasWindowFocus is false while it owns input.
            shell("dumpsys window displays").lineSequence().any {
                it.contains("mCurrentFocus") && it.contains(component.flattenToString())
            } && ui.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        ui.waitForIdle()
    }

    private fun resumed(component: android.content.ComponentName): Boolean =
        shell("dumpsys activity activities").lineSequence().any {
            it.contains("ResumedActivity") && (it.contains(component.flattenToShortString()) ||
                it.contains(component.flattenToString()))
        }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private companion object {
        const val PROVIDER = "com.example.missing855"
        const val SETTINGS = "com.android.settings"
    }
}
