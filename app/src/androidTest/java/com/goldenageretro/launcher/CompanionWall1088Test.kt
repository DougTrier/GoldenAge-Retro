/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * INV-708 (baseline 1088), on a disposable emulator with the app's own card cache: the second screen's game wall is
 * off by default and kept once chosen; it shows the most recently played first, each game once, at most forty; and the
 * wall draws one still cover per game. Showing it on a real second screen waits for a two-screen device (owner list).
 */
@RunWith(AndroidJUnit4::class)
class CompanionWall1088Test {
    @get:Rule val ui = createComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before @After fun reset() {
        context.getSharedPreferences("companion-wall", Context.MODE_PRIVATE).edit().clear().commit()
        CompanionWall.forget()
    }

    @Test fun theWallIsOffByDefaultAndKeptOnceChosen() {
        assertFalse(CompanionWall.on(context))
        assertTrue(CompanionWall.set(context, true))
        CompanionWall.forget()
        assertTrue("kept across a restart", CompanionWall.on(context))
    }

    /** Forced red for INV-708: a game played lately must come first and never twice. */
    @Test fun recentlyPlayedComesFirstEachGameOnceAtMostForty() {
        val library = (1..60).map { "g$it" }
        val wall = CompanionWall.order(listOf("g50", "g3"), library)
        assertEquals(listOf("g50", "g3", "g1", "g2", "g4"), wall.take(5))
        assertEquals(CompanionWall.MAX, wall.size)
        assertEquals(wall.size, wall.distinct().size)
        assertEquals(listOf("a"), CompanionWall.order(listOf("a"), emptyList()))
    }

    @Test fun theWallDrawsOneStillCoverPerGame() {
        val games = (1..6).map { UUID.randomUUID().toString() }
        ui.setContent { CompanionWallGrid(ThemeResolver.bundled().resolve(emptyMap()).theme, games) }
        ui.onNodeWithTag(WALL_TAG).assertExists()
        ui.waitUntil(5_000) { ui.onAllNodesWithTag(WALL_COVER_TAG).fetchSemanticsNodes().size == games.size }
    }
}
