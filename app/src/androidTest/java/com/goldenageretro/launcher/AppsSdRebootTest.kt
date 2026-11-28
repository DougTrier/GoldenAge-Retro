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
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.AppManagement
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.InstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.UUID

/**
 * IMPLEMENTATION-BASELINE-339:
 * Actual adopted external-storage (SD card) qualification tests for Apps inventory and UI dispatch.
 * Proves adopted volume code path verification, boot ID tracking across reboot phases,
 * typed inventory completeness, badged presentation with verified red icon pixels,
 * and distinct pointer touch dispatch to exact resumed component and user handle.
 */
@RunWith(AndroidJUnit4::class)
class AppsSdRebootTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private val FIXTURE_PKG = "com.goldenageretro.testfixture.apps310"
    private val FIXTURE_LABEL = "GoldenAge Apps Fixture310"
    private val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps310.FixtureActivity"
    private val FIXTURE_COMPONENT = ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY)
    private val EXPECTED_FIXTURE_SHA = "d3da618aa21b79c5b15756e3a67ef3160087027a90549f6b47fa6608197c97d6"

    private lateinit var myUser: UserHandle
    private var myUserId: Int = 0
    private lateinit var phase: String

    private data class ResumedRecord(
        val userId: Int,
        val packageName: String,
        val className: String,
        val taskId: Int
    )

    private data class FocusRecord(
        val userId: Int,
        val packageName: String,
        val className: String
    )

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
                assertTrue("prerequisite: installed APK exceeded 8MiB during stream read", totalBytesRead <= maxBytes)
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

    private fun normalizeClass(pkg: String, rawClass: String): String {
        return if (rawClass.startsWith(".")) "$pkg$rawClass" else rawClass
    }

    private fun parseResumedRecords(dump: String): Pair<List<ResumedRecord>?, Boolean> {
        val insideBraceRegex = Regex("""^(?:mResumedActivity|topResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\s+t([0-9]+)\}$""")
        val outsideBraceRegex = Regex("""^(?:mResumedActivity|topResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\}\s+t([0-9]+)$""")

        val records = mutableListOf<ResumedRecord>()
        var malformedFound = false

        for (line in dump.lines()) {
            val trimmed = line.trim()
            val isPurportedResumed = trimmed.startsWith("mResumedActivity:") ||
                trimmed.startsWith("mResumedActivity=") ||
                trimmed.startsWith("topResumedActivity=") ||
                trimmed.startsWith("topResumedActivity:") ||
                trimmed.startsWith("ResumedActivity:") ||
                trimmed.startsWith("ResumedActivity=")

            if (isPurportedResumed) {
                val match = insideBraceRegex.matchEntire(trimmed) ?: outsideBraceRegex.matchEntire(trimmed)
                if (match != null) {
                    val uId = match.groupValues[1].toInt()
                    val pkg = match.groupValues[2]
                    val rawCls = match.groupValues[3]
                    val tId = match.groupValues[4].toInt()
                    val normalizedCls = normalizeClass(pkg, rawCls)
                    records.add(ResumedRecord(uId, pkg, normalizedCls, tId))
                } else {
                    malformedFound = true
                }
            }
        }

        if (malformedFound) {
            return Pair(null, true)
        }
        return Pair(records.distinct(), false)
    }

    private fun parseFocusRecords(dump: String): Pair<List<FocusRecord>?, Boolean> {
        val focusRegex = Regex("""^(?:mCurrentFocus|mFocusedWindow|focusedWindow)=Window\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\}(?:\s+.*)?$""")

        val records = mutableListOf<FocusRecord>()
        var malformedFound = false

        for (line in dump.lines()) {
            val trimmed = line.trim()
            val isPurportedFocus = trimmed.startsWith("mCurrentFocus=") ||
                trimmed.startsWith("mFocusedWindow=") ||
                trimmed.startsWith("focusedWindow=")

            if (isPurportedFocus) {
                if (trimmed.endsWith("=null") || trimmed.contains("=null ")) {
                    continue
                }
                val match = focusRegex.matchEntire(trimmed)
                if (match != null) {
                    val uId = match.groupValues[1].toInt()
                    val pkg = match.groupValues[2]
                    val rawCls = match.groupValues[3]
                    val normalizedCls = normalizeClass(pkg, rawCls)
                    records.add(FocusRecord(uId, pkg, normalizedCls))
                } else {
                    malformedFound = true
                }
            }
        }

        if (malformedFound) {
            return Pair(null, true)
        }
        return Pair(records.distinct(), false)
    }

    private fun captureFailureEvidence(
        attemptTag: String,
        expectedPkg: String,
        expectedUserId: Int,
        activitiesDump: String,
        windowDump: String
    ) {
        try {
            val dir = context.getExternalFilesDir(null) ?: context.cacheDir ?: return
            val filename = "closure339-sd-$attemptTag-${UUID.randomUUID()}.log"
            val file = File(dir, filename)

            val resumedLines = activitiesDump.lines()
                .map { it.trim() }
                .filter {
                    it.startsWith("mResumedActivity:") ||
                    it.startsWith("mResumedActivity=") ||
                    it.startsWith("topResumedActivity=") ||
                    it.startsWith("topResumedActivity:") ||
                    it.startsWith("ResumedActivity:") ||
                    it.startsWith("ResumedActivity=")
                }
                .take(20)

            val focusLines = windowDump.lines()
                .map { it.trim() }
                .filter {
                    it.startsWith("mCurrentFocus=") ||
                    it.startsWith("mFocusedWindow=") ||
                    it.startsWith("focusedWindow=")
                }
                .take(20)

            val text = buildString {
                appendLine("Attempt: $attemptTag")
                appendLine("Expected: pkg=$expectedPkg, class=$FIXTURE_ACTIVITY, user=u$expectedUserId")
                appendLine("--- RESUMED ACTIVITY RECORDS ---")
                for (line in resumedLines) {
                    appendLine(line)
                }
                appendLine("--- FOCUSED WINDOW RECORDS ---")
                for (line in focusLines) {
                    appendLine(line)
                }
            }.take(8192)

            file.writeText(text)
        } catch (_: Exception) {
            // Retain execution state on capture refusal
        }
    }

    private fun verifyResumedAndFocusedFixture(
        attemptTag: String,
        expectedPkg: String,
        expectedActivity: String,
        expectedUserId: Int
    ) {
        val deadline = System.currentTimeMillis() + 15_000L
        var lastActivitiesDump = ""
        var lastWindowDump = ""
        var verified = false

        while (System.currentTimeMillis() < deadline) {
            val activitiesDump = shell("dumpsys activity activities")
            lastActivitiesDump = activitiesDump
            val windowDump = shell("dumpsys window")
            lastWindowDump = windowDump

            val (resumedList, resumedMalformed) = parseResumedRecords(activitiesDump)
            val (focusList, focusMalformed) = parseFocusRecords(windowDump)

            if (!resumedMalformed && !focusMalformed && resumedList != null && focusList != null) {
                val hasGoldenAgeResumed = resumedList.any { it.packageName == context.packageName }
                val matchingResumed = resumedList.filter {
                    it.userId == expectedUserId &&
                    it.packageName == expectedPkg &&
                    it.className == expectedActivity &&
                    it.taskId > 0
                }
                val matchingFocus = focusList.filter {
                    it.userId == expectedUserId &&
                    it.packageName == expectedPkg &&
                    it.className == expectedActivity
                }

                if (!hasGoldenAgeResumed &&
                    resumedList.size == 1 &&
                    matchingResumed.size == 1 &&
                    focusList.size == 1 &&
                    matchingFocus.size == 1
                ) {
                    verified = true
                    break
                }
            }
            Thread.sleep(100)
        }

        if (!verified) {
            captureFailureEvidence(attemptTag, expectedPkg, expectedUserId, lastActivitiesDump, lastWindowDump)
        }
        assertTrue(
            "prerequisite: dumpsys activity activities and window must confirm exact resumed and focused $expectedPkg/$expectedActivity for u$expectedUserId without GoldenAge resumed",
            verified
        )
    }

    private fun assertAdapterRedIcon(management: AppManagement, entry: AppEntry) {
        val icon = management.icon(entry, 52) ?: throw AssertionError("prerequisite: badged adapter icon readable")
        val buffer = IntArray(icon.width * icon.height)
        icon.readPixels(buffer)
        val centerIndex = (icon.height / 2) * icon.width + (icon.width / 2)
        val pixel = buffer[centerIndex]
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        assertTrue("adapter icon must be red", r > 128 && g < 128 && b < 128)
    }

    private fun countTileRedPixels(tileMatcher: SemanticsMatcher): Int {
        val image = ui.onNode(tileMatcher).captureToImage()
        val centerX = image.width / 2
        val centerY = image.height / 3
        val radius = image.height / 12
        val left = centerX - radius
        val top = centerY - radius
        val side = radius * 2
        assertTrue("icon sample has meaningful area", side * side > 100)
        assertTrue(
            "icon sample stays inside the captured tile",
            left >= 0 && top >= 0 && left + side <= image.width && top + side <= image.height
        )
        val buffer = IntArray(side * side)
        image.readPixels(buffer, startX = left, startY = top, width = side, height = side)
        var redCount = 0
        for (pixel in buffer) {
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            val a = Color.alpha(pixel)
            if (a > 128 && r > 128 && g < 128 && b < 128) {
                redCount++
            }
        }
        return redCount
    }

    private fun assertOwnership(originalActivity: MainActivity, originalTask: Int) {
        val currentActivity = ui.activity
        assertTrue("same activity", originalActivity === currentActivity)
        assertEquals("same task", originalTask, currentActivity.taskId)
        assertEquals("RESUMED state", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        assertTrue("window/input ownership", currentActivity.hasWindowFocus())
    }

    private fun returnToGoldenAge(originalActivity: MainActivity, originalTask: Int) {
        val returnIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(returnIntent)
        ui.waitUntil(15_000) {
            ui.activityRule.scenario.state == Lifecycle.State.RESUMED &&
            ui.activity.hasWindowFocus()
        }
        assertOwnership(originalActivity, originalTask)
    }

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

    private fun countLine(count: Int) =
        context.resources.getQuantityString(R.plurals.apps_count, count, NumberFormat.getIntegerInstance().format(count))

    @Before
    fun setup() {
        val isEmulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
        assertTrue("prerequisite: adopted SD card qualification requires emulator hardware (ranchu/goldfish)", isEmulator)

        val args = InstrumentationRegistry.getArguments()
        val optIn = args.getString("goldenageExternalFixture")
        assertTrue(
            "prerequisite: execution requires goldenageExternalFixture=closure339-root-authorized",
            optIn == "closure339-root-authorized"
        )

        val phaseArg = args.getString("goldenageExternalPhase")
        assertTrue(
            "prerequisite: goldenageExternalPhase must be BEFORE_REBOOT or AFTER_REBOOT",
            phaseArg == "BEFORE_REBOOT" || phaseArg == "AFTER_REBOOT"
        )
        phase = phaseArg!!

        val volumeUuidStr = args.getString("goldenageExternalVolumeUuid")
        val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        assertTrue(
            "prerequisite: goldenageExternalVolumeUuid must be valid UUID string",
            volumeUuidStr != null && uuidRegex.matches(volumeUuidStr)
        )
        val expectedVolumeUuid = UUID.fromString(volumeUuidStr)

        val expectedCodePath = args.getString("goldenageExternalCodePath")
        val codePathRegex = Regex("""^/mnt/expand/[0-9a-fA-F-]+/app/(?:[A-Za-z0-9_~+=.-]+/){1,2}base\.apk$""")
        assertTrue(
            "prerequisite: goldenageExternalCodePath must match safe expanded app path format",
            expectedCodePath != null && codePathRegex.matches(expectedCodePath) && expectedCodePath.startsWith("/mnt/expand/$volumeUuidStr/app/")
        )
        val pathSegments = expectedCodePath!!.removePrefix("/mnt/expand/$volumeUuidStr/app/").removeSuffix("/base.apk").split("/")
        assertTrue(
            "prerequisite: code path directory segments must not contain '.' or '..'",
            pathSegments.none { it == "." || it == ".." || it.isEmpty() }
        )

        val expectedCurrentBootId = args.getString("goldenageCurrentBootId")
        assertTrue(
            "prerequisite: goldenageCurrentBootId must be valid UUID string",
            expectedCurrentBootId != null && uuidRegex.matches(expectedCurrentBootId)
        )

        val actualBootIdOutput = shell("cat /proc/sys/kernel/random/boot_id").trim()
        assertTrue(
            "prerequisite: /proc/sys/kernel/random/boot_id output must be valid UUID",
            uuidRegex.matches(actualBootIdOutput)
        )
        assertEquals(
            "prerequisite: actual boot ID must match goldenageCurrentBootId",
            expectedCurrentBootId,
            actualBootIdOutput
        )

        if (phase == "AFTER_REBOOT") {
            val previousBootId = args.getString("goldenagePreviousBootId")
            assertTrue(
                "prerequisite: AFTER_REBOOT requires goldenagePreviousBootId as valid UUID",
                previousBootId != null && uuidRegex.matches(previousBootId)
            )
            assertTrue(
                "prerequisite: AFTER_REBOOT current boot ID must differ from goldenagePreviousBootId",
                actualBootIdOutput != previousBootId
            )
        } else {
            val previousBootId = args.getString("goldenagePreviousBootId")
            assertTrue(
                "prerequisite: BEFORE_REBOOT must not supply goldenagePreviousBootId",
                previousBootId.isNullOrEmpty()
            )
        }

        myUser = Process.myUserHandle()
        myUserId = myUser.hashCode()

        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(FIXTURE_PKG, 0)
        assertEquals("fixture version code must be 1", 1L, pkgInfo.longVersionCode)
        val appInfo = pm.getApplicationInfo(FIXTURE_PKG, 0)
        assertEquals("fixture label must match FIXTURE_LABEL", FIXTURE_LABEL, pm.getApplicationLabel(appInfo).toString())
        assertEquals("package sourceDir must match expected external code path", expectedCodePath, appInfo.sourceDir)
        assertEquals("storageUuid must match expected volume UUID", expectedVolumeUuid, appInfo.storageUuid)

        val installedFile = File(appInfo.sourceDir)
        assertTrue(
            "prerequisite: installed APK must exist and be readable (${appInfo.sourceDir})",
            installedFile.exists() && installedFile.isFile && installedFile.canRead()
        )
        assertTrue("prerequisite: installed APK nonempty", installedFile.length() > 0L)
        assertTrue("prerequisite: installed APK within 8MiB limit", installedFile.length() <= 8L * 1024L * 1024L)
        val actualSha256 = sha256(installedFile)
        assertEquals(
            "prerequisite: installed APK SHA256 must match EXPECTED_FIXTURE_SHA",
            EXPECTED_FIXTURE_SHA,
            actualSha256
        )

        val launcherApps = context.getSystemService(LauncherApps::class.java)!!
        assertTrue(
            "prerequisite: fixture activity must be enabled for current user in LauncherApps",
            launcherApps.isActivityEnabled(FIXTURE_COMPONENT, myUser)
        )

        val resolve = launcherApps.resolveActivity(Intent().setComponent(FIXTURE_COMPONENT), myUser)
        assertNotNull("prerequisite: fixture activity must resolve in LauncherApps", resolve)
        assertEquals("prerequisite: fixture component match", FIXTURE_COMPONENT, resolve!!.componentName)
        assertEquals("prerequisite: fixture user match", myUser, resolve.user)
    }

    @Test
    fun appsPageDisplaysExternalStorageTileAndPointerTouchResumesExactComponentAndUser() {
        val activity = ui.activity
        val task = activity.taskId
        val management = AppManagement(context)

        val readResult = InstalledApps(context).read()
        assertTrue("prerequisite: InstalledApps.read() must return complete snapshot", readResult is AppsRead.Complete)
        val apps = (readResult as AppsRead.Complete).apps

        val fixtureEntries = apps.filter { it.component == FIXTURE_COMPONENT && it.user == myUser }
        assertEquals(
            "fixture component must appear exactly once in current profile inventory",
            1,
            fixtureEntries.size
        )

        val fixtureEntry = fixtureEntries.single()
        val badgedLabel = management.label(fixtureEntry)
        assertTrue("badged label must be non-null and not blank", !badgedLabel.isNullOrBlank())

        assertAdapterRedIcon(management, fixtureEntry)

        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        ui.waitUntil(15_000) { shown(countLine(apps.size)) }

        val tileMatcher = hasContentDescription(context.getString(R.string.apps_open, badgedLabel))

        // Verify tile is present in grid and scroll to it
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(tileMatcher)
        ui.waitUntil(15_000) { ui.onAllNodes(tileMatcher).fetchSemanticsNodes().size == 1 }

        // Verify rendered tile interior contains red icon pixels after delivery
        ui.waitUntil(15_000) {
            countTileRedPixels(tileMatcher) > 100
        }
        assertTrue("rendered tile interior must contain red icon pixels", countTileRedPixels(tileMatcher) > 100)

        // Touch tile via pointer input
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(tileMatcher)
        ui.onNode(tileMatcher).performTouchInput { click() }

        // Independently wait for GoldenAge to naturally leave RESUMED and lose window focus
        ui.waitUntil(15_000) {
            ui.activityRule.scenario.state != Lifecycle.State.RESUMED && !ui.activity.hasWindowFocus()
        }
        assertTrue(
            "GoldenAge naturally left RESUMED after external storage tile touch ($phase)",
            ui.activityRule.scenario.state != Lifecycle.State.RESUMED
        )
        assertTrue(
            "GoldenAge lost window focus after external storage tile touch ($phase)",
            !ui.activity.hasWindowFocus()
        )

        // Independently verify external storage fixture is resumed and focused in dumpsys with myUserId
        verifyResumedAndFocusedFixture("apps-sd-$phase", FIXTURE_PKG, FIXTURE_ACTIVITY, myUserId)

        // Return to GoldenAge
        returnToGoldenAge(activity, task)
        assertTrue(
            "still on Apps page after returning from external storage fixture ($phase)",
            shown(text(R.string.apps_title))
        )
    }
}
