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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** A field that opens the keyboard only on request (KeyboardOnRequest; INV-307), as one page shows it. */
internal interface ImeSurface {
    /** The text field's own name. */
    val fieldName: String

    fun field(): SemanticsNode

    /** The field's focusable box: focus there shows the words without typing. */
    fun box(): SemanticsNode

    /** [node], brought wholly into its own viewport by that viewport's scroll if it was not (never a press). */
    fun reveal(node: SemanticsNode): SemanticsNode

    fun keyboardMode()

    fun restoreTouchMode()
}

/** The Library's search, through its own harness's documented helpers. */
internal class LibraryImeSurface(private val chrome: LibraryChromeHarness) : ImeSurface {
    override val fieldName = LibraryChromeHarness.FIELD
    override fun field() = chrome.field()
    override fun box() = chrome.fieldBox()
    override fun reveal(node: SemanticsNode) = chrome.reveal(node)
    override fun keyboardMode() = chrome.keyboardMode()
    override fun restoreTouchMode() {
        chrome.restoreTouchMode()
    }
}

/** The Manual's search, through its own harness's documented helpers. */
internal class ManualImeSurface(private val manual: ManualSearchHarness) : ImeSurface {
    override val fieldName = ManualSearchHarness.FIELD
    override fun field() = manual.field()
    override fun box() = manual.fieldBox()
    override fun reveal(node: SemanticsNode) = manual.reveal(node)
    override fun keyboardMode() = manual.keyboardMode()
    override fun restoreTouchMode() {
        manual.restoreTouchMode()
    }
}

/** The profile the runner set, named by `-e imeProfile` (P360, F2_360 or F2_320); a missing name is a prerequisite. */
internal object ImeRunnerProfile {
    private const val ARG = "imeProfile"
    private val NAMES = setOf("P360", "F2_360", "F2_320")

    fun named(): String {
        val name = InstrumentationRegistry.getArguments().getString(ARG)
        assertTrue("prerequisite: the runner names its profile with -e $ARG (one of $NAMES), not '$name'",
            name in NAMES)
        return checkNotNull(name)
    }

    fun library(): LibraryChromeHarness.Profile = LibraryChromeHarness.Profile.valueOf(named())

    fun manual(): ManualSearchHarness.Profile = when (named()) {
        "F2_360" -> ManualSearchHarness.Profile.F2_360
        "F2_320" -> ManualSearchHarness.Profile.F2_320
        else -> ManualSearchHarness.Profile.Any
    }
}

/**
 * The real-keyboard lifecycle of one [surface] (baseline 182; INV-307/329/330/332): passive D-pad arrival opens
 * nothing; a real A, D-pad centre or Enter on the box, or a raw touch on the field, opens the keyboard exactly once;
 * Back keeps the words and hands focus back to the box; a fresh request after an actual close opens it exactly once
 * more. Every action is real input ([RealInput]); every keyboard reading is Android's own insets.
 */
internal class ImeLifecycle(private val surface: ImeSurface, private val input: RealInput) {
    /** Real D-pad moves bring focus to the box, and no keyboard opens: nothing asked to type. */
    fun passiveArrival() = try {
        arrive()
    } finally {
        surface.restoreTouchMode()
    }

    private fun arrive() {
        assertFalse("prerequisite: the keyboard is closed before the D-pad moves", input.keyboardUp())
        input.ready("leaving touch mode")
        surface.keyboardMode()
        val from = input.reach({ surface.box() }, "the field's box")
        input.assertStaysClosed("passive D-pad arrival", from)
        assertTrue("prerequisite: real D-pad moves reach the field's box within ${RealInput.MAX_PRESSES} presses",
            input.focused(surface.box()))
        assertFalse("passive D-pad arrival leaves the field itself unfocused", input.focused(surface.field()))
    }

    /** After passive arrival, one real [code] on the box opens the keyboard once and the field takes focus. */
    fun keyAdmission(code: Int, name: String) = try {
        arrive()
        val at = input.press(code, name)
        input.assertOpensOnce("a real $name on the field's box", at)
        assertTrue("a real $name gives the field focus for typing", input.focused(surface.field()))
    } finally {
        surface.restoreTouchMode()
    }

    /** One raw touch on the field opens the keyboard once and the field takes focus; returns the touch's position. */
    fun touchAdmission(): Int {
        assertFalse("prerequisite: the keyboard is closed before the touch", input.keyboardUp())
        val at = input.touch(surface.reveal(surface.field()), "the field")
        input.assertOpensOnce("a raw touch on the field", at)
        assertTrue("a raw touch gives the field focus for typing", input.focused(surface.field()))
        return at
    }

    /** [words] typed by real keys into the focused field. */
    fun typeRaw(words: String) {
        input.type(words)
        input.await("the raw keys typed '$words'") { input.words(surface.fieldName) == words }
    }

    /** The keyboard opened by touch, [words] typed, then the user's own Back: words kept, focus back on the box. */
    fun backKeepsWords(words: String): Int {
        touchAdmission()
        typeRaw(words)
        val fields = input.fields(surface.fieldName)
        val at = input.press(KeyEvent.KEYCODE_BACK, "Back")
        input.assertCloses("Back")
        assertClosedKeepingWords("Back", words, fields, at)
        return at
    }

    /**
     * A controller's B closes the keyboard as Back does (INV-911). The keyboard is shown over the window and sees every
     * key first; on the Thor Gboard's full-screen keyboard kept B, so Android never made its Back fallback.
     */
    fun bKeepsWords(words: String): Int {
        touchAdmission()
        typeRaw(words)
        val fields = input.fields(surface.fieldName)
        val at = input.press(KeyEvent.KEYCODE_BUTTON_B, "B")
        input.assertCloses("B")
        assertClosedKeepingWords("B", words, fields, at)
        return at
    }

    /** After a close by [how]: the same words, the same one field, the box focused, and no reopening. */
    fun assertClosedKeepingWords(how: String, words: String, fields: Int, at: Int) {
        assertEquals("$how keeps the words", words, input.words(surface.fieldName))
        assertEquals("$how keeps exactly one field", 1, fields)
        assertEquals("$how keeps the one field", fields, input.fields(surface.fieldName))
        // The app believes a hide only once it has lasted 250 ms (INV-607, issue 1041) and then hands focus to the box;
        // read at once, the handover had not happened yet, so every close failed here since that fix (QA-01.08, 1154).
        input.assertWithin("the field's box holds focus after the keyboard closed", HANDOVER_MS) {
            input.focused(surface.box())
        }
        assertFalse("the field no longer holds focus after the keyboard closed", input.focused(surface.field()))
        input.assertStaysClosed("after $how", at)
    }

    /** After Back, a fresh raw touch opens the keyboard exactly once more, over the same words. */
    fun freshRequestAfterClose(words: String) {
        backKeepsWords(words)
        val at = input.touch(surface.reveal(surface.field()), "the field again")
        input.assertOpensOnce("a fresh raw touch after the keyboard closed", at)
        assertEquals("the words are still there", words, input.words(surface.fieldName))
    }
}

/** The app's 250 ms hide settle (INV-607) with room for a slow emulator frame; past it, focus never moved. */
private const val HANDOVER_MS = 2_000L
