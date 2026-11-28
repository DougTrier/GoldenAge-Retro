/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Actual handler capability and real cancellation; no fixture grant, folder registration or scan. */
class FolderPickerCapabilityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @Test fun actualPickerRouteAndCancellationPreserveExistingRootsAndGrants() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folders = LibraryFolderSelection.open(context)
        val roots = folders.folders()
        val grants = context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.sorted()
        val handler = context.packageManager.queryIntentActivities(folders.requestIntent(),
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_META_DATA).firstOrNull {
            val activity = it.activityInfo
            activity != null && functionalFolderPicker(activity.name, activity.metaData?.getBoolean("com.android.tv.stub") == true,
                activity.enabled && activity.applicationInfo.enabled, activity.exported, activity.permission.isNullOrEmpty())
        }?.activityInfo
        ui.activityRule.scenario.onActivity { it.setContent {
            LibraryScreen(ThemeResolver.bundled().resolve(emptyMap()).theme, folders, null) { }
        } }
        ui.waitUntil(15_000) { ui.onAllNodesWithText("Add folder").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Add folder").performClick()
        if (handler == null) {
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Choose a game folder").fetchSemanticsNodes().isNotEmpty() }
        } else {
            ui.waitUntil(10_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == handler.packageName }
            // The external picker owns the window; querying a stopped Compose hierarchy is invalid.
        }
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(
                KeyEvent(time, time, action, KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD), true))
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(context.getString(R.string.folder_result_cancelled)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(roots, folders.folders())
        assertEquals(grants, context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.sorted())
    }
}
