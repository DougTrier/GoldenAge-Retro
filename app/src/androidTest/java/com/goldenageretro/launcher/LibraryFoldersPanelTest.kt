/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.provider.DocumentsContract
import android.os.storage.StorageManager
import com.goldenageretro.persistence.LibraryFolder
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.persistence.LibrarySubfolder
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The folder list and checklist on the Library screen (IMPLEMENTATION-BASELINE-34). */
@RunWith(AndroidJUnit4::class)
class LibraryFoldersPanelTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    /** Behaves like the store: the last ticked folder cannot be unticked; ticking every folder means the whole folder. */
    private class Fake : FolderChoices {
        var locations = listOf<String?>(null, null)
        var ticks = mutableMapOf("n64" to true, "psx" to true, "misc" to true)
        val removed = mutableListOf<String>()
        override suspend fun folders() = listOf(
            LibraryFolder("roms", "Roms", LibraryFolderState.Active, if (ticks.values.all { it }) 0 else ticks.values.count { it }, locations[0]),
            LibraryFolder("snes", "SNES", LibraryFolderState.Included("Roms"), 0, locations[1])).filter { it.id !in removed }
        override suspend fun subfolders(folderId: String) = listOf(
            LibrarySubfolder("n64", "N64", "Nintendo 64", ticks.getValue("n64")),
            LibrarySubfolder("psx", "PS1", "PlayStation", ticks.getValue("psx")),
            LibrarySubfolder("misc", "Misc", null, ticks.getValue("misc")))
        override suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean): Boolean {
            if (!ticked && ticks.count { it.value } == 1 && ticks.getValue(subfolderId)) return false
            ticks[subfolderId] = ticked; return true
        }
        override suspend fun selectAll(folderId: String): Boolean { ticks.replaceAll { _, _ -> true }; return true }
        override suspend fun remove(folderId: String): Boolean { removed += folderId; return true }
    }

    private fun present(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun menu(folder: String) =
        hasContentDescription(context.getString(R.string.folder_more_description, folder))
    private fun show(fake: Fake, scanning: Boolean = false) {
        // The Library screen scrolls; the panel is hosted the same way.
        ui.activityRule.scenario.onActivity { it.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) { LibraryFoldersPanel(theme, fake, scanning) {} }
        } }
        ui.waitUntil(5_000) { present("Roms") }
    }

    @Test fun foldersShowWhatEachScansAndACoveredFolderSaysWhereItIsIncluded() {
        show(Fake())
        assertTrue(present(context.getString(R.string.folder_state_all)))
        assertTrue(present(context.getString(R.string.folder_state_included, "Roms")))
    }

    /** Concept R001: small buttons are drawn compact (40 dp), but each keeps at least a 48 dp touch and focus target (INV-51). */
    @Test fun compactButtonsKeepAFullSizeTouchTarget() {
        show(Fake())
        val nodes = listOf(
            ui.onNodeWithText(context.getString(R.string.choose_dropdown)),
            ui.onNode(menu("Roms") and hasClickAction()),
            ui.onNode(menu("SNES") and hasClickAction()),
        ).map { it.fetchSemanticsNode() }
        with(ui.density) {
            nodes.forEach {
                assertEquals(Role.Button, it.config[SemanticsProperties.Role])
                assertTrue("touch target ${it.size.width.toDp()} x ${it.size.height.toDp()}",
                    it.size.width.toDp() >= 48.dp && it.size.height.toDp() >= 48.dp)
            }
        }
    }

    @Test fun ticksAreCheckboxesThatSaveAsTheyChangeAndTheLastOneStays() {
        val fake = Fake()
        show(fake)
        ui.onNodeWithText(context.getString(R.string.choose_dropdown)).performScrollTo().performClick()
        val system = "N64"
        ui.waitUntil(5_000) { present(system) }
        ui.onNodeWithText(system, useUnmergedTree = false).assertIsOn()
        assertTrue("a checklist row is announced as a checkbox", ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .fetchSemanticsNodes().size == 3)
        ui.onNodeWithText("PS1").performScrollTo().performClick()
        ui.onNodeWithText("Misc").performScrollTo().performClick()
        ui.waitUntil(5_000) { !fake.ticks.getValue("misc") }
        assertEquals(mapOf("n64" to true, "psx" to false, "misc" to false), fake.ticks)
        ui.waitUntil(5_000) { present("Scanning 1 chosen folder") }
        ui.onNodeWithText(system).performScrollTo().performClick()
        ui.waitUntil(5_000) { present(context.getString(R.string.keep_one_folder)) }
        ui.onNodeWithText(system).assertIsOn()
        ui.onNodeWithText("Misc").assertIsOff()
    }

    @Test fun removeNeedsASecondDistinctActionAndSaysFilesAreKept() {
        val fake = Fake()
        show(fake)
        ui.onNode(menu("Roms")).performScrollTo().performClick()
        ui.waitUntil(5_000) { present(context.getString(R.string.remove_folder_note)) }
        val note = context.getString(R.string.remove_folder_note)
        assertTrue("the note says the games leave at once (INV-181, INV-266): $note", note.contains("leave your library now"))
        assertFalse("the note never says the games stay until a scan: $note", note.contains("until a scan"))
        assertTrue("one tap removes nothing", fake.removed.isEmpty())
        ui.onNodeWithText(context.getString(R.string.keep_folder)).performClick()
        ui.waitUntil(5_000) { !present(context.getString(R.string.remove_folder_note)) }
        ui.onNode(menu("Roms")).performScrollTo().performClick()
        ui.onNodeWithText(context.getString(R.string.remove_folder_confirm)).performClick()
        ui.waitUntil(5_000) { fake.removed == listOf("roms") }
    }

    @Test fun aFolderAddedElsewhereAppearsWithoutReopeningTheScreen() {
        val fake = Fake().apply { removed += "roms" }
        val key = androidx.compose.runtime.mutableIntStateOf(0)
        ui.activityRule.scenario.onActivity { it.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) { LibraryFoldersPanel(theme, fake, false, reload = key.intValue) {} }
        } }
        ui.waitUntil(5_000) { present("SNES") }
        assertTrue("the whole-folder line belongs to the folder not yet added", !present(context.getString(R.string.folder_state_all)))
        fake.removed.clear()
        key.intValue++
        ui.waitUntil(5_000) { present(context.getString(R.string.folder_state_all)) }
    }

    @Test fun nothingCanBeChangedWhileAScanRuns() {
        show(Fake(), scanning = true)
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.choose_dropdown)).fetchSemanticsNodes().isEmpty())
        ui.onNode(menu("Roms")).assertDoesNotExist()
        ui.onNode(menu("SNES")).assertDoesNotExist()
        assertTrue(ui.onAllNodes(hasClickAction()).fetchSemanticsNodes().isEmpty())
    }

    /** Same leaf names cannot conceal different selected parent directories, including during a scan. */
    @Test fun directoryRowsRemainVisibleDuringScanningWithoutChangingTheSelection() {
        val primary = context.getSystemService(StorageManager::class.java).storageVolumes.single { it.isPrimary }.directory!!
        val fake = Fake().apply { locations = listOf("Set-A/Roms", "Set-B/Roms").map {
            DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:$it").toString()
        } }
        show(fake, scanning = true)
        assertTrue(present(java.io.File(primary, "Set-A/Roms").path))
        assertTrue(present(java.io.File(primary, "Set-B/Roms").path))
        assertEquals(emptyList<String>(), fake.removed)
        assertTrue(fake.ticks.values.all { it })
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.choose_dropdown)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun opaqueProviderLocationsStayUrisAndMalformedLocationsAreNotDisplayed() {
        val opaque = DocumentsContract.buildTreeDocumentUri("example.provider", "primary:not-a-filesystem").toString()
        assertEquals(opaque, folderDirectory(context, opaque))
        assertEquals(null, folderDirectory(context, "content://secret@example.provider/tree/folder"))
        assertEquals(null, folderDirectory(context, "content://example.provider/tree/folder?password=secret"))
        assertEquals(null, folderDirectory(context, "file:///storage/not-authorized"))
        val traversal = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:../private").toString()
        assertEquals(traversal, folderDirectory(context, traversal))
    }

    @Test fun ownSharedDirectoryUsesTheSameVolumeLabelWithoutGrantingAccess() {
        val primary = context.getSystemService(StorageManager::class.java).storageVolumes.single { it.isPrimary }.directory!!
        val shared = DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders", "shared-primary:Download/Roms").toString()
        assertEquals(java.io.File(primary, "Download/Roms").path, folderDirectory(context, shared))
        val owned = DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders", "internal:Demo/Roms").toString()
        assertEquals(java.io.File(context.filesDir, "games/Demo/Roms").path, folderDirectory(context, owned))
    }
}
