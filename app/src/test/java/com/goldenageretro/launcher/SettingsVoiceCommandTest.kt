/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsVoiceCommandTest {
    private val aliases = listOf("settings", "android settings", "go settings", "go to android settings",
        "go to settings", "open settings", "open android settings", "open system settings")
    @Test fun allOwnerSettingsPhrasesDispatchExactlyOnce() {
        var calls = 0
        val command = SettingsVoiceCommand(aliases, { true }, { calls++; true }, { error("Unexpected refusal") })
        listOf("Settings", "Android Settings", "Go Settings", "Go to Android Settings", "Go To Settings").forEach {
            assertTrue(it, command.consume(it))
        }
        assertEquals(5, calls)
    }
    @Test fun exactCommandIsNormalizedAndDispatched() {
        var calls = 0
        val command = SettingsVoiceCommand(aliases, { true }, { calls++; true }, { error("Unexpected refusal") })
        assertTrue(command.consume("  OPEN Android SETTINGS.  "))
        assertEquals(1, calls)
    }
    @Test fun ordinaryGameSearchAndGoldenAgeNavigationRemainUnclaimed() {
        val command = SettingsVoiceCommand(aliases, { true }, { error("Must not launch") }, { error("Must not refuse") })
        listOf("Mario", "Racing", "Settings Deluxe", "go to library", "open Settings Deluxe").forEach {
            assertFalse(it, command.consume(it))
        }
    }
    @Test fun retiredWindowCannotDispatchOrFallThrough() {
        val command = SettingsVoiceCommand(aliases, { false }, { error("Retired authority") }, { error("No late message") })
        assertTrue(command.consume("open settings"))
    }
    @Test fun refusedDispatchIsTruthfulAndNeverRetried() {
        var starts = 0
        var refusals = 0
        val command = SettingsVoiceCommand(aliases, { true }, { starts++; false }, { refusals++ })
        assertTrue(command.consume("open system settings"))
        assertEquals(1, starts)
        assertEquals(1, refusals)
    }
}
