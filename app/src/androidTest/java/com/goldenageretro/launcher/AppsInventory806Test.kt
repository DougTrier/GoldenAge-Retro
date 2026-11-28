/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ComponentName
import android.os.Process
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.InstalledApps
import java.text.NumberFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppsInventory806Test {
    @get:Rule val ui806 = createAndroidComposeRule<MainActivity>()
    private val instrumentation806 = InstrumentationRegistry.getInstrumentation()
    private val context806 = instrumentation806.targetContext
    private val numbers806 = NumberFormat.getIntegerInstance()
    private fun text806(id: Int, vararg args: Any) = context806.getString(id, *args)
    private fun present806(label806: String) =
        ui806.onAllNodesWithText(label806, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tile806(label806: String) =
        ui806.onAllNodes(hasContentDescription(text806(R.string.apps_open, label806)))
    private fun entry806(label806: String, pkg806: String) =
        AppEntry(label806, ComponentName(pkg806, pkg806 + ".Main"), Process.myUserHandle())

    private fun openAppsPage806() {
        // Startup preparation is asynchronous (baseline260); a cold first frame is the recovery shell, not the tabs.
        // Await the real Apps action without bypassing recovery or accepting a missing page as a skipped test.
        ui806.waitUntil(15_000) {
            ui806.onAllNodesWithText(text806(R.string.apps)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui806.onAllNodesWithText(text806(R.string.apps)).filter(hasClickAction()).onFirst().performClick()
        ui806.waitUntil(10_000) { present806(text806(R.string.apps_title)) }
    }

    @org.junit.Before fun requireInventory806() {
        assertEquals("com.goldenageretro.launcher.proof", context806.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("apps806-mode"))
    }
    @Test fun anUnreadableAppIsLeftOutAndTheListIsSortedWithoutGoldenage() {
        val reads806 = listOf({ entry806("zebra", "z.pkg") }, { error("mid-install") }, { entry806("Alpha", "a.pkg") },
            { entry806("Goldenage Retro", context806.packageName) }, { entry806("beta", "b.pkg") })
        assertEquals(listOf("Alpha", "beta", "zebra"),
            InstalledApps.entries(reads806, context806.packageName).map { it.label })
    }

    @Test fun anAppIsFoundByWhatIsSaid() {
        val apps806 = listOf(entry806("YouTube", "y"), entry806("Chrome", "c"),
            entry806("Settings", "s"), entry806("Play Store", "p"))
        assertEquals("YouTube", InstalledApps.spoken("open YouTube", apps806)?.label)
        assertEquals("Chrome", InstalledApps.spoken("launch chrome", apps806)?.label)
        assertEquals("Settings", InstalledApps.spoken("open settings app", apps806)?.label)
        assertEquals("Play Store", InstalledApps.spoken("play store", apps806)?.label)
        assertNull(InstalledApps.spoken("open zzyzx", apps806))
        assertNull(InstalledApps.spoken("open", apps806))
    }

    @Test fun thePageShowsEveryAppAndItsCount() {
        val apps806 = InstalledApps(context806).list()
        assertTrue("the emulator has launchable apps", apps806.isNotEmpty())
        assertTrue("never Goldenage itself", apps806.none { it.component.packageName == context806.packageName })
        openAppsPage806()
        ui806.waitUntil(10_000) {
            present806(context806.resources.getQuantityString(R.plurals.apps_count,
                apps806.size, numbers806.format(apps806.size)))
        }
        ui806.waitUntil(10_000) { tile806(apps806.first().label).fetchSemanticsNodes().isNotEmpty() }
    }
}
