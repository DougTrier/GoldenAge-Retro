/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.launcher.apps.APPS_GRID
import com.goldenageretro.launcher.apps.InstalledApps
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import com.goldenageretro.bbs.android.R as BbsR

// T-case coverage (baseline 649): IA-28.
/**
 * AV-13 on every top-level page of the real shell (QA-09.14; INV-324; baseline 552). Each case puts one page into its own
 * non-default state (typed words, a scrolled grid, an open screen, a chosen period), lets Android rebuild MainActivity
 * through one system change ([SystemChange]: plain recreation, dark mode, font size, display size, the app's language),
 * and requires the page and its state after the change and again after the change is put back, which is the same
 * change the other way round. Settings is walked section by section, one change per section. Emulator only; every
 * setting is put back and read back, and the person's BBS data is fenced off as in BbsRecreationTest.
 */
@RunWith(AndroidJUnit4::class)
class ConfigurationChangeMatrixTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var storage: AndroidBbsTestStorage.Lease
    private lateinit var originals: Map<String, String>

    @get:Rule(order = 0) val fixture = object : ExternalResource() {
        override fun before() {
            originals = manifest()
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            val deadline = System.nanoTime() + 15_000_000_000L
            while (AndroidBbs.inFront || BbsService.current != null || AndroidBbs.call != null) {
                check(System.nanoTime() < deadline) { "BBS fixture quiescent after activity disposal" }
                Thread.sleep(25)
            }
            storage.close()
            assertEquals("personal BBS data changed", originals, manifest())
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test fun libraryAfterRecreation() { keeps(SystemChange.RECREATE, ::library) }
    @Test fun libraryAfterDarkMode() { keeps(SystemChange.DARK_MODE, ::library) }
    @Test fun libraryAfterFontSize() { keeps(SystemChange.FONT_SIZE, ::library) }
    @Test fun libraryAfterDisplaySize() { keeps(SystemChange.DISPLAY_SIZE, ::library) }
    @Test fun libraryAfterLanguage() { keeps(SystemChange.LANGUAGE, ::library) }

    @Test fun appsAfterRecreation() { keeps(SystemChange.RECREATE, ::apps) }
    @Test fun appsAfterDarkMode() { keeps(SystemChange.DARK_MODE, ::apps) }
    @Test fun appsAfterFontSize() { keeps(SystemChange.FONT_SIZE, ::apps) }
    @Test fun appsAfterDisplaySize() { keeps(SystemChange.DISPLAY_SIZE, ::apps) }
    @Test fun appsAfterLanguage() { keeps(SystemChange.LANGUAGE, ::apps) }

    @Test fun bbsConnectAfterRecreation() { keeps(SystemChange.RECREATE, ::bbsConnect) }
    @Test fun bbsConnectAfterDarkMode() { keeps(SystemChange.DARK_MODE, ::bbsConnect) }
    @Test fun bbsConnectAfterFontSize() { keeps(SystemChange.FONT_SIZE, ::bbsConnect) }
    @Test fun bbsConnectAfterDisplaySize() { keeps(SystemChange.DISPLAY_SIZE, ::bbsConnect) }
    @Test fun bbsConnectAfterLanguage() { keeps(SystemChange.LANGUAGE, ::bbsConnect) }

    @Test fun manualAfterRecreation() { keeps(SystemChange.RECREATE, ::manual) }
    @Test fun manualAfterDarkMode() { keeps(SystemChange.DARK_MODE, ::manual) }
    @Test fun manualAfterFontSize() { keeps(SystemChange.FONT_SIZE, ::manual) }
    @Test fun manualAfterDisplaySize() { keeps(SystemChange.DISPLAY_SIZE, ::manual) }
    @Test fun manualAfterLanguage() { keeps(SystemChange.LANGUAGE, ::manual) }

    @Test fun settingsAfterRecreation() { keeps(SystemChange.RECREATE, ::settings) }
    @Test fun settingsAfterDarkMode() { keeps(SystemChange.DARK_MODE, ::settings) }
    @Test fun settingsAfterFontSize() { keeps(SystemChange.FONT_SIZE, ::settings) }
    @Test fun settingsAfterDisplaySize() { keeps(SystemChange.DISPLAY_SIZE, ::settings) }
    @Test fun settingsAfterLanguage() { keeps(SystemChange.LANGUAGE, ::settings) }

    @Test fun settingsSectionsAfterRecreation() { walksSettings(SystemChange.RECREATE) }
    @Test fun settingsSectionsAfterDarkMode() { walksSettings(SystemChange.DARK_MODE) }
    @Test fun settingsSectionsAfterFontSize() { walksSettings(SystemChange.FONT_SIZE) }
    @Test fun settingsSectionsAfterDisplaySize() { walksSettings(SystemChange.DISPLAY_SIZE) }
    @Test fun settingsSectionsAfterLanguage() { walksSettings(SystemChange.LANGUAGE) }

    /** A page in its own non-default state: what must still hold after a change (told when), and its clean-up. */
    private class PageState(val holds: (after: String) -> Unit, val cleanUp: () -> Unit = {})

    /** One page's state through one change and the change put back. */
    private fun keeps(change: SystemChange, prepare: () -> PageState) {
        awaitShell("the first start")
        val state = prepare()
        try {
            SystemChangeSwitch.open(change) { ui.activityRule.scenario.recreate() }.use { switch ->
                switch.flip()
                awaitShell("the ${change.label} change")
                state.holds("after the ${change.label} change")
            }
            awaitShell("the ${change.label} change put back")
            state.holds("after the ${change.label} change was put back")
        } finally {
            runCatching { state.cleanUp() }
        }
    }

    /** Library: typed search words (rememberSaveable in the Library's saveable session, baseline 250). */
    private fun library(): PageState {
        pressTab(R.string.library)
        val field = hasContentDescription(text(R.string.a11y510_search_field))
        await("the Library search field") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        ui.onNode(field, useUnmergedTree = true).performTextReplacement(LIBRARY_WORDS)
        await("the Library field holds the typed words") { editable(field) == LIBRARY_WORDS }
        return PageState(holds = { after ->
            await("the Library tab is current $after") { tabSelected(R.string.library) }
            await("the Library field still holds '$LIBRARY_WORDS' $after") { editable(field) == LIBRARY_WORDS }
        }, cleanUp = { ui.onNode(field, useUnmergedTree = true).performTextReplacement("") })
    }

    /**
     * Apps: the page and, where the apps do not all fit, the grid's place (rememberLazyGridState). A grid that fits after
     * the change is at its top by necessity; one that still scrolls must not be back at its top.
     */
    private fun apps(): PageState {
        pressTab(R.string.apps)
        val apps = InstalledApps(context).list()
        assertTrue("prerequisite: the emulator has launchable apps", apps.isNotEmpty())
        val tiles = apps.map { text(R.string.apps_open, it.label) }.toSet()
        fun listed() = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
            .fetchSemanticsNodes().any { node -> node.config[SemanticsProperties.ContentDescription].any { it in tiles } }
        await("the Apps grid lists the apps") {
            present(text(R.string.apps_title)) && ui.onAllNodes(appsGrid()).fetchSemanticsNodes().size == 1 && listed()
        }
        ui.onNodeWithTag(APPS_GRID).performScrollToNode(hasContentDescription(text(R.string.apps_open, apps.last().label)))
        ui.waitForIdle()
        val scrolled = gridPosition().first > 0f
        return PageState(holds = { after ->
            await("the Apps tab is current $after") { tabSelected(R.string.apps) }
            await("the Apps grid lists the apps $after") {
                present(text(R.string.apps_title)) && ui.onAllNodes(appsGrid()).fetchSemanticsNodes().size == 1 && listed()
            }
            if (scrolled) await("the Apps grid kept its place, not back at its top, $after") {
                gridPosition().let { (value, max) -> max == 0f || value > 0f }
            }
        })
    }

    /** BBS: the Connect screen and a number being typed (the screen is saveable since baseline 102; the number, 552). */
    private fun bbsConnect(): PageState {
        pressTab(R.string.bbs_tab)
        await("the BBS Home") { present(text(BbsR.string.bbs_state_off)) }
        press(text(BbsR.string.bbs_connect))
        await("the Connect screen") { present(text(BbsR.string.bbs_dial_label)) && fields().size == 1 }
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(DIAL_TYPED)
        await("the dial field holds the typed number") { fields() == listOf(DIAL_TYPED) }
        return PageState(holds = { after ->
            await("the BBS tab is current $after") { tabSelected(R.string.bbs_tab) }
            await("the Connect screen still holds '$DIAL_TYPED' $after") {
                present(text(BbsR.string.bbs_dial_label)) && fields() == listOf(DIAL_TYPED)
            }
        })
    }

    /** Manual: typed search words (the place saved with the activity and kept by ManualPlaceKeeper, baseline 178). */
    private fun manual(): PageState {
        pressTab(R.string.manual)
        val field = hasContentDescription(text(R.string.manual_search_name))
        await("the Manual search field") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        ui.onNode(field, useUnmergedTree = true).performTextReplacement(MANUAL_WORDS)
        await("the Manual field holds the typed words") { editable(field) == MANUAL_WORDS }
        return PageState(holds = { after ->
            await("the Manual tab is current $after") { tabSelected(R.string.manual) }
            await("the Manual field still holds '$MANUAL_WORDS' $after") { editable(field) == MANUAL_WORDS }
        }, cleanUp = { ui.onNode(field, useUnmergedTree = true).performTextReplacement("") })
    }

    /** Settings: the tiles page itself (the shell's saveable page). */
    private fun settings(): PageState {
        openTiles()
        return PageState(holds = { after ->
            await("the Settings tiles are shown $after") {
                tabSelected(R.string.settings) && present(text(R.string.tile_arrange_line))
            }
        })
    }

    /** One Settings section: the tile that opens it, what only its page shows, and any state of its own. */
    private class Section(val tile: Int, val shows: List<Int>, val optional: Boolean = false,
        val prepare: (() -> Unit)? = null, val kept: (() -> Boolean)? = null,
        val category: SettingsCategory882 = SettingsCategory882.LIBRARY)

    /**
     * Every Settings section reachable without personal data or the network, each opened from its tile and taken through
     * one flip of [change] (the other value, then back, then the other again): the open section is the shell's saveable
     * section, and Play history keeps its chosen period (rememberSaveable, baseline 497). ScreenScraper is left out: its
     * page reads the account's kept login as it opens.
     */
    private fun walksSettings(change: SystemChange) {
        awaitShell("the first start")
        val reviewShows = listOf(R.string.review_scan_first, R.string.review_empty_title, R.string.review_unavailable,
            R.string.review_nothing_applied)
        val sections = listOf(
            Section(R.string.folders_tile, listOf(R.string.folders_title)),
            Section(R.string.arrange_title, listOf(R.string.arrange_title), category = SettingsCategory882.DEVICE),
            Section(R.string.voice_title, listOf(R.string.voice_title), category = SettingsCategory882.DEVICE),
            Section(R.string.review_title, reviewShows, optional = true),
            Section(R.string.ignored_open, listOf(R.string.review_scan_first, R.string.ignored_footer,
                R.string.review_unavailable), optional = true),
            Section(R.string.cover_style_tile_title_283, listOf(R.string.cover283_title),
                category = SettingsCategory882.LOOK),
            Section(R.string.update495_tile, listOf(R.string.update495_title), optional = true,
                category = SettingsCategory882.MAINTENANCE),
            Section(R.string.history497_tile_title, listOf(R.string.history497_subtitle),
                prepare = {
                    await("Play history's periods") { present(text(R.string.history497_period_all)) }
                    press(text(R.string.history497_period_all))
                    await("Play history shows All time") { allTimeShown() }
                }, kept = ::allTimeShown, category = SettingsCategory882.MAINTENANCE), // moved for BIOS files (baseline 1051)
            Section(R.string.advanced, listOf(R.string.clear_title), category = SettingsCategory882.MAINTENANCE),
        )
        val walked = mutableListOf<Int>()
        SystemChangeSwitch.open(change) { ui.activityRule.scenario.recreate() }.use { switch ->
            for (section in sections) {
                openTiles(section.category)
                // An optional tile is shown or not as a whole, pressable tile titled exactly so.
                if (section.optional && ui.onAllNodesWithText(text(section.tile)).filter(hasClickAction())
                        .fetchSemanticsNodes().isEmpty()) continue
                press(text(section.tile))
                val name = text(section.tile)
                await("the $name section opened") { inSection(section) }
                section.prepare?.invoke()
                switch.flip()
                awaitShell("the ${change.label} change in $name")
                await("the $name section is still open after the ${change.label} change") { inSection(section) }
                section.kept?.let { kept -> await("$name kept its state after the ${change.label} change") { kept() } }
                walked += section.tile
            }
        }
        awaitShell("the ${change.label} change put back")
        assertTrue("every section that is always there was walked ($walked)",
            sections.filterNot { it.optional }.all { it.tile in walked })
    }

    private fun inSection(section: Section): Boolean = tabSelected(R.string.settings) &&
        !present(text(R.string.tile_arrange_line)) &&
        SettingsCategory882.entries.none { present(text(R.string.look872_dropdown, text(it.label))) } &&
        section.shows.any { present(text(it)) }

    /** All time is the period in force once both reads are done: every session, with no "since" date. */
    private fun allTimeShown(): Boolean = !present(text(R.string.history497_reading)) &&
        present(text(R.string.history497_period_everything)) &&
        !present(text(R.string.history497_period_since, "").trim())

    private fun openTiles(category: SettingsCategory882 = SettingsCategory882.DEVICE) {
        pressTab(R.string.settings)
        selectSettingsCategory(ui, category)
        await("the Settings tiles") {
            present(text(R.string.look872_dropdown, text(category.label))) &&
                (category != SettingsCategory882.DEVICE || present(text(R.string.tile_arrange_line)))
        }
    }

    private fun gridPosition(): Pair<Float, Float> {
        val range = ui.onNodeWithTag(APPS_GRID).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return ui.runOnUiThread { range.value() to range.maxValue() }
    }

    private fun appsGrid() = SemanticsMatcher.expectValue(SemanticsProperties.TestTag, APPS_GRID)

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun present(label: String) =
        ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun fields(): List<String> = ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        .map { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }

    private fun editable(field: SemanticsMatcher): String? = ui.onAllNodes(field, useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.EditableText)?.text

    /** One header tab, by its page name and its tab role. */
    private fun tab(name: Int) =
        hasText(text(name)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tabSelected(name: Int): Boolean =
        ui.onAllNodes(tab(name)).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Selected) == true

    private fun pressTab(name: Int) {
        await("the ${text(name)} tab") { ui.onAllNodes(tab(name)).fetchSemanticsNodes().size == 1 }
        ui.onNode(tab(name)).performClick()
        await("the ${text(name)} tab is current") { tabSelected(name) }
    }

    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    /** The shell is drawn again (startup is asynchronous after every rebuild, baseline 260): one of each header tab. */
    private fun awaitShell(what: String) = await("the shell after $what") {
        listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)
            .all { ui.onAllNodes(tab(it)).fetchSemanticsNodes().size == 1 }
    }

    private fun await(what: String, condition: () -> Boolean) {
        try {
            ui.waitUntil(WAIT_MS) { runCatching(condition).getOrDefault(false) }
        } catch (timeout: ComposeTimeoutException) {
            val shown = runCatching {
                ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.take(SHOWN_LABELS)
            }.getOrDefault(emptyList())
            throw AssertionError("$what (shown: $shown)", timeout)
        }
    }

    private fun manifest(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { name -> File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList() }
        .associate { file -> file.relativeTo(context.noBackupFilesDir).invariantSeparatorsPath to
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } }

    private companion object {
        const val WAIT_MS = 20_000L
        const val SHOWN_LABELS = 60
        /** Words no game or topic is called, so the search finds nothing and starts nothing. */
        const val LIBRARY_WORDS = "zq tidewater 552"
        const val MANUAL_WORDS = "controller"
        /** Seven digits: a ten-digit number is needed to dial, so nothing is ever dialled (bbsNumber). */
        const val DIAL_TYPED = "555 0100"
    }
}
