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
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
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
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.InstalledApps
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure381 (baselines 244, 303, 381; INV-01/16/17/19/21/23/88/89/90/129/186/191/321/372): on the real shipped
 * MainActivity Apps route, one activation of the Root-owned permission-guarded fixture's tile, by pointer or by an actual
 * D-pad Centre on the focused tile, shows the useful refusal message, opens no Activity and leaves the same GoldenAge
 * Activity, task and window in front. Root installs and verifies the fixture outside this test; every prerequisite is
 * asserted here and fails closed: explicit Root opt-in, the exact installed digest by the existing bounded hash, exact
 * package/component/current user, the declared android.permission.DUMP, GoldenAge's denied permission, listed and enabled
 * state, and the English locale. Expected words are written out here, never read from the app's resources. Nothing
 * here installs, removes, changes, grants, adopts shell identity, opens Settings or changes Home; dumpsys reads are
 * read-only. One refusal condition is exercised: no dispatch-attempt count, retry absence or other platform exception
 * is inferred from it.
 */
@RunWith(AndroidJUnit4::class)
class AppsRefusedLaunchUiTest {
    companion object {
        private const val FIXTURE_PKG = "com.goldenageretro.testfixture.apps381"
        private const val FIXTURE_ACTIVITY = "com.goldenageretro.testfixture.apps381.FixtureActivity"
        private const val FIXTURE_LABEL = "GoldenAge Refused Fixture381"
        private const val REQUIRED_PERMISSION = "android.permission.DUMP"
        private const val TILE = "Open GoldenAge Refused Fixture381"
        private const val REFUSED = "GoldenAge Refused Fixture381 couldn't be opened. It may have just been removed."
        private const val APPS_TAB = "Apps"
        private const val APPS_TITLE = "Your apps"
        private const val ENGLISH = "en"
        private const val OPT_IN_ARG = "goldenageAppsRefusedFixture"
        private const val OPT_IN = "closure381-root-owned"
        private const val DIGEST_ARG = "goldenageAppsRefusedFixtureSha256"
        private const val MAX_APK_BYTES = 8L * 1024L * 1024L
        private const val WAIT_MS = 15_000L
        /** Bounded observation after the message: samples of Android's activity and window records. */
        private const val SAMPLES = 10
        private const val SAMPLE_MS = 200L
        private const val MAX_PRESSES = 40
        /** No control holds focus. */
        private const val NONE = -1
        private val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val component = ComponentName(FIXTURE_PKG, FIXTURE_ACTIVITY)
    private val tile = hasContentDescription(TILE) and hasClickAction()
    private lateinit var myUser: UserHandle
    private var myUserId = 0

    private data class ResumedRecord(val userId: Int, val packageName: String, val className: String, val taskId: Int)
    private data class FocusRecord(val userId: Int, val packageName: String, val className: String)

    @Before fun prerequisites() {
        val args = InstrumentationRegistry.getArguments()
        assertEquals("prerequisite: execution requires $OPT_IN_ARG=$OPT_IN", OPT_IN, args.getString(OPT_IN_ARG))
        val expectedSha = args.getString(DIGEST_ARG)
        assertTrue("prerequisite: $DIGEST_ARG must be 64 lowercase hex characters",
            expectedSha != null && Regex("^[0-9a-f]{64}$").matches(expectedSha))

        var language: String? = null
        ui.activityRule.scenario.onActivity { language = it.resources.configuration.locales[0].language }
        assertEquals("prerequisite: the activity's locale is English", ENGLISH, language)

        myUser = Process.myUserHandle()
        myUserId = myUser.hashCode()
        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(FIXTURE_PKG, 0)
        assertEquals("prerequisite: fixture label", FIXTURE_LABEL, pm.getApplicationLabel(appInfo).toString())
        assertTrue("prerequisite: fixture is a single installed APK", appInfo.splitSourceDirs.isNullOrEmpty())
        verifyInstalledApk(checkNotNull(appInfo.sourceDir) { "prerequisite: fixture sourceDir" }, checkNotNull(expectedSha))

        val activityInfo = pm.getActivityInfo(component, 0)
        assertEquals("prerequisite: exact fixture activity", FIXTURE_ACTIVITY, activityInfo.name)
        assertTrue("prerequisite: fixture activity is exported", activityInfo.exported)
        assertTrue("prerequisite: fixture activity is enabled in its manifest", activityInfo.isEnabled)
        assertEquals("prerequisite: fixture activity declares the required permission", REQUIRED_PERMISSION,
            activityInfo.permission)
        assertEquals("prerequisite: GoldenAge lacks $REQUIRED_PERMISSION", PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(REQUIRED_PERMISSION))
        assertEquals("prerequisite: PackageManager confirms GoldenAge lacks $REQUIRED_PERMISSION",
            PackageManager.PERMISSION_DENIED, pm.checkPermission(REQUIRED_PERMISSION, context.packageName))

        val launcher = checkNotNull(context.getSystemService(LauncherApps::class.java)) { "prerequisite: LauncherApps" }
        assertTrue("prerequisite: Android reports the exact current-user target enabled",
            launcher.isActivityEnabled(component, myUser))
        val resolved = launcher.resolveActivity(Intent().setComponent(component), myUser)
        assertNotNull("prerequisite: the exact target resolves for the current user", resolved)
        assertEquals("prerequisite: resolved component", component, resolved!!.componentName)
        assertEquals("prerequisite: resolved user", myUser, resolved.user)

        val read = InstalledApps(context).read()
        val apps = when (read) {
            is AppsRead.Complete -> read.apps
            is AppsRead.Partial -> read.apps
            AppsRead.Unavailable -> null
        }
        assertNotNull("prerequisite: Android shares the app list", apps)
        val listed = apps!!.filter { it.component.packageName == FIXTURE_PKG }
        assertEquals("prerequisite: the fixture is listed exactly once", 1, listed.size)
        assertEquals("prerequisite: listed component", component, listed.single().component)
        assertEquals("prerequisite: listed for the current user", myUser, listed.single().user)
        assertEquals("prerequisite: listed label", FIXTURE_LABEL, listed.single().label)
    }

    @After fun restore() {
        chrome.restoreTouchMode()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    /** The existing bounded read/hash technique (AppsInstallUpdateTest): at most 8 MiB, streamed. */
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                total += read
                assertTrue("prerequisite: fixture exceeded 8MiB during stream read", total <= MAX_APK_BYTES)
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }

    private fun verifyInstalledApk(path: String, expectedSha256: String) {
        val file = File(path)
        assertTrue("prerequisite: installed APK exists and is readable ($path)", file.exists() && file.isFile && file.canRead())
        assertTrue("prerequisite: installed APK is nonempty ($path)", file.length() > 0L)
        assertTrue("prerequisite: installed APK is within 8MiB ($path)", file.length() <= MAX_APK_BYTES)
        assertEquals("prerequisite: installed fixture SHA-256 ($path)", expectedSha256, sha256(file))
    }

    private fun normalizeClass(pkg: String, raw: String) = if (raw.startsWith(".")) "$pkg$raw" else raw

    /** Resumed records as AppsProfileTest parses them; null when a purported record is malformed (fail closed). */
    private fun resumedRecords(dump: String): List<ResumedRecord>? {
        val inside = Regex("""^(?:mResumedActivity|topResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\s+t([0-9]+)\}$""")
        val outside = Regex("""^(?:mResumedActivity|topResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\}\s+t([0-9]+)$""")
        val records = mutableListOf<ResumedRecord>()
        for (line in dump.lines()) {
            val trimmed = line.trim()
            val purported = listOf("mResumedActivity", "topResumedActivity", "ResumedActivity")
                .any { trimmed.startsWith("$it:") || trimmed.startsWith("$it=") }
            if (!purported) continue
            val match = inside.matchEntire(trimmed) ?: outside.matchEntire(trimmed) ?: return null
            val pkg = match.groupValues[2]
            records.add(ResumedRecord(match.groupValues[1].toInt(), pkg, normalizeClass(pkg, match.groupValues[3]),
                match.groupValues[4].toInt()))
        }
        return records.distinct()
    }

    /** Focused-window records as AppsProfileTest parses them; null when a purported record is malformed. */
    private fun focusRecords(dump: String): List<FocusRecord>? {
        val focus = Regex("""^(?:mCurrentFocus|mFocusedWindow|focusedWindow)=Window\{[0-9a-fA-F]+\s+u([0-9]+)\s+([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)\}(?:\s+.*)?$""")
        val records = mutableListOf<FocusRecord>()
        for (line in dump.lines()) {
            val trimmed = line.trim()
            val purported = trimmed.startsWith("mCurrentFocus=") || trimmed.startsWith("mFocusedWindow=") ||
                trimmed.startsWith("focusedWindow=")
            if (!purported || trimmed.endsWith("=null") || trimmed.contains("=null ")) continue
            val match = focus.matchEntire(trimmed) ?: return null
            val pkg = match.groupValues[2]
            records.add(FocusRecord(match.groupValues[1].toInt(), pkg, normalizeClass(pkg, match.groupValues[3])))
        }
        return records.distinct()
    }

    /**
     * Android's own records, read-only: exactly GoldenAge's MainActivity is resumed in [task] for the current user and
     * holds the focused window, and the fixture has no Activity record at all.
     */
    private fun assertOnlyGoldenAgeInFront(task: Int, moment: String) {
        val activities = shell("dumpsys activity activities")
        val windows = shell("dumpsys window")
        val resumed = resumedRecords(activities)
        val focused = focusRecords(windows)
        assertNotNull("prerequisite: resumed Activity records are parseable $moment", resumed)
        assertNotNull("prerequisite: focused window records are parseable $moment", focused)
        val main = MainActivity::class.java.name
        assertEquals("only GoldenAge's MainActivity is resumed, in its task, for the current user $moment",
            listOf(ResumedRecord(myUserId, context.packageName, main, task)), resumed)
        assertEquals("only GoldenAge's MainActivity holds the focused window $moment",
            listOf(FocusRecord(myUserId, context.packageName, main)), focused)
        assertTrue("the fixture has no Activity record $moment",
            activities.lines().none { it.contains("ActivityRecord{") && it.contains(" $FIXTURE_PKG/") })
    }

    private fun assertOwnership(original: MainActivity, task: Int, moment: String) {
        val current = ui.activity
        assertTrue("same GoldenAge activity $moment", original === current)
        assertEquals("same task $moment", task, current.taskId)
        assertEquals("GoldenAge is resumed $moment", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        assertTrue("GoldenAge's window has input focus $moment", current.hasWindowFocus())
    }

    private fun shown(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    /** The shipped route: the header's Apps tab, then the fixture's tile brought into the grid's view. */
    private fun openAppsAtFixture() {
        val tab = hasText(APPS_TAB) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(WAIT_MS) { ui.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(tab).assertCountEquals(1)[0].performClick()
        ui.waitUntil(WAIT_MS) { shown(APPS_TITLE) > 0 }
        ui.waitUntil(WAIT_MS) { ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size == 1 }
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(tile)
        ui.waitUntil(WAIT_MS) { ui.onAllNodes(tile).fetchSemanticsNodes().size == 1 }
        assertEquals("no refusal message before activation", 0, shown(REFUSED))
    }

    /** After one activation: the refusal message, then a bounded observation that nothing else came to the front. */
    private fun assertRefused(original: MainActivity, task: Int, route: String) {
        chrome.expect("the useful refusal message after $route") { shown(REFUSED) == 1 }
        repeat(SAMPLES) { sample ->
            Thread.sleep(SAMPLE_MS)
            ui.waitForIdle()
            val moment = "after $route (sample $sample)"
            assertEquals("the refusal message stays once $moment", 1, shown(REFUSED))
            assertOwnership(original, task, moment)
            assertOnlyGoldenAgeInFront(task, moment)
        }
        assertEquals("the refused tile is still listed after $route", 1, ui.onAllNodes(tile).fetchSemanticsNodes().size)
    }

    /** (1) One pointer touch on the refused tile shows the useful message and opens nothing. */
    @Test fun pointerOnRefusedTileShowsTheUsefulMessageAndOpensNothing() {
        val original = ui.activity
        val task = original.taskId
        openAppsAtFixture()
        assertOwnership(original, task, "before the touch")
        assertOnlyGoldenAgeInFront(task, "before the touch")
        ui.onNode(tile).performTouchInput { click() }
        assertRefused(original, task, "one pointer touch")
    }

    /**
     * (2) The same tile reached by real D-pad keys (at most 40) and pressed with Centre once semantics report it focused
     * shows the useful message and opens nothing. No semantic focus request or click stands in for the controller.
     */
    @Test fun dpadCentreOnRefusedTileShowsTheUsefulMessageAndOpensNothing() {
        val original = ui.activity
        val task = original.taskId
        openAppsAtFixture()
        assertOwnership(original, task, "before D-pad input")
        assertOnlyGoldenAgeInFront(task, "before D-pad input")
        chrome.keyboardMode()
        traverseTo(tile, "the refused fixture tile")
        assertTrue("prerequisite: the refused tile holds focus immediately before Centre", reached(tile))
        assertTrue("prerequisite: GoldenAge's window has focus before Centre", original.hasWindowFocus())
        assertEquals("no refusal message before Centre", 0, shown(REFUSED))
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertRefused(original, task, "Centre on the focused tile")
    }

    private fun focused(): SemanticsNode? =
        ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }

    private fun reached(target: SemanticsMatcher) = ui.onAllNodes(target).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /**
     * Bounded exploration of the real focus graph by D-pad keys until [target] holds focus, as LibraryLargeBrowserWiringTest
     * does (its helper is private there): every press is a real Android key through the harness, each edge is recorded,
     * untried directions toward the target go first, then the recorded edges are walked to the nearest control with an
     * untried direction. Never Centre, never a semantic focus request. Fails with every edge walked.
     */
    private fun traverseTo(target: SemanticsMatcher, what: String) {
        val edges = LinkedHashMap<Pair<Int, Int>, Int>()
        val names = HashMap<Int, String>()
        var presses = 0
        fun here(): Int = focused()?.also { names[it.id] = name(it) }?.id ?: NONE
        fun press(key: Int) {
            val from = here()
            chrome.key(key); presses++
            edges[from to key] = here()
        }
        while (presses < MAX_PRESSES && !reached(target)) {
            val goal = ui.onAllNodes(target).fetchSemanticsNodes().singleOrNull()
            assertTrue("prerequisite: one $what is shown", goal != null)
            val now = here()
            val untried = towards(focused(), checkNotNull(goal)).filter { (now to it) !in edges }
            if (untried.isNotEmpty()) { press(untried.first()); continue }
            val route = routeToUntried(now, edges) ?: break
            for (key in route) {
                if (presses >= MAX_PRESSES || reached(target)) break
                press(key)
            }
        }
        val walked = edges.entries.joinToString("; ") { (edge, to) ->
            "${names[edge.first] ?: edge.first} ${KeyEvent.keyCodeToString(edge.second)} -> ${names[to] ?: to}"
        }
        assertTrue("real D-pad exploration reaches $what within $MAX_PRESSES presses ($presses used): $walked", reached(target))
    }

    private fun towards(here: SemanticsNode?, goal: SemanticsNode): List<Int> {
        if (here == null) return DIRECTIONS
        val dx = centreX(goal) - centreX(here)
        val dy = centreY(goal) - centreY(here)
        return DIRECTIONS.sortedByDescending { key ->
            when (key) {
                KeyEvent.KEYCODE_DPAD_DOWN -> dy
                KeyEvent.KEYCODE_DPAD_UP -> -dy
                KeyEvent.KEYCODE_DPAD_RIGHT -> dx
                else -> -dx
            }
        }
    }

    private fun routeToUntried(start: Int, edges: Map<Pair<Int, Int>, Int>): List<Int>? {
        val via = HashMap<Int, Pair<Int, Int>>()
        val queue = ArrayDeque(listOf(start))
        val seen = hashSetOf(start)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node != start && DIRECTIONS.any { (node to it) !in edges }) {
                val keys = ArrayDeque<Int>()
                var at = node
                while (at != start) { val (from, key) = via.getValue(at); keys.addFirst(key); at = from }
                return keys.toList()
            }
            for (key in DIRECTIONS) {
                val next = edges[node to key] ?: continue
                if (seen.add(next)) { via[next] = node to key; queue.addLast(next) }
            }
        }
        return null
    }

    private fun centreX(node: SemanticsNode) = node.positionInRoot.x + node.size.width / 2f
    private fun centreY(node: SemanticsNode) = node.positionInRoot.y + node.size.height / 2f
    private fun name(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription)
        ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })?.joinToString("/") ?: "node ${node.id}"
}
