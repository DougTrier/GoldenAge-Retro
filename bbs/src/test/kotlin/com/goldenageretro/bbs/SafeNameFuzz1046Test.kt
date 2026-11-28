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

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Baseline 1046 (stress): any name another device offers for a file becomes either nothing or one safe file name: not
 * empty, at most [SafeName.MAX] characters, no path or reserved character, no control character, not hidden, and whole
 * Unicode (no half of an emoji left by trimming, no lone surrogate passed through).
 */
class SafeNameFuzz1046Test {
    private val forbidden = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    private fun wholeUnicode(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c)) { if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return false; i += 2; continue }
            if (Character.isLowSurrogate(c)) return false
            i++
        }
        return true
    }

    private fun check(raw: String, seed: Long) {
        val name = try { SafeName.of(raw) } catch (error: Throwable) { fail("seed $seed: threw ${error.javaClass.simpleName}"); return }
        if (name == null) return
        assertTrue("seed $seed: not empty", name.isNotEmpty())
        assertTrue("seed $seed: at most ${SafeName.MAX} (${name.length})", name.length <= SafeName.MAX)
        assertTrue("seed $seed: no path or reserved character in '$name'", name.none { it in forbidden })
        assertTrue("seed $seed: no control character", name.none { it.code < 32 || it.code == 0x7f })
        assertTrue("seed $seed: not hidden", !name.startsWith("."))
        assertTrue("seed $seed: whole Unicode in '${name.map { it.code.toString(16) }}'", wholeUnicode(name))
        // Receivers accept a name only when SafeName leaves it unchanged (FileAreas, FileInbox): a name it made must pass.
        assertEquals("seed $seed: a safe name is its own safe name", name, SafeName.of(name))
    }

    @Test fun randomNamesBecomeNothingOrASafeWholeName() {
        val alphabet = "aZ09 ._-/\\:*?\"<>|\u0000\u001f\u007f\u202e\u200bé中"
        for (seed in 0L until 20_000L) {
            val random = Random(seed)
            val raw = buildString {
                repeat(random.nextInt(0, 140)) {
                    when (random.nextInt(5)) {
                        0 -> append(alphabet[random.nextInt(alphabet.length)])
                        1 -> appendCodePoint(0x1F300 + random.nextInt(0x300)) // emoji: two UTF-16 units
                        2 -> append((0xD800 + random.nextInt(0x800)).toChar()) // a lone surrogate, as JSON \ud800 can carry
                        else -> append(('a' + random.nextInt(26)))
                    }
                }
            }
            check(raw, seed)
        }
    }

    @Test fun aLongEmojiNameIsCutBetweenCharactersNeverInsideOne() {
        val raw = "a" + "🎮".repeat(80) + ".gbc" // 1 + 160 + 4 UTF-16 units
        val name = SafeName.of(raw)!!
        assertTrue("whole Unicode", wholeUnicode(name))
        assertTrue(name.endsWith(".gbc"))
        assertTrue(name.length <= SafeName.MAX)
    }

    @Test fun aLongNameCutAtASpaceIsStillItsOwnSafeName() {
        val raw = "a".repeat(SafeName.MAX - 1) + " tail"
        val name = SafeName.of(raw)!!
        assertEquals(name, SafeName.of(name))
    }

    @Test fun traversalAndHiddenNamesNeverSurvive() {
        for (raw in listOf("..", ".", "../../etc/passwd", "/abs", "..\\..\\win", ".hidden", " . ", "\u0000", "")) {
            val name = SafeName.of(raw)
            if (name != null) {
                assertTrue("'$raw' -> '$name'", !name.startsWith(".") && name.none { it == '/' || it == '\\' })
            }
        }
        assertEquals(null, SafeName.of(".."))
    }
}
