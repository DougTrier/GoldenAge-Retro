/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral regression tests for UTF-16 surrogate boundaries and sensitive-field bypass (ASTRA-IN-05, INV-921). */
class TypewriterRemediationRegressionTest {

    @Test fun safeTruncateUtf16NeverLeavesUnpairedHighSurrogate() {
        val emoji = "\uD83D\uDE80" // rocket emoji (2 UTF-16 code units)
        val exactBoundary = "a".repeat(2047) + emoji // length = 2049, high surrogate at index 2047
        val truncated = TypewriterController.safeTruncateUtf16(exactBoundary, 2048)
        assertEquals(2047, truncated.length)
        assertFalse("Must never end with an unpaired high surrogate", truncated.last().isHighSurrogate())

        val fitsCleanly = "a".repeat(2046) + emoji // length = 2048
        val full = TypewriterController.safeTruncateUtf16(fitsCleanly, 2048)
        assertEquals(2048, full.length)
        assertTrue(full.endsWith(emoji))
    }

    @Test fun stepCursorCodePointStepsAcrossWholeSurrogatePairs() {
        val text = "A\uD83C\uDFAE" + "B" // A (0), 🎮 (1..2), B (3)
        assertEquals(3, TypewriterController.stepCursorCodePoint(text, 1, +1))
        assertEquals(1, TypewriterController.stepCursorCodePoint(text, 3, -1))
        assertEquals(0, TypewriterController.stepCursorCodePoint(text, 1, -1))
        assertEquals(4, TypewriterController.stepCursorCodePoint(text, 3, +1))
        // Clamps safely at boundaries
        assertEquals(0, TypewriterController.stepCursorCodePoint(text, 0, -1))
        assertEquals(4, TypewriterController.stepCursorCodePoint(text, 4, +1))
    }

    @Test fun sensitivePasswordInputTypesBypassMechanicalTypewriter() {
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(isSensitiveEditorInput(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(isSensitiveEditorInput(InputType.TYPE_CLASS_TEXT))
    }
}
