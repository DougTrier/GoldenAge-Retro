/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.WindowInsets
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.hamcrest.CoreMatchers.equalTo
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith

/** Real UI/provider with an independent host SHA observation; no personal sources or device settings. */
@RunWith(AndroidJUnit4::class)
class ImagePublish1015Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val errors = ErrorCollector()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var scene: ImagePublishScene1015
    private var hideKeyboard: () -> Unit = {}

    @Before fun ownPublication1015() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-publish1015-mode"))
        val library = hasText(real.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        scene = ImagePublishScene1015(real)
    }

    @After fun releasePublication1015() {
        try {
            ui.activityRule.scenario.onActivity { it.setContent {} }
            ui.waitForIdle()
            if (::scene.isInitialized) {
                val cleanup = runCatching {
                    ui.waitUntil(10_000) { scene.cleanupAttempt() }
                    assertTrue("Generated export cleanup must complete before proof removal", scene.cleaned)
                }
                cleanup.exceptionOrNull()?.let {
                    File(scene.handoff, "cleanup.json").writeText(JSONObject().put("token", scene.token)
                        .put("cleaned", false).put("error", it.javaClass.simpleName).toString())
                }
                cleanup.getOrThrow()
            }
        } finally {
            AppearancePictures.testRoot = null
            Appearance.load(real)
        }
    }

    private fun mount1015() {
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            SideEffect { hideKeyboard = { focus.clearFocus(force = true); keyboard?.hide() } }
            CompositionLocalProvider(LocalContext provides scene.context,
                LocalActivityResultRegistryOwner provides activity) { AppearancePage(theme) }
        } }
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.theming1052_elements)))
            .performClick()
        click1015(real.getString(R.string.look_share))
        val fields = ui.onAllNodes(hasSetTextAction())
        assertEquals(3, fields.fetchSemanticsNodes().size)
        fields[0].performTextReplacement(scene.name)
        fields[1].performTextReplacement("Synthetic1015")
        fields[2].performTextReplacement("Notes1015")
        ui.runOnIdle { hideKeyboard() }
        ui.waitUntil(5_000) { ui.runOnIdle {
            ui.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
        } }
    }

    private fun ready1015(text: String, timeout: Long = 5_000) {
        ui.waitUntil(timeout) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().singleOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }
    }

    private fun click1015(text: String) {
        ready1015(text)
        val target = ui.onNodeWithText(text)
        if (!target.isDisplayed()) target.performScrollTo()
        target.assertIsDisplayed().performClick()
    }

    private fun selectImage1015() {
        click1015(real.getString(R.string.look955_whole))
        click1015(real.getString(R.string.look955_none))
        click1015(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories)))
        click1015(real.getString(R.string.look955_elements))
        click1015(real.getString(R.string.look955_checked, real.getString(R.string.look_scope_both), 0, 1))
        click1015(real.getString(R.string.look955_done))
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(real.getString(R.string.look955_choose)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun statusAction1015(label: Int) {
        val text = real.getString(label)
        ready1015(text)
        val before = (ui.onNodeWithText(text).fetchSemanticsNode().root as ViewRootForTest).view
        ui.onNodeWithText(text).performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(5_000) {
            val node = ui.onAllNodesWithText(text).fetchSemanticsNodes().singleOrNull()
            val host = (node?.root as? ViewRootForTest)?.view
            host != null && host !== before && ui.runOnIdle { host.hasWindowFocus() }
        }
    }

    private fun contains1015(text: String): Boolean = ui.onAllNodesWithText(text, substring = true)
        .fetchSemanticsNodes().isNotEmpty()

    private fun capture1015(name: String) {
        val bitmap = ui.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(scene.handoff, name).outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun actualImageAndCreditsPublishAndFailedContinuationCannotLookSaved1015() {
        val before = scene.saved.readBytes()
        mount1015()
        selectImage1015()
        click1015(real.getString(R.string.image1014_export))
        ready1015(real.getString(R.string.image1014_original))
        ui.onNodeWithText("Protected original1015", substring = true).performScrollTo().assertIsDisplayed()
        scene.freezeExpected()
        assertArrayEquals(before, scene.saved.readBytes())
        click1015(real.getString(R.string.image1014_confirm))
        ready1015(real.getString(R.string.image1014_saved), timeout = 30_000)
        val record = scene.completed()
        ui.waitUntil(30_000) { scene.acknowledged() }
        val names = contains1015(record.plan.image.name) && contains1015(record.plan.credits.name)
        capture1015("published.png")
        statusAction1015(R.string.image1014_refresh)
        val history = contains1015("Completed export record") &&
            !contains1015(real.getString(R.string.image1014_failed))
        scene.removeGeneratedImage(record)
        statusAction1015(R.string.image1014_continue)
        val refused = contains1015(real.getString(R.string.image1014_failed)) &&
            !contains1015(real.getString(R.string.image1014_saved))
        capture1015("absent1015.png")
        assertEquals(ImageJournalLoaded1007(record), ImageJournal1007(scene.context).read())
        assertArrayEquals(before, scene.saved.readBytes())
        assertArrayEquals(scene.source, AppearancePictures.original(scene.context, scene.sourceHash))
        errors.checkThat("Saved status must identify both actual output files", names, equalTo(true))
        errors.checkThat("Refresh must distinguish a historical receipt from fresh verified publication", history,
            equalTo(true))
        errors.checkThat("A refused continuation cannot retain a fresh Saved presentation", refused, equalTo(true))
    }
}
