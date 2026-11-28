/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Component controller proof; outer Appearance selection retains its separate1030 route evidence. */
@RunWith(AndroidJUnit4::class)
class ImageController1032Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scene: ImagePublicScene1030
    private lateinit var control: ImageControl1014
    private val keys = ImageKeys1032({ (node(R.string.image1014_back).root as ViewRootForTest).view }) {
        ui.waitForIdle()
    }

    @Before fun ownController1032() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-controller1032-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImagePublicScene1030()
        ui.runOnIdle { control = ImageControl1014(scene.context) }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent { ImageDialog1014(theme, control) } }
        open()
    }

    @After fun releaseController1032() {
        if (::control.isInitialized) {
            keys.cancelHeld()
            ui.runOnIdle { control.close() }
        }
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        if (::scene.isInitialized) {
            ui.waitUntil(10_000) {
                ImagePublicationLane1008.run(scene.journal) { ImageInspected1015 } == ImageInspected1015
            }
            scene.release()
        }
    }

    @Test fun canceledRepeatedAndOrphanARequireOneFreshConfirmation1032() {
        for (id in listOf(R.string.image1014_original, R.string.image1014_png,
            R.string.image1014_back, R.string.image1014_confirm)) reach(id)
        val review = current()
        scene.capture(ImageMode1006.Original)
        val canceled = keys.down(KeyEvent.KEYCODE_BUTTON_A)
        keys.up(KeyEvent.KEYCODE_BUTTON_A, canceled, canceled = true)
        unchanged(review)
        val repeated = keys.down(KeyEvent.KEYCODE_BUTTON_A)
        keys.down(KeyEvent.KEYCODE_BUTTON_A, repeats = 1)
        keys.up(KeyEvent.KEYCODE_BUTTON_A, repeated)
        unchanged(review)
        keys.up(KeyEvent.KEYCODE_BUTTON_A, repeated)
        unchanged(review)
        keys.press(KeyEvent.KEYCODE_BUTTON_A)
        saved()
        val record = scene.completed(ImageMode1006.Original)
        keys.up(KeyEvent.KEYCODE_BUTTON_A, repeated)
        assertEquals(record, scene.completed(ImageMode1006.Original))
    }

    @Test fun heldAFromRetiredReviewCannotConfirmItsReplacement1032() {
        reach(R.string.image1014_confirm)
        val old = current()
        val held = keys.down(KeyEvent.KEYCODE_BUTTON_A)
        ui.runOnIdle { control.back() }
        open()
        assertTrue(current() !== old)
        reach(R.string.image1014_confirm)
        val replacement = current()
        scene.capture(ImageMode1006.Original)
        keys.up(KeyEvent.KEYCODE_BUTTON_A, held)
        unchanged(replacement)
        keys.press(KeyEvent.KEYCODE_BUTTON_A)
        saved()
        scene.completed(ImageMode1006.Original)
    }

    @Test fun controllerChoosesPngAndCanceledBackCannotDismiss1032() {
        reach(R.string.image1014_png)
        keys.press(KeyEvent.KEYCODE_BUTTON_A)
        ready()
        ui.waitUntil(10_000) { current().prepared.output.mode == ImageMode1006.PngCopy }
        val review = current()
        val canceled = keys.down(KeyEvent.KEYCODE_BUTTON_B)
        keys.up(KeyEvent.KEYCODE_BUTTON_B, canceled, canceled = true)
        unchanged(review)
        keys.press(KeyEvent.KEYCODE_BUTTON_B)
        ui.waitUntil(5_000) { ui.runOnIdle { control.owner.view === ImageClosed1013 } }
        assertEquals(ImageJournalMissing1007, scene.journal.read())
        assertTrue(scene.store.operationUris(scene.token).isEmpty())
    }

    @Test fun canceledCenterThenOrphanReleaseCannotReviveConfirmation1033() {
        reach(R.string.image1014_confirm)
        val review = current()
        scene.capture(ImageMode1006.Original)
        val canceled = keys.down(KeyEvent.KEYCODE_DPAD_CENTER)
        keys.up(KeyEvent.KEYCODE_DPAD_CENTER, canceled, canceled = true)
        unchanged(review)
        keys.up(KeyEvent.KEYCODE_DPAD_CENTER, canceled)
        assertSame("Image1033 canceled press must be retired synchronously", review,
            ui.runOnIdle { control.owner.view })
        unchanged(review)
        keys.press(KeyEvent.KEYCODE_DPAD_CENTER)
        saved()
        scene.completed(ImageMode1006.Original)
    }

    private fun open() {
        ui.runOnIdle { control.open(ImageInput1006(scene.token, "Exporter1030", "Notes1030",
            scene.privateScene.look, LookScope955(setOf("backdrop.BOTH")), ImageMode1006.Original)) }
        ready()
        assertTrue("Image1032 opening focuses Back", focused(R.string.image1014_back))
    }

    private fun ready() {
        ui.waitUntil(60_000) { ui.runOnIdle { control.owner.view is ImageReview1013 } }
        ui.waitUntil(10_000) {
            val n = ui.onAllNodesWithText(real.getString(R.string.image1014_back)).fetchSemanticsNodes().singleOrNull()
            val view = (n?.root as? ViewRootForTest)?.view
            view != null && ui.runOnIdle { view.isAttachedToWindow && view.hasWindowFocus() }
        }
        ui.onNodeWithText(real.getString(R.string.image1014_confirm)).assertIsDisplayed()
    }

    private fun current() = ui.runOnIdle { control.owner.view as ImageReview1013 }
    private fun node(id: Int) = ui.onNodeWithText(real.getString(id)).fetchSemanticsNode()
    private fun focused(id: Int) = node(id).config.getOrNull(SemanticsProperties.Focused) == true

    private fun reach(id: Int) {
        repeat(MOVES1032) {
            if (focused(id)) return
            val there = node(id).boundsInWindow
            val from = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                .fetchSemanticsNodes().minByOrNull { it.size.width.toLong() * it.size.height }?.boundsInWindow
            val code = when {
                from == null -> KeyEvent.KEYCODE_DPAD_DOWN
                there.bottom <= from.top -> KeyEvent.KEYCODE_DPAD_UP
                there.top >= from.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
                there.right <= from.left -> KeyEvent.KEYCODE_DPAD_LEFT
                else -> KeyEvent.KEYCODE_DPAD_RIGHT
            }
            keys.press(code)
        }
        assertTrue("Image1032 D-pad must reach " + real.getString(id), focused(id))
    }

    private fun unchanged(review: ImageReview1013) {
        assertSame(review, current())
        assertEquals(ImageJournalMissing1007, scene.journal.read())
        assertTrue(scene.store.operationUris(scene.token).isEmpty())
    }

    private fun saved() {
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.image1014_saved))
            .fetchSemanticsNodes().singleOrNull() != null }
    }
}

private const val MOVES1032 = 12
