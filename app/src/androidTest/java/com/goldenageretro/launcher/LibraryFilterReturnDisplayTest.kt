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
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfPlatform
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 302 RETURN: the same Library session keeps its presentation filter, its filter line and Show all across an
 * actual external foreground activity, an actual Home and return of the existing task, and, on a Root-authorized
 * disposable emulator only, an actual narrow-wide-narrow display-size change. The shipped MainActivity tree is used
 * throughout: no replacement content, constructed bundle or recreated task. Android Settings is only a foreground
 * handoff fixture; it proves nothing about any emulator or game. Nothing here scans, hides, unhides, favorites or
 * launches; the display cases alone change the display size, and always restore the exact prior state.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterReturnDisplayTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val ours = chrome.context.packageName
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val showAll = hasContentDescription("Show all games")
    private val words = "zzclosure302return"
    private val hiddenLabel get() = chrome.context.getString(R.string.browser_hidden_row)
    private val allLabel get() = chrome.context.getString(R.string.browser_all_platforms)

    @Test fun typedFilterSurvivesAnExternalSettingsActivityAndBack() {
        filtered()
        val before = identity()
        leaveForSettingsAndComeBack()
        assertEquals("Back returned to the same activity in the same task", before, identity())
        assertKept()
        assertTrue("the filter line still names the words", described(words))
    }

    @Test fun platformFilterHiddenRecoveryAndShowAllSurviveAnExternalSettingsActivityAndBack() {
        ready()
        val platform = selectPlatform()
        val before = identity()
        leaveForSettingsAndComeBack()
        assertEquals("Back returned to the same activity in the same task", before, identity())
        chrome.expect("the filter line still names $platform") { described(platform) }
        assertEquals("one reachable Show all remains", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        assertHiddenRecoveryInReach()
        pressShowAll()
        chrome.expect("Show all leaves $platform") { !described(platform) && ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun homeThenTheExistingTaskForwardKeepsTheTypedFilter() {
        filtered()
        val before = identity()
        assertTrue("Home is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        chrome.await("Home brings another app forward (Goldenage is not this device's Home app)") {
            foreground().let { it != null && it != ours } && !chrome.resumed()
        }
        // The launcher entry for the existing task: no clearing, multiple-task or document flags, so Android brings the
        // existing singleTask task forward instead of making a new one.
        val launch = checkNotNull(chrome.context.packageManager.getLaunchIntentForPackage(ours)) { "Goldenage's own launch entry" }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals("no flag that clears or multiplies the task", 0, launch.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
        chrome.context.startActivity(launch)
        chrome.await("the existing Goldenage task is in front again") { foreground() == ours && chrome.resumed() }
        settle("after the task came forward")
        assertEquals("the same activity in the same task, never a new or recreated one", before, identity())
        assertKept()
        assertTrue("the filter line still names the words", described(words))
    }

    @Test fun typedFilterSurvivesNarrowWideNarrowOnAnAuthorizedEmulator() = withDisplayOverride { narrow, wide ->
        resize(narrow, wide = false)
        filtered()
        val first = width()
        resize(wide, wide = true)
        val widened = width()
        assertTrue("the display grew wider: $first -> $widened", widened.first > first.first && widened.second > first.second)
        assertKept()
        assertTrue("the filter line still names the words", described(words))
        resize(narrow, wide = false)
        assertEquals("narrow again, as it began", first, width())
        assertKept()
        pressShowAll()
        chrome.expect("Show all still clears the words") { text().isEmpty() && ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun platformFilterSurvivesNarrowWideNarrowOnAnAuthorizedEmulator() = withDisplayOverride { narrow, wide ->
        resize(narrow, wide = false)
        val platform = selectPlatform()
        val first = width()
        resize(wide, wide = true)
        val widened = width()
        assertTrue("the display grew wider: $first -> $widened", widened.first > first.first && widened.second > first.second)
        chrome.expect("wide: the filter line still names $platform") { described(platform) }
        assertEquals("wide: one Show all", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        resize(narrow, wide = false)
        assertEquals("narrow again, as it began", first, width())
        chrome.expect("narrow again: the filter line still names $platform") { described(platform) }
        assertEquals("narrow again: one Show all", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        pressShowAll()
        chrome.expect("Show all leaves $platform") { !described(platform) && ui.onAllNodes(showAll).fetchSemanticsNodes().isEmpty() }
    }

    // Readiness and the filter, as in the executed lifecycle cases.

    private fun composed(read: () -> Boolean): Boolean = try { read() } catch (missing: IllegalStateException) {
        // Android can resume the activity before Compose registers its semantics owner; only that is retried.
        if (missing.message?.startsWith("No compose hierarchies found in the app") == true) false else throw missing
    }

    private fun ready() {
        chrome.await("actual MainActivity Library field") {
            composed { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        }
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun filtered() {
        ready()
        assertEquals("the case starts with no typed presentation filter", "", text())
        chrome.typeWords(words)
        chrome.await("active search filter offers Show all") { ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 }
        assertEquals(words, text())
        chrome.key(KeyEvent.KEYCODE_BACK) // the keyboard down, as in the lifecycle cases
    }

    private fun assertKept() {
        ready()
        assertEquals("same words remain, not a later broad browse", words, text())
        assertEquals("one reachable Show all remains", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    private fun described(vararg parts: String) =
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true)
            .fetchSemanticsNodes().any { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
                parts.all { it in description }
            }

    private fun windowFocused(): Boolean {
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    /** The live activity resumed and focused, its Library shown and the on-screen keyboard down, before any action. */
    private fun settle(moment: String) {
        chrome.await("the activity is resumed with window focus $moment") { composed { chrome.resumed() && windowFocused() } }
        ready()
        if (composed { chrome.keyboardUp() }) chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.await("the on-screen keyboard is down $moment") { composed { !chrome.keyboardUp() } }
        ui.waitForIdle()
    }

    /** Show all, revealed by its own viewport's scroll first (a short page scrolls its top chrome), then pressed. */
    private fun pressShowAll() {
        val shown = chrome.reveal(ui.onNode(showAll).fetchSemanticsNode())
        chrome.press({ shown }, "Show all")
    }

    // Selected platform and Hidden recovery, through the shipped controls.

    /**
     * The first platform the store has games for, chosen through the Library's own platform list; its name. The list
     * (PlatformPanel) is a lazy column whose rows exist only once the page's own platform read is in, beginning with All
     * and its count: that All row carrying the store's total is the positive readiness observation. The platform's row
     * is then scrolled into the list's view by the list's own scroll and pressed. Any miss reports the store's platforms
     * and the actual merged and unmerged semantics, never a guessed cause.
     */
    private fun selectPlatform(): String {
        val shelf = runBlocking { LibraryShelf.open(chrome.context).platforms() }
        val entry = shelf.second.firstOrNull { it.games > 0 }
        assertTrue("prerequisite: this device's library has a platform with games to select ($shelf)", entry != null)
        val name = checkNotNull(entry).platformId?.let(SearchLibrary::systemName)
            ?: chrome.context.getString(R.string.browser_no_system)
        assertEquals("no filter before the platform is chosen", 0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
        val row = hasText(name) and hasClickAction()
        val all = hasText(allLabel) and hasClickAction()
        val counted = all and hasText(NumberFormat.getIntegerInstance().format(shelf.first))
        // Compact layouts keep the platform list in the pull-down; wide ones show it in the sidebar.
        if (ui.onAllNodes(all).fetchSemanticsNodes().isEmpty()) {
            chrome.await("the compact layout offers the Platforms pull-down") { chrome.dropdowns() == 1 }
            chrome.pressPlatform()
        }
        diagnosed({ platformState(name, shelf, null) }) {
            chrome.await("the page's own platform read lists All with the store's ${shelf.first} games") {
                ui.onAllNodes(counted).fetchSemanticsNodes().size == 1
            }
        }
        // The exact platform list, fixed by its own semantics ID while All is still composed in it, so the scroll and
        // the row's count never depend on All staying composed, and a game card's system name outside it never counts.
        val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyDescendant(all)
        var listId: Int? = null
        diagnosed({ platformState(name, shelf, null) }) {
            val holders = ui.onAllNodes(holder).fetchSemanticsNodes()
            assertEquals("one platform list holds the All row", 1, holders.size)
            listId = holders.single().id
        }
        val list = chrome.byId(checkNotNull(listId))
        val listed = row and hasAnyAncestor(list)
        diagnosed({ platformState(name, shelf, listId) }) {
            ui.onNode(list).performScrollToNode(listed)
            ui.waitForIdle()
            chrome.await("exactly one selectable '$name' row in the platform list") {
                ui.onAllNodes(listed).fetchSemanticsNodes().size == 1
            }
        }
        val node = ui.onAllNodes(listed).fetchSemanticsNodes().single()
        chrome.press({ node }, "the $name platform row")
        settle("after choosing $name")
        chrome.expect("the filter line names $name with Show all") {
            described(name) && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1
        }
        return name
    }

    /** [block], whose assertion failure carries [state] as read at that moment. */
    private fun diagnosed(state: () -> String, block: () -> Unit) {
        try { block() } catch (failure: AssertionError) { throw AssertionError("${failure.message}; ${state()}", failure) }
    }

    /**
     * What the platform lookup saw (bounded): the store's platforms, the pull-downs, every node naming [name] or All
     * with its text, click action, role and ancestor chain (marking scrollable lists and the platform list [listId]),
     * the platform list's own children, and the semantics trees to a bounded depth.
     */
    private fun platformState(name: String, shelf: Pair<Long, List<ShelfPlatform>>, listId: Int?): String {
        fun nodes(matcher: SemanticsMatcher, unmerged: Boolean) =
            runCatching { ui.onAllNodes(matcher, useUnmergedTree = unmerged).fetchSemanticsNodes() }
        fun details(matcher: SemanticsMatcher, unmerged: Boolean) = nodes(matcher, unmerged).fold(
            { found -> "${found.size}: " + found.take(DETAILED).joinToString(" | ") { node(it, listId) } },
            { "unreadable ($it)" })
        val children = listId?.let { id ->
            nodes(chrome.byId(id), false).fold({ found ->
                found.singleOrNull()?.children?.take(DETAILED)?.joinToString(" | ") { node(it, listId) } ?: "list $id not found"
            }, { "unreadable ($it)" })
        } ?: "not yet identified"
        fun tree(unmerged: Boolean) =
            runCatching { ui.onAllNodes(isRoot(), useUnmergedTree = unmerged).printToString(maxDepth = TREE_DEPTH) }
                .getOrElse { "unreadable ($it)" }.take(TREE_CHARS)
        return "store platforms $shelf; pull-downs ${runCatching { chrome.dropdowns() }.getOrNull()}; " +
            "'$name' merged ${details(hasText(name), false)}; '$name' unmerged ${details(hasText(name), true)}; " +
            "'$allLabel' merged ${details(hasText(allLabel), false)}; platform list $listId children: $children; " +
            "merged tree: ${tree(false)}; unmerged tree: ${tree(true)}"
    }

    /** One node's identity for a failure: ID, text, click action, role, and its ancestors (lists marked). */
    private fun node(node: SemanticsNode, listId: Int?): String {
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("/") { it.text }
        val ancestors = generateSequence(node.parent) { it.parent }.take(ANCESTORS).joinToString(">") { parent ->
            parent.id.toString() + (if (parent.id == listId) "[platform list]"
                else if (SemanticsActions.ScrollToIndex in parent.config) "[list]" else "") +
                (parent.config.getOrNull(SemanticsProperties.Role)?.let { "($it)" } ?: "")
        }
        return "#${node.id} text=$text click=${SemanticsActions.OnClick in node.config} " +
            "role=${node.config.getOrNull(SemanticsProperties.Role)} ancestors=$ancestors"
    }

    /** Hidden is pinned in reach: in the wide sidebar, or as a row of the Platforms pull-down, which is then closed. */
    private fun assertHiddenRecoveryInReach() {
        val hidden = hasText(hiddenLabel) and hasClickAction()
        if (ui.onAllNodes(hidden).fetchSemanticsNodes().size == 1) return
        chrome.await("the compact layout offers the Platforms pull-down") { chrome.dropdowns() == 1 }
        chrome.pressPlatform()
        chrome.expect("the Platforms pull-down pins the Hidden row") { ui.onAllNodes(hidden).fetchSemanticsNodes().size == 1 }
        // Back closes only the pull-down's own window; the page and its filter stay.
        chrome.key(KeyEvent.KEYCODE_BACK)
        settle("after closing the Platforms pull-down")
    }

    // The external activity, Home and the task.

    /** The package of the window Android has in front now, by the instrumentation's own UiAutomation. */
    private fun foreground(): String? = try { automation.rootInActiveWindow?.packageName?.toString() } catch (_: RuntimeException) { null }

    /** This activity instance and its task: the same session must come back, not a new or recreated one. */
    private fun identity(): Pair<Int, Int> {
        var task = -1
        var instance = 0
        ui.activityRule.scenario.onActivity { task = it.taskId; instance = System.identityHashCode(it) }
        return task to instance
    }

    /**
     * Opens Android Settings from the activity, positively observes another package in front while Goldenage is no
     * longer resumed, then one system Back returns Goldenage to the front.
     */
    private fun leaveForSettingsAndComeBack() {
        var missing: ActivityNotFoundException? = null
        ui.activityRule.scenario.onActivity {
            try { it.startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (absent: ActivityNotFoundException) { missing = absent }
        }
        assertTrue("prerequisite: an external Settings activity is available ($missing)", missing == null)
        chrome.await("an external Settings package is in front and Goldenage is not resumed") {
            foreground().let { it != null && it != ours } && !chrome.resumed()
        }
        val external = foreground()
        assertNotEquals("the foreground package is not Goldenage", ours, external)
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        chrome.await("Back from $external returns Goldenage to the front") { foreground() == ours && chrome.resumed() }
        settle("after returning from $external")
    }

    // The display override: a Root-authorized disposable emulator only, and always the exact prior state restored.

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    /** `wm size` as Android reports it: the physical size and any override, exactly. */
    private fun displaySize(): Pair<String, String?> {
        val report = shell("wm size")
        val physical = Regex("Physical size: (\\d+x\\d+)").find(report)?.groupValues?.get(1)
        assertTrue("prerequisite: wm size reports a physical size ($report)", physical != null)
        return checkNotNull(physical) to Regex("Override size: (\\d+x\\d+)").find(report)?.groupValues?.get(1)
    }

    /**
     * [test] with its narrow and wide sizes, only when Root passed the display argument on an emulator; a missing
     * authority fails as a prerequisite, never a skip. The prior override (or none) is restored in finally and verified.
     */
    private fun withDisplayOverride(test: (narrow: String, wide: String) -> Unit) {
        val authority = InstrumentationRegistry.getArguments().getString(DISPLAY_ARGUMENT)
        assertEquals("prerequisite: Root authorizes display override on this disposable emulator ($DISPLAY_ARGUMENT)",
            DISPLAY_AUTHORIZED, authority)
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
        val original = displaySize()
        val (w, h) = original.first.split('x').map(String::toInt)
        val narrow = "${minOf(w, h)}x${maxOf(w, h)}"
        val wide = "${maxOf(w, h)}x${minOf(w, h)}"
        var failure: Throwable? = null
        try {
            test(narrow, wide)
        } catch (thrown: Throwable) {
            failure = thrown
            throw thrown
        } finally {
            shell(original.second?.let { "wm size $it" } ?: "wm size reset")
            val restored = displaySize()
            if (restored != original) {
                val unrestored = AssertionError("the display was not restored: $original, now $restored")
                failure?.addSuppressed(unrestored) ?: throw unrestored
            }
        }
    }

    /** Overrides the display to [size] and waits for the live activity to take that shape and settle. */
    private fun resize(size: String, wide: Boolean) {
        shell("wm size $size")
        chrome.await("the window is ${if (wide) "wide" else "narrow"} at $size") {
            composed {
                val root = ui.onMainRoot().fetchSemanticsNode().size
                if (wide) root.width > root.height else root.height > root.width
            }
        }
        settle("at $size")
    }

    /** The root's width in pixels and the configuration's width in dp, read from the live activity. */
    private fun width(): Pair<Int, Int> {
        var dp = 0
        ui.activityRule.scenario.onActivity { dp = it.resources.configuration.screenWidthDp }
        return ui.onMainRoot().fetchSemanticsNode().size.width to dp
    }

    private companion object {
        /** Root's explicit instrumentation argument for the display cases, and its only accepted value. */
        const val DISPLAY_ARGUMENT = "goldenageDisplayOverride"
        const val DISPLAY_AUTHORIZED = "avd"
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
        /** Each semantics tree in a lookup failure is cut to this many characters. */
        const val TREE_CHARS = 6000
        /** The semantics tree depth printed in a lookup failure. */
        const val TREE_DEPTH = 12
        /** At most this many nodes, and ancestors per node, are detailed in a lookup failure. */
        const val DETAILED = 24
        const val ANCESTORS = 10
    }

    // Baseline 317: the Manual tab and back through the actual header tabs of the shipped MainActivity tree. Library's
    // own session keeps its words, scope and filter line; the Manual is positively shown (its own search field) while
    // the Library field has left, and nothing durable or launched changes. These are bounded Manual return cases, not
    // process-kill, lid, anchor or whole-leaf proof.

    @Test fun typedFilterSurvivesTheManualTabAndTheLibraryTabBack() {
        filtered()
        settle("before leaving for the Manual")
        val lines = filterLines()
        assertEquals("one filter line names the words before the Manual ($lines)", 1, lines.size)
        visitManualAndComeBack()
        assertKept()
        assertEquals("the same filter line, exactly, after the Manual", lines, filterLines())
    }

    @Test fun wordsAndPagesScopeSurviveTheManualTabAndTheLibraryTabBack() {
        filtered()
        settle("before choosing the Pages scope")
        val pages = chrome.context.getString(R.string.nav_scope_pages)
        val scoped = chrome.context.getString(R.string.browser_filter_words_in, words, pages)
        // The search band's own Pages chip, shown while words are typed; the only clickable node reading exactly Pages.
        val chips = ui.onAllNodes(hasText(pages) and hasClickAction()).fetchSemanticsNodes()
        assertEquals("one Pages scope chip in the search band", 1, chips.size)
        val chip = chrome.reveal(chips.single())
        chrome.press({ chip }, "the Pages scope chip")
        settle("after choosing the Pages scope")
        chrome.expect("the filter line names the words in Pages, with one Show all") {
            filterLines().let { it.size == 1 && scoped in it.single() } && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1
        }
        assertEquals("the scope leaves the typed words as they were", words, text())
        val lines = filterLines()
        visitManualAndComeBack()
        assertKept()
        assertEquals("the same scoped filter line, exactly, after the Manual", lines, filterLines())
        assertTrue("the words are still in Pages, not a broader scope (${filterLines()})", scoped in filterLines().single())
    }

    private val manualField get() = hasContentDescription(chrome.context.getString(R.string.manual_search_name))

    /** One header tab, by its localized page name and its tab role. */
    private fun tab(name: Int) =
        hasText(chrome.context.getString(name)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tabSelected(name: Int): Boolean =
        ui.onAllNodes(tab(name)).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Selected) == true

    private fun pressTab(name: Int) {
        val label = chrome.context.getString(name)
        val tabs = ui.onAllNodes(tab(name)).fetchSemanticsNodes()
        assertEquals("one header tab reads '$label'", 1, tabs.size)
        chrome.press({ tabs.single() }, "the $label tab")
    }

    /** Every shown text line quoting the typed words as the filter line does (never the field's own bare words). */
    private fun filterLines(): List<String> {
        val quoted = chrome.context.getString(R.string.browser_filter_words, words)
        return ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            .filter { quoted in it }.sorted()
    }

    /** The latest recorded launch, by its ID and state; null when none was ever recorded. */
    private fun latestLaunch(): Pair<Any?, Any?>? =
        runBlocking { GameLaunches.open(chrome.context).latest() }?.let { it.launchId to it.state }

    /**
     * The actual Manual tab, the Manual positively shown in the same resumed, window-focused activity while Library has
     * left, then the actual Library tab: the same activity and task resumed, focused and in front (focus observed through
     * the real ActivityScenario at both boundaries), and no durable count or launch record changed.
     */
    private fun visitManualAndComeBack() {
        val before = identity()
        val stored = chrome.storeState()
        val launched = latestLaunch()
        pressTab(R.string.manual)
        chrome.expect("the Manual is shown and its tab is current while the Library field has left") {
            composed {
                ui.onAllNodes(manualField, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                    ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                    tabSelected(R.string.manual) && !tabSelected(R.string.library)
            }
        }
        assertEquals("the Manual is in the same activity and task", before, identity())
        chrome.expect("Goldenage stays resumed in front with window focus on the Manual") {
            foreground() == ours && composed { chrome.resumed() && windowFocused() }
        }
        pressTab(R.string.library)
        settle("after returning from the Manual")
        chrome.expect("the Library tab is current again and the Manual has left") {
            tabSelected(R.string.library) && !tabSelected(R.string.manual) &&
                ui.onAllNodes(manualField, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        assertEquals("the same activity in the same task after the Manual", before, identity())
        chrome.expect("Goldenage is resumed in front with window focus on the restored Library") {
            foreground() == ours && composed { chrome.resumed() && windowFocused() }
        }
        assertEquals("no durable game, favorite or hidden count changed", stored, chrome.storeState())
        assertEquals("no launch was recorded or changed", launched, latestLaunch())
    }

    // Baseline 320: the two Details exits, its real Close control and system Back, from the card of the exact generated
    // fixture document Root prepares (ScanFixtureProvider scan-fixture/System 1/Game 0.gbc, canonical platform gameboy-color). The game is
    // found by one bounded catalog page and its own launch source, and its card by the shipped grid's own key-to-index
    // mapping and that card's view number: never a first row, a title alone, a dialog's presence or a guessed ordinal.
    // Nothing is played, favorited, hidden, scanned or saved. Bounded Details return cases only, not whole-leaf proof.

    @Test fun platformAndWordsSurviveTheFixtureDetailsClosedByItsCloseControl() = fixtureDetailsExit("its Close control") {
        val close = hasContentDescription(chrome.context.getString(R.string.view_close)) and hasAnyAncestor(isDialog())
        val closes = ui.onAllNodes(close).fetchSemanticsNodes()
        assertEquals("one Close control in the Details window", 1, closes.size)
        chrome.press({ closes.single() }, "the Details Close control")
    }

    @Test fun platformAndWordsSurviveTheFixtureDetailsLeftBySystemBack() = fixtureDetailsExit("system Back") {
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    /**
     * The exact generated fixture game: its grid key (its UUID), its source label and the release the card and Details
     * present now (the source label's own name and qualifiers, with the current media title when there is one).
     */
    private class DetailsFixture(val key: String, val sourceTitle: String, val release: ReleaseLabel, val detailsTitle: String)

    /** The fixture's actual card: its node, its index in the shipped grid and the view number its name carries. */
    private class FixtureCard(val node: SemanticsNode, val index: Int, val ordinal: Long)

    /**
     * Selects the fixture's platform and types its exact title through the shipped controls, proves the filter and the
     * fixture's own card, opens Details by that card, positively observes the actual Details window over the same
     * resumed activity, then leaves by [leave] ([exit]) and requires the same session, filter, card and stored state.
     */
    private fun fixtureDetailsExit(exit: String, leave: () -> Unit) {
        ready()
        assertEquals("the case starts with no typed presentation filter", "", text())
        val before = identity()
        val stored = chrome.storeState()
        val launched = latestLaunch()
        val fixture = detailsFixture()
        val platform = selectPlatform()
        assertEquals("the platform chosen is the fixture's own", SearchLibrary.systemName(DETAILS_PLATFORM), platform)
        chrome.typeWords(DETAILS_WORDS)
        chrome.await("the field holds exactly the fixture's title") { text() == DETAILS_WORDS }
        settle("after typing the fixture's title")
        assertDetailsFilter(platform)
        val card = fixtureCard(fixture)
        assertTrue("no window is over the Library before Details", ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        val shown = chrome.reveal(card.node)
        chrome.press({ shown }, "the fixture's own card")
        val inDetails = hasAnyAncestor(isDialog())
        val line = listOfNotNull(platform, GameTitles.split(fixture.sourceTitle).second).joinToString(" · ")
        chrome.expect("the actual Details window shows the fixture's current title and system") {
            ui.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(hasText(fixture.detailsTitle) and inDetails, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(hasText(line) and inDetails, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // The Details window holds input: the activity stays resumed beneath it while its own window has lost focus.
        chrome.expect("Details holds input over the same resumed activity") {
            foreground() == ours && composed { chrome.resumed() && !windowFocused() }
        }
        assertEquals("Details is over the same activity and task", before, identity())
        assertEquals("opening Details recorded or changed no launch", launched, latestLaunch())
        leave()
        chrome.expect("Details has left by $exit") { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        settle("after leaving Details by $exit")
        assertEquals("the same activity in the same task after Details", before, identity())
        chrome.expect("Goldenage is resumed in front with window focus on the Library") {
            foreground() == ours && composed { chrome.resumed() && windowFocused() }
        }
        assertEquals("the same typed words after Details", DETAILS_WORDS, text())
        assertDetailsFilter(platform)
        assertEquals("the same current release after Details", fixture.release, release(fixture.key, fixture.sourceTitle))
        val after = fixtureCard(fixture)
        assertEquals("the same card at the same place in the grid after Details", card.index to card.ordinal,
            after.index to after.ordinal)
        assertEquals("no durable game, favorite or hidden count changed", stored, chrome.storeState())
        assertEquals("no launch was recorded or changed", launched, latestLaunch())
    }

    /**
     * The fixture game, read only and bounded: exactly one firstAtPlatform page of the fixture's platform from its letter
     * (a genuine Page, at most its fixed preview bound, closed in finally), its exact-title candidates (at most
     * [DETAILS_SOURCE_READS]), and of those exactly one whose own launch source is Ready at the generated provider's
     * authority, document and platform. Anything missing, ambiguous or out of bound fails as a prerequisite.
     */
    private fun detailsFixture(): DetailsFixture = runBlocking {
        val catalog = LibraryBrowseCatalog.open(chrome.context)
        val candidates = try {
            val page = catalog.firstAtPlatform(DETAILS_PLATFORM, DETAILS_LETTER)
            assertTrue("prerequisite: one genuine $DETAILS_PLATFORM page from $DETAILS_LETTER ($page)",
                page is LibraryBrowseView.Page && page.letterFound)
            val games = (page as LibraryBrowseView.Page).games
            assertTrue("prerequisite: the page keeps its fixed bound (${games.size})", games.size <= DETAILS_PAGE_PREVIEWS)
            games.filter { GameTitles.clean(it.title.orEmpty()) == DETAILS_WORDS }
        } finally {
            catalog.close()
        }
        assertTrue("prerequisite: 1 to $DETAILS_SOURCE_READS exact-title candidates on the page (${candidates.size})",
            candidates.size in 1..DETAILS_SOURCE_READS)
        val launches = GameLaunches.open(chrome.context)
        val exact = candidates.filter { preview ->
            val source = launches.source(preview.gameId.toString())
            source is LaunchSource.Ready && Uri.parse(source.treeUri).authority == ScanFixtureProvider.AUTHORITY &&
                source.documentId == DETAILS_DOCUMENT && source.platformId == DETAILS_PLATFORM
        }
        assertEquals("prerequisite: exactly one candidate is the generated document $DETAILS_DOCUMENT", 1, exact.size)
        val game = exact.single()
        val title = game.title.orEmpty()
        assertEquals("prerequisite: the fixture's source label", DETAILS_LABEL, GameTitles.release(title).sourceLabel)
        assertTrue("prerequisite: the fixture is a visible, available $DETAILS_PLATFORM game ($game)",
            game.platformId == DETAILS_PLATFORM && game.hidden != true && !game.unavailable)
        val key = game.gameId.toString()
        val media = GameArt.shared(chrome.context).cardOrEmpty(key, DETAILS_ART_WIDTH).media?.title
        DetailsFixture(key, title, GameTitles.release(title, media), media ?: GameTitles.split(title).first)
    }

    /** The release the card presents now for [key]: its source label with this UUID's current media title, if any. */
    private fun release(key: String, sourceTitle: String): ReleaseLabel = runBlocking {
        GameTitles.release(sourceTitle, GameArt.shared(chrome.context).cardOrEmpty(key, DETAILS_ART_WIDTH).media?.title)
    }

    /** The fixture's words and platform named by the filter line, with one Show all. */
    private fun assertDetailsFilter(platform: String) {
        val quoted = chrome.context.getString(R.string.browser_filter_words, DETAILS_WORDS)
        chrome.expect("the filter line names $platform and the fixture's words, with one Show all") {
            described(platform) && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
                    .count { quoted in it } == 1
        }
    }

    /** The shipped grid's own index for item [key], or null while no single grid is composed. */
    private fun gridIndex(key: Any): Int? = ui.onAllNodes(hasTestTag(BROWSER_GRID)).fetchSemanticsNodes().singleOrNull()
        ?.config?.getOrNull(SemanticsProperties.IndexForKey)?.invoke(key)

    /**
     * The fixture's actual card: the grid's own index for its UUID key, brought into view by the grid's own scroll; the
     * view number its card carries (the index after any leading lookup rows and the games header); and exactly one
     * clickable card whose name is that number with the fixture's current release.
     */
    private fun fixtureCard(fixture: DetailsFixture): FixtureCard {
        chrome.await("the shipped grid lists the fixture's own game") { composed { (gridIndex(fixture.key) ?: -1) >= 0 } }
        ui.onNode(hasTestTag(BROWSER_GRID)).performScrollToKey(fixture.key)
        ui.waitForIdle()
        val index = checkNotNull(gridIndex(fixture.key)) { "the shipped grid" }
        val header = checkNotNull(gridIndex(DETAILS_GAMES_HEADER)) { "the shipped grid" }
        val ordinal = (index - (if (header >= 0) header + 1 else 0) + 1).toLong()
        assertTrue("the fixture's card follows any leading rows (index $index, header $header)", ordinal >= 1L)
        val name = chrome.context.getString(R.string.browser_open_game, selectionName(fixture.release, ordinal))
        val cards = ui.onAllNodes(hasContentDescription(name) and hasClickAction()).fetchSemanticsNodes()
        assertEquals("exactly one card is the fixture's, by the grid's own key and its view number ('$name')", 1, cards.size)
        return FixtureCard(cards.single(), index, ordinal)
    }

    /** The card's numbered selection name for [label], composed from the same resources the card uses. */
    private fun selectionName(label: ReleaseLabel, ordinal: Long): String {
        val context = chrome.context
        val qualifiers = label.qualifiers
        val description = when {
            !qualifiers.isNullOrBlank() && label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_full, label.title, qualifiers, label.sourceLabel)
            !qualifiers.isNullOrBlank() -> context.getString(R.string.release282_selection_qualifiers, label.title, qualifiers)
            label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_source, label.title, label.sourceLabel)
            else -> label.title
        }
        return context.getString(R.string.release282_selection_numbered, ordinal, description)
    }

    // Baseline 326: exact game focus and nonzero viewport restoration across Activity recreation and Settings tab/Back.
    // Starts with no typed filter, chooses gameboy-color, types "Game", and proves multiple games and scrolling.
    // System 1 / Game 1.gbc is bound to its exact current UUID and release through bounded catalog/source reads.
    // The target is scrolled into a nonzero viewport, focused via RequestFocus in keyboard mode, and proven focused.
    // After recreation or Settings/Back, UI state is observed only (no scroll, reveal, or focus reapplication).

    @Test fun exactGameFocusAndNonzeroViewportSurviveActivityRecreation() {
        val before = prepareFocusAnchor()
        ui.activityRule.scenario.recreate()
        settle("after activity recreation")
        assertRestoredFocusAnchor(before, recreated = true)
    }

    @Test fun exactGameFocusAndNonzeroViewportSurviveSettingsTabAndBack() {
        val before = prepareFocusAnchor()
        pressTab(R.string.settings)
        chrome.expect("the Settings tab is shown and selected while Library has left") {
            composed {
                tabSelected(R.string.settings) && !tabSelected(R.string.library) &&
                    ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
        }
        assertEquals("Settings is in the same activity and task", before.identity, identity())
        chrome.expect("Goldenage stays resumed in front with window focus on Settings") {
            foreground() == ours && composed { chrome.resumed() && windowFocused() }
        }
        assertTrue("one system Back is accepted", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        settle("after returning from Settings")
        chrome.expect("the Library tab is current again and Settings has left") {
            tabSelected(R.string.library) && !tabSelected(R.string.settings)
        }
        assertRestoredFocusAnchor(before, recreated = false)
    }

    /**
     * Captured state before the transition: target fixture, card index, ordinal, description, bounds, nonzero scroll,
     * filter/platform/words, activity identity, durable counts and launch journal.
     */
    private class FocusAnchorState(
        val fixture: DetailsFixture,
        val cardIndex: Int,
        val cardOrdinal: Long,
        val cardName: String,
        val cardBounds: Rect,
        val scrollValue: Float,
        val scrollMax: Float,
        val platform: String,
        val words: String,
        val identity: Pair<Int, Int>,
        val storeState: Triple<Long, Long, Long>,
        val latestLaunch: Pair<Any?, Any?>?,
    )

    /** Reads the scroll position and range from the shipped grid's SemanticsProperties.VerticalScrollAxisRange. */
    private fun gridScroll(): Pair<Float, Float> {
        val node = ui.onNode(hasTestTag(BROWSER_GRID)).fetchSemanticsNode()
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("prerequisite: BROWSER_GRID has VerticalScrollAxisRange", range != null)
        return checkNotNull(range).value() to range.maxValue()
    }

    /**
     * Binds the exact target fixture document (ScanFixtureProvider scan-fixture/System 1/Game 1.gbc, canonical
     * gameboy-color), awaits the target key in the grid, awaits positive scroll range, scrolls the target card into a
     * nonzero viewport, acquires keyboard focus on the target card, and captures all pre-departure state.
     */
    private fun prepareFocusAnchor(): FocusAnchorState {
        ready()
        assertEquals("the case starts with no typed presentation filter", "", text())
        val beforeIdentity = identity()
        val stored = chrome.storeState()
        val launched = latestLaunch()
        val fixture = focusFixture()
        val platform = selectPlatform()
        assertEquals("the platform chosen is the fixture's own", SearchLibrary.systemName(FOCUS_PLATFORM), platform)
        chrome.typeWords(FOCUS_WORDS)
        chrome.await("the field holds exactly the search words '$FOCUS_WORDS'") { text() == FOCUS_WORDS }
        settle("after typing the search words")
        assertFocusFilter(platform)

        // Await genuine target grid IndexForKey BEFORE sampling scroll (Root C2)
        chrome.await("the shipped grid lists the target fixture game") { composed { (gridIndex(fixture.key) ?: -1) >= 0 } }
        val index = checkNotNull(gridIndex(fixture.key)) { "the shipped grid" }
        val header = checkNotNull(gridIndex(DETAILS_GAMES_HEADER)) { "the shipped grid" }
        val ordinal = (index - (if (header >= 0) header + 1 else 0) + 1).toLong()
        assertTrue("the fixture's card follows any leading rows (index $index, header $header)", ordinal >= 1L)
        val cardName = chrome.context.getString(R.string.browser_open_game, selectionName(fixture.release, ordinal))

        // Bounded await for positive scroll range (no arbitrary sleeps); diagnosed if still zero
        diagnosed({ "grid index=$index header=$header key=${fixture.key} scroll=${runCatching { gridScroll() }.getOrNull()}" }) {
            chrome.await("filtered grid can scroll") {
                composed {
                    val scroll = runCatching { gridScroll() }.getOrNull()
                    scroll != null && scroll.second > 0f
                }
            }
        }

        // Scroll only the target's actual grid into a NONZERO viewport
        ui.onNode(hasTestTag(BROWSER_GRID)).performScrollToKey(fixture.key)
        ui.waitForIdle()

        // Enter keyboard mode and explicitly focus that card through its own RequestFocus action
        chrome.keyboardMode()
        val cardMatcher = hasContentDescription(cardName) and hasClickAction()
        chrome.await("target card is composed in the grid") {
            ui.onAllNodes(cardMatcher).fetchSemanticsNodes().size == 1
        }
        ui.onNode(cardMatcher).performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // Positively prove exactly that card Focused=true, current resumed Activity/window focus, exact filter/platform/words
        val targetNode = ui.onAllNodes(cardMatcher).fetchSemanticsNodes().single()
        assertEquals("prerequisite: exactly the target card has keyboard focus", true, targetNode.config.getOrNull(SemanticsProperties.Focused))
        assertTrue("prerequisite: activity is resumed and has window focus", chrome.resumed() && windowFocused())
        assertEquals("prerequisite: exact typed filter words", FOCUS_WORDS, text())
        assertFocusFilter(platform)

        // Resample actual nonzero scroll, bounds, identity/foreground AFTER focus and capture THAT departure state
        val departureScroll = gridScroll()
        assertTrue("prerequisite: nonzero scroll axis value after focus (${departureScroll.first})", departureScroll.first > 0f)

        val departureBounds = targetNode.boundsInRoot
        assertTrue("prerequisite: target card has positive dimensions (${departureBounds.width}x${departureBounds.height})",
            departureBounds.width > 0f && departureBounds.height > 0f)

        val departureIdentity = identity()
        assertEquals("departure activity identity unchanged during focus preparation", beforeIdentity, departureIdentity)

        return FocusAnchorState(
            fixture = fixture,
            cardIndex = index,
            cardOrdinal = ordinal,
            cardName = cardName,
            cardBounds = departureBounds,
            scrollValue = departureScroll.first,
            scrollMax = departureScroll.second,
            platform = platform,
            words = FOCUS_WORDS,
            identity = departureIdentity,
            storeState = stored,
            latestLaunch = launched,
        )
    }

    /**
     * The target fixture game (Game 1.gbc): read only and bounded: exactly one firstAtPlatform page of the fixture's
     * platform from its letter (bounded by [DETAILS_PAGE_PREVIEWS]), its exact-title candidates (at most
     * [DETAILS_SOURCE_READS]), and of those exactly one whose own launch source is Ready at the generated provider's
     * authority, document and platform.
     */
    private fun focusFixture(): DetailsFixture = runBlocking {
        val catalog = LibraryBrowseCatalog.open(chrome.context)
        val candidates = try {
            val page = catalog.firstAtPlatform(FOCUS_PLATFORM, FOCUS_LETTER)
            assertTrue("prerequisite: one genuine $FOCUS_PLATFORM page from $FOCUS_LETTER ($page)",
                page is LibraryBrowseView.Page && page.letterFound)
            val games = (page as LibraryBrowseView.Page).games
            assertTrue("prerequisite: the page keeps its fixed bound (${games.size})", games.size <= DETAILS_PAGE_PREVIEWS)
            games.filter { GameTitles.clean(it.title.orEmpty()) == FOCUS_TARGET_TITLE }
        } finally {
            catalog.close()
        }
        assertTrue("prerequisite: 1 to $DETAILS_SOURCE_READS exact-title candidates on the page (${candidates.size})",
            candidates.size in 1..DETAILS_SOURCE_READS)
        val launches = GameLaunches.open(chrome.context)
        val exact = candidates.filter { preview ->
            val source = launches.source(preview.gameId.toString())
            source is LaunchSource.Ready && Uri.parse(source.treeUri).authority == ScanFixtureProvider.AUTHORITY &&
                source.documentId == FOCUS_DOCUMENT && source.platformId == FOCUS_PLATFORM
        }
        assertEquals("prerequisite: exactly one candidate is the generated document $FOCUS_DOCUMENT", 1, exact.size)
        val game = exact.single()
        val title = game.title.orEmpty()
        assertEquals("prerequisite: the fixture's source label", FOCUS_LABEL, GameTitles.release(title).sourceLabel)
        assertTrue("prerequisite: the fixture is a visible, available $FOCUS_PLATFORM game ($game)",
            game.platformId == FOCUS_PLATFORM && game.hidden != true && !game.unavailable)
        val key = game.gameId.toString()
        val media = GameArt.shared(chrome.context).cardOrEmpty(key, DETAILS_ART_WIDTH).media?.title
        DetailsFixture(key, title, GameTitles.release(title, media), media ?: GameTitles.split(title).first)
    }

    /** Filter line check for [FOCUS_WORDS] ("Game") and the selected platform. */
    private fun assertFocusFilter(platform: String) {
        val quoted = chrome.context.getString(R.string.browser_filter_words, FOCUS_WORDS)
        chrome.expect("the filter line names $platform and the filter words '$FOCUS_WORDS', with one Show all") {
            described(platform) && ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
                    .count { quoted in it } == 1
        }
    }

    /**
     * Post-return/post-recreation observation ONLY:
     * Demands same query/platform/target/release/focus/anchor, correct Activity/task/current foreground/window focus,
     * unchanged durable counts and latest launch.
     * NO performScrollToKey, scroll, RequestFocus, reveal, or focus reapplication.
     */
    private fun assertRestoredFocusAnchor(before: FocusAnchorState, recreated: Boolean) {
        val currentIdentity = identity()
        if (recreated) {
            assertEquals("recreation keeps the same Android task", before.identity.first, currentIdentity.first)
            assertNotEquals("recreation creates a new Activity instance", before.identity.second, currentIdentity.second)
        } else {
            assertEquals("the same activity instance and task", before.identity, currentIdentity)
        }
        assertEquals("Goldenage is the foreground package", ours, foreground())
        chrome.expect("Goldenage is resumed with window focus on the restored Library") {
            foreground() == ours && composed { chrome.resumed() && windowFocused() }
        }
        assertTrue("Library tab is selected", tabSelected(R.string.library))
        assertTrue("Settings tab is not selected", !tabSelected(R.string.settings))
        assertTrue("Manual tab is not selected", !tabSelected(R.string.manual))
        assertEquals("the same typed words after return", before.words, text())
        assertFocusFilter(before.platform)
        assertEquals("the same current release after return", before.fixture.release,
            release(before.fixture.key, before.fixture.sourceTitle))

        // Bounded read-only await for restored grid to compose target key and positive scroll range (Root C3)
        diagnosed({ restoredState(before) }) {
            chrome.await("restored grid lists the target key and can scroll") {
                composed {
                    val keyIndex = gridIndex(before.fixture.key) ?: -1
                    val scroll = runCatching { gridScroll() }.getOrNull()
                    keyIndex >= 0 && scroll != null && scroll.second > 0f
                }
            }
        }

        diagnosed({ restoredState(before) }) {
            // OBSERVE ONLY: no performScrollToKey, scroll, RequestFocus, reveal, or focus reapplication
            val restoredScroll = gridScroll()
            assertEquals("scroll axis value restored within tolerance", before.scrollValue, restoredScroll.first, SCROLL_TOLERANCE)
            assertEquals("scroll max value restored within tolerance", before.scrollMax, restoredScroll.second, SCROLL_TOLERANCE)
            assertEquals("grid index for target key is unchanged", before.cardIndex, checkNotNull(gridIndex(before.fixture.key)))

            val afterCards = ui.onAllNodes(hasContentDescription(before.cardName) and hasClickAction()).fetchSemanticsNodes()
            assertEquals("exactly one card matches the fixture description ('${before.cardName}')", 1, afterCards.size)
            val afterCard = afterCards.single()
            assertEquals("the target card retains keyboard focus without re-requesting", true,
                afterCard.config.getOrNull(SemanticsProperties.Focused))
            val afterBounds = afterCard.boundsInRoot
            assertEquals("card bounds left restored within tolerance", before.cardBounds.left, afterBounds.left, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds top restored within tolerance", before.cardBounds.top, afterBounds.top, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds width restored within tolerance", before.cardBounds.width, afterBounds.width, GEOMETRY_TOLERANCE_PX)
            assertEquals("card bounds height restored within tolerance", before.cardBounds.height, afterBounds.height, GEOMETRY_TOLERANCE_PX)
        }

        assertEquals("no durable game, favorite or hidden count changed", before.storeState, chrome.storeState())
        assertEquals("no launch was recorded or changed", before.latestLaunch, latestLaunch())
    }

    /** Bounded diagnostic of restored grid state for lookup or assertion failure. */
    private fun restoredState(before: FocusAnchorState): String {
        val keyIndex = runCatching { gridIndex(before.fixture.key) }.getOrNull()
        val headerIndex = runCatching { gridIndex(DETAILS_GAMES_HEADER) }.getOrNull()
        val scroll = runCatching { gridScroll() }.getOrNull()
        val cards = runCatching {
            ui.onAllNodes(hasContentDescription(before.cardName) and hasClickAction()).fetchSemanticsNodes()
        }.getOrNull().orEmpty()
        val focused = cards.singleOrNull()?.config?.getOrNull(SemanticsProperties.Focused)
        val bounds = cards.singleOrNull()?.boundsInRoot
        val task = runCatching { identity() }.getOrNull()
        val libSelected = runCatching { tabSelected(R.string.library) }.getOrNull()
        val settSelected = runCatching { tabSelected(R.string.settings) }.getOrNull()
        return "targetKey=${before.fixture.key} keyIndex=$keyIndex headerIndex=$headerIndex scroll=$scroll " +
            "cardsFound=${cards.size} focused=$focused bounds=$bounds task=$task route=Library($libSelected)/Settings($settSelected)"
    }
}

/** Baseline 320's exact generated fixture: Root's ScanFixtureProvider document, its label, platform and words. */
private const val DETAILS_PLATFORM = "gameboy-color"
private const val DETAILS_LETTER = "G"
private const val DETAILS_WORDS = "Game 0"
private const val DETAILS_LABEL = "Game 0.gbc"
private const val DETAILS_DOCUMENT = ScanFixtureProvider.ROOT + "/System 1/Game 0.gbc"

/** The catalog page's existing fixed bound and the most exact-title candidates whose source may be read. */
private const val DETAILS_PAGE_PREVIEWS = 48
private const val DETAILS_SOURCE_READS = 10

/** The bounded width the media title is read at (the Details view's own card width). */
private const val DETAILS_ART_WIDTH = 480

/** The shipped grid's key for the games header that follows lookup rows in the combined grid. */
private const val DETAILS_GAMES_HEADER = "games:header"

/** Baseline 326's exact generated fixture: Root's ScanFixtureProvider document, its label, platform and words. */
private const val FOCUS_PLATFORM = "gameboy-color"
private const val FOCUS_LETTER = "G"
private const val FOCUS_WORDS = "Game"
private const val FOCUS_TARGET_TITLE = "Game 1"
private const val FOCUS_LABEL = "Game 1.gbc"
private const val FOCUS_DOCUMENT = ScanFixtureProvider.ROOT + "/System 1/Game 1.gbc"

/** Tolerance for scroll axis value comparison in SemanticsProperties.VerticalScrollAxisRange. */
private const val SCROLL_TOLERANCE = 0.00001f

/** Tolerance for on-screen pixel geometry bounds. */
private const val GEOMETRY_TOLERANCE_PX = 1f
