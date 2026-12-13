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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryFolder
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibrarySubfolder
import com.goldenageretro.persistence.ScanProgressReader
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Game folders render boundary: regressions for the normal-app failure in baseline863. */
@RunWith(AndroidJUnit4::class)
class LibraryPageLayout863Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val folderName = "GoldenageAvailability863-long-generated-folder-name"

    private class Choices(private val name: String) : FolderChoices {
        override suspend fun folders() = listOf(LibraryFolder("owned863", name, LibraryFolderState.Active, 0, null))
        override suspend fun subfolders(folderId: String) = emptyList<LibrarySubfolder>()
        override suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean) = false
        override suspend fun selectAll(folderId: String) = false
        override suspend fun remove(folderId: String) = false
    }

    @Test fun longFolderKeepsReadableWidthInTheActualCompactPage() {
        val choices = Choices(folderName)
        ui.activityRule.scenario.onActivity { it.setContent {
            Box(Modifier.requiredSize(320.dp, 300.dp)) {
                LibraryPageLayout(theme, firstRun = false, addFolder = {}, actions = {
                    Action("Scan games", theme, primary = true) {}
                    Action("Start fresh", theme) {}
                }, folders = { LibraryFoldersPanel(theme, choices, scanning = false) {} },
                    library = { Copy("Your library", theme) })
            }
        } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isNotEmpty() }
        val label = ui.onNodeWithText(folderName).fetchSemanticsNode()
        with(ui.density) {
            assertTrue("folder name needs at least 96dp of readable width: ${label.size.width.toDp()}",
                label.size.width.toDp() >= 96.dp)
        }
    }

    @Test fun platformStatusLeavesAllThreeActionsVisibleOnAHandheld() {
        val target = mutableStateOf<String?>("gameboy-advance")
        val heading = ui.activity.getString(R.string.library_head_platform_unchanged, "Game Boy Advance")
        val buttons = listOf(R.string.first_run_open_library, R.string.scan_games, R.string.start_fresh_scan)
            .map { ui.activity.getString(it) }
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            // The Thor's second pane at the default font scale. Use the same viewport on the other test devices.
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Pane(theme, "Your library", Modifier.requiredSize(380.dp, 292.dp), actions = {
                    LibraryActionRow(theme) {
                        buttons.forEachIndexed { index, label ->
                            Action(label, theme, primary = index == 0, compact = true) {}
                        }
                    }
                }) {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false,
                        status = LibraryScanStatus.UpToDate(7394, if (target.value == null) 0 else 308, 3),
                        files = null,
                        progress = ScanProgressReader.open(activity), openReview = {}, platformId = target.value)
                }
            }
        } }
        ui.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(heading).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("The scoped result must fit at the default size", layouts.single().lineCount == 1)
        fun checkButtons() {
            buttons.forEach { label ->
                val node = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
                val height = node.boundsInRoot.height
                assertTrue("$label must fit without scrolling: ${node.boundsInRoot}",
                    height >= 48f && height >= node.size.height.toFloat())
            }
        }
        checkButtons()
        ui.runOnIdle { target.value = null }
        ui.waitForIdle()
        ui.onNodeWithText(ui.activity.getString(R.string.library_head_up_to_date)).assertIsDisplayed()
        checkButtons()
    }

    @Test fun oneGameInOneFileUsesSingularWords() {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            Column {
                LibraryState(theme, scanning = false, firstRun = false, stopped = false,
                    status = LibraryScanStatus.Published(true, 1, 0, 0), files = 1,
                    progress = ScanProgressReader.open(activity), openReview = {})
            }
        } }
        ui.waitForIdle()
        assertTrue("one game and one file must use singular words",
            ui.onAllNodesWithText("1 game in 1 file · 0 unavailable").fetchSemanticsNodes().size == 1)
    }

    @Test fun compactLargeTextKeepsCompleteActionsReachableAndInvokesTheCurrentCallback() {
        val choices = Choices(folderName)
        var scan = 0
        var fresh = 0
        var add = 0
        val generation = mutableStateOf(1)
        var inputMode: InputModeManager? = null
        ui.activityRule.scenario.onActivity { it.setContent {
            val density = LocalDensity.current
            val current = generation.value
            val mode = LocalInputModeManager.current
            SideEffect { inputMode = mode }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                Box(Modifier.requiredSize(320.dp, 300.dp)) {
                    LibraryPageLayout(theme, false, { add += current }, actions = {
                        Action("Scan games", theme) { scan += current }
                        Action("Start fresh", theme) { fresh += current }
                    }, folders = { LibraryFoldersPanel(theme, choices, false) {} },
                        library = { Copy("Your library", theme) })
                }
            }
        } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(folderName).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { generation.value = 2 }
        ui.waitForIdle()
        for (label in listOf("Add folder", "Scan games", "Start fresh")) {
            val button = ui.onNodeWithText(label).performScrollTo()
            ui.runOnIdle {
                assertTrue("controller input mode is required",
                    checkNotNull(inputMode).requestInputMode(InputMode.Keyboard))
            }
            button.performSemanticsAction(SemanticsActions.RequestFocus) {
                assertTrue("$label must accept controller focus", it())
            }
            ui.waitForIdle()
            button.assertIsDisplayed()
            val results = mutableListOf<TextLayoutResult>()
            button.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertTrue("$label must keep whole readable words", results.single().lineCount <= 2)
            val node = button.fetchSemanticsNode()
            with(ui.density) {
                assertTrue("$label keeps a 48dp target",
                    node.size.width.toDp() >= 48.dp && node.size.height.toDp() >= 48.dp)
            }
            button.performClick()
        }
        ui.runOnIdle {
            assertTrue("current callbacks: add=$add scan=$scan fresh=$fresh", add == 2 && scan == 2 && fresh == 2)
        }
    }

    @Test fun adaptingPanesKeepsTheActualOpenFolderTask() {
        val choices = Choices(folderName)
        val width = mutableStateOf(320.dp)
        ui.activityRule.scenario.onActivity { it.setContent {
            Box(Modifier.requiredSize(width.value, 400.dp)) {
                LibraryPageLayout(theme, false, {}, actions = null,
                    folders = { LibraryFoldersPanel(theme, choices, false) {} },
                    library = { Copy("Library marker", theme) })
            }
        } }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val more = context.getString(R.string.folder_more_description, folderName)
        val note = context.getString(R.string.remove_folder_note)
        ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription(more).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(more).performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText(note).fetchSemanticsNodes().isNotEmpty() }
        // A synthetic oversized component exercises the real branch change, not hardware-default wide-screen fit.
        ui.runOnIdle { width.value = 640.dp }
        ui.waitForIdle()
        ui.runOnIdle { width.value = 320.dp }
        ui.waitForIdle()
        assertTrue("the in-progress folder task survives the two-pane round trip",
            ui.onAllNodesWithText(note).fetchSemanticsNodes().size == 1)
        ui.onNodeWithText(context.getString(R.string.keep_folder)).performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText(note).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun usableWideConstraintsRetainTwoPanes() {
        ui.activityRule.scenario.onActivity { it.setContent {
            Box(Modifier.requiredSize(640.dp, 400.dp)) {
                LibraryPageLayout(theme, false, {}, actions = null,
                    folders = { Copy("Folder marker", theme) }, library = { Copy("Library marker", theme) })
            }
        } }
        ui.waitForIdle()
        val folder = ui.onNodeWithText("Folder marker").fetchSemanticsNode().boundsInRoot
        val library = ui.onNodeWithText("Library marker").fetchSemanticsNode().boundsInRoot
        assertTrue("usable wide constraints keep adjacent panes",
            library.left > folder.left && library.top == folder.top)
    }


    @Test fun completedStatusCopyUsesBothSingularAndPluralFileCounts() {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            Column {
                Copy(scanStatusCopy(LibraryScanStatus.Published(true, 1, 0, 0), 1), theme)
                Copy(scanStatusCopy(LibraryScanStatus.UpToDate(2, 0, 0), 2), theme)
            }
        } }
        ui.waitForIdle()
        for (line in listOf("Library updated. Found 1 game in 1 file · Unavailable: 0 · Review: 0.",
            "Your library is up to date. 2 games in 2 files — nothing changed.")) {
            assertTrue("completed status must preserve exact counts and quantity words: $line",
                ui.onAllNodesWithText(line).fetchSemanticsNodes().size == 1)
        }
    }

}
