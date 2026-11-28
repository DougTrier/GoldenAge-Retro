/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import com.goldenageretro.hardware.ControllerQuestionDismiss.Companion.DOWN
import com.goldenageretro.hardware.ControllerQuestionDismiss.Companion.UP
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The controller question's explicit Not now pair (baseline 292; INV-19/20/117/118/321). The allowed set is the
 * wrapper's: Android BUTTON_A 96, BUTTON_B 97, DPAD_CENTER 23, ENTER 66, NUMPAD_ENTER 160, BACK 4, ESCAPE 111,
 * SPACE 62. The question opened at 1000 ms; device 5 is the presser unless stated. Each case states the sequence a
 * real device sends and whether it may dismiss. Pure JVM fixtures, not device proof.
 */
class ControllerQuestionDismissTest {
    private val commands = mapOf("BUTTON_A" to 96, "BUTTON_B" to 97, "DPAD_CENTER" to 23, "ENTER" to 66,
        "NUMPAD_ENTER" to 160, "BACK" to 4, "ESCAPE" to 111, "SPACE" to 62)
    private val opened = 1_000L
    private val device = 5

    private fun gate() = ControllerQuestionDismiss(opened, commands.values.toSet())

    /** A drawn question, ready for a fresh command pair. */
    private fun shown() = gate().apply { visible() }

    private fun ControllerQuestionDismiss.down(key: Int, at: Long, repeat: Int = 0, canceled: Boolean = false,
        from: Int = device) = event(from, key, DOWN, at, repeat, canceled)

    private fun ControllerQuestionDismiss.up(key: Int, at: Long, canceled: Boolean = false, from: Int = device) =
        event(from, key, UP, at, 0, canceled)

    @Test
    fun `each allowed command key dismisses with one fresh pair and no other key does`() {
        for ((name, key) in commands) {
            val question = shown()
            assertFalse(name, question.down(key, 2_000))
            assertTrue(name, question.up(key, 2_000))
        }
        val rejected = mapOf("BUTTON_X" to 99, "BUTTON_Y" to 100, "DPAD_UP" to 19, "DPAD_DOWN" to 20,
            "VOLUME_UP" to 24, "HOME" to 3, "KEYCODE_A" to 29)
        for ((name, key) in rejected) {
            val question = shown()
            assertFalse(name, question.down(key, 2_000))
            assertFalse(name, question.up(key, 2_000))
            // The question is still open to a real command afterwards.
            assertFalse(name, question.down(96, 3_000))
            assertTrue(name, question.up(96, 3_000))
        }
    }

    @Test
    fun `the common A and Back commands each dismiss once`() {
        val byA = shown()
        assertFalse(byA.down(96, 2_000))
        assertTrue("BUTTON_A", byA.up(96, 2_000))
        val byBack = shown()
        assertFalse(byBack.down(4, 2_000))
        assertTrue("BACK", byBack.up(4, 2_000))
    }

    @Test
    fun `opening, old, pre-visible and orphan presses never dismiss`() {
        val question = gate()
        assertFalse("before the prompt is drawn", question.down(96, 2_000))
        assertFalse("its repeat", question.down(96, 2_000, repeat = 1))
        question.visible()
        assertFalse("its release after drawing", question.up(96, 2_000))
        assertFalse("the opening moment", question.down(4, opened))
        assertFalse(question.up(4, opened))
        assertFalse("a press held from before the question", question.down(4, 900))
        assertFalse(question.up(4, 900))
        assertFalse("an orphan release", question.up(97, 2_500))
        assertFalse(question.down(97, 3_000))
        assertTrue(question.up(97, 3_000))
    }

    @Test
    fun `repeats keep a fresh press but never start one`() {
        val question = shown()
        assertFalse("a repeat with no fresh press", question.down(23, 2_000, repeat = 1))
        assertFalse(question.up(23, 2_000))
        assertFalse(question.down(23, 3_000))
        assertFalse(question.down(23, 3_000, repeat = 1))
        assertFalse(question.down(23, 3_000, repeat = 2))
        assertTrue(question.up(23, 3_000))
    }

    @Test
    fun `canceled, mismatched and other-key releases clear the press without dismissing`() {
        val question = shown()
        assertFalse(question.down(66, 2_000))
        assertFalse("canceled", question.up(66, 2_000, canceled = true))
        assertFalse("cleared by the canceled release", question.up(66, 2_000))
        assertFalse(question.down(66, 3_000))
        assertFalse("another down time", question.up(66, 2_999))
        assertFalse("cleared by the mismatched release", question.up(66, 3_000))
        assertFalse(question.down(66, 4_000))
        assertFalse("another key's release", question.up(111, 4_000))
        assertFalse("cleared by it", question.up(66, 4_000))
        assertFalse("a canceled press", question.down(66, 5_000, canceled = true))
        assertFalse(question.up(66, 5_000))
        assertFalse(question.down(66, 6_000))
        assertTrue(question.up(66, 6_000))
    }

    @Test
    fun `another device's release neither completes nor clears the tracked press`() {
        val question = shown()
        assertFalse(question.down(4, 2_000))
        assertFalse("same key and time, other device", question.up(4, 2_000, from = 6))
        assertFalse("other device, other key", question.up(97, 2_000, from = 6))
        assertTrue("the presser's own release", question.up(4, 2_000))
    }

    @Test
    fun `an overlapping fresh press replaces the earlier one`() {
        val replaced = shown()
        assertFalse(replaced.down(96, 2_000))
        assertFalse(replaced.down(97, 2_100))
        assertTrue("the newer press's own release", replaced.up(97, 2_100))
        val lateRelease = shown()
        assertFalse(lateRelease.down(96, 2_000))
        assertFalse(lateRelease.down(97, 2_100))
        assertFalse("the replaced press's late release", lateRelease.up(96, 2_000))
        assertFalse("which cleared the newer press too", lateRelease.up(97, 2_100))
        val otherDevice = shown()
        assertFalse(otherDevice.down(96, 2_000))
        assertFalse("another device's fresh press replaces it", otherDevice.down(97, 2_100, from = 6))
        assertFalse("the first device's release is now foreign", otherDevice.up(96, 2_000))
        assertTrue(otherDevice.up(97, 2_100, from = 6))
    }

    @Test
    fun `invalidating a device clears only its own press and keeps the question`() {
        val question = shown()
        assertFalse(question.down(96, 2_000))
        question.invalidate(6)
        assertTrue("another device's invalidation changes nothing", question.up(96, 2_000))
        val removed = shown()
        assertFalse(removed.down(96, 2_000))
        removed.invalidate(device)
        assertFalse("its press was cleared", removed.up(96, 2_000))
        removed.invalidate(device)
        assertFalse(removed.down(96, 3_000))
        assertTrue("the question itself is still open", removed.up(96, 3_000))
    }

    @Test
    fun `a retired or dismissed question never dismisses again`() {
        val retired = shown()
        assertFalse(retired.down(96, 2_000))
        retired.retire()
        retired.visible()
        assertFalse("retired between press and release", retired.up(96, 2_000))
        assertFalse(retired.down(96, 3_000))
        assertFalse(retired.up(96, 3_000))
        val dismissed = shown()
        assertFalse(dismissed.down(4, 2_000))
        assertTrue(dismissed.up(4, 2_000))
        assertFalse("the same release again", dismissed.up(4, 2_000))
        dismissed.visible()
        assertFalse(dismissed.down(4, 3_000))
        assertFalse("not revived", dismissed.up(4, 3_000))
    }

    @Test
    fun `malformed or unsupported events clear the press and never dismiss`() {
        val question = shown()
        for (label in listOf("negative device", "negative time", "negative repeat", "unsupported action")) {
            assertFalse(label, question.down(96, 2_000))
            val malformed = when (label) {
                "negative device" -> question.event(-1, 96, UP, 2_000, 0, false)
                "negative time" -> question.event(device, 96, UP, -1, 0, false)
                "negative repeat" -> question.event(device, 96, DOWN, 2_000, -1, false)
                else -> question.event(device, 96, 2, 2_000, 0, false)
            }
            assertFalse(label, malformed)
            assertFalse("$label cleared the press", question.up(96, 2_000))
        }
        assertFalse(question.down(96, 3_000))
        assertTrue(question.up(96, 3_000))
    }

    @Test
    fun `invalid questions are refused and the allowed set is copied`() {
        fun refused(build: () -> ControllerQuestionDismiss) =
            assertTrue(runCatching(build).exceptionOrNull() is IllegalArgumentException)
        refused { ControllerQuestionDismiss(-1, setOf(96)) }
        refused { ControllerQuestionDismiss(opened, emptySet()) }
        refused { ControllerQuestionDismiss(opened, (1..9).toSet()) }
        refused { ControllerQuestionDismiss(opened, setOf(96, 0)) }
        refused { ControllerQuestionDismiss(opened, setOf(-4)) }
        val supplied = mutableSetOf(96)
        val copied = ControllerQuestionDismiss(0, supplied).apply { visible() }
        supplied.clear()
        supplied += 4
        assertFalse(copied.down(4, 2_000))
        assertFalse("a key added later is not allowed", copied.up(4, 2_000))
        assertFalse(copied.down(96, 3_000))
        assertTrue("the original key still is", copied.up(96, 3_000))
    }
}
