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
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.view.KeyEvent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppsPage
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.InstalledApps
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure383 (baselines 244, 303, 380, 383; INV-01/09/19/20/21/23/88/89/90/127/191/321/372): Android's own ordinary
 * refusal of a LauncherApps callback registration, through public APIs only. A fresh package context for the
 * instrumentation package (Context.createPackageContext, flags 0) yields a genuine LauncherApps bound to that package,
 * while every Binder call still comes from GoldenAge's own UID; Android's service checks that package against the caller
 * and refuses registration with SecurityException. A separate fresh probe must positively observe that refusal first,
 * and unregisters only its own callback. The product's service is never probe-registered: a failed registration leaves
 * its callback recorded locally and would mask the product's own first refusal. Each probe and product use a fresh
 * context and service. Only LAUNCHER_APPS_SERVICE is answered by the wrapper; everything else is the Activity's.
 * Expected words are written out here, never read from the app's resources; Android's inventory is read directly. This
 * qualifies the ordinary registration refusal only, never unregister refusal, cancellation or fatal errors, partial or
 * failed-refresh rendering, voice, SD or the whole shipped shell. Root opts in on an isolated emulator.
 */
@RunWith(AndroidJUnit4::class)
class AppsRegistrationRefusalTest {
    companion object {
        private const val OPT_IN_ARG = "goldenageAppsRegistrationRefusal"
        private const val OPT_IN = "closure383-root-owned"
        private const val LIVE_UNAVAILABLE = "New and removed apps won't appear by themselves. Choose Refresh to update."
        private const val UNAVAILABLE = "Android didn't share your apps just now. Choose Refresh to try again."
        private const val NONE_TO_SHOW = "No apps to show."
        private const val NONE_READABLE = "No apps could be listed just now."
        private const val PARTIAL = "Some apps may be missing: Android didn't share every profile just now."
        private const val REFRESH_FAILED = "Couldn't refresh. Showing your apps as they were."
        private const val REFRESH = "Refresh"
        private const val ENGLISH = "en"
        private const val MAX_PRESSES = 40
        /** Bounded observations: samples of the page, [SAMPLE_MS] apart. */
        private const val SAMPLES = 10
        private const val SAMPLE_MS = 100L
        /** No control holds focus. */
        private const val NONE = -1
        private val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }

    /**
     * The Activity, except that LauncherApps is exactly [launcher], the genuine service of a foreign package context.
     * It is its own application context, so the page's readers, which keep the application context, see that service;
     * resources, UserManager and every other lookup are the Activity's own.
     */
    private class ForeignLauncherContext(base: Context, private val launcher: LauncherApps) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? =
            if (name == Context.LAUNCHER_APPS_SERVICE) launcher else super.getSystemService(name)
    }

    /** One fresh foreign package context and its own LauncherApps, never registered before. */
    private class Foreign(val context: Context, val launcher: LauncherApps)

    /** An app as Android lists it: name, exact activity and profile. */
    private data class Native(val label: String, val component: ComponentName, val user: UserHandle)

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val testPackage = instrumentation.context.packageName
    private val refresh = hasText(REFRESH) and hasClickAction()
    private val numbers = NumberFormat.getIntegerInstance()
    private val used = mutableListOf<Foreign>()
    private lateinit var myUser: UserHandle

    @Before fun prerequisites() {
        assertEquals("prerequisite: execution requires $OPT_IN_ARG=$OPT_IN", OPT_IN,
            InstrumentationRegistry.getArguments().getString(OPT_IN_ARG))
        assertTrue("prerequisite: isolated emulator hardware (ranchu/goldfish)",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        var language: String? = null
        ui.activityRule.scenario.onActivity { language = it.resources.configuration.locales[0].language }
        assertEquals("prerequisite: the activity's locale is English", ENGLISH, language)

        myUser = Process.myUserHandle()
        val targetUid = target.applicationInfo.uid
        val testUid = instrumentation.context.applicationInfo.uid
        assertEquals("prerequisite: this process runs as GoldenAge's own UID", targetUid, Process.myUid())
        assertTrue("prerequisite: the instrumentation package differs from GoldenAge's",
            testPackage != target.packageName)
        assertTrue("prerequisite: the instrumentation package has its own UID ($testUid vs $targetUid)", testUid != targetUid)
        val users = checkNotNull(target.getSystemService(UserManager::class.java)) { "prerequisite: UserManager" }
        assertEquals("prerequisite: Android shows GoldenAge only the current user's profile", listOf(myUser), users.userProfiles)
    }

    @After fun detach() {
        chrome.restoreTouchMode()
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
    }

    /**
     * A fresh public package context for the instrumentation package and its own genuine LauncherApps: a new object,
     * distinct from every context and service this test used before, bound to the foreign package with its foreign UID.
     */
    private fun fresh(): Foreign {
        val context = target.createPackageContext(testPackage, 0)
        assertNotNull("prerequisite: a package context for $testPackage", context)
        assertEquals("prerequisite: the fresh context names the instrumentation package", testPackage, context.packageName)
        assertEquals("prerequisite: the fresh context's package has the instrumentation UID",
            instrumentation.context.applicationInfo.uid, context.applicationInfo.uid)
        val launcher = context.getSystemService(LauncherApps::class.java)
        assertNotNull("prerequisite: the fresh context has LauncherApps", launcher)
        assertNotSame("prerequisite: not GoldenAge's own LauncherApps", target.getSystemService(LauncherApps::class.java),
            launcher)
        for (earlier in used) {
            assertNotSame("prerequisite: a fresh package context", earlier.context, context)
            assertNotSame("prerequisite: a fresh LauncherApps never registered before", earlier.launcher, launcher)
        }
        return Foreign(context, launcher!!).also { used += it }
    }

    /**
     * The independent probe, on its own fresh service: a public registerCallback with the main-looper Handler must be
     * refused by Android with SecurityException. Only the probe's own callback is unregistered, in finally.
     */
    private fun probeRefusal() {
        val probe = fresh()
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) = Unit
            override fun onPackageAdded(packageName: String?, user: UserHandle?) = Unit
            override fun onPackageChanged(packageName: String?, user: UserHandle?) = Unit
            override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = Unit
            override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = Unit
        }
        var refusal: Throwable? = null
        try {
            probe.launcher.registerCallback(callback, Handler(Looper.getMainLooper()))
        } catch (refused: SecurityException) {
            refusal = refused
        } finally {
            probe.launcher.unregisterCallback(callback)
        }
        assertTrue("prerequisite: Android refuses the foreign-package registration with SecurityException",
            refusal is SecurityException)
    }

    /** Android's own current-user list from [launcher], as the page should show it: not GoldenAge, named, one per target. */
    private fun native(launcher: LauncherApps): List<Native> {
        val activities = launcher.getActivityList(null, myUser)
        assertNotNull("prerequisite: Android lists the current user's activities through this service", activities)
        val apps = activities!!.map { Native(it.label.toString(), it.componentName, it.user) }
            .filter { it.component.packageName != target.packageName && it.label.isNotBlank() }
            .distinctBy { it.component to it.user }
        assertTrue("prerequisite: Android's readable current-user list is nonempty", apps.isNotEmpty())
        assertTrue("prerequisite: every listed app is the current user's", apps.all { it.user == myUser })
        return apps
    }

    /** The wrapper over the Activity for [product], with its delegation positively checked. */
    private fun wrapper(product: Foreign): ForeignLauncherContext {
        val activity = ui.activity
        val wrapped = ForeignLauncherContext(activity, product.launcher)
        assertSame("prerequisite: the wrapper is its own application context", wrapped, wrapped.applicationContext)
        assertSame("prerequisite: the wrapper gives exactly the product's genuine LauncherApps", product.launcher,
            wrapped.applicationContext.getSystemService(LauncherApps::class.java))
        val users = activity.getSystemService(UserManager::class.java)
        assertNotNull("prerequisite: the Activity has UserManager", users)
        assertSame("prerequisite: UserManager is the Activity's own, delegated", users,
            wrapped.applicationContext.getSystemService(UserManager::class.java))
        assertSame("prerequisite: resources are the Activity's own, delegated", activity.resources, wrapped.resources)
        return wrapped
    }

    /**
     * (1) The adapter: with Android's ordinary registration refusal on the product's own fresh service, InstalledApps.watch
     * returns null and never runs its change callback, while the product's read stays complete and exactly Android's
     * readable current-user list (label, activity, profile). No retry, dispatch or mutation follows.
     */
    @Test fun ordinaryRegistrationRefusalLeavesNoWatchAndTheExactReadableList() {
        probeRefusal()
        val product = fresh()
        val expected = native(product.launcher)
        val installed = InstalledApps(wrapper(product))

        var changes = 0
        var stop: (() -> Unit)? = null
        instrumentation.runOnMainSync { stop = installed.watch { changes++ } }
        assertNull("Android's refusal leaves no watch", stop)
        repeat(SAMPLES) {
            Thread.sleep(SAMPLE_MS)
            instrumentation.waitForIdleSync()
        }
        assertEquals("the change callback never ran", 0, changes)

        val read = installed.read()
        assertTrue("the product read is complete (was $read)", read is AppsRead.Complete)
        val apps = (read as AppsRead.Complete).apps
        assertEquals("the product lists each of Android's apps once", expected.size, apps.size)
        assertEquals("the product lists exactly Android's readable current-user apps", expected.toSet(),
            apps.map { Native(it.label, it.component, it.user) }.toSet())
    }

    /**
     * (2) The real AppsPage on the product's fresh service: it says new and removed apps won't appear by themselves, never
     * an unavailable, empty, partial or failed-refresh message, counts exactly Android's apps and shows a verified tile.
     * Refresh is reached by real D-pad keys (at most 40) and pressed with Centre once semantics report it focused; the
     * same Activity, task, input, warning, count and tiles remain, and detaching the page does not crash.
     */
    @Test fun registrationRefusalKeepsAWarnedUsableListAndDpadRefresh() {
        probeRefusal()
        val product = fresh()
        val expected = native(product.launcher)
        val context = wrapper(product)
        val count = "${numbers.format(expected.size.toLong())} ${if (expected.size == 1) "app" else "apps"} · A to Z · " +
            "new apps appear here"

        ui.runOnUiThread { ui.activity.setContent {
            // The shell's primary-action requester, as FoundationShell provides it to every page.
            CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides ui.activity,
                LocalPrimary provides remember { FocusRequester() }) {
                AppsPage(theme)
            }
        } }
        chrome.await("the page warns that live updates are off and counts Android's ${expected.size} apps") {
            shown(LIVE_UNAVAILABLE) == 1 && shown(count) == 1
        }
        chrome.await("a tile for one of Android's own apps is shown") { verifiedTiles(expected) > 0 }
        assertUsable(expected, count, "on the first read")
        val disabled = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
        assertEquals("one enabled Refresh is offered", 1, ui.onAllNodes(refresh and !disabled).fetchSemanticsNodes().size)

        val original = activityIdentity()
        chrome.keyboardMode()
        traverseTo(refresh, REFRESH)
        assertTrue("prerequisite: Refresh holds focus immediately before Centre", reached(refresh))
        assertTrue("prerequisite: the activity's window has focus before Centre", windowFocused())
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)

        repeat(SAMPLES) { sample ->
            Thread.sleep(SAMPLE_MS)
            ui.waitForIdle()
            assertUsable(expected, count, "after Centre on Refresh (sample $sample)")
            assertEquals("the same Activity and task (sample $sample)", original, activityIdentity())
            assertTrue("the same Activity is resumed and focused (sample $sample)", chrome.resumed() && windowFocused())
        }
        assertEquals("Android's readable list is unchanged after Refresh", expected.toSet(), native(product.launcher).toSet())

        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        assertEquals("the page's composition is detached", 0, shown(LIVE_UNAVAILABLE))
        assertEquals("no replacement activity or task after disposal", original, activityIdentity())
        assertTrue("the same Activity is still resumed after disposal", chrome.resumed())
    }

    private fun count(matcher: SemanticsMatcher) = ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun shown(text: String) = count(hasText(text))
    private fun verifiedTiles(expected: List<Native>) =
        expected.map { it.label }.distinct().sumOf { ui.onAllNodes(hasContentDescription("Open $it") and hasClickAction())
            .fetchSemanticsNodes().size }

    /** The warned list: the live-update warning and exact count once, a verified tile, no failure or empty message. */
    private fun assertUsable(expected: List<Native>, count: String, moment: String) {
        assertEquals("the live-update warning is shown once $moment", 1, shown(LIVE_UNAVAILABLE))
        assertEquals("the exact count of Android's apps is shown once $moment", 1, shown(count))
        assertEquals("one app grid $moment", 1, ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size)
        assertTrue("a tile for one of Android's own apps is shown $moment", verifiedTiles(expected) > 0)
        for (wrong in listOf(UNAVAILABLE, NONE_TO_SHOW, NONE_READABLE, PARTIAL, REFRESH_FAILED)) {
            assertEquals("never '$wrong' $moment", 0, shown(wrong))
        }
    }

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
