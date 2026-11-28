/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure427: actual rotation, external return, display change and D-pad traversal on current UI.
 * Generated fixture/display overrides require explicit disposable authority; handhelds run only
 * the read-only rotation and traversal methods. Legacy tests and production remain unchanged.
 */
@RunWith(AndroidJUnit4::class)
class TemporaryFilterCurrentBoundaryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val clear = hasText("Clear") and hasClickAction()
    private val words = "zzclosure427missing"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation
    private val picker = FixturePicker(instrumentation)
    private var priorOrientation: Int? = null
    private var ownsFixture = false
    private var priorFixtureChoices: Pair<String, Map<String, Boolean>>? = null

    @After fun releaseActivityInput() {
        if (ownsFixture) {
            ui.waitUntil(240_000) { !ScanSession.running.value }
            try {
                priorFixtureChoices?.let { (root, choices) -> runBlocking {
                    val folders = LibraryFolderSelection.open(context)
                    checkNotNull(folders.subfolders(root)).forEach {
                        val original = checkNotNull(choices[it.id])
                        if (it.ticked != original) assertTrue("restore generated child choice",
                            folders.setTicked(root, it.id, original))
                    }
                    assertEquals(choices, checkNotNull(folders.subfolders(root)).associate { it.id to it.ticked })
                } }
            } finally { removeOwnedRoot() }
        }
        priorOrientation?.let { prior -> ui.activityRule.scenario.onActivity { it.requestedOrientation = prior } }
        ui.activityRule.scenario.onActivity {
            it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        chrome.restoreTouchMode()
    }

    private fun composed(read: () -> Boolean): Boolean = try { read() }
    catch (missing: IllegalStateException) {
        if (missing.message?.startsWith("No compose hierarchies found in the app") == true) false
        else throw missing
    }

    private fun ready() {
        ui.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        chrome.await("the actual Library field", millis = 90_000) {
            composed { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        }
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun filtered() {
        ready()
        assertEquals("a new activity has no saved search session", "", text())
        chrome.typeWords(words)
        chrome.await("current words and their Clear action are visible") {
            text() == words && ui.onAllNodes(clear).fetchSemanticsNodes().size == 1
        }
        chrome.key(KeyEvent.KEYCODE_BACK)
    }

    private fun kept() {
        ready()
        assertEquals("the exact current words remain", words, text())
        assertEquals("one current Clear action", 1, ui.onAllNodes(clear).fetchSemanticsNodes().size)
        assertEquals("owner397 removed the extra Show all control", 0,
            ui.onAllNodes(hasContentDescription("Show all games")).fetchSemanticsNodes().size)
    }

    private fun identity(): Pair<Int, Int> {
        var value: Pair<Int, Int>? = null
        ui.activityRule.scenario.onActivity { value = System.identityHashCode(it) to it.taskId }
        return checkNotNull(value)
    }

    private fun windowFocused() = ui.runOnUiThread { ui.activity.hasWindowFocus() }

    private fun settle(moment: String) {
        chrome.await("resumed focused window $moment") { composed { chrome.resumed() && windowFocused() } }
        ready()
        if (chrome.keyboardUp()) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("keyboard down $moment") { !chrome.keyboardUp() }
        chrome.awaitLayoutSettled(moment)
    }

    private fun orient(landscape: Boolean) {
        ui.activityRule.scenario.onActivity {
            if (priorOrientation == null) priorOrientation = it.requestedOrientation
            it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        chrome.await("actual native orientation", millis = 90_000) {
            ui.runOnUiThread { ui.activity.window.decorView.let { if (landscape) it.width > it.height else it.height > it.width } }
        }
        settle("after actual rotation")
        val size = ui.onMainRoot().fetchSemanticsNode().size
        assertTrue("Compose window follows actual rotation", if (landscape) size.width > size.height else size.height > size.width)
    }

    @Test fun typedWordsAndClearSurviveActualPortraitLandscape() {
        ready()
        orient(false)
        filtered()
        orient(true)
        kept()
        chrome.assertRevealed(chrome.field(), "retained search after actual rotation")
    }

    @Test fun realDpadTraversalReachesClearAndClearsWithoutDispatch() {
        filtered()
        val before = identity()
        val launches = runBlocking { GameLaunches.open(context) }
        val latest = runBlocking { launches.latest() }
        chrome.keyboardMode()
        traverseTo(clear, "current Clear")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("real centre activation clears current words") { text().isEmpty() }
        assertEquals("same activity/task after Clear", before, identity())
        assertEquals("Clear never dispatches a game", latest, runBlocking { launches.latest() })
        assertEquals("no game view opened", 0, ui.onAllNodes(hasText("Close") and hasClickAction()).fetchSemanticsNodes().size)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun removeOwnedRoot() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach {
            assertTrue("remove generated root only", folders.remove(it.id))
        }
    }

    private fun press(id: Int) {
        ui.onNode(hasText(context.getString(id)) and hasClickAction()).performClick()
        ui.waitForIdle()
    }

    private fun prepareFixture() {
        assertEquals("Root disposable fixture authority", "closure427-api37",
            InstrumentationRegistry.getArguments().getString("owned_fixture"))
        assertEquals("disposable hardware", "ranchu", Build.HARDWARE)
        assertEquals("reviewed API", 37, Build.VERSION.SDK_INT)
        assertTrue("no other root", runBlocking {
            LibraryFolderSelection.open(context).folders().all { it.name == ScanFixtureProvider.TITLE }
        })
        ownsFixture = true
        removeOwnedRoot()
        assertEquals("no non-fixture population", 0L, chrome.total())
        openGameFolders(ui)
        chrome.await("Add folder available") { ui.onAllNodes(hasText(context.getString(R.string.add_folder)) and hasClickAction()).fetchSemanticsNodes().size == 1 }
        picker.chooseFixtureFolder { press(R.string.add_folder) }
        chrome.await("scan available") { ui.onAllNodes(hasText(context.getString(R.string.scan_games)) and hasClickAction()).fetchSemanticsNodes().size == 1 }
        runBlocking {
            val folders = LibraryFolderSelection.open(context)
            val root = folders.folders().single { it.name == ScanFixtureProvider.TITLE }
            val children = checkNotNull(folders.subfolders(root.id))
            assertEquals(ScanFixtureProvider.FOLDERS, children.size)
            priorFixtureChoices = root.id to children.associate { it.id to it.ticked }
            children.filter { !it.ticked }.forEach { assertTrue(folders.setTicked(root.id, it.id, true)) }
        }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(R.string.scan_games)
        picker.declineIfAsked()
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        assertTrue("real successful publication", ScanSession.finished.value?.status is LibraryScanStatus.Published ||
            ScanSession.finished.value?.status is LibraryScanStatus.UpToDate)
        press(R.string.library)
        ready()
    }

    private val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
    private val all get() = hasText(context.getString(R.string.browser_all_platforms)) and hasClickAction()
    private fun platformList(): SemanticsMatcher {
        // Favorites is the one pinned row (INV-610 as amended 2026-11-05): the list is the scrollable node beside it.
        val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasParent(hasAnyChild(
            hasText(context.getString(R.string.browser_favorites_row)) and hasClickAction()))
        assertEquals("one actual platform list", 1, ui.onAllNodes(holder).fetchSemanticsNodes().size)
        return chrome.byId(ui.onNode(holder).fetchSemanticsNode().id)
    }

    private fun selectGeneratedPlatform(): String {
        val rows = runBlocking { LibraryShelf.open(context).platforms().second }
        assertEquals("one generated platform", 1, rows.size)
        val name = SearchLibrary.systemName(checkNotNull(rows.single().platformId))
        if (chrome.dropdowns() == 1) chrome.pressPlatform()
        chrome.await("actual platform panel") { ui.onAllNodes(all).fetchSemanticsNodes().size == 1 }
        val list = platformList()
        val row = hasText(name) and hasClickAction() and hasAnyAncestor(list)
        ui.onNode(list).performScrollToNode(row)
        ui.onNode(row).performClick()
        chosen(name)
        return name
    }

    private fun chosen(name: String) {
        if (chrome.dropdowns() == 1) {
            assertEquals("compact selector names the chosen platform", 1,
                ui.onAllNodes(dropdown and hasText("▾  " + name)).fetchSemanticsNodes().size)
        } else {
            val row = hasText(name) and hasClickAction() and hasAnyAncestor(platformList())
            val rowId = ui.onNode(row).fetchSemanticsNode().id
            val label = ui.onNode(hasText(name) and hasAnyAncestor(chrome.byId(rowId)), useUnmergedTree = true).fetchSemanticsNode()
            val laid = mutableListOf<TextLayoutResult>()
            ui.runOnIdle { assertTrue("actual selected label layout", label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid) == true) }
            assertEquals("one selected platform text layout", 1, laid.size)
            assertEquals("sidebar selected emphasis", 600, checkNotNull(laid.single().layoutInput.style.fontWeight).weight)
        }
    }

    private fun foreground(): String? = try { automation.rootInActiveWindow?.packageName?.toString() } catch (_: RuntimeException) { null }

    private fun externalReturns(name: String) {
        val before = identity()
        ui.activityRule.scenario.onActivity { it.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        chrome.await("Android Settings genuinely leaves GoldenAge") { foreground() == "com.android.settings" && !chrome.resumed() }
        assertTrue("system Back accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        chrome.await("same GoldenAge task returns from Settings") { foreground() == context.packageName && chrome.resumed() }
        settle("after Android Settings")
        assertEquals(before, identity()); kept(); chosen(name)
        assertTrue("Home accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        chrome.await("Home genuinely foregrounds another app") { foreground()?.let { it != context.packageName } == true && !chrome.resumed() }
        val launch = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals("no task clearing", 0, launch.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
        context.startActivity(launch)
        chrome.await("existing task brought forward") { foreground() == context.packageName && chrome.resumed() }
        settle("after Home/existing task")
        assertEquals(before, identity()); kept(); chosen(name)
    }

    private fun displaySize(): Pair<String, String?> {
        val report = shell("wm size")
        val physical = checkNotNull(Regex("Physical size: (\\d+x\\d+)").find(report)?.groupValues?.get(1))
        return physical to Regex("Override size: (\\d+x\\d+)").find(report)?.groupValues?.get(1)
    }

    private fun resize(size: String, wide: Boolean) {
        shell("wm size $size")
        chrome.await("native display shape changed", millis = 90_000) {
            ui.runOnUiThread { ui.activity.window.decorView.let { if (wide) it.width > it.height else it.height > it.width } }
        }
        settle("after display resize")
        val sizeNow = ui.onMainRoot().fetchSemanticsNode().size
        assertTrue("actual Compose display shape", if (wide) sizeNow.width > sizeNow.height else sizeNow.height > sizeNow.width)
    }

    private fun capture(name: String) {
        val directory = File(context.cacheDir, "closure427-boundary")
        assertTrue(directory.isDirectory || directory.mkdir())
        val bitmap = checkNotNull(automation.takeScreenshot())
        try { File(directory, name).outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        println("Closure427 generated-frame $name")
    }

    @Test fun ownedPlatformAndWordsSurviveSettingsHomeAndNarrowWideNarrow() {
        ready()
        prepareFixture()
        val original = displaySize()
        val (w, h) = original.first.split('x').map(String::toInt)
        val narrow = "${minOf(w, h)}x${maxOf(w, h)}"
        val wide = "${maxOf(w, h)}x${minOf(w, h)}"
        try {
            resize(narrow, false)
            val name = selectGeneratedPlatform()
            filtered()
            chosen(name)
            externalReturns(name)
            val before = ui.onMainRoot().fetchSemanticsNode().size.width
            resize(wide, true)
            assertTrue("display grew wider", ui.onMainRoot().fetchSemanticsNode().size.width > before)
            kept(); chosen(name); capture("wide.png")
            resize(narrow, false)
            assertEquals("actual narrow width restored", before, ui.onMainRoot().fetchSemanticsNode().size.width)
            kept(); chosen(name); capture("narrow.png")
        } finally {
            shell(original.second?.let { "wm size $it" } ?: "wm size reset")
            assertEquals("exact original global display", original, displaySize())
        }
    }
    private fun focused(): SemanticsNode? =
        ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }

    private fun reached(target: SemanticsMatcher) = ui.onAllNodes(target).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /**
     * Bounded exploration of the real focus graph by D-pad keys until [target] holds focus. Every press is a real
     * Android key and its edge (control, key → control) is recorded. From the focused control an untried direction is
     * pressed, those toward the target first; when every direction from it is known, the recorded edges are walked to
     * the nearest control that still has an untried direction. So no edge is pressed twice by choice, and a cycle such
     * as Pages → Platforms → Pages cannot repeat. Never Centre, never a semantic focus request. Fails with every edge.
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

    /** The four D-pad directions, those pointing most toward [goal] from [here] first (down first with no focus). */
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

    /** The recorded keys from [start] to the nearest control with a direction not yet pressed; null when none is known. */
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

    private companion object {
        const val MAX_PRESSES = 60
        /** No control holds focus. */
        const val NONE = -1
        val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }
}
