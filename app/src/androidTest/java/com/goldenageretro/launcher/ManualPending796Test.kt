/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline796: hold the actual workspace request pending; no activity, files or external operation. */
@RunWith(AndroidJUnit4::class)
class ManualPending796Test {
    @Before fun requireOperatorProofPackage() {
        assertEquals("com.goldenageretro.launcher.proof",
            InstrumentationRegistry.getInstrumentation().targetContext.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual796-mode"))
    }

    private fun pending796(): ManualWorkspaceState = ManualWorkspaceState(true).apply {
        openTopic = "manual.home"
        opened("arrange")
        assertEquals("manual.arrange", followRequest?.topicId)
    }

    @Test fun turningOffWithdrawsThePendingJump() {
        val state = pending796()
        state.followChanged(false)
        assertFalse(state.follow)
        assertNull("Off must withdraw a jump not yet consumed", state.followRequest)
    }

    @Test fun anUnmappedSectionWithdrawsTheOlderJump() {
        val state = pending796()
        state.opened("storage")
        assertEquals("storage", state.section)
        assertNull("an unmapped current section must retire older help", state.followRequest)
    }

    @Test fun anAlreadyShownTopicWithdrawsADifferentPendingJump() {
        val state = pending796()
        state.openTopic = "manual.artwork"
        state.opened("cover-style")
        assertNull("the current visible topic must not be replaced by the older jump", state.followRequest)
        assertEquals("manual.artwork", state.openTopic)
    }

    @Test fun manualGoToWithdrawsTheOlderSettingsJump() {
        val state = pending796()
        state.goTo("scraper")
        assertTrue(state.fromGoTo)
        assertEquals(WorkspacePane.SETTINGS, state.active)
        assertNull("manual-origin Go to must retire reciprocal pending help", state.followRequest)
    }

    @Test fun settingsBackWithdrawsTheDepartedSectionsJump() {
        val state = pending796()
        state.opened("scraper")
        assertEquals("manual.scraper", state.followRequest?.topicId)
        assertTrue(state.back())
        assertEquals("arrange", state.section)
        assertNull("Back must not deliver help for the departed section", state.followRequest)
    }

    @Test fun theNewestMappedSectionReplacesThePendingIdentity() {
        val state = pending796()
        val older = state.followRequest
        state.opened("scraper")
        val newer = state.followRequest
        assertNotSame(older, newer)
        assertEquals("manual.scraper", newer?.topicId)
        assertSame("reading the owner retains the one admitted identity", newer, state.followRequest)
    }

    @Test fun aConsumedSameTopicNeverRequestsAnotherScrollReset() {
        val state = pending796()
        state.followRequest = null
        state.openTopic = "manual.arrange"
        state.opened("arrange")
        assertNull("already shown help must retain its reading place", state.followRequest)
        state.followChanged(false)
        state.followChanged(true)
        assertNull("resuming on the shown topic must also retain its reading place", state.followRequest)
    }
}
