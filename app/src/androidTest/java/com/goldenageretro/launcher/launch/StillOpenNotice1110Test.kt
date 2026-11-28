/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-770: back from a game, the person is told it may still be open and offered Android's own Force stop for its
 * emulator; Goldenage never closes it itself. Asked for by Doug, 2026-11-03.
 */
@RunWith(AndroidJUnit4::class)
class StillOpenNotice1110Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    /** An app every emulator image has, standing in for an emulator: nothing is sent to it. */
    private val installed = "com.android.settings"

    @After fun clear() {
        StillOpenNotice.showing = null
        ui.activityRule.scenario.onActivity { it.setContent { } }
    }

    @Test fun onlyAnInstalledOtherAppIsOffered() {
        val context = ui.activity
        assertNull("an emulator no longer installed", StillOpenNotice.forReturn(context, "1110-a", "com.example.notinstalled"))
        assertNull("Goldenage itself", StillOpenNotice.forReturn(context, "1110-a", context.packageName))
        assertNull("no package", StillOpenNotice.forReturn(context, "1110-a", ""))
        val shown = StillOpenNotice.forReturn(context, "1110-a", installed)
        assertNotNull("an installed app is offered", shown)
        assertTrue("named by its own label", shown!!.emulator.isNotBlank())
    }

    @Test fun theGameIsNamedOnlyForItsOwnLaunch() {
        val context = ui.activity
        StillOpenNotice.sent("1110-b", "Advance Wars - Days of Ruin")
        assertEquals("Advance Wars - Days of Ruin", StillOpenNotice.forReturn(context, "1110-b", installed)?.title)
        assertNull("another launch's return is not given this title", StillOpenNotice.forReturn(context, "1110-c", installed)?.title)
        val unnamed = checkNotNull(StillOpenNotice.forReturn(context, "1110-c", installed))
        assertEquals(context.getString(R.string.still_open_in, unnamed.emulator), StillOpenNotice.line(context, unnamed))
    }

    @Test fun theGameIsNamedAsTheLibraryShowsIt() {
        StillOpenNotice.sent("1110-e", "Advance Wars - Days of Ruin (USA) (En,Fr,Es).nds")
        assertEquals("Advance Wars - Days of Ruin", StillOpenNotice.forReturn(ui.activity, "1110-e", installed)?.title)
    }

    @Test fun closeItOpensAndroidsOwnAppPage() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", installed, null))
        assertNotNull("Android has the app page Close it opens", ui.activity.packageManager.resolveActivity(intent, 0))
    }

    @Test fun theNoticeSaysWhyAndLeaveItRunningClosesIt() {
        val context = ui.activity
        StillOpenNotice.sent("1110-d", "Kirby Triple Deluxe")
        val shown = checkNotNull(StillOpenNotice.forReturn(context, "1110-d", installed))
        var done = false
        ui.activityRule.scenario.onActivity { it.setContent { StillOpenDialog(theme, shown) { done = true } } }
        ui.waitForIdle()
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.still_open_game_in, "Kirby Triple Deluxe", shown.emulator))
            .fetchSemanticsNodes().isNotEmpty())
        assertTrue("it warns to save first", ui.onAllNodesWithText(context.getString(R.string.still_open_save_first))
            .fetchSemanticsNodes().isNotEmpty())
        ui.onAllNodesWithText(context.getString(R.string.still_open_leave)).onFirst().performClick()
        ui.waitForIdle()
        assertTrue(done)
    }
}
