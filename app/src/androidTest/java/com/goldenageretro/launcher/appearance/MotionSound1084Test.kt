/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-704 (baseline 1084), on a disposable emulator with Android's own sound pool: cover and disc spin and interface
 * sounds are off by default and kept at once when turned on; nothing moves while Android's animations are off; only
 * the direction pad and choosing make a sound, never a held repeat; and a sound plays only while sounds are on.
 */
@RunWith(AndroidJUnit4::class)
class MotionSound1084Test {
    @get:Rule val ui = createComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before @After fun reset() {
        context.getSharedPreferences("motion-sound", Context.MODE_PRIVATE).edit().clear().commit()
        MotionSound.forget()
    }

    @Test fun eachChoiceIsOffByDefaultAndKeptOnceTurnedOn() {
        for (choice in MotionSound.Choice.entries) assertFalse("$choice off by default", MotionSound.on(context, choice))
        assertTrue(MotionSound.set(context, MotionSound.Choice.COVER_SPIN, true))
        MotionSound.forget()
        assertTrue("kept across a restart", MotionSound.on(context, MotionSound.Choice.COVER_SPIN))
        assertFalse(MotionSound.on(context, MotionSound.Choice.UI_SOUNDS))
    }

    @Test fun nothingMovesWhileAndroidsAnimationsAreOff() {
        assertTrue(MotionSound.moving(on = true, still = false))
        assertFalse(MotionSound.moving(on = true, still = true))
        assertFalse(MotionSound.moving(on = false, still = false))
    }

    @Test fun onlyMovingAndChoosingMakeASoundAndNeverAHeldRepeat() {
        fun down(code: Int, repeat: Int = 0) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, repeat)
        assertEquals(UiSounds.Kind.MOVE, UiSounds.kindFor(down(KeyEvent.KEYCODE_DPAD_LEFT)))
        assertEquals(UiSounds.Kind.CHOOSE, UiSounds.kindFor(down(KeyEvent.KEYCODE_BUTTON_A)))
        assertNull("a held repeat", UiSounds.kindFor(down(KeyEvent.KEYCODE_DPAD_LEFT, repeat = 3)))
        assertNull("the release", UiSounds.kindFor(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertNull("Back makes none", UiSounds.kindFor(down(KeyEvent.KEYCODE_BUTTON_B)))
        assertNull("volume makes none", UiSounds.kindFor(down(KeyEvent.KEYCODE_VOLUME_UP)))
    }

    /** Forced red for INV-704: a sound must not play while interface sounds are off. */
    @Test fun aSoundPlaysOnlyWhileSoundsAreOn() {
        assertEquals("off: nothing plays", 0, UiSounds.play(context, UiSounds.Kind.MOVE))
        MotionSound.set(context, MotionSound.Choice.UI_SOUNDS, true)
        val until = SystemClock.elapsedRealtime() + 5_000
        var stream = 0
        while (stream == 0 && SystemClock.elapsedRealtime() < until) {
            stream = UiSounds.play(context, UiSounds.Kind.CHOOSE); if (stream == 0) SystemClock.sleep(100)
        }
        assertTrue("on: Android's sound pool plays it", stream != 0)
        MotionSound.set(context, MotionSound.Choice.UI_SOUNDS, false)
        assertEquals("off again: nothing plays", 0, UiSounds.play(context, UiSounds.Kind.CHOOSE))
    }

    @Test fun eachToneIsAShortValidWavFile() {
        for (kind in UiSounds.Kind.entries) {
            val wav = UiSounds.tone(kind)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
            assertEquals(44 + 22_050 * kind.ms / 1_000 * 2, wav.size)
        }
    }

    @Test fun theSectionTurnsEachChoiceOnWithNoSave() {
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MotionSoundSection1083(ThemeResolver.bundled().resolve(emptyMap()).theme)
            }
        }
        ui.onNodeWithText(context.getString(R.string.motion1084_spin_off)).performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.motion1084_spin_on))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(context.getString(R.string.motion1084_sounds_off)).performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.motion1084_sounds_on))).fetchSemanticsNodes().isNotEmpty() }
        MotionSound.forget()
        assertTrue(MotionSound.on(context, MotionSound.Choice.COVER_SPIN))
        assertTrue(MotionSound.on(context, MotionSound.Choice.UI_SOUNDS))
    }
}
