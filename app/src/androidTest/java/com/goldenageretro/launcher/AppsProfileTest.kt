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
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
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
import com.goldenageretro.launcher.apps.AppManagement
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.InstalledApps
import com.goldenageretro.launcher.apps.SpokenApp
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
 * IMPLEMENTATION-BASELINE-335:
 * Actual managed-profile qualification tests for Apps inventory and UI dispatch.
 * Proves profile-aware multi-user app enumeration, badged presentation, ambiguous label resolution,
 * and distinct pointer touch dispatch to exact resumed component and user handle.
 */
@RunWith(AndroidJUnit4::class)
class AppsProfileTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private val FIXTURE_PKG = "com.goldenageretro.testfixture.apps308"
    private val FIXTURE_LABEL = "GoldenAge Apps Fixture308"
    private val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps308.FixtureActivity"
    private val FIXTURE_COMPONENT = ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY)
    private val APK_PATH = "/data/local/tmp/goldenage-apps-closure335/fixture-v1.apk"
    private val EXPECTED_FIXTURE_SHA = "8718e6e07ba66065877a72b887e38a3159e6c3188c10405e94f279beb6858185"

    private lateinit var myUser: UserHandle
    private var myUserId: Int = 0
    private lateinit var ownedUser: UserHandle
    private var ownedProfileId: Int = 0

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
            val filename = "closure335-profile-$attemptTag-${UUID.randomUUID()}.log"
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
        assertTrue("prerequisite: managed profile qualification requires emulator hardware (ranchu/goldfish)", isEmulator)

        val args = InstrumentationRegistry.getArguments()
        val optIn = args.getString("goldenageApprovedProfileFixture")
        assertTrue(
            "prerequisite: execution requires goldenageApprovedProfileFixture=closure335-root-authorized",
            optIn == "closure335-root-authorized"
        )

        val profileIdStr = args.getString("goldenageOwnedProfileId")
        assertTrue(
            "prerequisite: goldenageOwnedProfileId must be non-null and decimal positive",
            profileIdStr != null && Regex("^[1-9][0-9]*$").matches(profileIdStr)
        )
        ownedProfileId = profileIdStr!!.toInt()
        assertTrue("prerequisite: goldenageOwnedProfileId must be positive", ownedProfileId > 0)

        myUser = Process.myUserHandle()
        myUserId = myUser.hashCode()
        assertTrue(
            "prerequisite: owned profile ID must be different from Process.myUserHandle ($myUserId vs $ownedProfileId)",
            ownedProfileId != myUserId
        )

        val expectedSha = args.getString("goldenageProfileFixtureSha256")
        assertEquals(
            "prerequisite: goldenageProfileFixtureSha256 must match exact fixture-v1 SHA",
            EXPECTED_FIXTURE_SHA,
            expectedSha
        )

        verifyFixtureApk(APK_PATH, EXPECTED_FIXTURE_SHA)

        val users = context.getSystemService(UserManager::class.java)!!
        val profiles = users.userProfiles
        assertTrue("prerequisite: userProfiles must not be null and contain at least 2 profiles", profiles != null && profiles.size >= 2)
        assertTrue("prerequisite: myUser must be in userProfiles", profiles.contains(myUser))

        val resolvedOwnedUser = profiles.firstOrNull { it.hashCode() == ownedProfileId || it.toString() == "UserHandle{$ownedProfileId}" }
        assertTrue("prerequisite: owned profile UserHandle ($ownedProfileId) must be present in userProfiles", resolvedOwnedUser != null)
        ownedUser = resolvedOwnedUser!!

        assertTrue("prerequisite: myUser must be unlocked", users.isUserUnlocked(myUser))
        assertTrue("prerequisite: ownedUser must be unlocked", users.isUserUnlocked(ownedUser))

        val launcherApps = context.getSystemService(LauncherApps::class.java)!!
        assertTrue("prerequisite: fixture activity must be enabled for myUser", launcherApps.isActivityEnabled(FIXTURE_COMPONENT, myUser))
        assertTrue("prerequisite: fixture activity must be enabled for ownedUser", launcherApps.isActivityEnabled(FIXTURE_COMPONENT, ownedUser))

        val myResolve = launcherApps.resolveActivity(Intent().setComponent(FIXTURE_COMPONENT), myUser)
        assertNotNull("prerequisite: fixture activity must resolve for myUser", myResolve)
        assertEquals("prerequisite: fixture component match for myUser", FIXTURE_COMPONENT, myResolve!!.componentName)
        assertEquals("prerequisite: fixture user match for myUser", myUser, myResolve.user)

        val ownedResolve = launcherApps.resolveActivity(Intent().setComponent(FIXTURE_COMPONENT), ownedUser)
        assertNotNull("prerequisite: fixture activity must resolve for ownedUser", ownedResolve)
        assertEquals("prerequisite: fixture component match for ownedUser", FIXTURE_COMPONENT, ownedResolve!!.componentName)
        assertEquals("prerequisite: fixture user match for ownedUser", ownedUser, ownedResolve.user)

        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(FIXTURE_PKG, 0)
        assertEquals("fixture version code must be 1", 1L, pkgInfo.longVersionCode)
        val appInfo = pm.getApplicationInfo(FIXTURE_PKG, 0)
        assertEquals("fixture label must match FIXTURE_LABEL", FIXTURE_LABEL, pm.getApplicationLabel(appInfo).toString())
    }

    @Test
    fun duplicateLabelAcrossProfilesMatchesAmbiguousWithBothExactTargetsInInventory() {
        val installedApps = InstalledApps(context)
        val readResult = installedApps.read()
        assertTrue("prerequisite: InstalledApps.read() must succeed", readResult !is AppsRead.Unavailable)
        val apps = when (readResult) {
            is AppsRead.Complete -> readResult.apps
            is AppsRead.Partial -> readResult.apps
            AppsRead.Unavailable -> emptyList()
        }

        val fixtureEntries = apps.filter { it.component == FIXTURE_COMPONENT }
        assertEquals("fixture component must appear exactly twice in inventory (once per profile)", 2, fixtureEntries.size)

        val ownerEntry = fixtureEntries.singleOrNull { it.user == myUser }
        assertNotNull("fixture entry for owner profile must exist", ownerEntry)
        assertEquals("owner entry label", FIXTURE_LABEL, ownerEntry!!.label)
        assertEquals("owner entry component", FIXTURE_COMPONENT, ownerEntry.component)

        val ownedEntry = fixtureEntries.singleOrNull { it.user == ownedUser }
        assertNotNull("fixture entry for owned profile must exist", ownedEntry)
        assertEquals("owned entry label", FIXTURE_LABEL, ownedEntry!!.label)
        assertEquals("owned entry component", FIXTURE_COMPONENT, ownedEntry.component)

        assertTrue("owner and owned UserHandles must be distinct", ownerEntry.user != ownedEntry.user)

        val matchResult = InstalledApps.match(FIXTURE_LABEL, apps)
        assertTrue("match must return SpokenApp.Ambiguous for duplicate label across profiles", matchResult is SpokenApp.Ambiguous)
        val ambiguous = matchResult as SpokenApp.Ambiguous
        val ambiguousTargets = ambiguous.component1()
        assertEquals("ambiguous match must have exactly 2 targets", 2, ambiguousTargets.size)

        val ambiguousUsers = ambiguousTargets.map { it.user }.toSet()
        assertEquals("ambiguous match must retain both exact user handles", setOf(myUser, ownedUser), ambiguousUsers)

        val ambiguousComponents = ambiguousTargets.map { it.component }.toSet()
        assertEquals("ambiguous match must retain exact component", setOf(FIXTURE_COMPONENT), ambiguousComponents)

        val spoken = InstalledApps.spoken(FIXTURE_LABEL, apps)
        assertEquals("InstalledApps.spoken must return null when ambiguous", null, spoken)
    }

    @Test
    fun appsPageDisplaysSeparateBadgedTilesAndPointerTouchResumesEachProfileComponent() {
        val activity = ui.activity
        val task = activity.taskId
        val management = AppManagement(context)

        val apps = InstalledApps(context).list()
        val fixtureEntries = apps.filter { it.component == FIXTURE_COMPONENT }
        assertEquals("fixture component must appear exactly twice in inventory", 2, fixtureEntries.size)

        val ownerEntry = fixtureEntries.single { it.user == myUser }
        val ownedEntry = fixtureEntries.single { it.user == ownedUser }

        val badgedOwnerLabel = management.label(ownerEntry)
        val badgedOwnedLabel = management.label(ownedEntry)

        assertTrue("badged label for owner profile must be non-null and not blank", !badgedOwnerLabel.isNullOrBlank())
        assertTrue("badged label for owned profile must be non-null and not blank", !badgedOwnedLabel.isNullOrBlank())
        assertTrue(
            "badged labels across profiles must be distinct ('$badgedOwnerLabel' vs '$badgedOwnedLabel')",
            badgedOwnerLabel != badgedOwnedLabel
        )

        val ownerIcon = management.icon(ownerEntry, 52)
        val ownedIcon = management.icon(ownedEntry, 52)
        assertNotNull("owner badged icon must be non-null", ownerIcon)
        assertNotNull("owned badged icon must be non-null", ownedIcon)

        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        ui.waitUntil(15_000) { shown(countLine(apps.size)) }

        val ownerTileMatcher = hasContentDescription(context.getString(R.string.apps_open, badgedOwnerLabel))
        val ownedTileMatcher = hasContentDescription(context.getString(R.string.apps_open, badgedOwnedLabel))

        // Verify both tiles are present in the grid
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownerTileMatcher)
        ui.waitUntil(15_000) { ui.onAllNodes(ownerTileMatcher).fetchSemanticsNodes().size == 1 }

        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownedTileMatcher)
        ui.waitUntil(15_000) { ui.onAllNodes(ownedTileMatcher).fetchSemanticsNodes().size == 1 }

        // Touch Owner tile via pointer input
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownerTileMatcher)
        ui.onNode(ownerTileMatcher).performTouchInput { click() }

        // Independently wait for GoldenAge to naturally leave RESUMED and lose window focus
        ui.waitUntil(15_000) {
            ui.activityRule.scenario.state != Lifecycle.State.RESUMED && !ui.activity.hasWindowFocus()
        }
        assertTrue("GoldenAge naturally left RESUMED after owner tile touch", ui.activityRule.scenario.state != Lifecycle.State.RESUMED)
        assertTrue("GoldenAge lost window focus after owner tile touch", !ui.activity.hasWindowFocus())

        // Independently verify Owner fixture is resumed and focused in dumpsys with myUserId
        verifyResumedAndFocusedFixture("owner-profile", FIXTURE_PKG, FIXTURE_ACTIVITY, myUserId)

        // Return to GoldenAge
        returnToGoldenAge(activity, task)
        assertTrue("still on Apps page after returning from owner fixture", shown(text(R.string.apps_title)))

        // Touch Owned profile tile via pointer input
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownedTileMatcher)
        ui.onNode(ownedTileMatcher).performTouchInput { click() }

        // Independently wait for GoldenAge to naturally leave RESUMED and lose window focus
        ui.waitUntil(15_000) {
            ui.activityRule.scenario.state != Lifecycle.State.RESUMED && !ui.activity.hasWindowFocus()
        }
        assertTrue("GoldenAge naturally left RESUMED after owned tile touch", ui.activityRule.scenario.state != Lifecycle.State.RESUMED)
        assertTrue("GoldenAge lost window focus after owned tile touch", !ui.activity.hasWindowFocus())

        // Independently verify Owned profile fixture is resumed and focused in dumpsys with ownedProfileId
        verifyResumedAndFocusedFixture("owned-profile", FIXTURE_PKG, FIXTURE_ACTIVITY, ownedProfileId)

        // Return to GoldenAge
        returnToGoldenAge(activity, task)
        assertTrue("still on Apps page after returning from owned profile fixture", shown(text(R.string.apps_title)))
    }
}
