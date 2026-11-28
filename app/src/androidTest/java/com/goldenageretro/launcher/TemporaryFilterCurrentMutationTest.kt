/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.GameContentHashes
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure426: current MainActivity controls over the original generated scanner fixture.
 * Disposable API37 only: refuse other roots before writes. No personal content is hidden.
 * Real grants/scans and revision-guarded writes prove resets and recovery; legacy302 stays exact.
 */
@RunWith(AndroidJUnit4::class)
class TemporaryFilterCurrentMutationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val chrome = LibraryChromeHarness(ui)
    private val picker = FixturePicker(instrumentation)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val clear = hasText("Clear") and hasClickAction()
    private val words = "zzclosure426missing"
    private var ownsFixture = false
    private var verification: FilterVerificationProbe.Lease? = null
    private var priorFixtureChoices: Pair<String, Map<String, Boolean>>? = null

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun press(id: Int) {
        ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
    }

    private fun removeOwnedRoot() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach {
            assertTrue("remove generated fixture root only", folders.remove(it.id))
        }
    }

    @Before fun prepareOwnedFixture() {
        assertEquals("Root's authorized disposable fixture contract", "closure426-api37",
            InstrumentationRegistry.getArguments().getString("owned_fixture"))
        assertEquals("disposable target hardware", "ranchu", Build.HARDWARE)
        assertEquals("reviewed target API", 37, Build.VERSION.SDK_INT)
        assertTrue("no non-fixture retained roots may be touched", runBlocking {
            LibraryFolderSelection.open(context).folders().all { it.name == ScanFixtureProvider.TITLE }
        })
        ui.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        ownsFixture = true
        removeOwnedRoot()
        assertEquals("no non-fixture visible population", 0L, chrome.total())
        chrome.await("current MainActivity ready", millis = 90_000) {
            try { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            catch (missing: IllegalStateException) {
                if (missing.message?.startsWith("No compose hierarchies found in the app") == true) false else throw missing
            }
        }
        openGameFolders(ui)
        chrome.await("Add folder is ready") {
            ui.onAllNodesWithText(context.getString(R.string.add_folder)).filter(hasClickAction())
                .fetchSemanticsNodes().isNotEmpty()
        }
        picker.chooseFixtureFolder { press(R.string.add_folder) }
        chrome.await("retained fixture can scan") {
            ui.onAllNodesWithText(context.getString(R.string.scan_games)).filter(hasClickAction())
                .fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking {
            val folders = LibraryFolderSelection.open(context)
            val root = folders.folders().single { it.name == ScanFixtureProvider.TITLE }
            val children = checkNotNull(folders.subfolders(root.id))
            assertEquals("generated folder inventory", ScanFixtureProvider.FOLDERS, children.size)
            priorFixtureChoices = root.id to children.associate { it.id to it.ticked }
            children.filter { !it.ticked }.forEach {
                assertTrue("prepare only the generated child", folders.setTicked(root.id, it.id, true))
            }
            assertTrue("prepared generated choices all true", checkNotNull(folders.subfolders(root.id)).all { it.ticked })
        }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(R.string.scan_games)
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("genuine initial publication, not Busy or partial: ${ScanSession.finished.value}",
            ScanSession.finished.value?.status is LibraryScanStatus.Published ||
                ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        enterSettledFixtureLibrary()
    }

    private fun enterSettledFixtureLibrary() {
        // Publication starts content hashing; its later proof writes legitimately invalidate a pinned Library view.
        // As in LibraryBrowserTest, settle only this fixture's already-started pass before exercising filter changes.
        runBlocking {
            withTimeout(120_000) { com.goldenageretro.launcher.storage.ContentHashWork.awaitCurrentPass() }
            assertTrue("fixture precondition: no pending content-hash nominations",
                GameContentHashes.open(context).nominated(null).isEmpty())
        }
        val expected = runBlocking { LibraryShelf.open(context).changeStamp() }
        assertTrue("fixture stamp is readable", expected is LibraryChangeRead.Current)
        val stamp = (expected as LibraryChangeRead.Current).stamp
        val sequence = checkNotNull(ScanSession.finished.value).sequence
        val proof = FilterVerificationProbe.open().also { verification = it }
        press(R.string.library)
        chrome.await("actual Library field") {
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        chrome.await("Library observer acknowledged the completed fixture") {
            val seen = proof.checkpoint
            seen != null && !seen.malformed && seen.process == ScanSession.process &&
                seen.scanSeen >= sequence && seen.stamp == stamp && seen.pendingWrite == null
        }
    }

    @After fun releaseOwnedFixture() {
        try {
            if (ownsFixture) {
                ui.waitUntil(240_000) { !ScanSession.running.value }
                try {
                    priorFixtureChoices?.let { (root, choices) -> runBlocking {
                        val folders = LibraryFolderSelection.open(context)
                        checkNotNull(folders.subfolders(root)).forEach {
                            val original = checkNotNull(choices[it.id])
                            if (it.ticked != original) assertTrue("restore exact generated child choice",
                                folders.setTicked(root, it.id, original))
                        }
                        assertEquals(choices, checkNotNull(folders.subfolders(root)).associate { it.id to it.ticked })
                    } }
                } finally { removeOwnedRoot() }
            }
            ui.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            chrome.restoreTouchMode()
        } finally {
            verification?.close()
            verification = null
        }
    }

    private fun filtered() {
        chrome.typeWords(words)
        chrome.await("current words and Clear active") { text() == words && ui.onAllNodes(clear).fetchSemanticsNodes().size == 1 }
        chrome.key(KeyEvent.KEYCODE_BACK)
    }

    private fun assertReset() {
        chrome.await("committed change resets filter") { text().isEmpty() }
        assertEquals("Clear retires with empty words", 0, ui.onAllNodes(clear).fetchSemanticsNodes().size)
    }

    @Test fun committedFolderChoiceResetsTheShownFilterThroughTheActualObserver() {
        selectGeneratedPlatform()
        filtered()
        runBlocking {
            val folders = LibraryFolderSelection.open(context)
            val root = folders.folders().single { it.name == ScanFixtureProvider.TITLE }
            val children = folders.subfolders(root.id)
            assertNotNull("real granted provider enumerates its children", children)
            assertEquals(ScanFixtureProvider.FOLDERS, children!!.size)
            assertTrue(children.all { it.ticked })
            assertTrue("actual committed tick write", folders.setTicked(root.id, children.first().id, false))
            assertEquals(ScanFixtureProvider.FOLDERS - 1, folders.subfolders(root.id)!!.count { it.ticked })
        }
        assertReset()
        chosenLabel(context.getString(R.string.browser_all_platforms))
    }

    @Test fun aGenuineSuccessfulUnchangedRescanResetsTheShownFilterOnce() {
        selectGeneratedPlatform()
        filtered()
        val before = ScanSession.finished.value?.sequence ?: 0L
        ScanSession.start(context, fresh = false)
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("a successful scan, never failure interpreted as finish", ScanSession.finished.value?.status is LibraryScanStatus.Published ||
            ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        assertReset()
        chosenLabel(context.getString(R.string.browser_all_platforms))
        filtered()
        ui.activityRule.scenario.recreate()
        chrome.await("recreated Library") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertEquals("already observed finish never clears a newer filter", words, text())
    }

    private fun hiddenContains(id: java.util.UUID): Boolean = runBlocking {
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            val first = catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN)
            assertTrue("bounded hidden read available", first is LibraryBrowseView.Page || first == LibraryBrowseView.NoView)
            (first as? LibraryBrowseView.Page)?.games?.any { it.gameId == id } == true
        } finally { catalog.close() }
    }

    @Test fun clearAndRecreationPreserveDurableHideCountAndActionableRecovery() {
        val game = runBlocking {
            val catalog = LibraryBrowseCatalog.open(context)
            try { (catalog.firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page).games.first() }
            finally { catalog.close() }
        }
        val shelf = LibraryShelf.open(context)
        selectGeneratedPlatform()
        filtered()
        try {
            assertEquals(ShelfWrite.Saved, runBlocking { shelf.hide(game, true) })
            // A committed external Hide legitimately resets filters. Observe that reset
            // before selecting a newer filter, instead of racing the asynchronous watcher.
            assertReset()
            chosenLabel(context.getString(R.string.browser_all_platforms))
            assertTrue("actual durable hide", hiddenContains(game.gameId))
            assertEquals("only the owned generated game is hidden", 1L, runBlocking { shelf.hidden() })
            chrome.assertRevealed(chrome.field(), "current empty search after the committed Hide")
            filtered()
            chrome.pressClear()
            assertReset()
            assertTrue("Clear never unhides", hiddenContains(game.gameId))
            ui.activityRule.scenario.recreate()
            chrome.await("recreated Library") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            assertTrue("hide survives Android recreation", hiddenContains(game.gameId))
            val hidden = hasText(context.getString(R.string.browser_hidden_row)) and hasClickAction()
            platformPanel()
            chrome.await("Hidden row truthfully counts one durable hidden game") {
                ui.onAllNodes(hidden and hasText("1")).fetchSemanticsNodes().size == 1
            }
            ui.onNode(hidden and hasText("1")).performClick()
            chrome.await("the real Hidden route displays the hidden generated card") {
                ui.onAllNodes(hasContentDescription("Open ", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("Hidden route does not unhide", 1L, runBlocking { shelf.hidden() })
            val shown = runBlocking {
                val catalog = LibraryBrowseCatalog.open(context)
                try { (catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN) as LibraryBrowseView.Page).games }
                finally { catalog.close() }
            }
            assertEquals("exact generated identity at recovery", listOf(game.gameId), shown.map { it.gameId })

        } finally {
            // Hide advances the row's revision. Restore through a fresh bounded preview,
            // preserving the production compare-and-set guard against stale user edits.
            val current = runBlocking {
                val catalog = LibraryBrowseCatalog.open(context)
                try {
                    (catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN) as LibraryBrowseView.Page)
                        .games.single { it.gameId == game.gameId }
                } finally { catalog.close() }
            }
            assertEquals("restore only generated game's hidden choice", ShelfWrite.Saved, runBlocking { shelf.hide(current, false) })
        }
    }
    private val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)

    private fun platformPanel() {
        LibraryPickerDiagnostics.around("filter939-platform") {
            if (chrome.dropdowns() == 1) chrome.pressPlatform()
            // Hidden is intentionally absent when its durable count is zero (October13 decision21).
            // All platforms is the pinned choice on every actual platform panel, regardless of hidden population.
            chrome.await("actual platform choices are shown") {
                ui.onAllNodes(hasText(context.getString(R.string.browser_all_platforms)) and hasClickAction())
                    .fetchSemanticsNodes().size == 1
            }
        }
    }

    private fun selectGeneratedPlatform() {
        val rows = runBlocking { LibraryShelf.open(context).platforms().second }
        assertEquals("one generated platform", 1, rows.size)
        val name = SearchLibrary.systemName(checkNotNull(rows.single().platformId))
        platformPanel()
        val all = hasText(context.getString(R.string.browser_all_platforms)) and hasClickAction()
        // Favorites is the one pinned row (INV-610 as amended 2026-11-05): the list is the scrollable node beside it.
        val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasParent(hasAnyChild(
            hasText(context.getString(R.string.browser_favorites_row)) and hasClickAction()))
        assertEquals("one actual platform list", 1, ui.onAllNodes(holder).fetchSemanticsNodes().size)
        val list = chrome.byId(ui.onNode(holder).fetchSemanticsNode().id)
        ui.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(list)).performClick()
        chosenLabel(name)
    }

    private fun chosenLabel(name: String) {
        chrome.await("compact selector visibly names $name") {
            ui.onAllNodes(dropdown and hasText("▾  " + name)).fetchSemanticsNodes().size == 1
        }
    }

    @Test fun visiblePlatformSurvivesClearAndRecreationAndAllExplicitlyResetsIt() {
        chosenLabel(context.getString(R.string.browser_all_platforms))
        val rows = runBlocking { LibraryShelf.open(context).platforms().second }
        assertEquals("fixture has one positively classified platform", 1, rows.size)
        val id = checkNotNull(rows.single().platformId)
        val name = SearchLibrary.systemName(id)
        filtered()
        platformPanel()
        ui.onNode(hasText(name) and hasClickAction()).performClick()
        chosenLabel(name)
        assertEquals("selecting platform retains visible words", words, text())
        chrome.pressClear()
        assertReset()
        chosenLabel(name)
        ui.activityRule.scenario.recreate()
        chrome.await("recreated current Library field") {
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        chosenLabel(name)
        assertEquals("recreation retains explicit Clear", "", text())
        platformPanel()
        ui.onNode(hasText(context.getString(R.string.browser_all_platforms)) and hasClickAction()).performClick()
        chosenLabel(context.getString(R.string.browser_all_platforms))
        assertEquals("All platforms does not alter durable game state", 0L,
            runBlocking { LibraryShelf.open(context).hidden() })
    }

}
