/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.R as BbsR
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.PlatformMenu
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.NumberFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-25, IA-28.
/**
 * The shell and platform menu keep their behaviour once their layout is split into smaller parts (baseline 144;
 * INV-21/23/44/51/90/96/199): every page is one tab away under its unchanged label; Back leaves a Settings section
 * before the page; the Settings section, the Apps page, the compact Manual's Settings pane and the Manual page's scroll
 * position survive actual activity recreation; a paused library stays paused while Settings, the Manual and Apps stay
 * reachable; and a menu with no game missing art, empty or with every game's art present, never starts a scrape.
 * Actual shipped theme and resources; the menu cases use the existing disposable GenreEditorFixture context.
 */
@RunWith(AndroidJUnit4::class)
class FoundationDecompositionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    init {
        // A temporary menu context can close its store; the shared art owner must keep the app's context.
        GameArt.shared(instrumentation.targetContext)
    }

    private fun text(id: Int) = ui.activity.getString(id)
    private fun shown(label: String) =
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    /**
     * The header tab reading [id], once the shell shows it and the window holds focus. October 14, on the Thor and the
     * Odin: the class's first tap came before the window had focus, and Android refused the touch ("Failed to inject
     * touch input").
     */
    private fun tab(id: Int): androidx.compose.ui.test.SemanticsNodeInteraction {
        ui.waitUntil(15_000) {
            var focused = false
            ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
            focused && ui.onAllNodesWithText(text(id)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        return ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst()
    }
    private fun back() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    /** Recreates the actual activity and waits until [label] is drawn again in the new instance. */
    private fun recreateUntilShown(label: String) {
        ui.activityRule.scenario.recreate()
        ui.waitUntil(10_000) { shown(label) }
    }

    /** The configuration's width and the drawn Compose surface's width, in dp, of the current activity. */
    private fun widthsDp(): Pair<Int, Float> {
        var configured = 0
        var density = 1f
        ui.activityRule.scenario.onActivity {
            configured = it.resources.configuration.screenWidthDp
            density = it.resources.displayMetrics.density
        }
        return configured to ui.onMainRoot().fetchSemanticsNode().size.width / density
    }

    private fun compact(): Boolean = runCatching { widthsDp().let { (configured, drawn) ->
        configured < COMPACT_DP && drawn < COMPACT_DP } }.getOrDefault(false)

    /**
     * Runs [block] while this activity itself asks for portrait through its own requested orientation (no system
     * rotation, display or scale setting is changed), and restores its original request afterwards. The width is
     * asserted, never assumed: a profile that cannot draw the shell narrower than 600 dp fails here, by name.
     */
    private fun inOwnPortrait(block: () -> Unit) {
        var original = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        ui.activityRule.scenario.onActivity {
            original = it.requestedOrientation
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        try {
            runCatching { ui.waitUntil(10_000) { compact() } }
            assertCompact("after the activity asked for portrait")
            block()
        } finally {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = original }
        }
    }

    private fun assertCompact(moment: String) {
        val (configured, drawn) = widthsDp()
        assertTrue("prerequisite: a compact (< $COMPACT_DP dp) shell $moment; configuration $configured dp, " +
            "drawn $drawn dp", configured < COMPACT_DP && drawn < COMPACT_DP)
    }

    /** The Manual page's own scroller: the scrollable node holding the Manual's title. */
    private fun manualScroller() =
        ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(text(R.string.manual_title))))

    private fun manualRange() = manualScroller().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

    private fun openCompactManual() {
        tab(R.string.manual).performClick()
        ui.waitUntil(5_000) { shown(text(R.string.manual_title)) }
        // Only the compact Manual has the pane switch.
        ui.waitUntil(5_000) { shown(text(R.string.settings_pane)) }
    }

    @Test fun everyHeaderTabKeepsItsLabelAndOpensItsPage() {
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme) { false } } }
        val destinations = listOf(
            R.string.bbs_tab to { shown(text(BbsR.string.bbs_state_off)) || shown(text(BbsR.string.bbs_state_on)) },
            R.string.apps to { shown(text(R.string.apps_title)) },
            R.string.manual to { shown(text(R.string.manual_title)) },
            R.string.settings to { shown(text(R.string.tile_arrange_line)) },
            R.string.library to { shown(text(R.string.browser_search)) },
        )
        for ((label, page) in destinations) {
            tab(label).assertHasClickAction().performClick()
            if (label == R.string.settings) selectSettingsCategory(ui, SettingsCategory882.DEVICE)
            ui.waitUntil(10_000) { page() }
        }
        assertEquals("the shipped tab labels", listOf("BBS", "Library", "Apps", "Manual", "Settings"),
            listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)
                .map { text(it) })
    }

    @Test fun backLeavesTheSettingsSectionBeforeReturningToLibrary() {
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme) { false } } }
        tab(R.string.settings).performClick()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(text(R.string.tile_arrange_line)) }
        ui.onNodeWithText(text(R.string.voice_title)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) { shown(text(R.string.voice_results_later)) }
        back()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(text(R.string.tile_arrange_line)) }
        assertFalse("still Settings, not the Library", shown(text(R.string.browser_search)))
        back()
        ui.waitUntil(5_000) { shown(text(R.string.browser_search)) }
    }

    @Test fun theSettingsSectionSurvivesActivityRecreation() {
        tab(R.string.settings).performClick()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(text(R.string.tile_arrange_line)) }
        ui.onNodeWithText(text(R.string.voice_title)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) { shown(text(R.string.voice_results_later)) }
        recreateUntilShown(text(R.string.voice_results_later))
        assertFalse("the section, not the tiles", shown(text(R.string.tile_arrange_line)))
        back()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(text(R.string.tile_arrange_line)) }
    }

    @Test fun theAppsPageSurvivesActivityRecreation() {
        tab(R.string.apps).performClick()
        ui.waitUntil(10_000) { shown(text(R.string.apps_title)) }
        recreateUntilShown(text(R.string.apps_title))
        assertFalse("not the Library", shown(text(R.string.browser_search)))
    }

    @Test fun theCompactManualsSettingsPaneSurvivesActivityRecreation() = inOwnPortrait {
        openCompactManual()
        assertCompact("before the pane switch is pressed")
        ui.onNodeWithText(text(R.string.settings_pane)).scrollIfNeeded().assertHasClickAction().performClick()
        ui.waitUntil(5_000) { shown(text(R.string.settings_message)) }
        assertFalse("the Settings pane replaces the Manual", shown(text(R.string.manual_title)))
        recreateUntilShown(text(R.string.settings_message))
        assertCompact("after recreation")
        assertFalse("still the Settings pane, not the Manual", shown(text(R.string.manual_title)))
        assertFalse("the switch now offers the Manual back", shown(text(R.string.settings_pane)))
    }

    @Test fun theCompactManualPagesScrollPositionSurvivesActivityRecreation() = inOwnPortrait {
        openCompactManual()
        assertCompact("before the Manual is scrolled")
        // To the end in steps: since baseline 618 the page can be longer than one step.
        repeat(8) {
            if (manualRange().let { it.value() < it.maxValue() || it.maxValue() == 0f }) {
                manualScroller().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, SCROLL_TO_END) }
                ui.waitForIdle()
            }
        }
        val scrolled = manualRange()
        assertTrue("prerequisite: the compact Manual overflows its page and is at its end",
            scrolled.value() > 0f && scrolled.value() == scrolled.maxValue())
        recreateUntilShown(text(R.string.manual_title))
        assertCompact("after recreation")
        ui.waitForIdle()
        // Decision 23 (October 13), C1: the same place, not the exact pixel; the place here is the end.
        val restored = manualRange()
        // Decision 23, C1: the same place, not the exact pixel; the end may round by a pixel or two (October 14: 45,749 of
        // 45,750 on the Odin, 119,857 of 119,859 on the Thor).
        assertTrue("the same build restores the Manual page's place, its end (${restored.value()} of ${restored.maxValue()})",
            kotlin.math.abs(restored.maxValue() - restored.value()) <= END_SLACK_PX)
    }

    @Test fun aPausedLibraryAndVoiceStayPausedWhileOtherPagesStayReachable() {
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme, libraryPaused = true) { false } } }
        val paused = text(R.string.paused_title)
        ui.waitUntil(5_000) { shown(paused) }
        assertFalse("no library is read", shown(text(R.string.browser_search)))
        tab(R.string.settings).performClick()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(text(R.string.tile_arrange_line)) }
        ui.onNodeWithText(text(R.string.voice_title)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) { shown(paused) }
        assertFalse("Voice search stays paused", shown(text(R.string.voice_results_later)))
        tab(R.string.manual).performClick()
        ui.waitUntil(5_000) { shown(text(R.string.manual_title)) }
        tab(R.string.apps).performClick()
        ui.waitUntil(10_000) { shown(text(R.string.apps_title)) }
        tab(R.string.library).performClick()
        ui.waitUntil(5_000) { shown(paused) }
        assertFalse(shown(text(R.string.browser_search)))
    }

    @Test fun aMenuWithNoGameMissingArtNeverStartsAScrape() {
        // The app's one art loader, bound to the app as the shipped app binds it, never to the disposable context.
        GameArt.shared(instrumentation.targetContext)
        val fixture = GenreEditorFixture()
        val scrapes = AtomicInteger()
        val hides = AtomicInteger()
        val dismissals = AtomicInteger()
        try {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) {
                    PlatformMenu(theme, "Cloud Harbor", emptyList(), { scrapes.incrementAndGet() },
                        { hides.incrementAndGet() }, { dismissals.incrementAndGet() }, screenScraperReady = true)
                }
            }
            val none = fixture.context.getString(R.string.batch_scrape_all_none)
            ui.waitUntil(5_000) {
                runCatching { ui.onAllNodesWithText(none).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
            }
            ui.onNodeWithText(fixture.context.getString(R.string.batch_scrape_all)).performClick()
            ui.waitForIdle()
            assertEquals("zero games without art start no scrape", 0, scrapes.get())
            assertEquals(0, hides.get())
            assertEquals(0, dismissals.get())
            assertTrue(ui.onAllNodesWithText(none).fetchSemanticsNodes().isNotEmpty())
        } finally {
            ui.activity.setContent { }
            ui.waitForIdle()
            fixture.close()
        }
    }

    @Test fun aMenuWhoseEveryGameHasArtNeverStartsAScrape() {
        val target = instrumentation.targetContext
        GameArt.shared(target)
        val games = (1..2).map {
            LibraryGamePreview(UUID.randomUUID(), "gba", "Cloud Harbor $it", LibraryTitleSource.SOURCE_LABEL,
                false, false, false, 0, 0, 1, true)
        }
        val fixture = GenreEditorFixture()
        val scrapes = AtomicInteger()
        val hides = AtomicInteger()
        val dismissals = AtomicInteger()
        try {
            // Each fresh game's picture, kept through the scraper's own store (the LibraryBrowserTest fixture route).
            games.forEach { game ->
                ScrapedMedia(target).save(game.gameId.toString(),
                    ScrapedGame(null, null, null, null, null, emptyMap()), mapOf(MediaKind.BOX to png()))
            }
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) {
                    PlatformMenu(theme, "Cloud Harbor", games, { scrapes.incrementAndGet() },
                        { hides.incrementAndGet() }, { dismissals.incrementAndGet() }, screenScraperReady = true)
                }
            }
            val numbers = NumberFormat.getIntegerInstance()
            val counted = fixture.context.getString(R.string.batch_menu_counts,
                fixture.context.resources.getQuantityString(R.plurals.batch_games, 2, numbers.format(2)),
                numbers.format(0))
            // The menu's own count, read from the art it found: two games, none without art.
            ui.waitUntil(10_000) { shown(counted) }
            assertTrue(shown(fixture.context.getString(R.string.batch_scrape_all_none)))
            ui.onNodeWithText(fixture.context.getString(R.string.batch_scrape_all)).performClick()
            ui.waitForIdle()
            assertEquals("games that all have art start no scrape", 0, scrapes.get())
            assertEquals(0, hides.get())
            assertEquals(0, dismissals.get())
            ui.onNodeWithText(fixture.context.getString(R.string.batch_hide_platform)).assertHasClickAction()
        } finally {
            ui.activity.setContent { }
            ui.waitForIdle()
            games.forEach { File(target.filesDir, "scraped/${it.gameId}").deleteRecursively() }
            instrumentation.runOnMainSync { games.forEach { GameArt.shared(target).changed(it.gameId.toString()) } }
            fixture.close()
        }
    }

    private fun png(): ByteArray = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).let { bitmap ->
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private companion object {
        /** NARROW in Parts.kt and ManualWorkspace's own split: below this the Manual shows one pane at a time. */
        const val COMPACT_DP = 600
        /** How far from its end a restored end may round. */
        const val END_SLACK_PX = 4f

        /** Further than any page scrolls; the scroller stops at its end. */
        const val SCROLL_TO_END = 100_000f
    }
}
