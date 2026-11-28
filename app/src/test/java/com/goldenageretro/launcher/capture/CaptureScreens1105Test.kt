/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import com.goldenageretro.launcher.SourceRule
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recording on two screens (the Thor, 2026-11-03, games arranged on the bottom screen):
 * - INV-748: Android records only the default display, so with games on another screen every clip was the launcher's
 *   1920x1080 top screen, never the game. Recording now says why and does not start.
 * - INV-749: Android's consent prompt opened on the screen with focus, over the game; it now opens on the control's own
 *   screen.
 * - INV-750: the control learned the arrangement only when the app started or rotated; it now follows a saved change.
 */
class CaptureScreens1105Test {
    private fun source(path: String) = SourceRule.structural("src/main/java/com/goldenageretro/launcher/$path",
        rule = "every place that asks for capture consent checks the game's screen first")

    @Test fun onlyTheDefaultDisplayIsRecordable() {
        assertTrue("one screen, or no arrangement: the game is on the default display", CaptureControl.recordable(null))
        assertTrue(CaptureControl.recordable(0))
        assertFalse("games on another screen are never substituted by the launcher's", CaptureControl.recordable(4))
    }

    @Test fun theConsentIsAskedOnlyWhenTheGamesScreenCanBeRecorded() {
        val consent = source("capture/CaptureTiles.kt")
        val check = consent.indexOf("CaptureControl.recordable(")
        val ask = consent.indexOf("createScreenCaptureIntent()")
        assertTrue(check in 0 until ask)
        assertTrue(consent.contains("R.string.capture1105_other_screen"))
    }

    @Test fun everyPlaceThatAsksForConsentChecksTheGamesScreenFirst() {
        // Recordings' own Record and Go live asked Android directly, past the check (the Thor, 2026-11-03).
        for (path in listOf("capture/CaptureTiles.kt", "capture/RecordingsPage.kt")) {
            val text = source(path)
            val check = text.indexOf("CaptureControl.recordable(")
            val asks = Regex("""createScreenCaptureIntent\(\)""").findAll(text).map { it.range.first }.toList()
            assertTrue("$path asks for consent", asks.isNotEmpty())
            assertTrue("$path: every consent request comes after the check", check >= 0 && asks.all { it > check })
        }
        // The page asks in one place only, its checked helper.
        assertTrue(Regex("""createScreenCaptureIntent\(\)""").findAll(source("capture/RecordingsPage.kt")).count() == 1)
    }

    /**
     * INV-752: the chosen frame rate is the clip's (CAP-16). On the Thor a 30 fps choice made a 46.5 fps clip: the screen
     * feeds the encoder at its own 60 Hz, and KEY_FRAME_RATE is only a rate-control hint. KEY_MAX_FPS_TO_ENCODER drops
     * the extra frames before encoding.
     */
    @Test fun theEncoderDropsFramesAboveTheChosenRate() {
        assertTrue(Regex("""setFloat\(MediaFormat\.KEY_MAX_FPS_TO_ENCODER, fps\.toFloat\(\)\)""")
            .containsMatchIn(source("capture/CaptureService.kt")))
    }

    @Test fun theControlOpensTheConsentOnItsOwnScreen() {
        assertTrue(Regex("""CaptureConsentActivity::class\.java[\s\S]{0,300}setLaunchDisplayId""")
            .containsMatchIn(source("capture/CaptureControl.kt")))
    }

    @Test fun aSavedArrangementReachesTheControl() {
        assertTrue(source("capture/CaptureControl.kt").contains("CaptureControl.arrangementChanges.collectAsState()"))
        assertTrue(Regex("""RememberStatus\.Remembered[\s\S]{0,200}CaptureControl\.arrangementChanged\(\)""")
            .containsMatchIn(source("ScreenSetupPanel.kt")))
    }
}
