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

        // Exhaustive flag combinations: extra flags must never mask password detection or false-trigger normal text.
        val extraFlags = listOf(
            0,
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE,
            InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            InputType.TYPE_TEXT_FLAG_CAP_WORDS,
        )
        val sensitiveBases = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        val nonSensitiveBases = listOf(
            InputType.TYPE_CLASS_TEXT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_NUMBER,
        )
        for (flag in extraFlags) {
            for (base in sensitiveBases) {
                assertTrue("Sensitive base $base | $flag must bypass Typewriter", isSensitiveEditorInput(base or flag))
            }
            for (base in nonSensitiveBases) {
                assertFalse(
                    "Normal base $base | $flag must not bypass Typewriter",
                    isSensitiveEditorInput(base or flag),
                )
            }
        }
    }

    @Test fun unicodeSurrogateCjkAndZwjTruncationAndCursorSteppingNeverSplitSurrogates() {
        val samples = listOf(
            "Retro \uD83C\uDFAE 1989 \uD83D\uDE80",
            "悪魔城伝説\uD83C\uDFAEゼルダ",
            "Cafe\u0301 \uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC67!",
            "\uD83C\uDFAE\uD83D\uDE80\uD83C\uDFB2\uD83C\uDFC6",
        )
        for (sample in samples) {
            // D08: Assert exact valid UTF-16 prefix for EVERY possible cut (kills destructive empty-return mutants).
            for (maxLen in 0..sample.length + 2) {
                val cut = TypewriterController.safeTruncateUtf16(sample, maxLen)
                val expectedLen = when {
                    maxLen <= 0 -> 0
                    maxLen >= sample.length -> sample.length
                    sample[maxLen - 1].isHighSurrogate() -> maxLen - 1
                    else -> maxLen
                }
                val expectedPrefix = sample.substring(0, expectedLen)
                assertEquals(
                    "Exact valid UTF-16 prefix mismatch at maxLen=$maxLen for '$sample'",
                    expectedPrefix,
                    cut,
                )
                if (cut.isNotEmpty()) {
                    assertFalse(
                        "Cut at $maxLen left unpaired high surrogate in '$sample'",
                        cut.last().isHighSurrogate(),
                    )
                }
            }
            // Stepping forward from 0 to end must visit the exact code-point boundaries and reverse symmetrically.
            val expectedOffsets = mutableListOf(0)
            var idx = 0
            while (idx < sample.length) {
                idx += Character.charCount(Character.codePointAt(sample, idx))
                expectedOffsets.add(idx)
            }
            val visited = mutableListOf(0)
            var pos = 0
            while (pos < sample.length) {
                val next = TypewriterController.stepCursorCodePoint(sample, pos, +1)
                assertTrue("Forward step must advance ($pos -> $next)", next > pos)
                if (next < sample.length) {
                    assertFalse(
                        "Cursor landed inside surrogate pair at $next in '$sample'",
                        sample[next].isLowSurrogate(),
                    )
                }
                visited.add(next)
                pos = next
            }
            assertEquals("Exact forward code-point cursor sequence mismatch for '$sample'", expectedOffsets, visited)
            for (i in visited.lastIndex downTo 1) {
                val back = TypewriterController.stepCursorCodePoint(sample, visited[i], -1)
                assertEquals("Reverse step must match forward boundary", visited[i - 1], back)
            }
        }
    }

    @Test fun invVoiceTypewriter001_yButtonPassesThroughToVoiceSearchInsteadOfAdvancingTypewriter() {
        assertFalse(
            "INV-VOICE-TYPEWRITER-001: KEYCODE_BUTTON_Y must NOT be swallowed by TypewriterController (reserved for Hold Y Voice Search)",
            TypewriterController.isControllerKeyReservedByTypewriter(android.view.KeyEvent.KEYCODE_BUTTON_Y),
        )
        assertTrue(TypewriterController.isControllerKeyReservedByTypewriter(android.view.KeyEvent.KEYCODE_BUTTON_A))
        assertTrue(TypewriterController.isControllerKeyReservedByTypewriter(android.view.KeyEvent.KEYCODE_BUTTON_X))
    }
}
