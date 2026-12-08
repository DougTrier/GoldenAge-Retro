/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.view.KeyEvent
import com.goldenageretro.launcher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral JVM verification of safe-mode recovery admission, key pairing, tokens, and escape formatting. */
class RecoveryAdmissionStateTest {

    @Test fun recoveryTokensAreStrictlyMonotonicWithoutReuse() {
        val tokens = RecoveryTokens()
        val seen = (1..200).map { tokens.next() }
        assertEquals(seen.size, seen.toSet().size)
        for (i in 1 until seen.size) {
            assertTrue("token $i must exceed previous", seen[i] > seen[i - 1])
        }
    }

    @Test fun canAdmitRecoveryActionRequiresEveryGuardToHold() {
        fun admit(
            alive: Boolean = true,
            hasWindowFocus: Boolean = true,
            resumed: Boolean = true,
            currentViewToken: Long = 5L,
            renderedViewToken: Long = 5L,
            currentActionToken: Long = 9L,
            renderedActionToken: Long = 9L,
            currentMode: RecoveryMode = RecoveryMode.MAIN,
            renderedMode: RecoveryMode = RecoveryMode.MAIN,
            snapshotMatches: Boolean = true,
        ) = canAdmitRecoveryAction(
            alive, hasWindowFocus, resumed, currentViewToken, renderedViewToken,
            currentActionToken, renderedActionToken, currentMode, renderedMode, snapshotMatches,
        )

        assertTrue(admit())
        assertFalse(admit(alive = false))
        assertFalse(admit(hasWindowFocus = false))
        assertFalse(admit(resumed = false))
        assertFalse(admit(currentViewToken = 6L, renderedViewToken = 5L))
        assertFalse(admit(currentActionToken = 10L, renderedActionToken = 9L))
        assertFalse(admit(currentMode = RecoveryMode.HELP, renderedMode = RecoveryMode.MAIN))
        assertFalse(admit(snapshotMatches = false))
    }

    @Test fun armedPressMatchesOnlyUnCanceledExactKeyUp() {
        val press = ArmedPress(code = KeyEvent.KEYCODE_BUTTON_A, deviceId = 7, downTime = 12345L, viewToken = 3L)
        assertTrue(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_A, 7, 12345L, 3L, flags = 0))
        assertFalse(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_B, 7, 12345L, 3L, flags = 0))
        assertFalse(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_A, 8, 12345L, 3L, flags = 0))
        assertFalse(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_A, 7, 12346L, 3L, flags = 0))
        assertFalse(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_A, 7, 12345L, 4L, flags = 0))
        assertFalse(press.matchesKeyUp(KeyEvent.KEYCODE_BUTTON_A, 7, 12345L, 3L, flags = KeyEvent.FLAG_CANCELED))
    }

    @Test fun mainChoicesScrollIndexAccountsForStatusMessageSlot() {
        assertEquals(3, mainChoicesScrollIndex(hasStatusMessage = false))
        assertEquals(4, mainChoicesScrollIndex(hasStatusMessage = true))
    }

    @Test fun escapeOutcomeMessageAndSafeStringFallbackFormatEveryBranch() {
        val direct = escapeOutcomeMessage(EscapeOutcome.AcceptedDirect, "App info", supportsFallback = true)
        assertEquals(R.string.recovery_escape_accepted, direct.resId)
        assertEquals("App info", direct.formatArg)
        assertEquals("Android accepted opening App info.", formatEscapeMessage(null, direct))

        val fallbackShown = escapeOutcomeMessage(EscapeOutcome.AcceptedFallbackSettings, "Change Home app", true)
        assertEquals(R.string.recovery_escape_fallback, fallbackShown.resId)
        assertEquals(
            "Change Home app was unavailable; Android accepted opening Android settings instead.",
            formatEscapeMessage(null, fallbackShown),
        )

        val fallbackCollapsed = escapeOutcomeMessage(EscapeOutcome.AcceptedFallbackSettings, "Android settings", false)
        assertEquals(R.string.recovery_escape_accepted, fallbackCollapsed.resId)
        assertEquals("Android accepted opening Android settings.", formatEscapeMessage(null, fallbackCollapsed))

        val refused = escapeOutcomeMessage(EscapeOutcome.Refused, "App info", supportsFallback = true)
        assertEquals(R.string.recovery_escape_refused, refused.resId)
        assertNull(refused.formatArg)
        assertEquals("Android refused to open that settings screen.", formatEscapeMessage(null, refused))

        assertEquals("bad %d format", safeString(null, 0, "bad %d format", "not-an-int"))
        assertEquals("Plain text", safeString(null, 0, "Plain text"))
    }
}
