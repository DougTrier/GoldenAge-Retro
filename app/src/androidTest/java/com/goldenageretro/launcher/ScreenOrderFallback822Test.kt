/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.InstalledEmulator
import com.goldenageretro.launcher.launch.SwapAnswer
import com.goldenageretro.launcher.launch.SwapCapability
import com.goldenageretro.launcher.launch.SwapUnavailable
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual hardware/package reads and real screen-choice component; no emulator/game launch. */
@RunWith(AndroidJUnit4::class)
class ScreenOrderFallback822Test {
    @get:Rule val ui822 = createAndroidComposeRule<MainActivity>()
    private val app822 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme822 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private fun displays822() = UsableSurfaces.usable(AndroidCapabilityObserver(app822).observe()).size
    private fun shown822(id822: Int) = ui822.onAllNodes(hasText(app822.getString(id822)))
        .fetchSemanticsNodes().isNotEmpty()

    @Before fun require822() {
        assertEquals("com.goldenageretro.launcher.proof", app822.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("fallback822-mode"))
        assertNull(runBlocking { GameLaunches.open(app822).latest() })
    }

    @Test fun aBundledUnprovenRoutesStayUnavailableOnActualHardware() {
        val count822 = displays822()
        assertTrue(count822 in 1..2)
        assertTrue(SwapCapability.OBSERVED.isEmpty())
        var read822 = 0
        for (handoff822 in EmulatorRoutes.ALL) {
            val installed822 = try {
                val info822 = app822.packageManager.getPackageInfo(handoff822.packageName, 0)
                info822.versionName?.let { InstalledEmulator(handoff822.packageName, it, info822.longVersionCode) }
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }
            if (installed822 != null) read822++
            val sample822 = LaunchRecord(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                handoff822.systems.first(), handoff822.packageName, installed822?.versionName ?: "unreadable822",
                handoff822.id, LaunchState.Dispatched, null, "library", null, 1000L)
            val expected822 = when {
                count822 != 2 -> SwapUnavailable.NotTwoScreens
                installed822 == null -> SwapUnavailable.VersionUnreadable
                handoff822.handoff is Handoff.RetroArchCore &&
                    handoff822.systems.any { it in setOf("nintendo-ds", "nintendo-3ds") } ->
                    SwapUnavailable.OneScreenEmulator
                else -> SwapUnavailable.NotChecked
            }
            for (front822 in listOf(true, false)) {
                assertEquals(handoff822.id, SwapAnswer.Unavailable(expected822), SwapCapability.resolve(sample822,
                    installed822, count822, "owned-observed822", front822))
            }
        }
        assertNull(runBlocking { GameLaunches.open(app822).latest() })
        println("SWAP822 displays=" + count822 + " installed=" + read822 + " routes=" + EmulatorRoutes.ALL.size)
    }

    @Test fun bGuidanceAndStartOrderUseActualScreensWithoutOfferingLiveSwap() = runBlocking {
        val games822 = LibraryShelf.every(app822, LibraryBrowseScope.LIBRARY_VISIBLE, null)
            .filter { it.platformId != null && !it.unavailable }
        assertEquals(3, games822.size)
        val selected822 = games822.first().gameId.toString()
        val orders822 = GameLaunches.open(app822).screenOrders()
        val before822 = orders822.read(selected822)
        val count822 = displays822()
        val occurrence822 = Any()
        fun mount822() {
            ui822.activityRule.scenario.onActivity { activity822 ->
                activity822.setContent {
                    Column(Modifier.fillMaxSize()) {
                        Copy("component822ready", theme822, MetricRole.CAPTION, ColorRole.TEXT)
                        GameScreenChoice(theme822, selected822, occurrence822) { it === occurrence822 }
                    }
                }
            }
            ui822.waitForIdle()
        }
        mount822()
        ui822.onNodeWithText("component822ready").assertIsDisplayed()
        if (count822 == 2) {
            ui822.waitUntil(15000) { shown822(R.string.screens505_swap_help) }
            ui822.onNodeWithText(app822.getString(R.string.screens505_swap_help)).assertIsDisplayed()
            val change822 = if (before822.swapped) R.string.screens505_use_games else R.string.screens505_use_library
            ui822.onNode(hasText(app822.getString(change822)) and hasClickAction()).performClick()
            ui822.waitUntil(10000) { runBlocking { orders822.read(selected822).revision == before822.revision + 1 } }
            assertEquals(!before822.swapped, orders822.read(selected822).swapped)
            ui822.activityRule.scenario.recreate(); mount822()
            ui822.waitUntil(15000) { shown822(R.string.screens505_swap_help) }
            val restore822 = if (before822.swapped) R.string.screens505_use_library else R.string.screens505_use_games
            ui822.onNode(hasText(app822.getString(restore822)) and hasClickAction()).performClick()
            ui822.waitUntil(10000) { runBlocking { orders822.read(selected822).revision == before822.revision + 2 } }
            assertEquals(before822.swapped, orders822.read(selected822).swapped)
        } else {
            assertEquals(1, count822)
            assertTrue(!shown822(R.string.screens505_swap_help))
            assertTrue(!shown822(R.string.screens505_use_games) && !shown822(R.string.screens505_use_library))
            assertEquals(before822, orders822.read(selected822))
        }
        assertNull(GameLaunches.open(app822).latest())
        assertEquals(games822.map { it.gameId }.toSet(), LibraryShelf.every(app822,
            LibraryBrowseScope.LIBRARY_VISIBLE, null).filter { it.platformId != null && !it.unavailable }
            .map { it.gameId }.toSet())
        println("GUIDANCE822 actualScreens=" + count822 + " dualPositive=" + (count822 == 2))
    }
}
