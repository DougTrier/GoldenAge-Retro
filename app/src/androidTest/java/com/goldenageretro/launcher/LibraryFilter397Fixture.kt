/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Baseline 545: the library a replacement case reads. Without Root's argument it is the device's own library, read only,
 * exactly as the original 302–326 cases read it (their prerequisites still name what is missing). With Root's
 * `owned_fixture` authority on the owned disposable API 37 emulator, it is the existing generated ScanFixtureProvider
 * library (closure 426/427's route): refused while any other folder is listed, granted through the real system picker,
 * every generated child ticked, scanned to a real successful publication; [release] restores the exact generated child
 * choices and removes only that root. Hidden recovery can temporarily hide and restore one generated game.
 * No personal folder, game, favourite or hidden choice is touched.
 */
internal class LibraryFilter397Fixture(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
    /** The exact `owned_fixture` value the calling class states and Root passes for it. */
    private val authority: String,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val picker = FixturePicker(instrumentation)
    private var owned = false
    private var priorChoices: Pair<String, Map<String, Boolean>>? = null
    private var recoveryHidden: String? = null

    /** Prepares the generated library when Root gave its authority (true), else leaves the device's own (false). */
    fun prepare(hiddenForRecovery: Boolean = false): Boolean {
        val given = InstrumentationRegistry.getArguments().getString("owned_fixture") ?: return false
        assertEquals("prerequisite: Root's disposable fixture authority for baseline 545", authority, given)
        assertEquals("prerequisite: an owned disposable emulator", "ranchu", Build.HARDWARE)
        assertEquals("prerequisite: the reviewed API", 37, Build.VERSION.SDK_INT)
        assertTrue("prerequisite: no folder but the generated fixture's is listed, so none other is touched", runBlocking {
            LibraryFolderSelection.open(context).folders().all { it.name == ScanFixtureProvider.TITLE }
        })
        owned = true
        removeOwnedRoot()
        assertEquals("prerequisite: no other population is shown", 0L, chrome.total())
        openGameFolders(ui)
        chrome.await("Add folder is offered") { ui.onAllNodes(action(R.string.add_folder)).fetchSemanticsNodes().size == 1 }
        picker.chooseFixtureFolder { press(R.string.add_folder) }
        chrome.await("the granted fixture can be scanned") { ui.onAllNodes(action(R.string.scan_games)).fetchSemanticsNodes().size == 1 }
        runBlocking {
            val folders = LibraryFolderSelection.open(context)
            val root = folders.folders().single { it.name == ScanFixtureProvider.TITLE }
            val children = checkNotNull(folders.subfolders(root.id)) { "the granted provider lists its folders" }
            assertEquals("the generated folder inventory", ScanFixtureProvider.FOLDERS, children.size)
            priorChoices = root.id to children.associate { it.id to it.ticked }
            children.filter { !it.ticked }.forEach { assertTrue("tick only a generated child", folders.setTicked(root.id, it.id, true)) }
            assertTrue("every generated child is ticked", checkNotNull(folders.subfolders(root.id)).all { it.ticked })
        }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(R.string.scan_games)
        picker.declineIfAsked()
        ui.waitUntil(SCAN_MS) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("a real successful publication, not Busy or partial: ${ScanSession.finished.value}",
            ScanSession.finished.value?.status is LibraryScanStatus.Published ||
                ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        ui.onNode(hasText(context.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        ui.waitForIdle()
        if (hiddenForRecovery) {
            val game = runBlocking {
                LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null).first()
            }
            recoveryHidden = game.gameId.toString()
            assertEquals("hide one generated game so Hidden recovery has a real prerequisite", ShelfWrite.Saved,
                runBlocking { LibraryShelf.open(context).hide(game, true) })
        }
        return true
    }

    /** Restores the exact generated child choices and removes only the generated root; nothing when none was prepared. */
    fun release() {
        if (!owned) return
        ui.waitUntil(SCAN_MS) { !ScanSession.running.value }
        try {
            recoveryHidden?.let { id ->
                runBlocking {
                    val game = LibraryShelf.every(context, LibraryBrowseScope.LOCAL_HIDDEN, null)
                        .singleOrNull { it.gameId.toString() == id }
                    if (game != null) assertEquals("restore only the generated game's visibility", ShelfWrite.Saved,
                        LibraryShelf.open(context).hide(game, false))
                }
                recoveryHidden = null
            }
            priorChoices?.let { (root, choices) -> runBlocking {
                val folders = LibraryFolderSelection.open(context)
                checkNotNull(folders.subfolders(root)).forEach {
                    val original = checkNotNull(choices[it.id])
                    if (it.ticked != original) assertTrue("restore the generated child's choice", folders.setTicked(root, it.id, original))
                }
                assertEquals(choices, checkNotNull(folders.subfolders(root)).associate { it.id to it.ticked })
            } }
        } finally {
            removeOwnedRoot()
            owned = false
        }
    }

    private fun action(id: Int) = hasText(context.getString(id)) and hasClickAction()

    private fun press(id: Int) {
        ui.onNode(action(id)).performClick()
        ui.waitForIdle()
    }

    private fun removeOwnedRoot() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach {
            assertTrue("remove the generated root only", folders.remove(it.id))
        }
    }

    private companion object {
        const val SCAN_MS = 240_000L
    }
}
