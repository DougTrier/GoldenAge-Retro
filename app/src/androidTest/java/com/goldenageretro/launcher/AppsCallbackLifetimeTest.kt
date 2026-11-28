/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.InstalledApps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.text.NumberFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * IMPLEMENTATION-BASELINE-305: Prove an actual availability change reaches a live watcher,
 * stopping retires exactly that watcher, and a replacement watcher receives subsequent changes.
 * The two MainActivity cases show the real Apps grid following an availability change without Refresh, and after leaving
 * through the Manual tab and returning in the same activity and task. Availability events only: no install, removal,
 * SD-card/reboot or icon-update claim; leave/return shows UI freshness, not a count of disposed callbacks.
 */
@RunWith(AndroidJUnit4::class)
class AppsCallbackLifetimeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val launcherApps = context.getSystemService(LauncherApps::class.java)!!
    private val pm = context.packageManager

    private val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")

    private var fixturePackage: String? = null
    private var fixtureEntry: AppEntry? = null
    private var originalEnabledState: Int = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    @Before
    fun setupFixture() {
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val homePkgs = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }
            .toSet()

        val apps = InstalledApps(context).list()
        val myUser = android.os.Process.myUserHandle()

        for (app in apps) {
            val pkg = app.component.packageName
            if (pkg == context.packageName || pkg == "com.android.settings" || pkg in homePkgs) continue
            if (!pkg.matches(Regex("^[a-zA-Z0-9_.]+$"))) continue
            // The UI cases find the tile by its exact name: one launchable entry for this package, in the current user only,
            // and no other entry sharing its name.
            if (app.user != myUser) continue
            if (apps.count { it.component.packageName == pkg } != 1 || apps.count { it.label == app.label } != 1) continue

            val state = pm.getApplicationEnabledSetting(pkg)
            if (state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) continue

            val info = try { pm.getApplicationInfo(pkg, 0) } catch (e: PackageManager.NameNotFoundException) { null }
            if (info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && info.enabled) {
                fixturePackage = pkg
                fixtureEntry = app
                originalEnabledState = state
                break
            }
        }

        assertNotNull("prerequisite: found an enabled non-Settings/non-launcher system app", fixturePackage)
    }

    @After
    fun restoreFixture() {
        fixturePackage?.let { pkg ->
            val stateArg = when (originalEnabledState) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "default-state"
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
                else -> return
            }
            shell("pm $stateArg $pkg")
            assertEquals("fixture accurately restored to original state", originalEnabledState, pm.getApplicationEnabledSetting(pkg))
        }
    }

    /**
     * Changes the fixture's availability and waits for an independent LauncherApps callback for exactly that package and
     * the current user (the delivered-event barrier), and for [watcherLatch] when a direct watcher is under test.
     */
    private fun toggleFixture(disable: Boolean, watcherLatch: CountDownLatch?) {
        val pkg = fixturePackage!!
        val action = if (disable) "disable-user" else "enable"
        val myUser = android.os.Process.myUserHandle()

        val barrierLatch = CountDownLatch(1)
        val barrierCallback = object : LauncherApps.Callback() {
            override fun onPackageChanged(packageName: String, user: UserHandle) { if (packageName == pkg && user == myUser) barrierLatch.countDown() }
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) { if (packageNames.contains(pkg) && user == myUser) barrierLatch.countDown() }
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) { if (packageNames.contains(pkg) && user == myUser) barrierLatch.countDown() }
            override fun onPackageAdded(packageName: String, user: UserHandle) { if (packageName == pkg && user == myUser) barrierLatch.countDown() }
            override fun onPackageRemoved(packageName: String, user: UserHandle) { if (packageName == pkg && user == myUser) barrierLatch.countDown() }
        }

        instrumentation.runOnMainSync {
            launcherApps.registerCallback(barrierCallback, Handler(Looper.getMainLooper()))
        }
        try {
            shell("pm $action $pkg")
            assertTrue("prerequisite: Android LauncherApps barrier signaled for $action", barrierLatch.await(15, TimeUnit.SECONDS))
            if (watcherLatch != null) {
                assertTrue("prerequisite: active watcher signaled for $action", watcherLatch.await(15, TimeUnit.SECONDS))
            }
        } finally {
            instrumentation.runOnMainSync {
                launcherApps.unregisterCallback(barrierCallback)
            }
        }
    }

    @Test
    fun installedAppsWatchLifecycleOwnership() {
        val firstCount = AtomicInteger(0)
        val secondCount = AtomicInteger(0)

        var firstLatch: CountDownLatch? = null
        var secondLatch: CountDownLatch? = null

        var firstStop: (() -> Unit)? = null
        var secondStop: (() -> Unit)? = null

        try {
            instrumentation.runOnMainSync {
                firstStop = InstalledApps(context).watch {
                    firstCount.incrementAndGet()
                    firstLatch?.countDown()
                }
            }
            assertNotNull("prerequisite: first watcher registered", firstStop)

            firstLatch = CountDownLatch(1)
            toggleFixture(disable = true, watcherLatch = firstLatch)

            instrumentation.runOnMainSync {
                firstStop!!()
                firstStop = null
            }

            val capturedFirstCount = firstCount.get()
            assertTrue("first watcher received event", capturedFirstCount > 0)

            instrumentation.runOnMainSync {
                secondStop = InstalledApps(context).watch {
                    secondCount.incrementAndGet()
                    secondLatch?.countDown()
                }
            }
            assertNotNull("prerequisite: second watcher registered", secondStop)

            secondLatch = CountDownLatch(1)
            toggleFixture(disable = false, watcherLatch = secondLatch)

            assertEquals("old watcher is completely retired", capturedFirstCount, firstCount.get())
            assertTrue("replacement watcher receives subsequent changes", secondCount.get() > 0)

        } finally {
            instrumentation.runOnMainSync {
                firstStop?.invoke()
                secondStop?.invoke()
            }
        }
    }

    // ---- The real Apps page in MainActivity (no content replacement, no Refresh) ----------------------------------------

    private fun text(id: Int) = context.getString(id)
    private fun shown(label: String) = ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun tab(label: String) {
        val tab = hasText(label) and hasClickAction()
        ui.waitUntil(15_000) { ui.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(tab).onFirst().performClick()
    }

    private fun openApps() {
        tab(text(R.string.apps))
        ui.waitUntil(15_000) { shown(text(R.string.apps_title)) }
    }

    /** The fixture's tile by the page's exact localized description for this current-user entry. */
    private fun fixtureTile(): SemanticsMatcher =
        hasContentDescription(context.getString(R.string.apps_open, checkNotNull(fixtureEntry).label))

    /** The header's exact count line for [count] apps, as the page formats it. */
    private fun countLine(count: Int) =
        context.resources.getQuantityString(R.plurals.apps_count, count, NumberFormat.getIntegerInstance().format(count))

    /**
     * Whether the real grid holds the fixture's tile: the lazy grid is scrolled through by Compose's own search, which
     * fails when no item matches. The grid itself must be present, so a missing grid is never read as a missing tile.
     */
    private fun tileInGrid(): Boolean {
        assertEquals("the Apps grid is shown", 1, ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size)
        return runCatching { ui.onNodeWithTag(APPS_GRID).performScrollToNode(fixtureTile()) }.isSuccess
    }

    /** The current readable list for the exact fixture component and profile, from Android, for comparison. */
    private fun currentApps() = InstalledApps(context).list()
    private fun fixtureListed(apps: List<AppEntry>) =
        apps.any { it.component == checkNotNull(fixtureEntry).component && it.user == checkNotNull(fixtureEntry).user }

    /** Waits until the grid and its count follow Android's current list, with the fixture [present] or not. */
    private fun gridFollows(present: Boolean) {
        val apps = currentApps()
        assertEquals("prerequisite: Android's list reflects the change", present, fixtureListed(apps))
        ui.waitUntil(15_000) { shown(countLine(apps.size)) }
        ui.waitUntil(15_000) { tileInGrid() == present }
    }

    /**
     * Case 1: on the open Apps page, the fixture's tile disappears after disable and reappears after enable, with its
     * count, through the page's own live update and never Refresh.
     */
    @Test
    fun openAppsPageFollowsAvailabilityWithoutRefresh() {
        val activity = ui.activity
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = true)

        toggleFixture(disable = true, watcherLatch = null)
        gridFollows(present = false)

        toggleFixture(disable = false, watcherLatch = null)
        gridFollows(present = true)

        assertTrue("still the same activity", activity === ui.activity)
        assertTrue("still the Apps page", shown(text(R.string.apps_title)))
    }

    /**
     * Case 2: leaving Apps through the real Manual tab, changing the fixture's availability while away, and returning to
     * Apps in the same MainActivity and task shows the current tiles without Refresh; then the same with enable.
     */
    @Test
    fun returningThroughTheManualTabShowsCurrentAppsWithoutRefresh() {
        val activity = ui.activity
        val task = activity.taskId
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = true)

        tab(text(R.string.manual))
        ui.waitUntil(15_000) { !shown(text(R.string.apps_title)) }
        toggleFixture(disable = true, watcherLatch = null)
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = false)

        tab(text(R.string.manual))
        ui.waitUntil(15_000) { !shown(text(R.string.apps_title)) }
        toggleFixture(disable = false, watcherLatch = null)
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = true)

        assertTrue("the same MainActivity", activity === ui.activity)
        assertEquals("the same task", task, ui.activity.taskId)
        assertEquals("never left the foreground", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
    }
}
