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
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// T-case coverage (baseline 649): T16 (INV-16), IA-05.
/**
 * IMPLEMENTATION-BASELINE-308 / IMPLEMENTATION-BASELINE-315:
 * Actual install, update, removal, and target refusal (disabled/removed) tests.
 * Asserts the Apps grid dynamically updates components and icons in place, while MainActivity/task remain unchanged.
 */
@RunWith(AndroidJUnit4::class)
class AppsInstallUpdateTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val launcherApps = context.getSystemService(LauncherApps::class.java)!!
    private val pm = context.packageManager

    private val FIXTURE_PKG = "com.goldenageretro.testfixture.apps308"
    private val FIXTURE_LABEL = "GoldenAge Apps Fixture308"
    private val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps308.FixtureActivity"
    private val APK_V1 = "/data/local/tmp/goldenage-apps-closure308/fixture-v1.apk"
    private val APK_V2 = "/data/local/tmp/goldenage-apps-closure308/fixture-v2.apk"

    private var ownsFixture = false

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun sha256(file: File): String {
        val maxBytes = 8L * 1024L * 1024L
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytesRead = 0L
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                totalBytesRead += bytesRead
                assertTrue("prerequisite: fixture exceeded 8MiB during stream read", totalBytesRead <= maxBytes)
                digest.update(buffer, 0, bytesRead)
            }
        }
        val hashBytes = digest.digest()
        val sb = StringBuilder(hashBytes.size * 2)
        for (b in hashBytes) {
            sb.append(String.format("%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    private fun verifyFixtureApk(path: String, expectedSha256: String) {
        val file = File(path)
        assertTrue("prerequisite: APK exists and is readable ($path)", file.exists() && file.isFile && file.canRead())
        assertTrue("prerequisite: APK is nonempty ($path)", file.length() > 0L)
        assertTrue("prerequisite: APK is within 8MiB limit ($path)", file.length() <= 8L * 1024L * 1024L)
        val actualSha256 = sha256(file)
        assertEquals("prerequisite: APK SHA256 mismatch ($path)", expectedSha256, actualSha256)
    }

    private fun assertPackageAbsent() {
        var absent = false
        try {
            pm.getPackageInfo(FIXTURE_PKG, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            absent = true
        }
        assertTrue("prerequisite: fixture package must be absent in PackageManager", absent)
    }

    private fun assertPackageInstalled(expectedVersion: Long) {
        val info = pm.getPackageInfo(FIXTURE_PKG, 0)
        assertEquals("fixture version", expectedVersion, info.longVersionCode)
        val appInfo = pm.getApplicationInfo(FIXTURE_PKG, 0)
        val label = pm.getApplicationLabel(appInfo).toString()
        assertEquals("fixture label", FIXTURE_LABEL, label)

        val apps = InstalledApps(context).list()
        val entry = apps.singleOrNull { it.component.packageName == FIXTURE_PKG }
        assertTrue("fixture must be in inventory", entry != null)
        assertEquals("current user", android.os.Process.myUserHandle(), entry!!.user)
        assertEquals("exact activity component", ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY), entry.component)
    }

    @Before
    fun setup() {
        val isEmulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
        if (!isEmulator) {
            val args = InstrumentationRegistry.getArguments()
            val optIn = args.getString("goldenageApprovedPhysicalAppsFixture")
            assertTrue(
                "prerequisite: physical execution requires goldenageApprovedPhysicalAppsFixture=closure312-root-authorized",
                optIn == "closure312-root-authorized"
            )
            val expectedV1 = args.getString("goldenageAppsFixtureV1Sha256")
            val expectedV2 = args.getString("goldenageAppsFixtureV2Sha256")
            val hexRegex = Regex("^[0-9a-f]{64}$")
            assertTrue(
                "prerequisite: goldenageAppsFixtureV1Sha256 must be 64 lowercase hex characters",
                expectedV1 != null && hexRegex.matches(expectedV1)
            )
            assertTrue(
                "prerequisite: goldenageAppsFixtureV2Sha256 must be 64 lowercase hex characters",
                expectedV2 != null && hexRegex.matches(expectedV2)
            )
            verifyFixtureApk(APK_V1, expectedV1!!)
            verifyFixtureApk(APK_V2, expectedV2!!)
        } else {
            for (apk in listOf(APK_V1, APK_V2)) {
                val file = File(apk)
                assertTrue("prerequisite: APK exists and is readable ($apk)", file.exists() && file.isFile && file.canRead())
            }
        }

        assertPackageAbsent()

        val apps = InstalledApps(context).list()
        val alreadyInstalled = apps.any { it.component.packageName == FIXTURE_PKG }
        assertTrue("prerequisite: fixture package must be absent from inventory before any mutation", !alreadyInstalled)
    }

    @After
    fun teardown() {
        if (ownsFixture) {
            shell("pm uninstall $FIXTURE_PKG")
            assertPackageAbsent()
            ownsFixture = false
        }
    }

    private fun installFixture(apkPath: String, isUpdate: Boolean, expectedVersion: Long) {
        if (isUpdate) {
            assertTrue("update requires ownership", ownsFixture)
        } else {
            assertPackageAbsent()
        }

        val myUser = android.os.Process.myUserHandle()
        val barrierLatch = CountDownLatch(1)
        val barrierCallback = object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) {
                if (!isUpdate && packageName == FIXTURE_PKG && user == myUser) barrierLatch.countDown()
            }
            override fun onPackageChanged(packageName: String, user: UserHandle) {
                if (isUpdate && packageName == FIXTURE_PKG && user == myUser) barrierLatch.countDown()
            }
            override fun onPackageRemoved(packageName: String, user: UserHandle) {}
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {}
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {}
        }

        instrumentation.runOnMainSync {
            launcherApps.registerCallback(barrierCallback, Handler(Looper.getMainLooper()))
        }
        try {
            val flag = if (isUpdate) "-r " else ""
            val result = shell("pm install $flag$apkPath")
            assertTrue("prerequisite: install shell command returned Success ($result)", result.contains("Success"))

            if (!isUpdate) {
                ownsFixture = true
            }
            assertPackageInstalled(expectedVersion)

            assertTrue("prerequisite: Android LauncherApps barrier signaled", barrierLatch.await(15, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync {
                launcherApps.unregisterCallback(barrierCallback)
            }
        }
    }

    private fun removeFixture() {
        assertTrue("remove requires ownership", ownsFixture)
        val myUser = android.os.Process.myUserHandle()
        val barrierLatch = CountDownLatch(1)
        val barrierCallback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String, user: UserHandle) {
                if (packageName == FIXTURE_PKG && user == myUser) barrierLatch.countDown()
            }
            override fun onPackageAdded(packageName: String, user: UserHandle) {}
            override fun onPackageChanged(packageName: String, user: UserHandle) {}
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {}
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {}
        }

        instrumentation.runOnMainSync {
            launcherApps.registerCallback(barrierCallback, Handler(Looper.getMainLooper()))
        }
        try {
            val result = shell("pm uninstall $FIXTURE_PKG")
            assertTrue("prerequisite: uninstall shell command returned Success", result.contains("Success"))

            assertPackageAbsent()
            ownsFixture = false

            assertTrue("prerequisite: Android LauncherApps barrier signaled for remove", barrierLatch.await(15, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync {
                launcherApps.unregisterCallback(barrierCallback)
            }
        }
    }

    // ---- The real Apps page in MainActivity -------------------------------------------------------------------------

    private fun text(id: Int) = context.getString(id)
    private fun shown(label: String) = ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun tab(label: String) {
        val tabMatcher = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(15_000) { ui.onAllNodes(tabMatcher).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(tabMatcher).assertCountEquals(1)[0].performClick()
    }

    private fun openApps() {
        tab(text(R.string.apps))
        ui.waitUntil(15_000) { shown(text(R.string.apps_title)) }
    }

    private fun fixtureTile(): SemanticsMatcher =
        hasContentDescription(context.getString(R.string.apps_open, FIXTURE_LABEL))

    private fun countLine(count: Int) =
        context.resources.getQuantityString(R.plurals.apps_count, count, NumberFormat.getIntegerInstance().format(count))

    private fun tileInGrid(present: Boolean) {
        ui.onAllNodes(hasTestTag(APPS_GRID)).assertCountEquals(1)
        if (present) {
            ui.onNodeWithTag(APPS_GRID).performScrollToNode(fixtureTile())
        } else {
            var failedToFind = false
            try {
                ui.onNodeWithTag(APPS_GRID).performScrollToNode(fixtureTile())
            } catch (e: AssertionError) {
                if (e.message?.contains("No node found that matches") == true) {
                    failedToFind = true
                } else {
                    throw e
                }
            }
            assertTrue("tile should not be found in grid", failedToFind)
        }
    }

    private fun currentApps() = InstalledApps(context).list()
    private fun fixtureListed(apps: List<AppEntry>) =
        apps.any { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) && it.user == android.os.Process.myUserHandle() }

    private fun gridFollows(present: Boolean) {
        val apps = currentApps()
        assertEquals("prerequisite: Android's list reflects the change", present, fixtureListed(apps))
        ui.waitUntil(15_000) { shown(countLine(apps.size)) }
        tileInGrid(present)
    }

    private fun getAdapterIcon(entry: AppEntry): ImageBitmap {
        val apps = InstalledApps(context)
        return apps.icon(entry, 48) ?: throw AssertionError("prerequisite: icon available")
    }

    private fun assertAdapterColor(entry: AppEntry, expectedRed: Boolean) {
        val icon = getAdapterIcon(entry)
        val buffer = IntArray(icon.width * icon.height)
        icon.readPixels(buffer)
        val centerIndex = (icon.height / 2) * icon.width + (icon.width / 2)
        val pixel = buffer[centerIndex]
        val r = Color.red(pixel)
        val b = Color.blue(pixel)
        if (expectedRed) {
            assertTrue("V1 adapter icon is red", r > 128 && b < 128)
        } else {
            assertTrue("V2 adapter icon is blue", b > 128 && r < 128)
        }
    }

    private fun countTileColors(): Pair<Int, Int> {
        val image = ui.onNode(fixtureTile()).captureToImage()
        // AppTile centers a 52dp icon above its label in a 112dp tile. Sample only its interior:
        // the tile's blue glass, focus border and label cannot count as updated icon pixels.
        val centerX = image.width / 2
        val centerY = image.height / 3
        val radius = image.height / 12
        val left = centerX - radius
        val top = centerY - radius
        val side = radius * 2
        assertTrue("icon sample has meaningful area", side * side > 100)
        assertTrue("icon sample stays inside the captured tile",
            left >= 0 && top >= 0 && left + side <= image.width && top + side <= image.height)
        val buffer = IntArray(side * side)
        image.readPixels(buffer, startX = left, startY = top, width = side, height = side)
        var redCount = 0
        var blueCount = 0
        for (pixel in buffer) {
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            val a = Color.alpha(pixel)
            if (a > 128) {
                if (r > 128 && g < 128 && b < 128) redCount++
                if (b > 128 && r < 128 && g < 128) blueCount++
            }
        }
        return Pair(redCount, blueCount)
    }

    private fun assertTileColor(expectedRed: Boolean) {
        val (redCount, blueCount) = countTileColors()
        if (expectedRed) {
            assertTrue("V1 rendered tile must contain red icon pixels", redCount > 100)
            assertTrue("V1 rendered tile must not contain blue icon pixels", blueCount == 0)
        } else {
            assertTrue("V2 rendered tile must contain blue icon pixels", blueCount > 100)
            assertTrue("V2 rendered tile must not contain red icon pixels", redCount == 0)
        }
    }

    private fun assertOwnership(originalActivity: MainActivity, originalTask: Int) {
        val currentActivity = ui.activity
        assertTrue("same activity", originalActivity === currentActivity)
        assertEquals("same task", originalTask, currentActivity.taskId)
        assertEquals("RESUMED state", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        assertTrue("window/input ownership", currentActivity.hasWindowFocus())
    }

    @Test
    fun openAppsPageFollowsInstallAndRemovalWithoutRefresh() {
        val activity = ui.activity
        val task = activity.taskId
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = false)

        installFixture(APK_V1, isUpdate = false, expectedVersion = 1L)
        gridFollows(present = true)

        removeFixture()
        gridFollows(present = false)

        assertOwnership(activity, task)
        assertTrue("still the Apps page", shown(text(R.string.apps_title)))
    }

    @Test
    fun inPlaceUpdateChangesIconPixelsWithoutRefreshWhileLabelAndComponentRemain() {
        val activity = ui.activity
        val task = activity.taskId
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }

        installFixture(APK_V1, isUpdate = false, expectedVersion = 1L)
        gridFollows(present = true)

        val apps1 = InstalledApps(context).list()
        val entry1 = apps1.single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }
        assertEquals(FIXTURE_LABEL, entry1.label)
        assertEquals(android.os.Process.myUserHandle(), entry1.user)

        val adapterIcon1 = getAdapterIcon(entry1)
        val bytes1 = IntArray(adapterIcon1.width * adapterIcon1.height)
        adapterIcon1.readPixels(bytes1)

        assertAdapterColor(entry1, expectedRed = true)
        assertTileColor(expectedRed = true)

        installFixture(APK_V2, isUpdate = true, expectedVersion = 2L)

        // Polling rendered tile pixels to update without Refresh
        ui.waitUntil(15_000) {
            val (r, b) = countTileColors()
            b > 100 && r == 0
        }
        gridFollows(present = true)

        val apps2 = InstalledApps(context).list()
        val entry2 = apps2.single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }

        assertEquals("label unchanged", entry1.label, entry2.label)
        assertEquals("component unchanged", entry1.component, entry2.component)
        assertEquals("user unchanged", entry1.user, entry2.user)

        val adapterIcon2 = getAdapterIcon(entry2)
        val bytes2 = IntArray(adapterIcon2.width * adapterIcon2.height)
        adapterIcon2.readPixels(bytes2)

        assertTrue("dimensions same or bytes changed",
            adapterIcon1.width != adapterIcon2.width ||
            adapterIcon1.height != adapterIcon2.height ||
            !bytes1.contentEquals(bytes2))

        assertAdapterColor(entry2, expectedRed = false)
        assertTileColor(expectedRed = false)

        assertOwnership(activity, task)
        assertTrue("still the Apps page", shown(text(R.string.apps_title)))
    }

    @Test
    fun returningThroughTheManualTabShowsCurrentAppsAfterInstall() {
        val activity = ui.activity
        val task = activity.taskId
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = false)

        tab(text(R.string.manual))
        ui.waitUntil(15_000) { !shown(text(R.string.apps_title)) }
        installFixture(APK_V1, isUpdate = false, expectedVersion = 1L)
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = true)

        tab(text(R.string.manual))
        ui.waitUntil(15_000) { !shown(text(R.string.apps_title)) }
        removeFixture()
        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        gridFollows(present = false)

        assertOwnership(activity, task)
    }

    @Test
    fun disabledFixtureTargetIsRefusedWithoutAlternateLaunch() {
        val activity = ui.activity
        val task = activity.taskId

        installFixture(APK_V1, isUpdate = false, expectedVersion = 1L)
        val entry = InstalledApps(context).list().single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }
        assertEquals(FIXTURE_LABEL, entry.label)
        assertEquals(android.os.Process.myUserHandle(), entry.user)
        assertTrue("prerequisite: activity initially enabled", launcherApps.isActivityEnabled(entry.component, entry.user))

        val disableResult = shell("pm disable-user --user ${android.os.Process.myUserHandle().hashCode()} $FIXTURE_PKG")
        assertTrue("prerequisite: disable command succeeded ($disableResult)",
            disableResult.contains("disabled") || disableResult.contains("new state"))

        val isEnabled = launcherApps.isActivityEnabled(entry.component, entry.user)
        assertTrue("prerequisite: Android confirms target activity is disabled", !isEnabled)

        val opened = InstalledApps(context).open(entry)
        assertTrue("InstalledApps.open must return false for disabled target", !opened)

        assertOwnership(activity, task)
    }

    @Test
    fun removedFixtureTargetIsRefusedWithoutAlternateLaunch() {
        val activity = ui.activity
        val task = activity.taskId

        installFixture(APK_V1, isUpdate = false, expectedVersion = 1L)
        val entry = InstalledApps(context).list().single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }
        assertEquals(FIXTURE_LABEL, entry.label)
        assertEquals(android.os.Process.myUserHandle(), entry.user)

        removeFixture()
        assertPackageAbsent()
        val currentApps = InstalledApps(context).list()
        assertTrue("prerequisite: fixture absent from inventory after removal", !fixtureListed(currentApps))

        val opened = InstalledApps(context).open(entry)
        assertTrue("InstalledApps.open must return false for removed target", !opened)

        assertOwnership(activity, task)
    }

    @Test
    fun densityChangeReloadsIconPixelsWithoutRefreshWhileTaskAndAppsRouteRemain() {
        val isEmulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
        assertTrue("prerequisite: emulator-only density test", isEmulator)

        val args = InstrumentationRegistry.getArguments()
        val expectedDensitySha256 = args.getString("goldenageAppsDensityFixtureSha256")
        val hexRegex = Regex("^[0-9a-f]{64}$")
        assertTrue(
            "prerequisite: goldenageAppsDensityFixtureSha256 must be 64 lowercase hex characters",
            expectedDensitySha256 != null && hexRegex.matches(expectedDensitySha256)
        )
        val apkDensity = "/data/local/tmp/goldenage-apps-closure323/fixture-density.apk"
        verifyFixtureApk(apkDensity, expectedDensitySha256!!)

        assertPackageAbsent()

        val initialDensityOutput = shell("wm density").trim()
        assertTrue("prerequisite: wm density output nonempty and bounded", initialDensityOutput.isNotEmpty() && initialDensityOutput.length < 512)
        val densityLines = initialDensityOutput.lines()
        assertTrue("prerequisite: wm density output has 1 or 2 lines", densityLines.size in 1..2)
        val physicalMatch = Regex("""^Physical density:\s*([1-9][0-9]*)$""").matchEntire(densityLines[0])
        assertTrue("prerequisite: line 1 matches Physical density with positive integer", physicalMatch != null)
        val physicalDensity = physicalMatch!!.groupValues[1].toInt()
        assertTrue("prerequisite: physical density is positive", physicalDensity > 0)
        val originalOverride: Int? = if (densityLines.size == 2) {
            val overrideMatch = Regex("""^Override density:\s*([1-9][0-9]*)$""").matchEntire(densityLines[1])
            assertTrue("prerequisite: line 2 matches Override density with positive integer", overrideMatch != null)
            val overrideVal = overrideMatch!!.groupValues[1].toInt()
            assertTrue("prerequisite: override density is positive", overrideVal > 0)
            overrideVal
        } else {
            null
        }

        try {
            shell("wm density 160")
            ui.waitUntil(15_000) { context.resources.configuration.densityDpi == 160 }
            assertEquals("target configuration density is 160", 160, context.resources.configuration.densityDpi)

            installFixture(apkDensity, isUpdate = false, expectedVersion = 3L)

            val originalTask = ui.activity.taskId
            openApps()
            ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
            gridFollows(present = true)

            val initialActivity = ui.activity
            assertEquals("initial 160 same task", originalTask, initialActivity.taskId)
            assertEquals("initial 160 RESUMED state", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
            ui.waitUntil(15_000) { initialActivity.hasWindowFocus() }
            assertTrue("initial 160 window/input ownership", initialActivity.hasWindowFocus())
            assertTrue("initial 160 Apps route", shown(text(R.string.apps_title)))

            val apps1 = InstalledApps(context).list()
            val entry1 = apps1.single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }
            assertEquals(FIXTURE_LABEL, entry1.label)
            assertEquals(android.os.Process.myUserHandle(), entry1.user)

            val adapterIcon1 = getAdapterIcon(entry1)
            val bytes1 = IntArray(adapterIcon1.width * adapterIcon1.height)
            adapterIcon1.readPixels(bytes1)

            assertAdapterColor(entry1, expectedRed = true)
            assertTileColor(expectedRed = true)

            shell("wm density 320")
            ui.waitUntil(15_000) { context.resources.configuration.densityDpi == 320 }
            assertEquals("target configuration density is 320", 320, context.resources.configuration.densityDpi)

            ui.waitUntil(15_000) { shown(text(R.string.apps_title)) }
            ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }

            val currentActivity = ui.activity
            assertEquals("same task", originalTask, currentActivity.taskId)
            assertEquals("RESUMED state", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
            ui.waitUntil(15_000) { currentActivity.hasWindowFocus() }
            assertTrue("window/input ownership", currentActivity.hasWindowFocus())
            assertTrue("retained Apps route", shown(text(R.string.apps_title)))

            assertPackageInstalled(3L)

            val apps2 = InstalledApps(context).list()
            val entry2 = apps2.single { it.component == ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY) }

            assertEquals("label unchanged", entry1.label, entry2.label)
            assertEquals("component unchanged", entry1.component, entry2.component)
            assertEquals("user unchanged", entry1.user, entry2.user)

            val adapterIcon2 = getAdapterIcon(entry2)
            val bytes2 = IntArray(adapterIcon2.width * adapterIcon2.height)
            adapterIcon2.readPixels(bytes2)

            assertTrue("dimensions same or bytes changed",
                adapterIcon1.width != adapterIcon2.width ||
                adapterIcon1.height != adapterIcon2.height ||
                !bytes1.contentEquals(bytes2))

            assertAdapterColor(entry2, expectedRed = false)

            // Polling rendered tile pixels to update without Refresh
            ui.waitUntil(15_000) {
                val (r, b) = countTileColors()
                b > 100 && r == 0
            }
            assertTileColor(expectedRed = false)

            gridFollows(present = true)

            removeFixture()
            gridFollows(present = false)
        } finally {
            if (originalOverride != null) {
                shell("wm density $originalOverride")
            } else {
                shell("wm density reset")
            }
            val restoredOutput = shell("wm density").trim()
            assertEquals("exact original wm density output restored", initialDensityOutput, restoredOutput)
        }
    }
}
