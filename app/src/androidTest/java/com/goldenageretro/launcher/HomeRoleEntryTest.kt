/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.provider.Settings
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

// T-case coverage (baseline 649): IA-24.
/** Exact owner-selected Home target only; this fixture never assigns or removes a device role. */
class HomeRoleEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun ready() {
        val role = ui.activity.getSystemService(RoleManager::class.java)
        assertTrue("Owner must select this exact app as Home before the test", role.isRoleHeld(RoleManager.ROLE_HOME))
        ui.waitUntil(15_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
    }
    private fun key(code: Int) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(automation.injectInputEvent(KeyEvent(time, time, action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD), true))
        }
        ui.waitForIdle()
    }
    @Test fun actualHomeDeclarationIsStableAndSingleTask() {
        ready()
        val activity = ui.activity
        val result = activity.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals(activity.packageName, result?.activityInfo?.packageName)
        assertEquals(MainActivity::class.java.name, result?.activityInfo?.name)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, result?.activityInfo?.launchMode)
    }
    @Test fun twentyHomePressesKeepOneInstanceAndReturnToLibrary() {
        ready()
        val original = ui.activity
        val task = original.taskId
        ui.onNodeWithText("Manual").performClick()
        ui.onNodeWithText("Manual").assertIsSelected()
        repeat(20) {
            key(KeyEvent.KEYCODE_HOME)
            // Native Home delivery is asynchronous to Compose idle; observe the original merged selection.
            try {
                ui.waitUntil(15_000) {
                    ui.onAllNodes(hasText("Library") and isSelected()).fetchSemanticsNodes().size == 1
                }
            } catch (failure: Throwable) {
                println(ui.onRoot(useUnmergedTree = true).printToString())
                throw failure
            }
            ui.onNodeWithText("Library").assertIsSelected()
            assertSame(original, ui.activity)
            assertEquals(task, ui.activity.taskId)
        }
    }
    @Test fun tenRootBackPressesNeverExitHome() {
        ready()
        key(KeyEvent.KEYCODE_HOME)
        val original = ui.activity
        repeat(10) {
            key(KeyEvent.KEYCODE_BACK)
            assertSame(original, ui.activity)
            assertTrue(!ui.activity.isFinishing && !ui.activity.isDestroyed)
            ui.onNodeWithText("Library").assertIsSelected()
        }
    }

    /**412: a retained rule reference cannot certify which native task Android actually resumed. */
    @Test fun nativeHomeAfterExternalAppKeepsCurrentMainAndSearch() {
        ready()
        val original = ui.activity
        val task = original.taskId
        val query = "home412probe"
        ui.waitUntil(15_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasSetTextAction()).performTextInput(query)
        ui.onNodeWithText(query).assertExists()
        ui.runOnUiThread {
            original.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ui.waitUntil(15_000) {
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
        }
        key(KeyEvent.KEYCODE_HOME)
        ui.waitUntil(15_000) {
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == original.packageName
        }
        var live: List<MainActivity> = emptyList()
        try {
            // Android retires the redundant native Activity asynchronously; wait for destruction, not a filtered count.
            ui.waitUntil(15_000) {
                instrumentation.runOnMainSync {
                    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                    live = listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED)
                        .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
                }
                live.size == 1
            }
        } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
            // Preserve the exact live-count assertion and print only this failed owned native boundary below.
        }
        if (live.size != 1) {
            println("native412 Main states=" + live.map {
                "task=${it.taskId},state=${it.lifecycle.currentState},focus=${it.hasWindowFocus()}," +
                    "finishing=${it.isFinishing},home=${it.intent.hasCategory(Intent.CATEGORY_HOME)},intent=${it.intent}"
            })
            instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").use {
                println(android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText())
            }
        }
        assertEquals("Home must not create another live Main task", 1, live.size)
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            // Android 11 refuses any move to the front just after Home, and an icon-started task can never become the
            // Home task (October 14, INV-184/186): the Home entry is the one instance, started, in the Home task.
            val home = live.single()
            assertTrue("on Android 11 the one Main is the Home entry", home.intent.hasCategory(Intent.CATEGORY_HOME))
            assertTrue("and the original's task is gone", original.isFinishing || original.isDestroyed)
            assertTrue("current native Main must have input focus", home.hasWindowFocus())
            ui.waitUntil(15_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }
            return
        }
        assertSame("the native foreground Main must be the original owner", original, live.single())
        assertEquals(task, live.single().taskId)
        assertTrue("current native Main must have input focus", live.single().hasWindowFocus())
        ui.onNodeWithText(query).assertExists()
    }
}
