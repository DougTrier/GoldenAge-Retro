/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import com.goldenageretro.hardware.ControllerQuestionPress.Companion.DOWN
import com.goldenageretro.hardware.ControllerQuestionPress.Companion.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The controller question's answer gate (baseline 291; INV-19/20/23/24/117/118/179/321). Codes are Android's
 * BUTTON_X (99) and BUTTON_Y (100); device 7's opening press went down at 1000 ms. Each case states the event sequence
 * a real controller sends and the one answer, or none, that the contract allows. Pure JVM fixtures, not device proof.
 */
class ControllerQuestionPressTest {
    private val x = 99
    private val y = 100
    private val device = 7
    private val opened = 1_000L

    private fun gate(trigger: Int = x) = ControllerQuestionPress(device, trigger, opened, x, y)

    private fun ControllerQuestionPress.down(key: Int, at: Long, repeat: Int = 0, canceled: Boolean = false,
        from: Int = device) = event(from, key, DOWN, at, repeat, canceled)

    private fun ControllerQuestionPress.up(key: Int, at: Long, canceled: Boolean = false, from: Int = device) =
        event(from, key, UP, at, 0, canceled)

    /** The opening press released, and the prompt drawn: ready for a fresh answer. */
    private fun ready(trigger: Int = x) = gate(trigger).apply {
        assertNull(up(trigger, opened))
        visible()
    }

    @Test
    fun `the press that opened the question and its release never answer`() {
        val question = gate()
        assertNull("the opening down as delivered", question.down(x, opened))
        assertNull("its repeats", question.down(x, opened, repeat = 1))
        question.visible()
        assertNull("its release, after the prompt was drawn", question.up(x, opened))
        assertNull("its release again", question.up(x, opened))
        // A fresh pair afterwards is the first thing that can answer.
        assertNull(question.down(y, 2_000))
        assertEquals(y, question.up(y, 2_000))
    }

    @Test
    fun `a fresh pair before the prompt is drawn is ignored`() {
        val question = gate()
        assertNull(question.up(x, opened))
        assertNull("not drawn yet", question.down(y, 2_000))
        question.visible()
        assertNull("its release cannot answer once drawn", question.up(y, 2_000))
        assertNull(question.down(y, 3_000))
        assertEquals(y, question.up(y, 3_000))
    }

    @Test
    fun `drawn before the opening release, only a pair after that release answers`() {
        val question = gate()
        question.visible()
        assertNull("the opening press is still held", question.down(y, 1_500))
        assertNull(question.up(x, opened))
        assertNull("its press was never armed", question.up(y, 1_500))
        assertNull(question.down(y, 2_000))
        assertEquals(y, question.up(y, 2_000))
    }

    @Test
    fun `drawn after the opening release, the next fresh pair answers`() {
        val question = gate()
        assertNull(question.up(x, opened))
        question.visible()
        assertNull(question.down(x, 2_000))
        assertEquals(x, question.up(x, 2_000))
    }

    @Test
    fun `either physical key can be the answer for Y`() {
        val swapped = ready(trigger = y)
        assertNull(swapped.down(x, 2_000))
        assertEquals("a controller whose Y sends X", x, swapped.up(x, 2_000))
        val straight = ready(trigger = x)
        assertNull(straight.down(y, 2_000))
        assertEquals("a controller whose Y sends Y", y, straight.up(y, 2_000))
    }

    @Test
    fun `repeats keep a fresh press but never start one`() {
        val question = ready()
        assertNull("a repeat with no fresh press", question.down(y, 2_000, repeat = 1))
        assertNull(question.up(y, 2_000))
        assertNull(question.down(y, 3_000))
        assertNull(question.down(y, 3_000, repeat = 1))
        assertNull(question.down(y, 3_000, repeat = 2))
        assertEquals(y, question.up(y, 3_000))
    }

    @Test
    fun `canceled, mismatched and orphan releases clear the press without answering`() {
        val question = ready()
        assertNull(question.down(y, 2_000))
        assertNull("canceled", question.up(y, 2_000, canceled = true))
        assertNull("cleared by the canceled release", question.up(y, 2_000))
        assertNull(question.down(y, 3_000))
        assertNull("another down time", question.up(y, 2_999))
        assertNull("cleared by the mismatched release", question.up(y, 3_000))
        assertNull(question.down(y, 4_000))
        assertNull("another key's orphan release", question.up(96, 4_000))
        assertNull("cleared by the orphan release", question.up(y, 4_000))
        assertNull(question.down(x, 5_000))
        assertNull("the other answer key's release", question.up(y, 5_000))
        assertNull(question.up(x, 5_000))
        assertNull(question.down(y, 6_000))
        assertEquals(y, question.up(y, 6_000))
    }

    @Test
    fun `another device can neither release the opening press nor answer`() {
        val question = gate()
        question.visible()
        assertNull("another device's release of the same key and time", question.up(x, opened, from = 8))
        assertNull(question.down(y, 2_000))
        assertNull("the opening press is still held", question.up(y, 2_000))
        assertNull(question.up(x, opened))
        assertNull(question.down(y, 3_000, from = 8))
        assertNull(question.up(y, 3_000, from = 8))
        assertNull(question.down(y, 4_000))
        assertNull("another device's matching release", question.up(y, 4_000, from = 8))
        assertEquals("the device's own press is undisturbed", y, question.up(y, 4_000))
    }

    @Test
    fun `an overlapping fresh press replaces the earlier one`() {
        val question = ready()
        assertNull(question.down(x, 2_000))
        assertNull(question.down(y, 2_100))
        assertNull("the replaced press", question.up(x, 2_000))
        assertNull(question.down(y, 2_200))
        assertNull("replaced again", question.up(y, 2_100))
        assertNull(question.down(x, 2_300))
        assertEquals(x, question.up(x, 2_300))
    }

    @Test
    fun `a retired or replaced question cannot answer or be revived`() {
        val retiredFirst = gate()
        retiredFirst.retire()
        retiredFirst.visible()
        assertNull(retiredFirst.up(x, opened))
        assertNull(retiredFirst.down(y, 2_000))
        assertNull(retiredFirst.up(y, 2_000))
        val armed = ready()
        assertNull(armed.down(y, 2_000))
        armed.retire()
        armed.visible()
        assertNull("retired between press and release", armed.up(y, 2_000))
        // The caller replaces a question with a new gate; the old one stays retired.
        val replacement = ControllerQuestionPress(device, y, 3_000, x, y)
        assertNull(armed.down(y, 4_000))
        assertNull(armed.up(y, 4_000))
        assertNull(replacement.up(y, 3_000))
        replacement.visible()
        assertNull(replacement.down(y, 4_000))
        assertEquals(y, replacement.up(y, 4_000))
    }

    @Test
    fun `a question answers only once`() {
        val question = ready()
        assertNull(question.down(y, 2_000))
        assertEquals(y, question.up(y, 2_000))
        assertNull("the same release again", question.up(y, 2_000))
        assertNull(question.down(x, 3_000))
        assertNull("a later pair", question.up(x, 3_000))
        question.visible()
        assertNull(question.down(x, 4_000))
        assertNull("not revived by another draw", question.up(x, 4_000))
    }

    @Test
    fun `presses that are not fresh X or Y from this device never arm`() {
        val question = ready()
        assertNull("another key", question.down(96, 2_000))
        assertNull(question.up(96, 2_000))
        assertNull("canceled down", question.down(y, 3_000, canceled = true))
        assertNull(question.up(y, 3_000))
        assertNull("not later than the opening press", question.down(y, opened))
        assertNull(question.up(y, opened))
        assertNull("earlier than the opening press", question.down(y, 900))
        assertNull(question.up(y, 900))
        assertNull(question.down(y, 4_000))
        assertNull("an unsupported action clears it", question.event(device, y, 2, 4_000, 0, false))
        assertNull(question.up(y, 4_000))
        assertNull(question.down(y, 5_000))
        assertNull("a malformed negative repeat clears it", question.event(device, y, DOWN, 5_000, -1, false))
        assertNull(question.up(y, 5_000))
        assertNull(question.down(y, 6_000))
        assertNull("a malformed negative time clears it", question.event(device, y, UP, -1, 0, false))
        assertNull(question.up(y, 6_000))
        assertNull(question.down(y, 7_000))
        assertEquals(y, question.up(y, 7_000))
    }

    @Test
    fun `invalid questions are refused`() {
        fun refused(build: () -> ControllerQuestionPress) =
            assertTrue(runCatching(build).exceptionOrNull() is IllegalArgumentException)
        refused { ControllerQuestionPress(-1, x, opened, x, y) }
        refused { ControllerQuestionPress(device, x, -1, x, y) }
        refused { ControllerQuestionPress(device, x, opened, x, x) }
        refused { ControllerQuestionPress(device, x, opened, 0, y) }
        refused { ControllerQuestionPress(device, 0, opened, -5, 0) }
        refused { ControllerQuestionPress(device, 96, opened, x, y) }
        ControllerQuestionPress(0, y, 0, x, y)
    }
}
