/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.PendingPinShortcut
import com.goldenageretro.launcher.shortcuts.PinDecisionOutcome
import com.goldenageretro.launcher.shortcuts.PinShortcutScreen
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose UI verification for GA-IND-001: PinShortcutScreen displays real app/package info and requires explicit click. */
class PinShortcutConsentUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun hostileRequestShowsPackageAndDeclineDoesNotApprove() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val pending = PendingPinShortcut(
            shortcut = GameShortcut("com.evil.spoof", "s1", 0L, "Fake Steam"),
            appLabel = "Moonlight",
            knownProvider = false,
        )
        var approved = 0
        var declined = 0
        rule.setContent {
            PinShortcutScreen(
                theme = theme,
                pending = pending,
                onApprove = { approved++; PinDecisionOutcome.Added },
                onDecline = { declined++ },
                onCompleted = {},
            )
        }
        rule.onNodeWithText("Add shortcut to Goldenage?").assertIsDisplayed()
        rule.onNodeWithText("com.evil.spoof", substring = true).assertIsDisplayed()
        assertEquals(0, approved)
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(0, approved)
        assertEquals(1, declined)
    }

    @Test fun explicitAllowClickApprovesAndCompletes() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val pending = PendingPinShortcut(
            shortcut = GameShortcut("com.limelight", "desk", 0L, "Desktop"),
            appLabel = "Moonlight",
            knownProvider = true,
        )
        var approved = 0
        var outcome: PinDecisionOutcome? = null
        rule.setContent {
            PinShortcutScreen(
                theme = theme,
                pending = pending,
                onApprove = { approved++; PinDecisionOutcome.Added },
                onDecline = {},
                onCompleted = { outcome = it },
            )
        }
        assertEquals(0, approved)
        rule.onNodeWithText("Add shortcut").performClick()
        rule.waitUntil(5_000) { outcome != null }
        assertEquals(1, approved)
        assertTrue(outcome == PinDecisionOutcome.Added)
    }
}
