/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.LauncherApps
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
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.AppsPage
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure380 (baselines 244, 303, 380; INV-01/09/19/20/21/23/88/89/90/127/191/321/372): the real [AppsPage] composed into
 * the test activity with the activity's own result-registry owner, the bundled theme and a local [ContextWrapper] that
 * answers null for exactly one public system-service lookup (LauncherApps, then UserManager) and delegates every other
 * lookup and resource to the real activity. The page must say Android's apps are unavailable, never that there are none.
 * Replacing the activity's content qualifies this component's wiring only, never the shipped whole MainActivity tree,
 * callback exception refusal, partial or failed-refresh retention, voice or SD behaviour. Expected English words are
 * written out here, never read from the app's resources. Refresh is reached by real Android D-pad keys (bounded
 * exploration of the real focus graph, as LibraryLargeBrowserWiringTest does) and pressed with Centre once semantics
 * report it focused; nothing is clicked semantically and no focus is requested. Y, settings, App sources, Home and app
 * tiles are never pressed. The composition is detached after each case.
 */
@RunWith(AndroidJUnit4::class)
class AppsUnavailableUiTest {
    companion object {
        private const val UNAVAILABLE = "Android didn't share your apps just now. Choose Refresh to try again."
        private const val LIVE_UNAVAILABLE = "New and removed apps won't appear by themselves. Choose Refresh to update."
        private const val NONE_TO_SHOW = "No apps to show."
        private const val REFRESH = "Refresh"
        private const val ENGLISH = "en"
        private const val MAX_PRESSES = 40
        /** Bounded observation after Centre: samples of the page, [SAMPLE_MS] apart. */
        private const val SAMPLES = 10
        private const val SAMPLE_MS = 100L
        /** No control holds focus. */
        private const val NONE = -1
        private val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }

    /**
     * The activity, except that [missing] (a [Context] service name) is absent: Android's own public lookup by class
     * resolves through [getSystemService] by name, so both routes answer null for it. It is its own application context,
     * so the page's readers, which keep the application context, see the same absence. Everything else is the activity's.
     */
    private class MissingServiceContext(base: Context, private val missing: String) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = if (name == missing) null else super.getSystemService(name)
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val refresh = hasText(REFRESH) and hasClickAction()

    @After fun detach() {
        chrome.restoreTouchMode()
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
    }

    /** The real page in the test activity with [context] as its context, the activity's result registry and the theme. */
    private fun show(context: Context) {
        ui.runOnUiThread { ui.activity.setContent {
            // The shell's primary-action requester, as FoundationShell provides it to every page.
            CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides ui.activity,
                LocalPrimary provides remember { FocusRequester() }) {
                AppsPage(theme)
            }
        } }
    }

    /** The test's words are English: the device's configured locale for the activity, checked, never assumed. */
    private fun assertEnglish() {
        var language: String? = null
        ui.activityRule.scenario.onActivity { language = it.resources.configuration.locales[0].language }
        assertEquals("prerequisite: the activity's locale is English", ENGLISH, language)
    }

    private fun count(matcher: SemanticsMatcher) = ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun shown(text: String) = count(hasText(text))
    private fun tiles() = ui.onAllNodes(hasTestTag(APPS_GRID)).fetchSemanticsNodes().size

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

    /** The page says the apps are unavailable, never that there are none, and shows no app tile. */
    private fun assertUnavailable(moment: String) {
        assertEquals("the unavailable message is shown once $moment", 1, shown(UNAVAILABLE))
        assertEquals("never the successful-empty message $moment", 0, shown(NONE_TO_SHOW))
        assertEquals("no app grid or tile $moment", 0, tiles())
    }

    /**
     * (1) LauncherApps is absent: the page says Android did not share the apps and that new and removed apps will not
     * appear by themselves, never "No apps to show." and no tile. The enabled Refresh is reached by real D-pad keys and
     * pressed with Centre once it holds focus; afterwards the page stays truthful, the same activity stays in front and
     * nothing crashes. Whether the refresh read ran is not counted here.
     */
    @Test fun missingLauncherAppsSaysUnavailableAndDpadRefreshStaysTruthful() {
        assertEnglish()
        val activity = ui.activity
        val context = MissingServiceContext(activity, Context.LAUNCHER_APPS_SERVICE)
        assertSame("prerequisite: the wrapper is its own application context", context, context.applicationContext)
        assertNull("prerequisite: LauncherApps is absent through the wrapper",
            context.applicationContext.getSystemService(LauncherApps::class.java))
        assertNotNull("prerequisite: the device itself has LauncherApps", activity.getSystemService(LauncherApps::class.java))
        val users = activity.getSystemService(UserManager::class.java)
        assertNotNull("prerequisite: the device has UserManager", users)
        assertSame("prerequisite: UserManager is the activity's own, delegated",
            users, context.applicationContext.getSystemService(UserManager::class.java))

        show(context)
        chrome.await("the page reports the apps unavailable without live updates") {
            shown(UNAVAILABLE) == 1 && shown(LIVE_UNAVAILABLE) == 1
        }
        assertUnavailable("on the first read")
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
            assertUnavailable("after Centre on Refresh (sample $sample)")
            assertEquals("live-updates guidance remains after Centre (sample $sample)", 1, shown(LIVE_UNAVAILABLE))
        }
        assertEquals("no replacement activity or task after Refresh", original, activityIdentity())
        assertTrue("the same activity is resumed and focused after Refresh", chrome.resumed() && windowFocused())
    }

    /**
     * (2) UserManager is absent while the real LauncherApps stays delegated: the whole enumeration is unavailable, never
     * "No apps to show." and no tile; detaching the page then completes without a crash, with the same activity in front.
     * This is service absence, not coverage of an ordinary register or unregister refusal.
     */
    @Test fun missingUserManagerSaysUnavailableAndDisposesCleanly() {
        assertEnglish()
        val activity = ui.activity
        val context = MissingServiceContext(activity, Context.USER_SERVICE)
        assertSame("prerequisite: the wrapper is its own application context", context, context.applicationContext)
        assertNull("prerequisite: UserManager is absent through the wrapper",
            context.applicationContext.getSystemService(UserManager::class.java))
        assertNotNull("prerequisite: the device itself has UserManager", activity.getSystemService(UserManager::class.java))
        val launcher = activity.getSystemService(LauncherApps::class.java)
        assertNotNull("prerequisite: the device has LauncherApps", launcher)
        assertSame("prerequisite: LauncherApps is the activity's own, delegated",
            launcher, context.applicationContext.getSystemService(LauncherApps::class.java))

        show(context)
        chrome.await("the page reports the apps unavailable") { shown(UNAVAILABLE) == 1 }
        assertUnavailable("with UserManager absent")
        val original = activityIdentity()

        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        assertEquals("the page's composition is detached", 0, shown(UNAVAILABLE))
        assertEquals("no replacement activity or task after disposal", original, activityIdentity())
        assertTrue("the same activity is still resumed after disposal", chrome.resumed())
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
