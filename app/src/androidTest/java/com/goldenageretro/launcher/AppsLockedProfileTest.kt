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
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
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
import com.goldenageretro.launcher.apps.SpokenApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.Collator
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * IMPLEMENTATION-BASELINE-341:
 * Actual credential-locked managed-profile qualification tests for Apps inventory and Owner0 UI dispatch.
 * Proves locked-profile enumeration behavior, truthful unread/partial policy reporting on platform refusal,
 * badged presentation with verified red icon pixels, and distinct pointer touch dispatch to Owner0
 * while the owned managed profile remains credential-locked.
 */
@RunWith(AndroidJUnit4::class)
class AppsLockedProfileTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private val FIXTURE_PKG = "com.goldenageretro.testfixture.apps308"
    private val FIXTURE_LABEL = "GoldenAge Apps Fixture308"
    private val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps308.FixtureActivity"
    private val FIXTURE_COMPONENT = ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY)
    private val APK_PATH = "/data/local/tmp/goldenage-apps-closure341/fixture-v1.apk"
    private val EXPECTED_FIXTURE_SHA = "8718e6e07ba66065877a72b887e38a3159e6c3188c10405e94f279beb6858185"

    private lateinit var myUser: UserHandle
    private var myUserId: Int = 0
    private lateinit var ownedLockedUser: UserHandle
    private var ownedLockedProfileId: Int = 0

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

    private fun shell(command: String): String {
        val maxBytes = 2 * 1024 * 1024
        val pfd = automation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                total += read
                assertTrue("shell command output exceeded 2MiB bound: $command", total <= maxBytes)
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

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

    private fun parseStartedUsersStateFromDumpsysUser(dump: String): Map<Int, String> {
        val line = dump.lines().map { it.trim() }.firstOrNull { it.startsWith("Started users state:") }
            ?: throw AssertionError("prerequisite: dumpsys user must contain 'Started users state:' line")
        val prefix = "Started users state:"
        val bracketContent = line.removePrefix(prefix).trim()
        assertTrue("prerequisite: started users state must be bracketed [...]", bracketContent.startsWith("[") && bracketContent.endsWith("]"))
        val inner = bracketContent.substring(1, bracketContent.length - 1).trim()
        if (inner.isEmpty()) return emptyMap()

        val entries = inner.split(",").map { it.trim() }
        val result = mutableMapOf<Int, String>()
        val entryRegex = Regex("""^([0-9]+)=([A-Z_]+)$""")
        for (entry in entries) {
            val match = entryRegex.matchEntire(entry)
                ?: throw AssertionError("prerequisite: malformed started user entry in dumpsys user: '$entry'")
            val uId = match.groupValues[1].toInt()
            val state = match.groupValues[2]
            assertTrue("prerequisite: duplicate user ID in started users state: $uId", !result.containsKey(uId))
            result[uId] = state
        }
        return result
    }

    private fun verifyLockedProfileRunningState(expectedLockedProfileId: Int, expectedOwnerId: Int) {
        val dumpUser = shell("dumpsys user")
        val parsedStates = parseStartedUsersStateFromDumpsysUser(dumpUser)
        assertEquals(
            "prerequisite: started users must contain exactly expected Owner $expectedOwnerId and locked profile $expectedLockedProfileId",
            setOf(expectedOwnerId, expectedLockedProfileId),
            parsedStates.keys
        )
        assertEquals("prerequisite: Owner $expectedOwnerId must be RUNNING_UNLOCKED", "RUNNING_UNLOCKED", parsedStates[expectedOwnerId])
        assertEquals("prerequisite: owned profile $expectedLockedProfileId must be RUNNING_LOCKED", "RUNNING_LOCKED", parsedStates[expectedLockedProfileId])
    }

    private fun independentlyEnumerateApps(users: UserManager, launcherApps: LauncherApps): Pair<List<AppEntry>, Int> {
        val profiles = users.userProfiles ?: return Pair(emptyList(), 0)
        var unreadProfiles = 0
        val entries = mutableListOf<AppEntry>()
        for (profile in profiles) {
            val activities: List<LauncherActivityInfo>? = try {
                launcherApps.getActivityList(null, profile)
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                null
            }
            if (activities == null) {
                unreadProfiles++
            } else {
                for (info in activities) {
                    val label = info.label?.toString()
                    val component = info.componentName
                    val user = info.user
                    if (!label.isNullOrBlank() && component.packageName != context.packageName) {
                        entries.add(AppEntry(label, component, user))
                    }
                }
            }
        }
        val distinct = entries.distinctBy { it.component to it.user }
        val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }
        val sorted = distinct.sortedWith(compareBy(collator) { it.label })
        return Pair(sorted, unreadProfiles)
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

    private fun assertNoActivityRecordForUser(dump: String, expectedPkg: String, userId: Int) {
        val activityRecordRegex = Regex("""ActivityRecord\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)""")
        for (line in dump.lines()) {
            val match = activityRecordRegex.find(line)
            if (match != null) {
                val uId = match.groupValues[1].toInt()
                val pkg = match.groupValues[2]
                if (uId == userId && pkg == expectedPkg) {
                    throw AssertionError("no ActivityRecord must exist for package $expectedPkg in locked profile u$userId, but found: ${line.trim()}")
                }
            }
        }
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
            val filename = "closure341-locked-$attemptTag-${UUID.randomUUID()}.log"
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
        expectedUserId: Int,
        prohibitedUserId: Int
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
        assertNoActivityRecordForUser(lastActivitiesDump, expectedPkg, prohibitedUserId)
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
        assertTrue("prerequisite: locked managed profile qualification requires emulator hardware (ranchu/goldfish)", isEmulator)

        val args = InstrumentationRegistry.getArguments()
        val optIn = args.getString("goldenageLockedProfileFixture")
        assertTrue(
            "prerequisite: execution requires goldenageLockedProfileFixture=closure341-root-authorized",
            optIn == "closure341-root-authorized"
        )

        val profileIdStr = args.getString("goldenageOwnedLockedProfileId")
        assertTrue(
            "prerequisite: goldenageOwnedLockedProfileId must be non-null and decimal positive",
            profileIdStr != null && Regex("^[1-9][0-9]*$").matches(profileIdStr)
        )
        ownedLockedProfileId = profileIdStr!!.toInt()
        assertTrue("prerequisite: goldenageOwnedLockedProfileId must be positive", ownedLockedProfileId > 0)

        myUser = Process.myUserHandle()
        myUserId = myUser.hashCode()
        assertTrue(
            "prerequisite: owned profile ID must be different from Process.myUserHandle ($myUserId vs $ownedLockedProfileId)",
            ownedLockedProfileId != myUserId
        )

        val expectedBootId = args.getString("goldenageLockedProfileBootId")
        val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        assertTrue(
            "prerequisite: goldenageLockedProfileBootId must be valid UUID",
            expectedBootId != null && uuidRegex.matches(expectedBootId)
        )

        val actualBootId = shell("cat /proc/sys/kernel/random/boot_id").trim()
        assertTrue("prerequisite: actual boot ID must be valid UUID", uuidRegex.matches(actualBootId))
        assertEquals("prerequisite: actual boot ID must match goldenageLockedProfileBootId", expectedBootId, actualBootId)

        verifyFixtureApk(APK_PATH, EXPECTED_FIXTURE_SHA)

        val users = context.getSystemService(UserManager::class.java)!!
        val profiles = users.userProfiles
        assertTrue("prerequisite: userProfiles must not be null and contain at least 2 profiles", profiles != null && profiles.size >= 2)
        assertTrue("prerequisite: myUser must be in userProfiles", profiles.contains(myUser))

        val resolvedOwnedUser = profiles.firstOrNull { it.hashCode() == ownedLockedProfileId || it.toString() == "UserHandle{$ownedLockedProfileId}" }
        assertTrue("prerequisite: owned profile UserHandle ($ownedLockedProfileId) must be present in userProfiles", resolvedOwnedUser != null)
        ownedLockedUser = resolvedOwnedUser!!

        assertTrue("prerequisite: myUser must be unlocked", users.isUserUnlocked(myUser))
        assertFalse("prerequisite: ownedLockedUser must be locked (isUserUnlocked == false)", users.isUserUnlocked(ownedLockedUser))

        verifyLockedProfileRunningState(ownedLockedProfileId, myUserId)

        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(FIXTURE_PKG, 0)
        assertEquals("fixture version code must be 1", 1L, pkgInfo.longVersionCode)
        val appInfo = pm.getApplicationInfo(FIXTURE_PKG, 0)
        assertEquals("fixture label must match FIXTURE_LABEL", FIXTURE_LABEL, pm.getApplicationLabel(appInfo).toString())

        val launcherApps = context.getSystemService(LauncherApps::class.java)!!
        assertTrue("prerequisite: fixture activity must be enabled for myUser", launcherApps.isActivityEnabled(FIXTURE_COMPONENT, myUser))
        val myResolve = launcherApps.resolveActivity(Intent().setComponent(FIXTURE_COMPONENT), myUser)
        assertNotNull("prerequisite: fixture activity must resolve for myUser", myResolve)
        assertEquals("prerequisite: fixture component match for myUser", FIXTURE_COMPONENT, myResolve!!.componentName)
        assertEquals("prerequisite: fixture user match for myUser", myUser, myResolve.user)
    }

    @Test
    fun lockedProfileInventoryMaintainsOwnerFixtureAndReportsTruthfulPolicy() {
        val users = context.getSystemService(UserManager::class.java)!!
        val launcherApps = context.getSystemService(LauncherApps::class.java)!!

        // Directly observe platform behavior for the credential-locked profile via LauncherApps
        var directLockedException: RuntimeException? = null
        var directLockedActivities: List<LauncherActivityInfo>? = null
        try {
            directLockedActivities = launcherApps.getActivityList(null, ownedLockedUser)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            directLockedException = e
        }

        // Independently enumerate apps across actual UserManager profiles
        val (expectedApps, expectedUnreadProfiles) = independentlyEnumerateApps(users, launcherApps)

        val installedApps = InstalledApps(context)
        val readResult = installedApps.read()
        assertTrue("prerequisite: InstalledApps.read() must not be Unavailable when Owner0 is readable", readResult !is AppsRead.Unavailable)

        val apps = when (readResult) {
            is AppsRead.Complete -> readResult.apps
            is AppsRead.Partial -> readResult.apps
            AppsRead.Unavailable -> emptyList()
        }

        // Compare exact membership and count against independently observed inventory
        assertEquals("InstalledApps inventory must match independently observed inventory", expectedApps, apps)

        // Owner0 fixture must always be present and readable
        val ownerEntries = apps.filter { it.component == FIXTURE_COMPONENT && it.user == myUser }
        assertEquals("Owner0 fixture must appear exactly once in inventory", 1, ownerEntries.size)
        val ownerEntry = ownerEntries.single()
        assertEquals("Owner0 entry label match", FIXTURE_LABEL, ownerEntry.label)
        assertEquals("Owner0 entry component match", FIXTURE_COMPONENT, ownerEntry.component)

        val lockedEntries = apps.filter { it.component == FIXTURE_COMPONENT && it.user == ownedLockedUser }

        if (directLockedException != null) {
            // Platform refused reading locked profile: InstalledApps must report AppsRead.Partial with truthful unread count
            assertTrue("readResult must be AppsRead.Partial when platform throws on locked profile", readResult is AppsRead.Partial)
            val partial = readResult as AppsRead.Partial
            assertEquals("unreadProfiles must match independently observed unread count (exactly 1)", expectedUnreadProfiles, partial.unreadProfiles)
            assertEquals("unreadProfiles must be 1 for the locked profile", 1, partial.unreadProfiles)
            assertEquals("unreadApps must be 0", 0, partial.unreadApps)
            assertEquals("locked profile fixture must be omitted when platform refuses", 0, lockedEntries.size)

            // Voice match must uniquely resolve to Owner0 target
            val matchResult = InstalledApps.match(FIXTURE_LABEL, apps)
            assertTrue("match must return SpokenApp.Unique when only Owner0 target is visible", matchResult is SpokenApp.Unique)
            val unique = matchResult as SpokenApp.Unique
            assertEquals("unique match must target Owner0", ownerEntry, unique.entry)
            assertEquals("InstalledApps.spoken must return Owner0 entry", ownerEntry, InstalledApps.spoken(FIXTURE_LABEL, apps))
        } else {
            // Platform succeeded in listing activities for the locked profile
            assertEquals("unreadProfiles must be 0 when all profile reads succeed", 0, expectedUnreadProfiles)
            assertTrue("readResult must be AppsRead.Complete when all profile reads succeed", readResult is AppsRead.Complete)
            val directFixtureVisible = directLockedActivities.orEmpty().any { it.componentName == FIXTURE_COMPONENT }
            if (directFixtureVisible) {
                assertEquals("locked fixture must appear in inventory when platform makes it visible", 1, lockedEntries.size)
                val lockedEntry = lockedEntries.single()
                assertEquals("locked entry label match", FIXTURE_LABEL, lockedEntry.label)
                assertEquals("locked entry component match", FIXTURE_COMPONENT, lockedEntry.component)

                // Duplicate label across profiles is ambiguous
                val matchResult = InstalledApps.match(FIXTURE_LABEL, apps)
                assertTrue("match must return SpokenApp.Ambiguous when both targets are visible", matchResult is SpokenApp.Ambiguous)
                val ambiguous = matchResult as SpokenApp.Ambiguous
                assertEquals("ambiguous match must contain both targets", 2, ambiguous.entries.size)
                assertEquals("ambiguous targets must retain exact users", setOf(myUser, ownedLockedUser), ambiguous.entries.map { it.user }.toSet())
                assertEquals("InstalledApps.spoken must return null when ambiguous", null, InstalledApps.spoken(FIXTURE_LABEL, apps))
            } else {
                assertEquals("locked fixture must be omitted when platform does not list it", 0, lockedEntries.size)
                val matchResult = InstalledApps.match(FIXTURE_LABEL, apps)
                assertTrue("match must return SpokenApp.Unique when only Owner0 target is visible", matchResult is SpokenApp.Unique)
                val unique = matchResult as SpokenApp.Unique
                assertEquals("unique match must target Owner0", ownerEntry, unique.entry)
            }
        }
    }

    @Test
    fun appsPageDisplaysOwnerTileAndPointerTouchResumesOwnerFixtureWhileProfileRemainsLocked() {
        val activity = ui.activity
        val task = activity.taskId
        val management = AppManagement(context)
        val users = context.getSystemService(UserManager::class.java)!!
        val launcherApps = context.getSystemService(LauncherApps::class.java)!!

        // Independently observe expected inventory from UserManager/LauncherApps
        val (expectedApps, _) = independentlyEnumerateApps(users, launcherApps)
        assertTrue("prerequisite: independently observed apps nonempty", expectedApps.isNotEmpty())

        val readResult = InstalledApps(context).read()
        assertTrue("prerequisite: InstalledApps.read() must succeed", readResult !is AppsRead.Unavailable)
        val apps = when (readResult) {
            is AppsRead.Complete -> readResult.apps
            is AppsRead.Partial -> readResult.apps
            AppsRead.Unavailable -> emptyList()
        }
        assertEquals("InstalledApps inventory must match independently observed inventory", expectedApps, apps)

        val ownerEntries = apps.filter { it.component == FIXTURE_COMPONENT && it.user == myUser }
        assertEquals("Owner0 fixture must be present in inventory", 1, ownerEntries.size)
        val ownerEntry = ownerEntries.single()

        val badgedOwnerLabel = management.label(ownerEntry)
        assertTrue("badged Owner0 label must be non-null and not blank", !badgedOwnerLabel.isNullOrBlank())

        assertAdapterRedIcon(management, ownerEntry)

        openApps()
        ui.waitUntil(15_000) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        // Verify UI count matches independently observed count
        ui.waitUntil(15_000) { shown(countLine(expectedApps.size)) }

        val ownerTileMatcher = hasContentDescription(context.getString(R.string.apps_open, badgedOwnerLabel))

        // Verify Owner0 tile is present in grid and scroll to it
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownerTileMatcher)
        ui.waitUntil(15_000) { ui.onAllNodes(ownerTileMatcher).fetchSemanticsNodes().size == 1 }

        // Verify rendered tile interior contains red icon pixels after delivery
        ui.waitUntil(15_000) {
            countTileRedPixels(ownerTileMatcher) > 100
        }
        assertTrue("rendered Owner0 tile interior must contain red icon pixels", countTileRedPixels(ownerTileMatcher) > 100)

        // Touch Owner0 tile via pointer input
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(ownerTileMatcher)
        ui.onNode(ownerTileMatcher).performTouchInput { click() }

        // Independently wait for GoldenAge to naturally leave RESUMED and lose window focus
        ui.waitUntil(15_000) {
            ui.activityRule.scenario.state != Lifecycle.State.RESUMED && !ui.activity.hasWindowFocus()
        }
        assertTrue("GoldenAge naturally left RESUMED after Owner0 tile touch", ui.activityRule.scenario.state != Lifecycle.State.RESUMED)
        assertTrue("GoldenAge lost window focus after Owner0 tile touch", !ui.activity.hasWindowFocus())

        // Independently verify Owner0 fixture is resumed and focused in dumpsys with myUserId, and NO ActivityRecord exists for ownedLockedProfileId
        verifyResumedAndFocusedFixture("owner-locked-profile-test", FIXTURE_PKG, FIXTURE_ACTIVITY, myUserId, ownedLockedProfileId)

        // Verify that the owned profile remained locked throughout
        assertFalse("owned profile must remain locked after Owner0 dispatch", users.isUserUnlocked(ownedLockedUser))
        verifyLockedProfileRunningState(ownedLockedProfileId, myUserId)

        // Return to GoldenAge
        returnToGoldenAge(activity, task)
        assertTrue("still on Apps page after returning from Owner0 fixture", shown(text(R.string.apps_title)))

        // Final verification that owned profile is still locked
        assertFalse("owned profile must remain locked after return to GoldenAge", users.isUserUnlocked(ownedLockedUser))
        verifyLockedProfileRunningState(ownedLockedProfileId, myUserId)
    }
}
