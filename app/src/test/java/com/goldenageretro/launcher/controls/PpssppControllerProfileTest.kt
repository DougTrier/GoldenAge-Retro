/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PpssppControllerProfileTest {
    private val xbox = PpssppControllerProfile.generate(96, 97, 99, 100)
    private val nintendo = PpssppControllerProfile.generate(97, 96, 100, 99)

    @Test fun newMappingIncludesTheAndroidAxesAndTheHotkeysClearedByCreatingTheSection() {
        val settings = PpssppControllerProfile.merge(null, xbox)
        assertEquals(xbox, settings)
        assertEquals(xbox, PpssppControllerProfile.merge(xbox, xbox))
        assertEquals(nintendo, PpssppControllerProfile.merge(xbox, nintendo))
        assertTrue(settings.contains("Cross = 10-96\nCircle = 10-97\nSquare = 10-99\nTriangle = 10-100\n"))
        assertTrue(nintendo.contains("Cross = 10-97\nCircle = 10-96\nSquare = 10-100\nTriangle = 10-99\n"))
        assertTrue(settings.contains("Up = 10-19,10-4033\nDown = 10-20,10-4032\n"))
        assertTrue(settings.contains("Left = 10-21,10-4031\nRight = 10-22,10-4030\n"))
        assertTrue(settings.contains("Start = 10-108\nSelect = 10-109\nL = 10-102\nR = 10-103\n"))
        assertTrue(settings.contains("An.Up = 10-4003\nAn.Down = 10-4002\nAn.Left = 10-4001\nAn.Right = 10-4000\n"))
        assertTrue(settings.contains("Pause = 10-4034,10-104,10-4046\n"))
        assertTrue(settings.contains("Fast-forward = 10-4036,10-105,10-4044\n"))
    }

    @Test fun keepsChordsKeyboardExtraPadInputsCommentsAndOtherSectionsThroughLayoutChanges() {
        val prefix = "\uFEFF# saved\r\n[controlmapping] # pad\r\n"
        val shortcuts = "Pause = 10-106\r\nFast-forward =\r\nSave State = 10-102:10-108\r\n" +
            "RightAn.Up = 10-4029\r\n; user note\r\nFuture Action = raw\r\n"
        val suffix = "[Other]\r\nCross = 10-99\r\nValue = 7"
        val old = prefix + "  CROSS  = 1-62,10-96,11-96,10-107,10-96:10-103  # keep\r\n" +
            "Up = 10-4033,10-19,1-19\r\n" + shortcuts + suffix
        val merged = PpssppControllerProfile.merge(old, nintendo)
        assertTrue(merged.startsWith(prefix + "  CROSS  = 10-97,1-62,11-96,10-107,10-96:10-103  # keep\r\n"))
        assertTrue(merged.contains("Up = 10-19,10-4033,1-19\r\n" + shortcuts))
        assertTrue(merged.endsWith("An.Right = 10-4000\r\n" + suffix))
        assertFalse('\n' in merged.replace("\r\n", ""))
        assertEquals(merged, PpssppControllerProfile.merge(merged, nintendo))
        val back = PpssppControllerProfile.merge(merged, xbox)
        assertTrue(back.contains("  CROSS  = 10-96,1-62,11-96,10-107,10-96:10-103  # keep\r\n"))
        assertTrue(back.contains(shortcuts))
    }

    @Test fun partialSectionGetsBasicControlsWithoutInventingPreviouslyUnboundShortcuts() {
        val old = "[ControlMapping]\nCross =\nPause = 10-106\n"
        val merged = PpssppControllerProfile.merge(old, xbox)
        assertTrue(merged.contains("Cross = 10-96\nPause = 10-106\n"))
        assertTrue(merged.contains("An.Up = 10-4003\n"))
        assertFalse(merged.contains("Fast-forward"))
        assertFalse(merged.contains("10-4034"))
        assertEquals(merged, PpssppControllerProfile.merge(merged, xbox))
    }

    @Test fun onlyAnExactPreviousGeneratedProfileReceivesTheMissingHotkeys() {
        val old = xbox.substringBefore("Pause = ")
        val legacy = "\uFEFF" + old.replace("\n", "\r\n")
        assertEquals("\uFEFF" + nintendo.replace("\n", "\r\n"), PpssppControllerProfile.merge(legacy, nintendo))
        val edited = PpssppControllerProfile.merge(old + "Pause = 10-106\n", xbox)
        assertTrue(edited.endsWith("Pause = 10-106\n"))
        assertFalse(edited.contains("Fast-forward"))
    }

    @Test fun minimalPausePlaceholderKeepsItsOwnShortcutAndOtherAssignmentsRequireReview() {
        val old = "[ControlMapping]\nPause = 10-106\n"
        assertTrue(PpssppControllerProfile.isStock(old))
        assertTrue(PpssppControllerProfile.merge(old, xbox).startsWith(old))
        assertFalse(PpssppControllerProfile.isStock(old.replace("10-106", "10-109")))
        assertFalse(PpssppControllerProfile.isStock(old + "RightAn.Left = 10-4023\n"))
        assertFalse(PpssppControllerProfile.isStock(" [ControlMapping]\n"))
    }

    @Test fun absentSectionIsAddedOnceWithoutChangingTheOtherSections() {
        val existing = "[General]\r\nSomething = 1"
        val merged = PpssppControllerProfile.merge(existing, xbox)
        assertEquals(existing + "\r\n" + xbox.replace("\n", "\r\n"), merged)
        assertEquals(merged, PpssppControllerProfile.merge(merged, xbox))
    }

    @Test fun duplicateOrAmbiguousInputCannotBeSilentlyRewritten() {
        for (old in listOf(
            "Cross = 10-96", "[ControlMapping", " [ControlMapping]", "[ ControlMapping ]",
            "[ControlMapping]\n[CONTROLMAPPING]", "[ControlMapping]\nCross=10-96\ncross=10-97",
            "[ControlMapping]\nCross 10-96", "[ControlMapping]\nCross = \"10-96\"",
            "[ControlMapping]\nCross = 10-96:bogus", "[ControlMapping]\nCross = 10-96,,1-20",
            "[ControlMapping]\r\nCross = 10-96\n", "[ControlMapping]\nCross = 10-96\u0000",
        )) {
            assertThrows(old, IllegalArgumentException::class.java) { PpssppControllerProfile.merge(old, xbox) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PpssppControllerProfile.merge(xbox, "[ControlMapping]\nCross = 10-97\n")
        }
    }
}
