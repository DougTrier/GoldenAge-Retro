/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Rect
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Actual typing must expose the field itself; these checks never reveal or scroll a target after the touch. */
@RunWith(AndroidJUnit4::class)
class ManualImeViewport1205Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)

    @After fun dispose() {
        input.retire()
        manual.dispose()
    }

    private fun show() {
        assertEquals("isolated proof only", "com.goldenageretro.launcher.proof", manual.context.packageName)
        input.attach()
        val slot = UUID.randomUUID()
        manual.show(keeper = manual.keeper(slot), workspace = slot)
        assertTrue("prerequisite: ordinary text, matching the Odin failure",
            ui.activity.resources.configuration.fontScale in 0.99f..1.1f)
        val density = ui.activity.resources.displayMetrics.density
        val width = ui.onMainRoot().fetchSemanticsNode().size.width / density
        assertTrue("prerequisite: the Odin's wide Manual layout, measured $width dp", width >= 600f)
        assertFalse("passive Manual opening never requests the keyboard", manual.keyboardUp())
    }

    private fun typeWithoutTestReveal() {
        manual.assertInView(manual.fieldBox(), "field before the real touch")
        input.touch(manual.fieldBox(), "Manual search")
        input.await("Android shows the real keyboard") { manual.keyboardUp() }
        input.type(QUERY)
        input.await("the raw words reach the actual field") {
            manual.field().config[SemanticsProperties.EditableText].text == QUERY
        }
        val owner = manual.reading
        println("1205 IME geometry: reader=${owner?.scroll?.viewportSize}, " +
            "scroll=${owner?.scroll?.value}/${owner?.scroll?.maxValue}, reveal=${owner?.lastReveal}, " +
            "field=${manual.fieldBox().positionOnScreen}/${manual.fieldBox().size}")
    }

    private fun assertFieldVisible() {
        val field = manual.fieldBox()
        val visible = Rect()
        ui.runOnUiThread { ui.activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
        val minimum = manual.theme.metric(com.goldenageretro.theme.MetricRole.COMPACT) *
            ui.activity.resources.displayMetrics.density
        assertTrue("the field retains its whole activation height", field.size.height >= minimum - 1f)
        manual.assertInView(field, "typing field through every scroll ancestor")
        assertTrue("the typing field is above the keyboard", field.positionOnScreen.y >= visible.top &&
            field.positionOnScreen.y + field.size.height <= visible.bottom)
    }

    @Test fun theRealKeyboardLeavesTheTypingFieldVisibleWithoutATestReveal() {
        show()
        typeWithoutTestReveal()
        input.assertWithin("the app reveals its typing field after the IME resize", 10_000) {
            runCatching { assertFieldVisible() }.isSuccess
        }
        assertTrue("the keyboard stays open", manual.keyboardUp())
        assertFieldVisible()
    }

    @Test fun theClosedKeyboardKeepsTheOrdinaryFieldAndReaderVisible() {
        show()
        assertFieldVisible()
        assertFalse("inspection never opens the keyboard", manual.keyboardUp())
        manual.assertInView(manual.label("Make yourself at home"), "ordinary reader heading")
    }

    @Test fun backRetiresTypingWithoutReopeningTheKeyboardOrLosingTheWords() {
        show()
        typeWithoutTestReveal()
        input.press(KeyEvent.KEYCODE_BACK, "end Manual typing")
        input.assertCloses("Back ends the actual typing session")
        val ended = timeline.mark("typing ended")
        input.assertStaysClosed("after the reader viewport grows again", ended)
        assertEquals("the typed words survive Back", QUERY,
            manual.field().config[SemanticsProperties.EditableText].text)
        assertFieldVisible()
    }

    private companion object {
        const val QUERY = "zzqa0201"
    }
}
