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
class AppsDeviceBoundaryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val installed = InstalledApps(context)

    private fun openPage() {
        val tab = hasText(context.getString(R.string.apps)) and hasClickAction()
        ui.waitUntil(15_000) { ui.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(tab).onFirst().performClick()
        ui.waitUntil(15_000) { shown(context.getString(R.string.apps_title)) }
    }

    private fun shown(label: String) = ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun settings() = installed.list().single { it.component.packageName == "com.android.settings" }

    /** An actual BUTTON_A press on the real focused tile opens only on release, through the normal Activity router. */
    @Test fun buttonAReleaseOpensTheExactSettingsTile() {
        val entry = settings()
        openPage()
        val tile = hasContentDescription(context.getString(R.string.apps_open, entry.label))
        ui.waitUntil(10_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(tile)
        val original = ui.activity
        val task = original.taskId
        val wasInTouchMode = ui.runOnIdle { original.window.decorView.isInTouchMode }
        try {
            // Like actual D-pad navigation, leave touch mode before choosing a keyboard-focus target.
            instrumentation.setInTouchMode(false)
            instrumentation.waitForIdleSync()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            ui.waitUntil(10_000) { ui.runOnIdle { original.hasWindowFocus() && !original.window.decorView.isInTouchMode } }
            ui.onAllNodes(tile).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            ui.onAllNodes(tile).onFirst().assertIsFocused()
            val down = android.os.SystemClock.uptimeMillis()
            instrumentation.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
            ui.waitForIdle()
            assertEquals("a down alone never opens", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
            instrumentation.sendKeySync(KeyEvent(down, down + 100, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0))
            ui.waitUntil(15_000) { ui.activityRule.scenario.state != Lifecycle.State.RESUMED }
            ui.waitUntil(10_000) {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == entry.component.packageName
            }
        } finally {
            context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!)
            instrumentation.setInTouchMode(wasInTouchMode)
        }
        ui.waitUntil(15_000) { ui.activityRule.scenario.state == Lifecycle.State.RESUMED }
        assertTrue("same activity returned", original === ui.activity)
        assertEquals("same task returned", task, ui.activity.taskId)
    }

    /** A stale/nonexistent explicit activity is refused without silently opening another installed Settings activity. */
    @Test fun absentActivityIsRefusedWithoutFallback() {
        openPage()
        val valid = settings()
        val missing = AppEntry(valid.label, ComponentName(valid.component.packageName,
            valid.component.packageName + ".GoldenageMissingActivity"), Process.myUserHandle())
        var opened = true
        ui.runOnIdle { opened = installed.open(missing) }
        assertFalse("absent exact component must be refused", opened)
        assertEquals("no alternate dispatch", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        assertTrue(shown(context.getString(R.string.apps_title)))
    }

    /** Real recreation restores the page and exact readable targets, rather than testing a replacement composition. */
    @Test fun activityRecreationKeepsAppsAndExactTargets() {
        val before = installed.list().map { it.component to it.user }.toSet()
        assertTrue("real launchable apps prerequisite", before.isNotEmpty())
        openPage()
        val original = ui.activity
        ui.activityRule.scenario.recreate()
        ui.waitUntil(15_000) { shown(context.getString(R.string.apps_title)) }
        assertTrue("actually recreated", original !== ui.activity)
        assertEquals(before, installed.list().map { it.component to it.user }.toSet())
        ui.waitUntil(10_000) { ui.onNodeWithTag(APPS_GRID).fetchSemanticsNode().children.isNotEmpty() }
    }

    /** Both real icon adapters return the requested dimensions for the exact current component/profile. */
    @Test fun currentProfileIconsRespectRequestedPixelSize() {
        val entry = settings()
        val management = AppManagement(context)
        for (size in listOf(52, 104)) {
            val plain = installed.icon(entry, size)
            val badged = management.icon(entry, size)
            assertNotNull("exact activity own icon", plain)
            assertNotNull("exact profile badged icon", badged)
            assertEquals(size, plain!!.width)
            assertEquals(size, plain.height)
            assertEquals(size, badged!!.width)
            assertEquals(size, badged.height)
        }
    }
}
