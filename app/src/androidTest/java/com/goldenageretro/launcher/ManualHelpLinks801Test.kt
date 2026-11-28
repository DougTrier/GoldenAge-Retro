/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRelease
import com.goldenageretro.persistence.ManualRestored
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual normal workspace notice plus independent existing-article mapping oracles; proof/operator only. */
@RunWith(AndroidJUnit4::class)
class ManualHelpLinks801Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context801 get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun require801() {
        assertEquals("com.goldenageretro.launcher.proof", context801.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual801-mode"))
    }

    private inner class Fixture801 : AutoCloseable {
        private val slot801 = UUID.randomUUID()
        private val parent801 = SupervisorJob()
        private val errors801 = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        private val facts801: ManualCatalogFacts
        private val session801: ManualPlaces
        private val keeper801: ManualPlaceKeeper
        var reading801: ManualReading? = null

        init {
            require801(); assertTrue(ManualFollow(context801).save(true))
            val catalog801 = ManualSearchTopics.catalog(context801.resources)
            check(catalog801 is ManualCatalog.Ready)
            facts801 = ManualCatalogFacts(MANUAL_CONTENT_REVISION, catalog801.index.topics.map { it.id })
            session801 = runBlocking {
                val opened801 = ManualPlaces.open(context801, slot801)
                check(opened801 is ManualPlacesOpen.Opened); opened801.places
            }
            val handler801 = CoroutineExceptionHandler { _, error801 -> errors801 += error801 }
            keeper801 = ManualPlaceKeeper({ ManualPlaces.open(context801, slot801) },
                CoroutineScope(parent801 + Dispatchers.Main.immediate + handler801))
        }

        fun show801() {
            val theme801 = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity801 ->
                activity801.setContent {
                    CompositionLocalProvider(LocalManualPlaceKeeper provides keeper801,
                        LocalManualReadingProbe provides { reading801 = it }) {
                        FoundationShell(theme801, openHomeSettings = { false })
                    }
                }
            }
            assertTrue("wide workspace prerequisite", ui.activity.resources.configuration.screenWidthDp >= 600)
            ui.onNode(hasText("Manual") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assertIsDisplayed().performClick()
            ui.waitUntil(WAIT801) { reading801 != null && ui.activity.hasWindowFocus() }
            // The initial reading view contains headings; only search results are article-opening actions.
            ui.onNode(hasSetTextAction()).performTextReplacement(context801.getString(R.string.manual_arrange_title))
            val topic801 = paneMatch801(context801.getString(R.string.manual_arrange_title), false)
            ui.waitUntil(WAIT801) { ui.onAllNodes(topic801).fetchSemanticsNodes().isNotEmpty() }
        }

        fun awaitArticle801(topic801: String = "manual.arrange") {
            ui.waitUntil(WAIT801) {
                runBlocking {
                    val place801 = session801.restore(facts801)
                    place801 is ManualRestored.Place && place801.place.open == topic801
                }
            }
            ui.waitUntil(WAIT801) { reading801?.anchorPending == false }
        }

        override fun close() {
            ui.activityRule.scenario.onActivity { it.setContent { } }
            runBlocking {
                assertTrue(keeper801.close(WAIT801)); parent801.cancelAndJoin()
                withTimeout(WAIT801) { session801.drain() }
                assertEquals(ManualRelease.Released, session801.release())
            }
            assertTrue(errors801.isEmpty())
        }
    }

    private fun paneMatch801(text801: String, right801: Boolean): SemanticsMatcher {
        val half801 = ui.runOnIdle { ui.activity.window.decorView.width / 2f }
        return hasText(text801) and hasClickAction() and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
            SemanticsMatcher("requested workspace pane801") {
            (it.positionInRoot.x >= half801) == right801
        }
    }

    private fun paneNode801(text801: String, right801: Boolean): SemanticsNodeInteraction =
        ui.onNode(paneMatch801(text801, right801))

    @Test fun aAnUnmappedSettingExplainsItsMissingHelpWithoutReplacingTheReader() {
        Fixture801().use { fixture801 ->
            fixture801.show801()
            paneNode801(context801.getString(R.string.manual_arrange_title), false)
                .performScrollTo().assertIsDisplayed().performClick()
            fixture801.awaitArticle801()
            val advanced801 = paneNode801(context801.getString(R.string.advanced), true)
            advanced801.performScrollTo().assertIsDisplayed()
            val reader801 = requireNotNull(fixture801.reading801)
            val anchors801 = ui.runOnIdle { reader801.anchorRequests }
            val offset801 = ui.runOnIdle { reader801.scroll.value }
            advanced801.performClick(); ui.waitForIdle()
            assertSame(reader801, fixture801.reading801)
            assertEquals(anchors801, ui.runOnIdle { reader801.anchorRequests })
            assertEquals(offset801, ui.runOnIdle { reader801.scroll.value })
            fixture801.awaitArticle801()
            val back801 = context801.getString(R.string.manual_back_to_results)
            assertTrue(ui.onAllNodes(hasText(back801)).fetchSemanticsNodes().isNotEmpty())
            val image801 = ui.onRoot().captureToImage().asAndroidBitmap()
            File(context801.cacheDir, "manual801-unmapped.png").outputStream().use {
                assertTrue(image801.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            assertTrue("an unmapped setting must explain why the current Manual article stays pinned",
                ui.onAllNodes(hasText("No specific help for this setting.")).fetchSemanticsNodes().isNotEmpty())
            ui.onNode(hasText("No specific help for this setting.")).assertIsDisplayed()
        }
    }

    @Test fun bTheExistingPanelsArticleIsMappedInBothDirections() {
        require801()
        assertEquals("manual.panels", ManualSettingLinks.topic("panels"))
        assertEquals("panels", ManualSettingLinks.section("manual.panels"))
        assertEquals(R.string.panels_title, ManualSettingLinks.label("panels"))
        bundled801("manual.panels")
    }

    @Test fun cTheExistingAchievementsArticleIsMappedInBothDirections() {
        require801()
        assertEquals("manual.achievements", ManualSettingLinks.topic("retroachievements"))
        assertEquals("retroachievements", ManualSettingLinks.section("manual.achievements"))
        assertEquals(R.string.ra_title, ManualSettingLinks.label("retroachievements"))
        bundled801("manual.achievements")
    }

    @Test fun dTheExistingSteamArticleIsMappedInBothDirections() {
        require801()
        assertEquals("manual.steam", ManualSettingLinks.topic("steam"))
        assertEquals("steam", ManualSettingLinks.section("manual.steam"))
        assertEquals(R.string.steam_title, ManualSettingLinks.label("steam"))
        bundled801("manual.steam")
    }

    private fun bundled801(topic801: String) {
        val catalog801 = ManualSearchTopics.catalog(context801.resources)
        check(catalog801 is ManualCatalog.Ready)
        assertEquals(1, catalog801.index.topics.count { it.id == topic801 })
    }

    @Test fun eTheNoticeClearsForPausedMappedAndOverviewContexts() {
        require801()
        val state801 = ManualWorkspaceState(true).apply { openTopic = "manual.arrange"; opened("advanced") }
        val theme801 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent { ManualContextHelp(theme801, state801) } }
        val notice801 = hasText("No specific help for this setting.")
        try {
            ui.onNode(notice801).assertIsDisplayed()
            ui.runOnIdle { state801.followChanged(false) }
            assertTrue(ui.onAllNodes(notice801).fetchSemanticsNodes().isEmpty())
            ui.runOnIdle { state801.followChanged(true) }
            ui.onNode(notice801).assertIsDisplayed()
            ui.runOnIdle { assertTrue(state801.back()) }
            assertTrue(ui.onAllNodes(notice801).fetchSemanticsNodes().isEmpty())
            ui.runOnIdle { state801.opened("arrange") }
            assertTrue(ui.onAllNodes(notice801).fetchSemanticsNodes().isEmpty())
            assertEquals("manual.arrange", state801.openTopic)
            assertNull(state801.followRequest)
        } finally { ui.activityRule.scenario.onActivity { it.setContent { } } }
    }

    @Test fun fRelatedHelpWaitsForExplicitActivationAndDoesNotReplaceSettings() {
        require801(); bundled801("manual.copies")
        val state801 = ManualWorkspaceState(true).apply { openTopic = "manual.arrange"; opened("storage") }
        val theme801 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent { ManualContextHelp(theme801, state801) } }
        try {
            val related801 = ui.onNode(hasText("Related help: Copies of network games"))
            related801.assertIsDisplayed()
            assertNull("a related category must never open automatically", state801.followRequest)
            // Both changes happen before the next composition: equal route contents still need a fresh ticket.
            ui.runOnIdle { assertTrue(state801.back()); state801.opened("storage") }
            val route801 = ui.runOnIdle { state801.settingsRoute }
            related801.performClick()
            assertEquals("manual.copies", state801.followRequest?.topicId)
            assertSame(route801, state801.settingsRoute)
            assertEquals("manual.arrange", state801.openTopic)
            assertNull("the subset is not a full Storage mapping", ManualSettingLinks.topic("storage"))
        } finally { ui.activityRule.scenario.onActivity { it.setContent { } } }
    }

    @Test fun gAStaleRelatedTicketCannotReviveAfterReturningToTheSameSection() {
        require801()
        val state801 = ManualWorkspaceState(true).apply { opened("storage") }
        val old801 = ManualRelatedHelp(state801)
        assertTrue(state801.back()); state801.opened("storage")
        assertFalse(old801.open()); assertNull(state801.followRequest)
        val current801 = ManualRelatedHelp(state801)
        assertTrue(current801.open())
        val request801 = state801.followRequest
        assertEquals("manual.copies", request801?.topicId)
        assertFalse("repeat activation must not replace the pending request", current801.open())
        assertSame(request801, state801.followRequest)
        state801.followRequest = null; state801.openTopic = "manual.copies"
        assertFalse("the shown topic must not be reopened", current801.open())
    }

    @Test fun hPausedRetiredAndManualOriginTicketsCannotNavigate() {
        require801()
        val state801 = ManualWorkspaceState(true).apply { opened("storage") }
        val paused801 = ManualRelatedHelp(state801)
        state801.followChanged(false)
        assertFalse(paused801.open()); assertNull(state801.followRequest)
        state801.followChanged(true)
        val retired801 = ManualRelatedHelp(state801); retired801.retire()
        assertFalse(retired801.open()); assertNull(state801.followRequest)
        val origin801 = ManualRelatedHelp(state801); state801.goTo("storage")
        assertFalse(origin801.open()); assertNull(state801.followRequest)
        assertNull(ManualRelatedHelp(ManualWorkspaceState(true).apply { opened("advanced") }).topicId)
    }

    private fun destination801(title801: Int, topic801: String, label801: Int) {
        Fixture801().use { fixture801 ->
            fixture801.show801()
            val titleText801 = context801.getString(title801)
            ui.onNode(hasSetTextAction()).performTextReplacement(titleText801)
            paneNode801(titleText801, false).performScrollTo().assertIsDisplayed().performClick()
            fixture801.awaitArticle801(topic801)
            val go801 = context801.getString(R.string.workspace_go_to, context801.getString(label801))
            val action801 = ui.onNode(hasText(go801) and hasClickAction())
            action801.performScrollTo().assertIsDisplayed()
            val reader801 = requireNotNull(fixture801.reading801)
            val anchors801 = ui.runOnIdle { reader801.anchorRequests }
            val offset801 = ui.runOnIdle { reader801.scroll.value }
            action801.performClick(); ui.waitForIdle()
            val image801 = ui.onRoot().captureToImage().asAndroidBitmap()
            File(context801.cacheDir, "manual801-$topic801.png").outputStream().use {
                assertTrue(image801.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            val half801 = ui.runOnIdle { ui.activity.window.decorView.width / 2f }
            val landing801 = hasText(context801.getString(label801)) and
                SemanticsMatcher("right destination title801") { it.positionInRoot.x >= half801 }
            ui.onNode(landing801).assertIsDisplayed()
            assertSame(reader801, fixture801.reading801)
            assertEquals(anchors801, ui.runOnIdle { reader801.anchorRequests })
            assertEquals(offset801, ui.runOnIdle { reader801.scroll.value })
            fixture801.awaitArticle801(topic801)
        }
    }

    @Test fun iThePanelsArticleOpensItsActualSettingsPageWithoutMovingTheReader() {
        destination801(R.string.manual617_panels_title, "manual.panels", R.string.panels_title)
    }

    @Test fun jTheAchievementsArticleOpensItsActualSettingsPageWithoutMovingTheReader() {
        destination801(R.string.manual617_achievements_title, "manual.achievements", R.string.ra_title)
    }

    @Test fun kTheSteamArticleOpensItsActualSettingsPageWithoutMovingTheReader() {
        destination801(R.string.manual617_steam_title, "manual.steam", R.string.steam_title)
    }

    @Test fun lScrollingSettingsToItsLastControlKeepsTheNonzeroManualPlace() {
        Fixture801().use { fixture801 ->
            fixture801.show801()
            paneNode801(context801.getString(R.string.manual_arrange_title), false).performScrollTo().performClick()
            fixture801.awaitArticle801()
            paneNode801(context801.getString(R.string.advanced), true).performScrollTo().performClick()
            ui.waitForIdle()
            val reader801 = requireNotNull(fixture801.reading801)
            runBlocking {
                withContext(Dispatchers.Main.immediate) {
                    reader801.scroll.scrollTo(minOf(100, reader801.scroll.maxValue))
                }
            }
            val offset801 = ui.runOnIdle { reader801.scroll.value }
            assertTrue("the actual Manual place must be nonzero", offset801 > 0)
            val anchors801 = ui.runOnIdle { reader801.anchorRequests }
            ui.onNode(hasText(context801.getString(R.string.clear_hold))).performScrollTo().assertIsDisplayed()
            assertSame(reader801, fixture801.reading801)
            assertEquals("Settings scroll must not move the Manual", offset801, ui.runOnIdle { reader801.scroll.value })
            assertEquals(anchors801, ui.runOnIdle { reader801.anchorRequests })
            fixture801.awaitArticle801()

            val go801 = context801.getString(R.string.workspace_go_to, context801.getString(R.string.arrange_title))
            ui.onNode(hasText(go801) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
            ui.waitForIdle()
            ui.onNode(hasText(context801.getString(R.string.workspace_return)) and hasClickAction())
                .performScrollTo().assertIsDisplayed().performClick()
            ui.waitForIdle()
            assertSame("Return keeps the same reader", reader801, fixture801.reading801)
            assertEquals("Return keeps the nonzero reading position", offset801,
                ui.runOnIdle { reader801.scroll.value })
            assertEquals("Return does not request a new reading anchor", anchors801,
                ui.runOnIdle { reader801.anchorRequests })
            fixture801.awaitArticle801()
        }
    }

    private companion object { const val WAIT801 = 15_000L }
}
