/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Appearance page, unique proof-private look only; never clicks import/export/picture or account actions. */
@RunWith(AndroidJUnit4::class)
class AppearanceLayout872Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var root: File

    @Before fun privateLook() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        root = File(context.filesDir, "appearance872-" + UUID.randomUUID()).apply { check(mkdir()) }
        Appearance.load(File(root, "appearance.json"))
    }

    @After fun detach() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        Appearance.load(context)
    }

    @Test fun finalFontControlsAreReachableWithoutScrollingThePage() {
        mount()
        chooseCategoryIfPresent(text(R.string.look_fonts))
        val first = "Body font ▾"
        if (ui.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty()) {
            pick(first, "Terminal font")
        }
        val node = ui.onAllNodesWithText(text(R.string.look_next_font)).onLast().assertIsDisplayed()
        assertEquals(theme.metric(MetricRole.ACTION), node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        ui.onNodeWithText(text(R.string.look_undo)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look_reset_all)).assertIsDisplayed()
        assertTrue(Appearance.shown.value.overrides.isEmpty())
    }

    @Test fun sharingActionsAreReachableWithoutScrollingThePageOrWriting() {
        mount()
        chooseCategoryIfPresent(text(R.string.look_share))
        for (id in listOf(R.string.look_export, R.string.look_import)) {
            val node = ui.onNodeWithText(text(id)).assertIsDisplayed()
            assertEquals(theme.metric(MetricRole.ACTION), node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        }
        assertTrue(Appearance.shown.value.overrides.isEmpty())
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun unfinishedColourDraftSurvivesOtherPropertiesAndOnlyTheSelectedKeyIsWritten() {
        mount()
        ui.onNode(hasSetTextAction()).performTextReplacement("#12")
        pick("Background ▾", "Accent")
        ui.onNode(hasSetTextAction()).performTextReplacement("#F1CF8E")
        ui.runOnIdle { assertEquals(mapOf("color.accent" to "#F1CF8E"), Appearance.shown.value.overrides) }
        pick("Accent ▾", "Background")
        ui.onNode(hasSetTextAction()).assertTextEquals("#12")
        pick(text(R.string.look_colours) + " ▾", text(R.string.look_fonts))
        pick(text(R.string.look_fonts) + " ▾", text(R.string.look_colours))
        ui.onNode(hasSetTextAction()).assertTextEquals("#12")
        val stored = JSONObject(File(root, "appearance.json").readText()).getJSONObject("look")
            .getJSONObject("overrides")
        assertEquals(1, stored.length())
        assertEquals("#F1CF8E", stored.getString("color.accent"))
    }

    @Test fun refusedColourWriteStaysVisibleAndAnotherExplicitEditKeepsTheDesiredRole() {
        val blocker = File(root, "appearance.json.new").apply { check(mkdir()) }
        mount()
        pick("Background ▾", "Accent")
        ui.onNode(hasSetTextAction()).performTextReplacement("#F1CF8E")
        ui.onNodeWithText(text(R.string.look_not_saved)).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertTextEquals("#F1CF8E")
        assertTrue(Appearance.shown.value.overrides.isEmpty())
        assertTrue(!File(root, "appearance.json").exists())
        check(blocker.delete())
        ui.onNode(hasSetTextAction()).performTextReplacement("#F1CF8F")
        ui.onNodeWithText(text(R.string.look_not_saved)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(mapOf("color.accent" to "#F1CF8F"), Appearance.shown.value.overrides) }
        assertEquals("#F1CF8F", JSONObject(File(root, "appearance.json").readText()).getJSONObject("look")
            .getJSONObject("overrides").getString("color.accent"))
    }

    @Test fun trialControlsStayVisibleAndCancelNeverChangesTheCommittedBytes() {
        assertTrue(Appearance.set("color.accent", "#F1CF8E"))
        val before = File(root, "appearance.json").readBytes()
        Appearance.startTrial("872 trial", Look(mapOf("color.accent" to "#F1CF8F"), emptyMap()))
        mount()
        val controls = listOf(R.string.look_keep, R.string.look_cancel_trial,
            R.string.look_undo, R.string.look_reset_all)
        for (id in controls) {
            val node = ui.onNodeWithText(text(id)).assertIsDisplayed()
            assertEquals(theme.metric(MetricRole.ACTION), node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        }
        ui.onNodeWithText(text(R.string.look_cancel_trial)).performClick()
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        assertNull(Appearance.trying.value)
        ui.runOnIdle { Appearance.startTrial("872 again", Look(mapOf("color.accent" to "#F1CF8F"), emptyMap())) }
        ui.onNodeWithText(text(R.string.look_keep)).performClick()
        ui.runOnIdle { assertNull(Appearance.trying.value) }
        assertEquals("#F1CF8F", JSONObject(File(root, "appearance.json").readText()).getJSONObject("look")
            .getJSONObject("overrides").getString("color.accent"))
    }

    @Test fun backgroundNamesAndIconsRemainReachableWithoutAWriteOrExternalHandoff() {
        mount()
        pick(text(R.string.look_colours) + " ▾", text(R.string.look_background))
        ui.onNodeWithText(text(R.string.look_scope_both) + " ▾").assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look_choose_picture)).assertIsDisplayed()
        pick(text(R.string.look_background) + " ▾", text(R.string.look_named))
        ui.onNodeWithText(text(R.string.look_name_this)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.look872_no_named)).assertIsDisplayed()
        pick(text(R.string.look_named) + " ▾", text(R.string.look_icon_packs))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.look_icon_pack_none))
            .fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(text(R.string.look_icon_pack_none)).assertIsDisplayed()
        assertTrue(Appearance.shown.value.overrides.isEmpty())
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    private fun text(id: Int) = context.getString(id)
    private fun chooseCategoryIfPresent(label: String) {
        val first = text(R.string.look_colours) + " ▾"
        if (ui.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty()) pick(first, label)
    }

    private fun pick(button: String, label: String) {
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
        ui.onNodeWithText(label).assertIsDisplayed().performClick()
    }

    private fun mount() {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { AppearancePage(theme) }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        // The page opens on Elements (baseline 1052); these checks are of the Colours section and the ones after it.
        pick(text(R.string.theming1052_elements) + " ▾", text(R.string.look_colours))
    }
}
