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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline302: the shipped MainActivity, real picker grant, scanner, store and change observer.
 * Root must explicitly bind this class to the disposable AVD before invoking it. Only generated
 * fixture cartridges and the fixture's own retained root/choices are modified. No personal
 * population is normalized. Hidden is restored in finally; fixture roots are released afterward.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterMutationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val chrome = LibraryChromeHarness(ui)
    private val picker = FixturePicker(instrumentation)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val showAll = hasContentDescription("Show all games")
    private val words = "zzclosure302missing"
    private var ownsFixture = false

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
        assertEquals("Root's authorized disposable fixture contract", "closure302-api37",
            InstrumentationRegistry.getArguments().getString("owned_fixture"))
        ownsFixture = true
        removeOwnedRoot()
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
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(R.string.scan_games)
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("genuine initial publication, not Busy or partial: ${ScanSession.finished.value}",
            ScanSession.finished.value?.status is LibraryScanStatus.Published ||
                ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        press(R.string.library)
        chrome.await("actual Library field") {
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
    }

    @After fun releaseOwnedFixture() {
        if (ownsFixture) {
            ui.waitUntil(240_000) { !ScanSession.running.value }
            removeOwnedRoot()
        }
        chrome.restoreTouchMode()
    }

    private fun filtered() {
        chrome.typeWords(words)
        chrome.await("filter and chip active") { text() == words && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 }
        chrome.key(KeyEvent.KEYCODE_BACK)
    }

    private fun assertReset() {
        chrome.await("committed change resets filter") { text().isEmpty() }
        assertEquals("active filter chip retires", 0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    @Test fun committedFolderChoiceResetsTheShownFilterThroughTheActualObserver() {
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
    }

    @Test fun aGenuineSuccessfulUnchangedRescanResetsTheShownFilterOnce() {
        filtered()
        val before = ScanSession.finished.value?.sequence ?: 0L
        ScanSession.start(context, fresh = false)
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("a successful scan, never failure interpreted as finish", ScanSession.finished.value?.status is LibraryScanStatus.Published ||
            ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        assertReset()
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

    @Test fun showAllAndRecreationPreserveDurableHideAndItsVisibleRecoveryRoute() {
        val game = runBlocking {
            val catalog = LibraryBrowseCatalog.open(context)
            try { (catalog.firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page).games.first() }
            finally { catalog.close() }
        }
        val shelf = LibraryShelf.open(context)
        filtered()
        try {
            assertEquals(ShelfWrite.Saved, runBlocking { shelf.hide(game, true) })
            // A committed external Hide legitimately resets filters. Observe that reset
            // before selecting a newer filter, instead of racing the asynchronous watcher.
            assertReset()
            assertTrue("actual durable hide", hiddenContains(game.gameId))
            filtered()
            ui.onNode(showAll).performClick()
            assertReset()
            assertTrue("Show all never unhides", hiddenContains(game.gameId))
            ui.activityRule.scenario.recreate()
            chrome.await("recreated Library") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            assertTrue("hide survives Android recreation", hiddenContains(game.gameId))
            // Compact layouts expose the pinned recovery rows through the real Platforms
            // pull-down; wide layouts show the same rows in the sidebar already.
            val hidden = hasText(context.getString(R.string.browser_hidden_row))
            if (ui.onAllNodes(hidden, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
                chrome.pressPlatform()
                chrome.await("actual compact Platforms panel") {
                    ui.onAllNodes(hidden, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
            }
            assertTrue("Hidden recovery remains offered", ui.onAllNodes(hasText(context.getString(R.string.browser_hidden_row)), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty())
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
}
