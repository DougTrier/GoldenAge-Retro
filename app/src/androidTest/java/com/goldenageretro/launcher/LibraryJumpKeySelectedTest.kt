/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.COUNT
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.F
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.PAGE
import com.goldenageretro.launcher.LibraryLargeUiFixture.Companion.title
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-09.
/**
 * Baseline 544 (INV-51; IMP-07.05): the letter the Library list starts from is shown by more than colour. While the
 * browse letters show, the chosen key reports itself selected to accessibility services and no other key does, whether
 * or not it holds focus; letting the letter go leaves no key selected. The real [LibraryBrowser] runs on the owned
 * fictional 100,000-game [LibraryLargeUiFixture] (F is a known group well past the first page), composed into the test
 * activity as LibraryLargeBrowserWiringTest does; no personal library, scan, launch or durable choice is involved. A–Z
 * and the letters are pressed with real Android touches; the letter keys are written out here, not read from the app.
 */
@RunWith(AndroidJUnit4::class)
class LibraryJumpKeySelectedTest {
    companion object {
        private var shared: LibraryLargeUiFixture? = null
        private val fixture: LibraryLargeUiFixture
            get() = checkNotNull(shared) { "prerequisite: the corpus was prepared" }

        @JvmStatic @BeforeClass fun prepare() {
            shared = LibraryLargeUiFixture()
        }

        @JvmStatic @AfterClass fun release() {
            shared?.close()
            shared = null
        }

        /** The browse's letter keys: # (numbers and symbols), then A to Z. */
        private val KEYS = listOf("#") + ('A'..'Z').map { it.toString() }
        /** Generous bound for the owned 100,000-game reads; a timeout is a named prerequisite failure. */
        private const val READ_MS = 60_000L
        /** A key other than the chosen one, beside it in the row, so it is composed on a phone's scrolling strip too. */
        private const val OTHER = "G"
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val touch = LibraryTouchMode(ui)
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val numbers = NumberFormat.getIntegerInstance()

    @After fun detach() {
        chrome.restoreTouchMode()
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
    }

    /** The real component on the owned store, with the activity's own result registry and the bundled theme. */
    private fun show() {
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context,
                LocalActivityResultRegistryOwner provides ui.activity) {
                // Clear of the system bars as the shipped shell draws it (MainActivity's safeDrawing padding): drawn edge
                // to edge, the search row sat under the status bar and a real touch on A–Z reached System UI, not the app.
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.windowInsetsPadding(
                    androidx.compose.foundation.layout.WindowInsets.safeDrawing)) {
                    LibraryBrowser(theme, onOpenFolders = {})
                }
            }
        } }
    }

    private fun count(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().size
    private fun titled(index: Int) = count(hasText(title(index)))

    /** A letter key: its one merged node holds the letter as its whole text and can be pressed. */
    private fun key(letter: String) = hasText(letter) and hasClickAction()

    private fun selected(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Selected) == true
    private fun focused(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Focused) == true
    private fun words(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ").orEmpty()

    /** The text of every node on screen that reports itself selected. */
    private fun selectedNodes(): List<String> = ui.onAllNodes(isSelected()).fetchSemanticsNodes().map(::words)

    /** Each letter key now composed, by its letter; a phone's scrolling strip composes only those near its view. */
    private fun composedKeys(): Map<String, SemanticsNode> = KEYS.mapNotNull { letter ->
        val nodes = ui.onAllNodes(key(letter)).fetchSemanticsNodes()
        assertTrue("prerequisite: at most one $letter key, found ${nodes.size}", nodes.size <= 1)
        nodes.singleOrNull()?.let { letter to it }
    }.toMap()

    private fun pressKey(letter: String) = touch.touch(ui.onNode(key(letter)).fetchSemanticsNode(), "the $letter key")

    /** The letters opened with exactly one F key; a failure names what was there (the row, and how many F keys). */
    private fun lettersWithOneF() {
        val met = runCatching { chrome.await("the letters show one F key") { count(key(F.letter)) == 1 } }
        met.exceptionOrNull()?.let { failure ->
            // The screen at that moment, kept in the app's own files for the diagnosis ("letters-missing.png").
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bmp ->
                java.io.File(chrome.context.getExternalFilesDir(null), "letters-missing.png").outputStream()
                    .use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o) }
            }
            throw AssertionError("${failure.message}; letters row shown: ${chrome.lettersShown()}, F keys: " +
                "${count(key(F.letter))}, any F text: ${count(hasText(F.letter))}", failure)
        }
    }

    @Test fun theChosenLetterAloneReportsItselfSelectedWhileTheLettersShow() {
        show()
        chrome.await("the owned 100,000-game first page is rendered", READ_MS) {
            count(hasText(chrome.context.getString(R.string.browser_shown, numbers.format(PAGE.toLong()),
                numbers.format(COUNT.toLong())))) == 1 && titled(0) == 1
        }
        assertEquals("prerequisite: F's first known game is not on the first page", 0, titled(F.first))
        touch.touch(chrome.lettersButton(), "A–Z")
        lettersWithOneF()
        assertEquals("before any letter is chosen no key reports itself selected", emptyList<String>(), selectedNodes())

        pressKey(F.letter)
        chrome.await("the F seek starts the list at F's first known title", READ_MS) { titled(F.first) == 1 }
        val keys = composedKeys()
        assertTrue("prerequisite: F and at least one other key are composed: ${keys.keys}",
            F.letter in keys && keys.size >= 2)
        assertTrue("the chosen F key reports itself selected", selected(keys.getValue(F.letter)))
        val others = keys.filter { (letter, node) -> letter != F.letter && selected(node) }.keys
        assertEquals("no other letter key reports itself selected", emptySet<String>(), others)
        assertEquals("exactly one node on screen reports itself selected, and it is F's key", listOf(F.letter),
            selectedNodes())

        // Focus draws the same outline as the choice but is not it: a focused key other than F is not selected.
        chrome.keyboardMode()
        ui.onNode(key(OTHER)).performSemanticsAction(SemanticsActions.RequestFocus)
        chrome.await("the $OTHER key holds keyboard focus") {
            ui.onAllNodes(key(OTHER)).fetchSemanticsNodes().singleOrNull()?.let(::focused) == true
        }
        assertEquals("with $OTHER focused, F alone still reports itself selected", listOf(F.letter), selectedNodes())

        // Choosing F again lets the letter go: the list starts from the top and no key reports itself selected.
        pressKey(F.letter)
        chrome.await("letting F go starts the list from its first known title again", READ_MS) { titled(0) == 1 }
        chrome.await("the letters still show") { count(key(F.letter)) == 1 }
        assertEquals("with no letter chosen no key reports itself selected", emptyList<String>(), selectedNodes())
    }

    /**
     * Baseline 544 root addition (INV-457; owner direction 397: "Returning from letters to Search must clear the letter
     * scalar as well as hide letters"): Back from the letters lets the chosen letter go, as the magnifier does, so the
     * list never stays started at a letter nothing on screen shows.
     */
    @Test fun backFromTheLettersLetsTheChosenLetterGo() {
        show()
        chrome.await("the owned 100,000-game first page is rendered", READ_MS) { titled(0) == 1 }
        touch.touch(chrome.lettersButton(), "A–Z")
        lettersWithOneF()
        pressKey(F.letter)
        chrome.await("the F seek starts the list at F's first known title", READ_MS) { titled(F.first) == 1 }
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        chrome.await("Back hides the letters") { count(key(F.letter)) == 0 }
        val back = try {
            ui.waitUntil(READ_MS) { titled(0) == 1 }
            true
        } catch (_: androidx.compose.ui.test.ComposeTimeoutException) { false }
        assertTrue("after Back the list starts from its first known title again, not from F", back)
        assertEquals("F's first known title, past the first page, is no longer shown", 0, titled(F.first))
    }
}
