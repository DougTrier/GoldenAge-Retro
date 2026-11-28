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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.HeaderTab
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.Page
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1052 on the actual Theming page, with a proof-private look only. INV-633: "Match all" is one Undo step that
 * shares a value and lets go of each element's own. INV-636: a renamed word is shown while the original stays the
 * accessible name; a word is kept once typing settles and an empty word is never kept. Element and word values travel
 * in a shared package beyond the 64 role values.
 */
@RunWith(AndroidJUnit4::class)
class ThemingPage1052Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var root: File

    @Before fun privateLook() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        root = File(context.filesDir, "theming1052-" + UUID.randomUUID()).apply { check(mkdir()) }
        Appearance.load(File(root, "appearance.json"))
    }

    @After fun detach() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        Appearance.load(context)
        root.deleteRecursively()
    }

    /** Forced red: committing each key alone leaves one element's own value behind after a single Undo. */
    @Test fun matchAllIsOneUndoStepThatLetsGoOfEachElementsOwnValue() {
        assertTrue(Appearance.set("el.playButton.round", "10"))
        assertTrue(Appearance.set("el.button.round", "20"))
        val before = Appearance.shown.value.overrides
        mount()
        ui.onNodeWithText(text(R.string.theming1052_elements) + " ▾").assertIsDisplayed()
        pick(text(R.string.theming1052_el_primary) + " ▾", text(R.string.theming1052_el_play))
        ui.onNodeWithText(text(R.string.theming1052_round)).performClick()
        ui.onNodeWithText(text(R.string.theming1052_match_all_off)).performClick()
        ui.runOnIdle { assertEquals(mapOf("all.round" to "10"), Appearance.shown.value.overrides) }
        ui.onNodeWithText(text(R.string.theming1052_match_all_on)).assertIsDisplayed()
        assertTrue(Appearance.undo())
        ui.runOnIdle { assertEquals(before, Appearance.shown.value.overrides) }
    }

    @Test fun aWordIsKeptOnceTypingSettlesAndAnEmptyWordNeverIs() {
        mount()
        pick(text(R.string.theming1052_elements) + " ▾", text(R.string.theming1052_words))
        val field = hasSetTextAction() and hasText(text(R.string.library))
        ui.onNode(field).performTextReplacement("Games")
        ui.waitUntil(5_000) { ui.runOnIdle { Appearance.shown.value.overrides["label.tabLibrary"] == "Games" } }
        ui.onNode(hasSetTextAction() and hasText("Games")).performTextReplacement("")
        ui.mainClock.advanceTimeBy(THEMING_SETTLE_MS * 4)
        ui.runOnIdle { assertEquals("Games", Appearance.shown.value.overrides["label.tabLibrary"]) }
        assertTrue(Appearance.undo())
        ui.runOnIdle { assertTrue(Appearance.shown.value.overrides.isEmpty()) }
    }

    /** INV-636. Forced red: without the original as its description, a reader hears only the person's word. */
    @Test fun aRenamedTabShowsTheWordAndKeepsTheOriginalForScreenReaders() {
        val renamed = ThemeResolver.bundled().resolve(mapOf("label.tabLibrary" to "Games")).theme
        ui.activityRule.scenario.onActivity { it.setContent {
            HeaderTab(text(R.string.library), renamed, Page.LIBRARY, Page.BBS, false, ThemeLabel.TAB_LIBRARY) {}
        } }
        ui.onNode(hasText("Games") and hasContentDescription(text(R.string.library)), useUnmergedTree = false).assertIsDisplayed()
    }

    /** Element and word values travel in a shared package past the 64 role values, and every part fits one selection. */
    @Test fun aSharedPackageCarriesEveryElementAndWordValue() {
        val values = ThemeResolver.elementKeys().associateWith { key ->
            val parts = key.split('.')
            if (parts[0] == "label") return@associateWith "Word"
            val property = ElementProperty.entries.first { it.key == parts.last() }
            val element = ThemeElement.entries.firstOrNull { it.key == parts[1] }
            when {
                property in setOf(ElementProperty.FILL, ElementProperty.CONTENT, ElementProperty.BORDER) -> "#203040"
                element != null -> element.range(property)!!.start.toString()
                else -> ThemeElement.entries.mapNotNull { it.range(property)?.start }.max().toString()
            }
        }
        assertTrue("every value is one the theme accepts",
            ThemeResolver.bundled().resolve(values).rejectedKeys.isEmpty())
        assertTrue("more than the 64 role values", values.size > 64)
        assertTrue("one selection can hold every part", LookParts955.supported.size <= LookParts955.MAX_COMPONENTS)
        val json = JSONObject().put("schemaVersion", 2).put("minimumFeatureVersion", 2)
            .put("scope", JSONArray(values.keys.toList())).put("elementCredits", JSONObject())
            .put("name", "Theming 1052").put("author", "").put("credits", "")
            .put("overrides", JSONObject(values as Map<*, *>)).put("backdrops", JSONObject()).put("pictures", JSONObject())
        val read = ScopedLookPackage955.read(context, json)
        assertTrue("$read", read is PackageRead.Ready)
        assertEquals(values, (read as PackageRead.Ready).look.overrides)
    }

    private fun text(id: Int) = context.getString(id)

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
                Box(Modifier.requiredSize(785.dp, 600.dp)) { AppearancePage(theme) }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
