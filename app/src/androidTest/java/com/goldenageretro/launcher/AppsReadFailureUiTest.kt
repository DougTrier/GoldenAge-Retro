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
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Parcel
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.view.KeyEvent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppsNativeCalls
import com.goldenageretro.launcher.apps.AppsPage
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.InstalledApps
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure388 (baselines 244, 303, 305, 380, 388; INV-01/09/19/20/21/23/88/89/90/92/127/186/191/321/372): the real
 * [AppsPage] component over an [InstalledApps] whose profile reads carry a labelled injected failure at the baseline388
 * native-call boundary, everything else being Android itself (genuine LauncherApps/UserManager reads and registration).
 * Injected failures are test-local and never claim that Android refused a call. Composed into the test MainActivity with
 * its own result-registry owner, the bundled theme and a remembered LocalPrimary, as the accepted 380/383 tests do:
 * component wiring, not the whole shipped shell. Android's own current-user list, read directly, is the identity oracle;
 * expected words are written out here, never read from the app's resources. Refresh is reached by real D-pad keys (at
 * most 40) and pressed with Centre only once semantics report it focused; nothing is clicked semantically and no focus
 * is requested. No app is opened. Root opts in on an isolated emulator.
 */
@RunWith(AndroidJUnit4::class)
class AppsReadFailureUiTest {
    companion object {
        private const val OPT_IN_ARG = "goldenageAppsFailurePaths"
        private const val OPT_IN = "closure388-root-owned"
        private const val PARTIAL = "Some apps may be missing: Android didn't share every profile just now."
        private const val REFRESH_FAILED = "Couldn't refresh. Showing your apps as they were."
        private const val UNAVAILABLE = "Android didn't share your apps just now. Choose Refresh to try again."
        private const val NONE_TO_SHOW = "No apps to show."
        private const val NONE_READABLE = "No apps could be listed just now."
        private const val REFRESH = "Refresh"
        private const val ENGLISH = "en"
        /** A user id for the synthetic unreadable profile; checked absent from Android's own profiles first. */
        private const val SYNTHETIC_USER_ID = 9871
        private const val MAX_PRESSES = 40
        /** Bounded observations: samples of the page, [SAMPLE_MS] apart. */
        private const val SAMPLES = 10
        private const val SAMPLE_MS = 100L
        /** No control holds focus. */
        private const val NONE = -1
        private val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }

    /** An app as Android lists it: name, exact activity and profile. */
    private data class Native(val label: String, val component: ComponentName, val user: UserHandle)

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val refresh = hasText(REFRESH) and hasClickAction()
    private val numbers = NumberFormat.getIntegerInstance()
    private lateinit var myUser: UserHandle
    private lateinit var launcher: LauncherApps

    @Before fun prerequisites() {
        assertEquals("prerequisite: execution requires $OPT_IN_ARG=$OPT_IN", OPT_IN,
            InstrumentationRegistry.getArguments().getString(OPT_IN_ARG))
        assertTrue("prerequisite: isolated emulator hardware (ranchu/goldfish)",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        var language: String? = null
        ui.activityRule.scenario.onActivity { language = it.resources.configuration.locales[0].language }
        assertEquals("prerequisite: the activity's locale is English", ENGLISH, language)
        assertEquals("prerequisite: this process runs as GoldenAge's own UID", target.applicationInfo.uid, Process.myUid())
        myUser = Process.myUserHandle()
        launcher = checkNotNull(target.getSystemService(LauncherApps::class.java)) { "prerequisite: LauncherApps" }
        val users = checkNotNull(target.getSystemService(UserManager::class.java)) { "prerequisite: UserManager" }
        assertEquals("prerequisite: Android shows GoldenAge only the current user's profile", listOf(myUser), users.userProfiles)
    }

    @After fun detach() {
        chrome.restoreTouchMode()
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
    }

    /** Android's own current-user list, as the page should show it: not GoldenAge, named, one per activity and profile. */
    private fun native(): List<Native> {
        val activities = launcher.getActivityList(null, myUser)
        assertNotNull("prerequisite: Android lists the current user's activities", activities)
        val apps = activities!!.map { Native(it.label.toString(), it.componentName, it.user) }
            .filter { it.component.packageName != target.packageName && it.label.isNotBlank() }
            .distinctBy { it.component to it.user }
        assertTrue("prerequisite: Android's readable current-user list is nonempty", apps.isNotEmpty())
        return apps
    }

    /** The header's count line for [count] apps, written out. */
    private fun countLine(count: Int) =
        "${numbers.format(count.toLong())} ${if (count == 1) "app" else "apps"} · A to Z · new apps appear here"

    /** A distinct synthetic profile handle made through the public Parcel route; never created on the device. */
    private fun syntheticProfile(): UserHandle {
        val parcel = Parcel.obtain()
        val handle = try {
            parcel.writeInt(SYNTHETIC_USER_ID)
            parcel.setDataPosition(0)
            UserHandle.readFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        assertNotNull("prerequisite: a synthetic profile handle", handle)
        assertTrue("prerequisite: the synthetic profile is not the current user", handle != myUser)
        val users = checkNotNull(target.getSystemService(UserManager::class.java))
        assertTrue("prerequisite: Android shows no profile with the synthetic id", handle !in users.userProfiles)
        return handle
    }

    /** The real page in the test activity over [installed], with the activity's result registry and the theme. */
    private fun show(installed: InstalledApps) {
        ui.runOnUiThread { ui.activity.setContent {
            // The shell's primary-action requester, as FoundationShell provides it to every page.
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides ui.activity,
                LocalPrimary provides remember { FocusRequester() }) {
                AppsPage(theme, installed)
            }
        } }
    }

    private fun shown(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tile(label: String) = hasContentDescription("Open $label") and hasClickAction()
    private fun visibleTiles(expected: List<Native>) =
        expected.map { it.label }.distinct().sumOf { ui.onAllNodes(tile(it)).fetchSemanticsNodes().size }

    private fun activityIdentity(): Pair<Int, Int> {
        var value: Pair<Int, Int>? = null
        ui.activityRule.scenario.onActivity { value = System.identityHashCode(it) to it.taskId }
        return checkNotNull(value)
    }

    private fun windowFocused(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    /** Every one of Android's app names has its tile in the real grid, found by the grid's own scroll (never a click). */
    private fun assertEveryNativeTile(expected: List<Native>, moment: String) {
        for (label in expected.map { it.label }.distinct()) {
            ui.onNodeWithTag(APPS_GRID).performScrollToNode(tile(label))
            assertTrue("Android's '$label' has its tile $moment", ui.onAllNodes(tile(label)).fetchSemanticsNodes().isNotEmpty())
        }
    }

    /** The list shown with [warning] once, Android's exact count and tiles, and no other failure or empty message. */
    private fun assertShownWith(warning: String?, expected: List<Native>, moment: String) {
        val all = listOf(PARTIAL, REFRESH_FAILED, UNAVAILABLE, NONE_TO_SHOW, NONE_READABLE)
        for (text in all) assertEquals("'$text' is shown ${if (text == warning) "once" else "never"} $moment",
            if (text == warning) 1 else 0, shown(text))
        assertEquals("Android's exact count is shown once $moment", 1, shown(countLine(expected.size)))
        assertEquals("one app grid $moment", 1, ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size)
        assertTrue("a tile for one of Android's own apps is visible $moment", visibleTiles(expected) > 0)
    }

    /**
     * (1) Android's genuine current-user list plus one synthetic profile whose activity read carries an injected ordinary
     * failure: the product read is partial with exactly Android's readable apps, and the page shows the literal partial
     * warning, Android's exact count and every app's tile, with the same Activity, task and input.
     */
    @Test fun unreadableSyntheticProfileShowsThePartialWarningWithAndroidsExactReadableApps() {
        val expected = native()
        val unreadable = syntheticProfile()
        val injected = AtomicInteger()
        val calls = object : AppsNativeCalls by AppsNativeCalls.NATIVE {
            override fun profiles(users: UserManager): List<UserHandle>? =
                AppsNativeCalls.NATIVE.profiles(users)?.plus(unreadable)
            override fun activities(launcher: LauncherApps, user: UserHandle): List<LauncherActivityInfo>? {
                if (user == unreadable) {
                    injected.incrementAndGet()
                    throw IllegalStateException("injected: synthetic profile unreadable (not an Android refusal)")
                }
                return AppsNativeCalls.NATIVE.activities(launcher, user)
            }
        }

        val read = InstalledApps(target, calls).read()
        assertTrue("the product read is partial (was $read)", read is AppsRead.Partial)
        read as AppsRead.Partial
        assertEquals("exactly the synthetic profile is unread", 1, read.unreadProfiles)
        assertEquals("the product lists each of Android's readable apps once", expected.size, read.apps.size)
        assertEquals("the product lists exactly Android's readable apps", expected.toSet(),
            read.apps.map { Native(it.label, it.component, it.user) }.toSet())

        val original = activityIdentity()
        injected.set(0)
        show(InstalledApps(ui.activity, calls))
        chrome.await("the page shows the partial warning and Android's ${expected.size} apps") {
            shown(PARTIAL) == 1 && shown(countLine(expected.size)) == 1 && visibleTiles(expected) > 0
        }
        assertTrue("the page's read met the injected synthetic-profile failure", injected.get() > 0)
        assertShownWith(PARTIAL, expected, "with the synthetic profile unreadable")
        assertEveryNativeTile(expected, "with the synthetic profile unreadable")
        repeat(SAMPLES) { sample ->
            Thread.sleep(SAMPLE_MS)
            ui.waitForIdle()
            assertEquals("the partial warning stays once (sample $sample)", 1, shown(PARTIAL))
            assertEquals("Android's exact count stays (sample $sample)", 1, shown(countLine(expected.size)))
            assertEquals("the same Activity and task (sample $sample)", original, activityIdentity())
            assertTrue("the same Activity is resumed and focused (sample $sample)", chrome.resumed() && windowFocused())
        }
    }

    /**
     * (2) Android's genuine nonempty list is shown first; then the profile read carries an injected ordinary failure.
     * Refresh, reached by real D-pad keys and pressed with Centre once focused, makes a read that positively meets that
     * failure; the page says it couldn't refresh and keeps Android's exact prior apps, count and tiles, never an empty or
     * unavailable list, and opens nothing: the same Activity, task and input remain.
     */
    @Test fun failedManualRefreshKeepsAndroidsExactPriorAppsWithTheFailedRefreshWarning() {
        val expected = native()
        val failing = AtomicBoolean(false)
        val failedReads = AtomicInteger()
        val calls = object : AppsNativeCalls by AppsNativeCalls.NATIVE {
            override fun profiles(users: UserManager): List<UserHandle>? {
                if (failing.get()) {
                    failedReads.incrementAndGet()
                    throw IllegalStateException("injected: profile read refused (not an Android refusal)")
                }
                return AppsNativeCalls.NATIVE.profiles(users)
            }
        }
        show(InstalledApps(ui.activity, calls))
        chrome.await("the page shows Android's ${expected.size} apps") {
            shown(countLine(expected.size)) == 1 && visibleTiles(expected) > 0
        }
        assertShownWith(null, expected, "before the failure")
        assertEveryNativeTile(expected, "before the failure")
        val disabled = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
        assertEquals("one enabled Refresh is offered", 1, ui.onAllNodes(refresh and !disabled).fetchSemanticsNodes().size)

        val original = activityIdentity()
        chrome.keyboardMode()
        traverseTo(refresh, REFRESH)
        assertTrue("prerequisite: Refresh holds focus immediately before Centre", reached(refresh))
        assertTrue("prerequisite: the activity's window has focus before Centre", windowFocused())
        failing.set(true)
        val before = failedReads.get()
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.expect("Refresh's read met the injected failure and the page says it couldn't refresh") {
            failedReads.get() > before && shown(REFRESH_FAILED) == 1
        }

        assertShownWith(REFRESH_FAILED, expected, "after the failed Refresh")
        assertEveryNativeTile(expected, "after the failed Refresh")
        repeat(SAMPLES) { sample ->
            Thread.sleep(SAMPLE_MS)
            ui.waitForIdle()
            assertEquals("the failed-refresh warning stays once (sample $sample)", 1, shown(REFRESH_FAILED))
            assertEquals("Android's exact prior count stays (sample $sample)", 1, shown(countLine(expected.size)))
            assertEquals("never an empty or unavailable list (sample $sample)", 0,
                shown(NONE_TO_SHOW) + shown(NONE_READABLE) + shown(UNAVAILABLE))
            assertEquals("the same Activity and task (sample $sample)", original, activityIdentity())
            assertTrue("the same Activity is resumed and focused (sample $sample)", chrome.resumed() && windowFocused())
        }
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
