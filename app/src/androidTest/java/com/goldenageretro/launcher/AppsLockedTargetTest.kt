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
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.AndroidComposeTestRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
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
import com.goldenageretro.launcher.apps.InstalledApps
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
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * IMPLEMENTATION-BASELINE-371:
 * Actual credential-locked managed-profile qualification tests for Apps locked target dispatch and explicit unlocked launch.
 * IMPLEMENTATION-BASELINE-374: a true dispatch adds Root's fresh GATE_PROOF and RELOCK phases (LOCK, GATE_PROOF, RELOCK,
 * UNLOCK); a false one stays LOCK, UNLOCK. The test never authenticates, clears credentials or manages users itself.
 */
@RunWith(AndroidJUnit4::class)
class AppsLockedTargetTest {
    /** Closure376: ordinary implicit Home entry; retain the actually resumed Activity, never inject lifecycle state. */
    class ActualHomeRule : TestRule {
        lateinit var activity: MainActivity
            private set

        override fun apply(base: Statement, description: Description): Statement = object : Statement() {
            override fun evaluate() {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val context = instrumentation.targetContext
                assertEquals("prerequisite: Root opt-in before any Home action",
                    "closure371-root-authorized",
                    InstrumentationRegistry.getArguments().getString("goldenageLockedTargetFixture"))
                val globalHome = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                assertEquals("prerequisite: exact current default Home before any action",
                    ComponentName(context.packageName, MainActivity::class.java.name),
                    globalHome.resolveActivity(context.packageManager))
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val resolved = home.resolveActivity(context.packageManager)
                assertEquals("prerequisite: exact current-package Home resolver",
                    ComponentName(context.packageName, MainActivity::class.java.name), resolved)
                context.startActivity(home)
                val deadline = SystemClock.elapsedRealtime() + 15_000L
                var observed: MainActivity? = null
                while (observed == null) {
                    instrumentation.runOnMainSync {
                        val matches = ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>()
                        assertTrue("prerequisite: unique actual Home Activity", matches.size <= 1)
                        observed = matches.singleOrNull()
                    }
                    if (observed == null) {
                        assertTrue("prerequisite: actual Home Activity within 15s",
                            SystemClock.elapsedRealtime() < deadline)
                        SystemClock.sleep(50)
                    }
                }
                activity = checkNotNull(observed)
                base.evaluate()
            }
        }
    }

    @get:Rule val ui = AndroidComposeTestRule(
        activityRule = ActualHomeRule(), activityProvider = { it.activity }
    )

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private val FIXTURE_PKG = "com.goldenageretro.testfixture.apps308"
    private val FIXTURE_LABEL = "GoldenAge Apps Fixture308"
    private val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps308.FixtureActivity"
    private val FIXTURE_COMPONENT = ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY)
    private val APK_PATH = "/data/local/tmp/goldenage-apps-closure371/fixture-v1.apk"
    private val EXPECTED_FIXTURE_SHA = "8718e6e07ba66065877a72b887e38a3159e6c3188c10405e94f279beb6858185"

    private lateinit var myUser: UserHandle
    private var myUserId: Int = 0
    private lateinit var ownedLockedUser: UserHandle
    private var ownedLockedProfileId: Int = 0
    private lateinit var expectedBootId: String
    private lateinit var phaseToken: String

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

    private fun readBoundedString(file: File, maxBytes: Int = 4096): String {
        val canonical = file.canonicalPath
        assertTrue("prerequisite: path must not be symlink escape ($canonical)", canonical == file.absolutePath)
        assertTrue("prerequisite: file must exist and be readable", file.exists() && file.canRead())
        val length = file.length()
        assertTrue("prerequisite: file must be bounded", length <= maxBytes.toLong())
        var total = 0
        val sb = java.lang.StringBuilder()
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1024)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                total += read
                assertTrue("prerequisite: stream exceeded bounds", total <= maxBytes)
                sb.append(String(buffer, 0, read, Charsets.UTF_8))
            }
        }
        return sb.toString()
    }

    private fun parseResponseJson(jsonStr: String): Map<String, String> {
        val trimmed = jsonStr.trim()
        val regex = Regex("""^\{\s*"schema"\s*:\s*1\s*,\s*"job_id"\s*:\s*"([^"]+)"\s*,\s*"phase_token"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"boot_id"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"profile_id"\s*:\s*([1-9][0-9]*)\s*,\s*"phase"\s*:\s*"(LOCK|UNLOCK)"\s*,\s*"status"\s*:\s*"APPLIED"\s*\}$""")
        val match = regex.matchEntire(trimmed) ?: throw AssertionError("prerequisite: malformed or incorrect response JSON: $jsonStr")
        
        return mapOf(
            "schema" to "1",
            "job_id" to match.groupValues[1],
            "phase_token" to match.groupValues[2],
            "boot_id" to match.groupValues[3],
            "profile_id" to match.groupValues[4],
            "phase" to match.groupValues[5],
            "status" to "APPLIED"
        )
    }

    /**
     * Closure374: Root's RELOCK response uses the original frame exactly, with RELOCK as its only phase value. Any other
     * shape, extra field or phase is refused (fail-closed), as the original LOCK/UNLOCK grammar is.
     */
    private fun parseRelockResponseJson(jsonStr: String): Map<String, String> {
        val trimmed = jsonStr.trim()
        val regex = Regex("""^\{\s*"schema"\s*:\s*1\s*,\s*"job_id"\s*:\s*"([^"]+)"\s*,\s*"phase_token"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"boot_id"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"profile_id"\s*:\s*([1-9][0-9]*)\s*,\s*"phase"\s*:\s*"(RELOCK)"\s*,\s*"status"\s*:\s*"APPLIED"\s*\}$""")
        val match = regex.matchEntire(trimmed) ?: throw AssertionError("prerequisite: malformed or incorrect RELOCK response JSON: $jsonStr")
        return mapOf(
            "schema" to "1",
            "job_id" to match.groupValues[1],
            "phase_token" to match.groupValues[2],
            "boot_id" to match.groupValues[3],
            "profile_id" to match.groupValues[4],
            "phase" to match.groupValues[5],
            "status" to "APPLIED"
        )
    }

    /**
     * Closure374: Root's GATE_PROOF response is the original frame with phase GATE_PROOF followed by exactly
     * target_user, process_user, gate_component, gate_task_id and proof_sha256, in that order, as the whole JSON
     * object. Users are decimal (target positive), the task positive and the proof hash 64 lowercase hex digits; the
     * component is captured whole and checked for exact equality by the caller. Anything else is refused.
     */
    private fun parseGateProofResponseJson(jsonStr: String): Map<String, String> {
        val trimmed = jsonStr.trim()
        val regex = Regex("""^\{\s*"schema"\s*:\s*1\s*,\s*"job_id"\s*:\s*"([^"]+)"\s*,\s*"phase_token"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"boot_id"\s*:\s*"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"\s*,\s*"profile_id"\s*:\s*([1-9][0-9]*)\s*,\s*"phase"\s*:\s*"(GATE_PROOF)"\s*,\s*"status"\s*:\s*"APPLIED"\s*,\s*"target_user"\s*:\s*([1-9][0-9]*)\s*,\s*"process_user"\s*:\s*(0|[1-9][0-9]*)\s*,\s*"gate_component"\s*:\s*"([^"]+)"\s*,\s*"gate_task_id"\s*:\s*([1-9][0-9]*)\s*,\s*"proof_sha256"\s*:\s*"([0-9a-f]{64})"\s*\}$""")
        val match = regex.matchEntire(trimmed) ?: throw AssertionError("prerequisite: malformed or incorrect GATE_PROOF response JSON: $jsonStr")
        return mapOf(
            "schema" to "1",
            "job_id" to match.groupValues[1],
            "phase_token" to match.groupValues[2],
            "boot_id" to match.groupValues[3],
            "profile_id" to match.groupValues[4],
            "phase" to match.groupValues[5],
            "status" to "APPLIED",
            "target_user" to match.groupValues[6],
            "process_user" to match.groupValues[7],
            "gate_component" to match.groupValues[8],
            "gate_task_id" to match.groupValues[9],
            "proof_sha256" to match.groupValues[10]
        )
    }

    /**
     * Closure374: the actual credential type of [userId] from the read-only lock-settings report, never a verify
     * command (which authenticates). Exactly one "User N" block and exactly one CredentialType line are required.
     */
    private fun credentialType(lockSettingsDump: String, userId: Int): String {
        val blocks = Regex("""(?ms)^  User $userId\n(.*?)(?=^  User \d+\n|^Keys in namespace:)""").findAll(lockSettingsDump).toList()
        assertEquals("prerequisite: exactly one lock-settings block for u$userId", 1, blocks.size)
        val types = Regex("""(?m)^    CredentialType: ([A-Z_]+)$""").findAll(blocks.single().groupValues[1])
            .map { it.groupValues[1] }.toList()
        assertEquals("prerequisite: exactly one credential type for u$userId", 1, types.size)
        return types.single()
    }

    /** The owned profile's actual credential type is [ownedExpected] and the parent's is NONE, from one report. */
    private fun verifyCredentialTypes(ownedExpected: String, moment: String) {
        val dump = shell("dumpsys lock_settings")
        assertEquals("owned profile u$ownedLockedProfileId credential must be $ownedExpected $moment",
            ownedExpected, credentialType(dump, ownedLockedProfileId))
        assertEquals("parent u$myUserId credential must remain NONE $moment", "NONE", credentialType(dump, myUserId))
    }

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

    private fun verifyProfileRunningState(expectedProfileId: Int, expectedOwnerId: Int, expectedProfileState: String = "RUNNING_LOCKED") {
        val dumpUser = shell("dumpsys user")
        val parsedStates = parseStartedUsersStateFromDumpsysUser(dumpUser)
        assertEquals(
            "prerequisite: started users must contain exactly expected Owner $expectedOwnerId and profile $expectedProfileId",
            setOf(expectedOwnerId, expectedProfileId),
            parsedStates.keys
        )
        assertEquals("prerequisite: Owner $expectedOwnerId must be RUNNING_UNLOCKED", "RUNNING_UNLOCKED", parsedStates[expectedOwnerId])
        assertEquals("prerequisite: owned profile $expectedProfileId must be $expectedProfileState", expectedProfileState, parsedStates[expectedProfileId])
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
                    throw AssertionError("no ActivityRecord must exist for package $expectedPkg in profile u$userId, but found: ${line.trim()}")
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
            val filename = "closure371-locked-target-$attemptTag-${UUID.randomUUID()}.log"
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

    private fun assertOwnership(originalActivity: MainActivity, originalTask: Int) {
        val currentActivity = ui.activity
        assertTrue("same activity", originalActivity === currentActivity)
        assertEquals("same task", originalTask, currentActivity.taskId)
        assertEquals("RESUMED state", Lifecycle.State.RESUMED, ui.activity.lifecycle.currentState)
        assertTrue("window/input ownership", currentActivity.hasWindowFocus())
    }

    private fun returnToGoldenAge(originalActivity: MainActivity, originalTask: Int) {
        shell("input keyevent KEYCODE_BACK")
        ui.waitUntil(15_000) {
            ui.activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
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

    @Before
    fun setup() {
        val isEmulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
        assertTrue("prerequisite: locked managed profile qualification requires emulator hardware (ranchu/goldfish)", isEmulator)

        val args = InstrumentationRegistry.getArguments()
        val optIn = args.getString("goldenageLockedTargetFixture")
        assertTrue(
            "prerequisite: execution requires goldenageLockedTargetFixture=closure371-root-authorized",
            optIn == "closure371-root-authorized"
        )

        val profileIdStr = args.getString("goldenageOwnedProfileId")
        assertTrue(
            "prerequisite: goldenageOwnedProfileId must be non-null and decimal positive",
            profileIdStr != null && Regex("^[1-9][0-9]*$").matches(profileIdStr)
        )
        ownedLockedProfileId = profileIdStr!!.toInt()
        assertTrue("prerequisite: goldenageOwnedProfileId must be positive", ownedLockedProfileId > 0)

        myUser = Process.myUserHandle()
        myUserId = myUser.hashCode()
        assertTrue(
            "prerequisite: owned profile ID must be different from Process.myUserHandle ($myUserId vs $ownedLockedProfileId)",
            ownedLockedProfileId != myUserId
        )

        val expectedBootIdArg = args.getString("goldenageLockedTargetBootId")
        val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        assertTrue(
            "prerequisite: goldenageLockedTargetBootId must be valid UUID",
            expectedBootIdArg != null && uuidRegex.matches(expectedBootIdArg)
        )
        expectedBootId = expectedBootIdArg!!

        val actualBootId = shell("cat /proc/sys/kernel/random/boot_id").trim()
        assertTrue("prerequisite: actual boot ID must be valid UUID", uuidRegex.matches(actualBootId))
        assertEquals("prerequisite: actual boot ID must match goldenageLockedTargetBootId", expectedBootId, actualBootId)

        val phaseTokenArg = args.getString("goldenagePhaseToken")
        assertTrue(
            "prerequisite: goldenagePhaseToken must be valid UUID",
            phaseTokenArg != null && uuidRegex.matches(phaseTokenArg)
        )
        phaseToken = phaseTokenArg!!

        verifyFixtureApk(APK_PATH, EXPECTED_FIXTURE_SHA)

        val users = context.getSystemService(UserManager::class.java)!!
        val profiles = users.userProfiles
        assertTrue("prerequisite: userProfiles must not be null and contain at least 2 profiles", profiles != null && profiles.size >= 2)
        assertTrue("prerequisite: myUser must be in userProfiles", profiles.contains(myUser))

        val resolvedOwnedUser = profiles.firstOrNull { it.hashCode() == ownedLockedProfileId || it.toString() == "UserHandle{$ownedLockedProfileId}" }
        assertTrue("prerequisite: owned profile UserHandle ($ownedLockedProfileId) must be present in userProfiles", resolvedOwnedUser != null)
        ownedLockedUser = resolvedOwnedUser!!

        assertTrue("prerequisite: myUser must be unlocked", users.isUserUnlocked(myUser))
        
        // Before starting test, BOTH users must actually be unlocked.
        assertTrue("prerequisite: owned profile must be unlocked initially", users.isUserUnlocked(ownedLockedUser))
        verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_UNLOCKED")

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

    private fun writeRequestAndWait(phase: String): Map<String, String> {
        assertTrue("prerequisite: known phase $phase", phase in setOf("LOCK", "GATE_PROOF", "RELOCK", "UNLOCK"))
        val actualBootId = shell("cat /proc/sys/kernel/random/boot_id").trim()
        assertEquals("prerequisite: actual boot ID must still match expected before phase $phase", expectedBootId, actualBootId)

        val cacheDir = context.cacheDir.canonicalFile
        assertEquals("cacheDir must remain inside this app data root",
            File(context.dataDir.canonicalFile, "cache").path, cacheDir.path)
        val commDir = File(cacheDir, "closure371-$phaseToken")
        assertTrue("commDir canonical escape", commDir.canonicalPath == commDir.absolutePath)
        
        if (phase == "LOCK") {
            assertTrue("prerequisite: directory must be newly created", !commDir.exists())
            assertTrue("prerequisite: directory creation must succeed", commDir.mkdir())
        } else {
            assertTrue("prerequisite: directory must exist", commDir.exists() && commDir.isDirectory)
        }

        val reqFile = File(commDir, "request.json")
        val reqTmp = File(commDir, "request.tmp")

        val reqJson = """{
            "schema": 1,
            "job_id": "closure371-gemini-locked-target",
            "phase_token": "$phaseToken",
            "boot_id": "$expectedBootId",
            "profile_id": $ownedLockedProfileId,
            "phase": "$phase"
        }""".trimIndent()
        
        assertTrue("temp write must succeed", !reqTmp.exists())
        reqTmp.writeText(reqJson)
        val reqWritten = reqTmp.exists() && reqTmp.length() > 0
        assertTrue("temp write verified", reqWritten)
        assertTrue("atomic rename must succeed", reqTmp.renameTo(reqFile))

        val start = SystemClock.elapsedRealtime()
        val respFile = File(commDir, "response.json")
        var responded = false
        var response: Map<String, String> = emptyMap()
        while (SystemClock.elapsedRealtime() - start < 90_000) {
            if (respFile.exists()) {
                val respStr = readBoundedString(respFile, 4096)
                // LOCK/UNLOCK keep the original grammar exactly; RELOCK and GATE_PROOF have their own fixed grammars.
                val map = when (phase) {
                    "GATE_PROOF" -> parseGateProofResponseJson(respStr)
                    "RELOCK" -> parseRelockResponseJson(respStr)
                    else -> parseResponseJson(respStr)
                }

                assertEquals("schema mismatch", "1", map["schema"])
                assertEquals("job_id mismatch", "closure371-gemini-locked-target", map["job_id"])
                assertEquals("phase_token mismatch", phaseToken, map["phase_token"])
                assertEquals("boot_id mismatch", expectedBootId, map["boot_id"])
                assertEquals("profile_id mismatch", ownedLockedProfileId.toString(), map["profile_id"])
                assertEquals("phase mismatch", phase, map["phase"])
                assertEquals("status mismatch", "APPLIED", map["status"])

                response = map
                responded = true
                break
            }
            Thread.sleep(200)
        }
        assertTrue("prerequisite: Root response not received in 90s for phase $phase", responded)
        assertTrue("request cleanup must succeed", reqFile.delete())
        assertTrue("response cleanup must succeed", respFile.delete())
        return response
    }

    @Test
    fun appsLockedTargetRefusesDispatchAndExplicitUnlockedTargetLaunches() {
        val users = context.getSystemService(UserManager::class.java)!!
        val launcherApps = context.getSystemService(LauncherApps::class.java)!!
        val activity = ui.activity
        val task = activity.taskId

        // Positively retain exact managed-profile fixture AppEntry.
        val (expectedApps, _) = independentlyEnumerateApps(users, launcherApps)
        val lockedEntries = expectedApps.filter { it.component == FIXTURE_COMPONENT && it.user == ownedLockedUser }
        assertEquals("managed-profile fixture must be exactly 1 in inventory", 1, lockedEntries.size)
        val retainedEntry = lockedEntries.single()

        // Request LOCK phase and wait for response.
        writeRequestAndWait("LOCK")

        // Independently require anchored RUNNING_LOCKED and UserManager false.
        verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_LOCKED")
        assertFalse("UserManager must report locked", users.isUserUnlocked(ownedLockedUser))

        // No prior fixture Activity either user
        assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)
        assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, ownedLockedProfileId)

        // Call normal InstalledApps.open once on retained AppEntry.
        val installedApps = InstalledApps(context)
        val openResult = installedApps.open(retainedEntry)

        // Record actual Boolean into observed.json (bounded, do not encode as PASS)
        val cacheDir = context.cacheDir
        val commDir = File(cacheDir, "closure371-$phaseToken")
        val obsTmp = File(commDir, "observed.tmp")
        val obsFile = File(commDir, "observed.json")
        val obsJson = """{
            "schema": 1,
            "job_id": "closure371-gemini-locked-target",
            "phase_token": "$phaseToken",
            "boot_id": "$expectedBootId",
            "profile_id": $ownedLockedProfileId,
            "open_result": $openResult
        }""".trimIndent()
        
        assertTrue("prerequisite: observed.tmp must not exist before write", !obsTmp.exists())
        obsTmp.writeText(obsJson)
        val obsWritten = obsTmp.exists() && obsTmp.length() > 0 && obsTmp.length() <= 4096
        assertTrue("observed temp write verified and bounded", obsWritten)
        assertTrue("observed atomic rename must succeed", obsTmp.renameTo(obsFile))

        if (!openResult) {
            // False requires no fixture activity in either user
            Thread.sleep(3000)
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, ownedLockedProfileId)
        } else {
            // True means accepted dispatch only: requires no fixture running. Closure374: the exact parent-user
            // ConfirmLockPassword screen is only a precondition; its credential target is proven by Root's fresh
            // GATE_PROOF effect together with this test's own independent observations, never by the screen alone.
            val gateClass = "com.android.settings.password.ConfirmLockPassword"
            val gateComponent = "com.android.settings/$gateClass"
            var gateTask = -1
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                val activitiesDump = shell("dumpsys activity activities")
                val windowDump = shell("dumpsys window")
                val (resumedList, resumedMalformed) = parseResumedRecords(activitiesDump)
                val (focusList, focusMalformed) = parseFocusRecords(windowDump)

                if (!resumedMalformed && !focusMalformed && resumedList != null && focusList != null) {
                    val matchingResumed = resumedList.filter {
                        it.userId == myUserId &&
                        it.packageName == "com.android.settings" &&
                        it.className == gateClass &&
                        it.taskId > 0
                    }
                    val matchingFocus = focusList.filter {
                        it.userId == myUserId &&
                        it.packageName == "com.android.settings" &&
                        it.className == gateClass
                    }
                    if (resumedList.size == 1 && matchingResumed.size == 1 && focusList.size == 1 && matchingFocus.size == 1) {
                        gateTask = matchingResumed.single().taskId
                        break
                    }
                }
                Thread.sleep(200)
            }
            assertTrue("credential gate precondition: exactly one resumed and focused parent-user $gateComponent", gateTask > 0)
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, ownedLockedProfileId)
            verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_LOCKED")
            assertFalse("owned profile must still be locked before GATE_PROOF", users.isUserUnlocked(ownedLockedUser))
            assertTrue("parent must be unlocked before GATE_PROOF", users.isUserUnlocked(myUser))
            verifyCredentialTypes("PIN", "before GATE_PROOF")

            // Root's single normal authentication of exactly that gate, bound to this run; refused before RELOCK on any
            // wrong target, user, component, task or malformed/stale frame.
            val proof = writeRequestAndWait("GATE_PROOF")
            assertEquals("GATE_PROOF target_user must be the owned profile", ownedLockedProfileId.toString(), proof["target_user"])
            assertEquals("GATE_PROOF process_user must be the parent user", myUserId.toString(), proof["process_user"])
            assertEquals("GATE_PROOF gate_component must be exact", gateComponent, proof["gate_component"])
            assertEquals("GATE_PROOF gate_task_id must be the gate task observed here", gateTask.toString(), proof["gate_task_id"])
            assertTrue("GATE_PROOF proof_sha256 must be 64 lowercase hex digits",
                Regex("^[0-9a-f]{64}$").matches(proof["proof_sha256"].orEmpty()))

            // Independent actual state after that authentication: the response never substitutes for these.
            ui.waitUntil(15_000) {
                ui.activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                ui.activity.hasWindowFocus()
            }
            assertOwnership(activity, task)
            assertTrue("owned profile must be unlocked by the gate's authentication", users.isUserUnlocked(ownedLockedUser))
            verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_UNLOCKED")
            assertTrue("parent must remain unlocked after GATE_PROOF", users.isUserUnlocked(myUser))
            verifyCredentialTypes("PIN", "after GATE_PROOF")
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)

            // RELOCK: the same owned profile stopped and started again without authentication.
            writeRequestAndWait("RELOCK")
            verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_LOCKED")
            assertFalse("owned profile must be locked again after RELOCK", users.isUserUnlocked(ownedLockedUser))
            assertTrue("parent must remain unlocked after RELOCK", users.isUserUnlocked(myUser))
            verifyCredentialTypes("PIN", "after RELOCK")
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)
            assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, ownedLockedProfileId)
        }

        // Request UNLOCK phase and wait for response.
        writeRequestAndWait("UNLOCK")

        // Prove same profile unlocked and no auto fixture launch either user
        assertTrue("UserManager must report unlocked after UNLOCK", users.isUserUnlocked(ownedLockedUser))
        verifyProfileRunningState(ownedLockedProfileId, myUserId, "RUNNING_UNLOCKED")

        Thread.sleep(3000)
        assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, myUserId)
        assertNoActivityRecordForUser(shell("dumpsys activity activities"), FIXTURE_PKG, ownedLockedProfileId)

        // After UNLOCK re-read actual current inventory and retain only the current exact fixture component/owned-user entry
        val (newExpectedApps, _) = independentlyEnumerateApps(users, launcherApps)
        val newLockedEntries = newExpectedApps.filter { it.component == FIXTURE_COMPONENT && it.user == ownedLockedUser }
        assertEquals("managed-profile fixture must be exactly 1 in inventory after UNLOCK", 1, newLockedEntries.size)
        val newRetainedEntry = newLockedEntries.single()

        // Refresh via actual Apps control if needed
        openApps()

        val management = AppManagement(context)
        val badgedLockedLabel = management.label(newRetainedEntry)
        assertTrue("badged locked label must be non-null and not blank", !badgedLockedLabel.isNullOrBlank())

        val lockedTileMatcher = hasContentDescription(context.getString(R.string.apps_open, badgedLockedLabel))
        
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(lockedTileMatcher)
        ui.waitUntil(15_000) { ui.onAllNodes(lockedTileMatcher).fetchSemanticsNodes().size == 1 }
        
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(lockedTileMatcher)
        ui.onNode(lockedTileMatcher).performTouchInput { click() }

        // Prove exact resumed component/user/task/current window, natural GoldenAge departure
        ui.waitUntil(15_000) {
            ui.activity.lifecycle.currentState != Lifecycle.State.RESUMED && !ui.activity.hasWindowFocus()
        }
        verifyResumedAndFocusedFixture("locked-target-unlocked", FIXTURE_PKG, FIXTURE_ACTIVITY, ownedLockedProfileId, myUserId)

        // Same Activity/task return through Back
        returnToGoldenAge(activity, task)
    }
}
