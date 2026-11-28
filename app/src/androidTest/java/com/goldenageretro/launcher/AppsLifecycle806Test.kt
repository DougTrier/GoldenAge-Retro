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
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.AppManagement
import com.goldenageretro.launcher.apps.InstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Apps/device boundaries for IMP-03.13, INV-191/21/321; no content replacement or personal-package mutation. */
@RunWith(AndroidJUnit4::class)
class AppsLifecycle806Test {
    @get:Rule val ui806 = createAndroidComposeRule<MainActivity>()
    private val instrumentation806 = InstrumentationRegistry.getInstrumentation()
    private val context806 = instrumentation806.targetContext
    private val installed806 = InstalledApps(context806)

    @org.junit.Before fun requireLifecycle806() {
        assertEquals("com.goldenageretro.launcher.proof", context806.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("apps806-mode"))
    }

    private fun openPage806() {
        val tab = hasText(context806.getString(R.string.apps)) and hasClickAction()
        ui806.waitUntil(15_000) { ui806.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui806.onAllNodes(tab).onFirst().performClick()
        ui806.waitUntil(15_000) { shown806(context806.getString(R.string.apps_title)) }
    }

    private fun shown806(label806: String) = ui806.onAllNodes(hasText(label806)).fetchSemanticsNodes().isNotEmpty()

    private fun settings806() = installed806.list().single { it.component.packageName == "com.android.settings" }

    /** Actual BUTTON_A on the focused tile opens only on release through the normal Activity router. */
    @Test fun buttonAReleaseOpensTheExactSettingsTile() {
        val entry806 = settings806()
        openPage806()
        val tile806 = hasContentDescription(context806.getString(R.string.apps_open, entry806.label))
        ui806.waitUntil(10_000) {
            ui806.onAllNodes(androidx.compose.ui.test.hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1
        }
        ui806.onNodeWithTag(APPS_GRID).performScrollToNode(tile806)
        val original806 = ui806.activity
        val task806 = original806.taskId
        val wasInTouchMode806 = ui806.runOnIdle { original806.window.decorView.isInTouchMode }
        try {
            // Like actual D-pad navigation, leave touch mode before806 choosing a keyboard-focus target.
            instrumentation806.setInTouchMode(false)
            instrumentation806.waitForIdleSync()
            instrumentation806.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation806.waitForIdleSync()
            ui806.waitForIdle()
            ui806.waitUntil(10_000) {
                ui806.runOnIdle { original806.hasWindowFocus() && !original806.window.decorView.isInTouchMode }
            }
            ui806.onAllNodes(tile806).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
            ui806.waitForIdle()
            ui806.onAllNodes(tile806).onFirst().assertIsFocused()
            val down806 = android.os.SystemClock.uptimeMillis()
            instrumentation806.sendKeySync(
                KeyEvent(down806, down806, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
            ui806.waitForIdle()
            assertEquals("a down alone never opens", Lifecycle.State.RESUMED, ui806.activityRule.scenario.state)
            instrumentation806.sendKeySync(
                KeyEvent(down806, down806 + 100, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0))
            ui806.waitUntil(15_000) { ui806.activityRule.scenario.state != Lifecycle.State.RESUMED }
            ui806.waitUntil(10_000) {
                instrumentation806.uiAutomation.rootInActiveWindow?.packageName?.toString() ==
                    entry806.component.packageName
            }
        } finally {
            context806.startActivity(context806.packageManager.getLaunchIntentForPackage(context806.packageName)!!)
            instrumentation806.setInTouchMode(wasInTouchMode806)
        }
        ui806.waitUntil(15_000) { ui806.activityRule.scenario.state == Lifecycle.State.RESUMED }
        assertTrue("same activity returned", original806 === ui806.activity)
        assertEquals("same task returned", task806, ui806.activity.taskId)
    }

    /** A nonexistent explicit activity refuses without opening another installed Settings activity. */
    @Test fun absentActivityIsRefusedWithoutFallback() {
        openPage806()
        val valid806 = settings806()
        val missing806 = AppEntry(valid806.label, ComponentName(valid806.component.packageName,
            valid806.component.packageName + ".GoldenageMissingActivity"), Process.myUserHandle())
        var opened806 = true
        ui806.runOnIdle { opened806 = installed806.open(missing806) }
        assertFalse("absent exact component must be refused", opened806)
        assertEquals("no alternate dispatch", Lifecycle.State.RESUMED, ui806.activityRule.scenario.state)
        assertTrue(shown806(context806.getString(R.string.apps_title)))
    }

    /** Real recreation restores the page and exact readable targets, rather than testing a replacement composition. */
    @Test fun activityRecreationKeepsAppsAndExactTargets() {
        val before806 = installed806.list().map { it.component to it.user }.toSet()
        assertTrue("real launchable apps prerequisite", before806.isNotEmpty())
        openPage806()
        val original806 = ui806.activity
        ui806.activityRule.scenario.recreate()
        ui806.waitUntil(15_000) { shown806(context806.getString(R.string.apps_title)) }
        assertTrue("Activity instance changed", original806 !== ui806.activity)
        assertEquals(before806, installed806.list().map { it.component to it.user }.toSet())
        ui806.waitUntil(10_000) { ui806.onNodeWithTag(APPS_GRID).fetchSemanticsNode().children.isNotEmpty() }
    }

    /** Both real icon adapters return the requested dimensions for the exact current component/profile. */
    @Test fun currentProfileIconsRespectRequestedPixelSize() {
        val entry806 = settings806()
        val management806 = AppManagement(context806)
        for (size806 in listOf(52, 104)) {
            val plain806 = installed806.icon(entry806, size806)
            val badged806 = management806.icon(entry806, size806)
            assertNotNull("exact activity own icon", plain806)
            assertNotNull("exact profile badged icon", badged806)
            assertEquals(size806, plain806!!.width)
            assertEquals(size806, plain806.height)
            assertEquals(size806, badged806!!.width)
            assertEquals(size806, badged806.height)
        }
    }
}
