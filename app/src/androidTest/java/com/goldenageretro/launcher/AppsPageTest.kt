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
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserManager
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

/**
 * The Apps page (IMPLEMENTATION-BASELINE-54, approved design; INV-191) against the device's real apps: the list Android
 * reports, installs and removals while the page is open, and opening an app. Package changes use `pm` on the disposable
 * disposable emulator only, and restore what they change.
 */
@RunWith(AndroidJUnit4::class)
class AppsPageTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val numbers = NumberFormat.getIntegerInstance()
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tile(label: String) = ui.onAllNodes(hasContentDescription(text(R.string.apps_open, label)))
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim()
    }
    private fun entry(label: String, pkg: String) = AppEntry(label, ComponentName(pkg, "$pkg.Main"), Process.myUserHandle())

    private fun packageFixture(apps: List<AppEntry>): AppEntry {
        assertTrue("prerequisite: package mutations only on an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("prerequisite: emulator system user 0", context.getSystemService(UserManager::class.java)!!.isSystemUser)
        val pm = context.packageManager
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.toSet()
        return apps.firstOrNull { app ->
            val pkg = app.component.packageName
            val eligible = pkg != "com.android.settings" && !pkg.startsWith("com.goldenageretro") && pkg !in homes &&
                pkg.matches(Regex("^[a-zA-Z0-9_.]+$")) && app.user == Process.myUserHandle() &&
                apps.count { it.component.packageName == pkg } == 1 && apps.count { it.label == app.label } == 1
            eligible && enabledSystemPackage(pkg)
        } ?: error("prerequisite: one enabled, uniquely named non-Home/non-Settings system app")
    }

    private fun enabledSystemPackage(pkg: String): Boolean {
        val pm = context.packageManager
        val state = pm.getApplicationEnabledSetting(pkg)
        val info = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) { return false }
        val admitted = setOf(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        return state in admitted &&
            info.flags and ApplicationInfo.FLAG_SYSTEM != 0 && info.enabled
    }

    private fun restoreEnabledState(pkg: String, expected: Int, legacyEnable: Boolean = false) {
        val action = when (expected) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> if (legacyEnable) "enable" else "default-state"
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
            else -> error("unadmitted fixture state $expected")
        }
        shell("pm $action --user 0 $pkg")
        assertEquals("fixture accurately restored to original state", expected,
            context.packageManager.getApplicationEnabledSetting(pkg))
    }

    private fun openAppsPage() {
        // Startup preparation is asynchronous (baseline260); a cold first frame is the recovery shell, not the tabs.
        // Await the real Apps action without bypassing recovery or accepting a missing page as a skipped test.
        ui.waitUntil(15_000) {
            ui.onAllNodesWithText(text(R.string.apps)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText(text(R.string.apps)).filter(hasClickAction()).onFirst().performClick()
        ui.waitUntil(10_000) { present(text(R.string.apps_title)) }
    }

    /** INV-191: an app whose details throw while read is left out, never a crash; Goldenage is never listed; A to Z. */
    @Test fun anUnreadableAppIsLeftOutAndTheListIsSortedWithoutGoldenage() {
        val reads = listOf({ entry("zebra", "z.pkg") }, { error("mid-install") }, { entry("Alpha", "a.pkg") },
            { entry("Goldenage Retro", context.packageName) }, { entry("beta", "b.pkg") })
        assertEquals(listOf("Alpha", "beta", "zebra"), InstalledApps.entries(reads, context.packageName).map { it.label })
    }

    /** "Hold Y and say open <app>": the app named, by the same scoring as game search; nothing when no app is close. */
    @Test fun anAppIsFoundByWhatIsSaid() {
        val apps = listOf(entry("YouTube", "y"), entry("Chrome", "c"), entry("Settings", "s"), entry("Play Store", "p"))
        assertEquals("YouTube", InstalledApps.spoken("open YouTube", apps)?.label)
        assertEquals("Chrome", InstalledApps.spoken("launch chrome", apps)?.label)
        assertEquals("Settings", InstalledApps.spoken("open settings app", apps)?.label)
        assertEquals("Play Store", InstalledApps.spoken("play store", apps)?.label)
        assertNull(InstalledApps.spoken("open zzyzx", apps))
        assertNull(InstalledApps.spoken("open", apps))
    }

    /** The page shows exactly what Android reports, with the count, and never Goldenage itself. */
    @Test fun thePageShowsEveryAppAndItsCount() {
        val apps = InstalledApps(context).list()
        assertTrue("the emulator has launchable apps", apps.isNotEmpty())
        assertTrue("never Goldenage itself", apps.none { it.component.packageName == context.packageName })
        openAppsPage()
        ui.waitUntil(10_000) { present(context.resources.getQuantityString(R.plurals.apps_count, apps.size, numbers.format(apps.size))) }
        ui.waitUntil(10_000) { tile(apps.first().label).fetchSemanticsNodes().isNotEmpty() }
    }

    /** INV-191: an app removed and added back while the page is open leaves and returns without leaving the page. */
    @Test fun anAppRemovedAndAddedWhileThePageIsOpenLeavesAndReturns() {
        val apps = InstalledApps(context).list()
        val victim = packageFixture(apps)
        val pkg = victim.component.packageName
        val originalState = context.packageManager.getApplicationEnabledSetting(pkg)
        val user = 0 // packageFixture proves this is the emulator's system user before any mutation.
        openAppsPage()
        ui.waitUntil(10_000) { present(context.resources.getQuantityString(R.plurals.apps_count, apps.size, numbers.format(apps.size))) }
        // Android 17 refuses the shell a per-user removal of a system app ("only root can delete system app for a particular
        // user", found 2026-09-29 on API 37); there the app is disabled for the user instead, which Android also reports to
        // launchers. Both routes are restored in the finally.
        var removed = false
        try {
            removed = shell("pm uninstall -k --user $user $pkg").startsWith("Success")
            if (!removed) assertTrue(shell("pm disable-user --user $user $pkg").contains("disabled-user"))
            ui.waitUntil(15_000) { present(context.resources.getQuantityString(R.plurals.apps_count, apps.size - 1, numbers.format(apps.size - 1))) }
        } finally {
            if (removed) {
                val installed = shell("pm install-existing --user $user $pkg")
                assertTrue("fixture installed again", installed.contains("installed"))
            }
            restoreEnabledState(pkg, originalState)
        }
        ui.waitUntil(15_000) { present(context.resources.getQuantityString(R.plurals.apps_count, apps.size, numbers.format(apps.size))) }
        assertTrue("still the Apps page", present(text(R.string.apps_title)))
    }

    /** INV-325: an available manifest-default app must not acquire an explicit enabled override during cleanup. */
    @Test fun defaultAndExplicitEnabledStatesAreRestoredExactly() {
        val pkg = packageFixture(InstalledApps(context).list()).component.packageName
        val original = context.packageManager.getApplicationEnabledSetting(pkg)
        val legacy = InstrumentationRegistry.getArguments().getString("apps938-legacy-restore") == "true"
        try {
            val states = listOf(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            for (state in states) {
                restoreEnabledState(pkg, state)
                assertTrue(shell("pm disable-user --user 0 $pkg").contains("disabled-user"))
                restoreEnabledState(pkg, state, legacyEnable = legacy)
            }
        } finally {
            // The controlled negative must never affect the outer cleanup of the true pre-test state.
            restoreEnabledState(pkg, original)
        }
    }

    /** A or a touch opens the app: Goldenage leaves the front for it. */
    @Test fun aTileOpensItsApp() {
        val settings = InstalledApps(context).list().first { it.component.packageName == "com.android.settings" }
        openAppsPage()
        // The grid is lazy: bring the tile into view first, as a user scrolling to it would.
        ui.onNodeWithTag(com.goldenageretro.launcher.apps.APPS_GRID).performScrollToNode(hasContentDescription(text(R.string.apps_open, settings.label)))
        tile(settings.label).onFirst().performClick()
        ui.waitUntil(15_000) { ui.activityRule.scenario.state != androidx.lifecycle.Lifecycle.State.RESUMED }
        shell("am start -n ${context.packageName}/com.goldenageretro.launcher.MainActivity")
    }
}
