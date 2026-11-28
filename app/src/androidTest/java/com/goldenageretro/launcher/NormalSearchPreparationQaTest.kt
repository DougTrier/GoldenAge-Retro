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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Operator-only prerequisite for two unchanged guards; its three records live only until the owned VM is disposed. */
@RunWith(AndroidJUnit4::class)
class NormalSearchPreparationQaTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()

    @Before fun requireOwnedFixture() {
        assertEquals("prerequisite: exact test slot", "com.goldenageretro.launcher.themeproof", context.packageName)
        assertEquals("prerequisite: disposable emulator", "ranchu", Build.HARDWARE)
        assertEquals("prerequisite: reviewed API", 30, Build.VERSION.SDK_INT)
        assertEquals("prerequisite: fixture operator mode", "operator", arguments.getString("normalSearchQa-mode"))
        assertTrue("prerequisite: exact owned folder label", Regex("qa-normal-search-[0-9a-f]{32}")
            .matches(arguments.getString("normalSearchQa-folder").orEmpty()))
    }

    @Test fun prepareThreeGamesForUnchangedNormalSearchGuards() = LibraryPickerDiagnostics.around("normalSearchPreparation") {
        val name = checkNotNull(arguments.getString("normalSearchQa-folder"))
        val folders = LibraryFolderSelection.open(context)
        runBlocking {
            assertTrue("prerequisite: no existing folder grant", folders.folders().isEmpty())
            assertEquals("prerequisite: empty fresh store", 0L, LibraryShelf.open(context).platforms().first)
        }
        openGameFolders(ui)
        ui.waitUntil(20_000L) { ui.onAllNodesWithText(context.getString(R.string.add_folder))
            .filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        FixturePicker(instrumentation).chooseOwnedDocumentsChild(name) {
            ui.onAllNodesWithText(context.getString(R.string.add_folder)).filter(hasClickAction()).onFirst().performClick()
        }
        try {
            ui.waitUntil(20_000L) { runBlocking { folders.folders().isNotEmpty() } }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("prerequisite: chosen fixture grant must be registered", error)
        }
        runBlocking {
            val owned = folders.folders()
            assertEquals("only one fixture grant", 1, owned.size)
            assertEquals("only the exact owned child", name, owned.single().name)
        }
        ui.waitUntil(20_000L) { ui.onAllNodesWithText(context.getString(R.string.scan_games))
            .filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val before = ScanSession.finished.value?.sequence ?: 0L
        val accepted = ScanSession.accepted.get()
        val scan = ui.onAllNodesWithText(context.getString(R.string.scan_games)).filter(hasClickAction()).onFirst()
        revealPreparationAction(scan).assertIsDisplayed().assertIsEnabled().performClick()
        try {
            ui.waitUntil(5_000L) { ScanSession.accepted.get() > accepted }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("prerequisite: visible scan action must be accepted", error)
        }
        assertEquals("only one fixture scan", accepted + 1L, ScanSession.accepted.get())
        ui.waitUntil(90_000L) { !ScanSession.running.value && (ScanSession.finished.value?.sequence ?: 0L) > before }
        val finished = checkNotNull(ScanSession.finished.value)
        assertTrue("prerequisite: successful publication", finished.status is LibraryScanStatus.Published)
        val status = finished.status as LibraryScanStatus.Published
        assertTrue("complete fixture scope", status.completeScope)
        assertEquals("exact three fictional games", 3L, status.gameCount)
        assertEquals("no unavailable fixtures", 0L, status.unavailableCount)
        assertEquals("no unclassified fixtures", 0L, status.reviewCount)
        assertEquals("exact three source files", 3L, finished.files)
        ui.onNode(hasText(context.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        ui.waitUntil(20_000L) { ui.onAllNodesWithText("3 of 3 shown").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Uses the qualified outer-to-inner reveal so a whole inner pane is visible before its action is clicked. */
    private fun revealPreparationAction(target: SemanticsNodeInteraction): SemanticsNodeInteraction {
        val ancestors = generateSequence(target.fetchSemanticsNode().parent) { it.parent }
            .filter { it.config.contains(SemanticsActions.ScrollBy) }.toList()
        assertTrue("prerequisite: bounded preparation scrolling", ancestors.size in 1..8)
        for (ancestor in ancestors.dropLast(1).asReversed()) {
            ui.onNode(SemanticsMatcher("preparation scrolling viewport") { it.id == ancestor.id },
                useUnmergedTree = true).performScrollTo()
            ui.waitForIdle()
        }
        target.performScrollTo()
        ui.waitForIdle()
        return target
    }
}
