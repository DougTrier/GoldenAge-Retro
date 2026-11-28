/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-300 (IMPLEMENTATION-BASELINE-86): text from friends — chat, posts, names — keeps at most four combining marks on any
 * one character, so stacked marks cannot flood or stall a screen or a notice, while real writing is unchanged.
 */
class TextCleaningTest {
    private fun marks(text: String) = text.count { CallFrame.isMark(Character.getType(it.code)) }

    @Test fun stackedMarksAreCutToFourPerCharacterInChatPostsAndNames() {
        val zalgo = "H" + "́̂̃̄̅̆̇̈̉̊".repeat(5) + "i"
        val text = requireNotNull(SessionProtocol.cleanText(zalgo))
        assertEquals("H" + "́̂̃̄" + "i", text)
        assertEquals(4, marks(CallFrame.cleanName(zalgo)))
        assertEquals("each character has its own four", 8,
            marks(requireNotNull(SessionProtocol.cleanText("a" + "́".repeat(9) + "b" + "́".repeat(9)))))
    }

    @Test fun realWritingThatUsesMarksIsUnchanged() {
        // Vietnamese written with combining accents, Hindi with its vowel signs and virama, Thai with tone marks.
        val vietnamese = "Việt Nam"
        val hindi = "नमस्ते"
        val thai = "สวัสดี"
        for (s in listOf(vietnamese, hindi, thai)) {
            assertEquals(s, SessionProtocol.cleanText(s))
            assertEquals(s, CallFrame.cleanName(s))
        }
    }
}
