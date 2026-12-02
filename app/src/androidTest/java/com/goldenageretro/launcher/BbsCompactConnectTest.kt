/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.ui.BbsPage
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import com.goldenageretro.bbs.android.R as BbsR

/** The available BBS area after a two-row application header on a compact handheld. */
class BbsCompactConnectTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var lease: AndroidBbsTestStorage.Lease? = null
    @get:Rule(order = 0) val storage = object : ExternalResource() {
        override fun before() { lease = AndroidBbsTestStorage.open(context) }
        override fun after() { lease?.close() }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    private fun open() {
        android.util.Log.i("BbsCompact22Test", "seed contact")
        assertTrue(AndroidBbs.book(context).answered("111-222-3333", ByteArray(32) { 1 }, "Saved layout contact"))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            Box(Modifier.requiredSize(768.dp, 240.dp)) {
                BbsPage(ThemeResolver.bundled().resolve(emptyMap()).theme, bbsUiHost())
            }
        } }
        val connect = context.getString(BbsR.string.bbs_connect)
        ui.waitUntil(15_000) {
            ui.onAllNodesWithText(connect).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        android.util.Log.i("BbsCompact22Test", "open Connect")
        ui.onAllNodesWithText(connect).filter(hasClickAction()).onLast().performScrollTo().performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Saved layout contact", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        android.util.Log.i("BbsCompact22Test", "contact composed")
    }

    private fun savedAction(id: Int) = ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onLast()

    private fun fullyVisible(id: Int) {
        val target = savedAction(id)
        android.util.Log.i("BbsCompact22Test", "scroll action $id")
        target.performScrollTo()
        target.assertIsDisplayed()
        val node = target.fetchSemanticsNode()
        assertTrue("The complete saved-contact action must fit, not just a clipped sliver: " +
            "${node.boundsInRoot.height}/${node.size.height}", node.boundsInRoot.height >= node.size.height - 1)
        assertTrue("The action must retain its normal touch target", node.size.height > 30)
    }

    @Test fun savedContactActionsFitAndTouchCanForgetWithoutDialing() {
        open()
        fullyVisible(BbsR.string.bbs_dial)
        fullyVisible(BbsR.string.bbs_forget)
        savedAction(BbsR.string.bbs_forget).performClick()
        ui.waitUntil(10_000) { AndroidBbs.book(context).all().isEmpty() }
        assertEquals(null, AndroidBbs.call)
    }

    @Test fun controllerCanReachAWholeSavedContactActionAndForgetWithoutDialing() {
        open()
        fullyVisible(BbsR.string.bbs_dial)
        val dial = savedAction(BbsR.string.bbs_dial)
        dial.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        dial.assertIsFocused()
        dial.performKeyInput { pressKey(Key.DirectionRight) }
        savedAction(BbsR.string.bbs_forget).assertIsFocused()
        fullyVisible(BbsR.string.bbs_forget)
        savedAction(BbsR.string.bbs_forget).performKeyInput { pressKey(Key.Enter) }
        ui.waitUntil(10_000) { AndroidBbs.book(context).all().isEmpty() }
        assertEquals(null, AndroidBbs.call)
    }
}
