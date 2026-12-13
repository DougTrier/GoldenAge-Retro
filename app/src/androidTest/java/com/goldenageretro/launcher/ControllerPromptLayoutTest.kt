/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ControllerLayouts
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The in-window question consumes controller input before Compose. Exercise its actual owner and drawn surface. */
@RunWith(AndroidJUnit4::class)
class ControllerPromptLayoutTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val notNow = context.getString(R.string.voice_not_now)
    private lateinit var owner: ControllerLearning

    @Test fun compactRtlWriteFailurePinsRetryWhileTheMessageScrollsAndLibraryRemainsUsable() {
        checkFailure(ControllerFeedback1203.WriteFailed, R.string.controller_buttons_write_failed1203)
    }

    @Test fun compactRtlLostChoicesRemainReadableWithoutOfferingAnIneligibleRetry() {
        checkFailure(ControllerFeedback1203.RetentionFailed, R.string.controller_buttons_retention_failed1203)
    }

    private fun checkFailure(expected: ControllerFeedback1203, messageId: Int) {
        val failedWrite = expected == ControllerFeedback1203.WriteFailed
        val digest = ControllerLayouts.digest("banner")
        val attempt = ControllerAttempt1203(digest, KeyEvent.KEYCODE_BUTTON_Y, ControllerWrite1203.Failed)
        val saved = ControllerLearningSnapshot1203.encode(
            if (failedWrite) listOf(attempt) else emptyList(), unavailable = !failedWrite,
        )
        val writes = AtomicInteger()
        val access = object : ControllerLearningAccess {
            override suspend fun all() = emptyMap<String, Int>()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                check(digest == attempt.digest && yKeyCode == attempt.key)
                writes.incrementAndGet()
            }
        }
        val message = context.getString(messageId)
        val retry = context.getString(R.string.controller_buttons_retry1203)
        val library = context.getString(R.string.library)
        var visits = 0
        lateinit var state: ControllerLearningState1203
        ui.setContent {
            val scope = rememberCoroutineScope()
            val current = remember { ControllerLearningState1203(scope, access, saved) }
            SideEffect { state = current }
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    ControllerQuestionLayer(
                        theme, null, onShown = {}, onNotNow = {}, foreground = { true },
                        feedback = current.feedback, retryAvailable = current.canRetry, onRetry = current::retry,
                    ) {
                        Box(Modifier.fillMaxSize().testTag("shell")) {
                            Action(library, theme, compact = true) { visits++ }
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        ui.waitUntil(10_000) { state.initialRead.isCompleted }
        ui.runOnIdle {
            assertEquals(expected, state.feedback)
            assertEquals(failedWrite, state.canRetry)
        }
        val action = ui.onNodeWithText(retry)
        val pinned = if (failedWrite) {
            ui.onNodeWithText(retry, useUnmergedTree = true).assertWholeLabel(retry)
            action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.also {
                assertTrue(it.height >= theme.metric(MetricRole.ACTION) - 1f)
            }
        } else {
            action.assertDoesNotExist()
            null
        }
        val reader = ui.onNode(hasScrollAction())
        val viewport = reader.fetchSemanticsNode()
        val range = viewport.config[SemanticsProperties.VerticalScrollAxisRange]
        val shell = ui.onNodeWithTag("shell").fetchSemanticsNode().boundsInRoot
        assertTrue(shell.height >= 120f && shell.top >= viewport.boundsInRoot.bottom)
        val text = ui.onNodeWithText(message, useUnmergedTree = true)
        text.assertIsDisplayed().assertWholeLabel(message)
        val distance = ui.runOnIdle { range.maxValue() }
        assertTrue(distance > 0f && viewport.size.height > 0)
        reader.performSemanticsAction(SemanticsActions.RequestFocus)
        reader.assertIsFocused()
        val pages = kotlin.math.ceil(2f * distance / viewport.size.height).toInt()
        reader.performKeyInput { repeat(pages) { pressKey(Key.DirectionDown) } }
        ui.runOnIdle { assertEquals(distance, range.value(), 1f) }
        val end = text.assertIsDisplayed().fetchSemanticsNode()
        assertEquals(end.positionInRoot.y + end.size.height, end.boundsInRoot.bottom, 1f)
        ui.onNodeWithText(library).assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, visits) }
        if (pinned != null) {
            assertEquals(pinned, action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
            action.performTouchInput { click() }
            ui.waitUntil(10_000) { state.feedback == null }
            action.assertDoesNotExist()
        }
        assertEquals(if (failedWrite) 1 else 0, writes.get())
    }

    @Test fun absentQuestionOwnerDefersOnlyUnlearnedButtonsAndNeverReplaysTheOpeningPress() {
        val known = ControllerLearningDevice(1, ControllerLayouts.digest("known"))
        val fresh = ControllerLearningDevice(2, ControllerLayouts.digest("new"))
        val access = object : ControllerLearningAccess {
            override suspend fun all() = mapOf(known.digest to KeyEvent.KEYCODE_BUTTON_X)
            override suspend fun learn(digest: String, yKeyCode: Int) = error("No answer was given")
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val learning = remember {
                ControllerLearning.forTesting(scope, access, { if (it.deviceId == known.deviceId) known else fresh })
            }
            SideEffect { owner = learning }
        }
        ui.waitForIdle()
        ui.waitUntil(10_000) { owner.initialRead.isCompleted }
        ui.runOnIdle {
            val x = KeyEvent.KEYCODE_BUTTON_X
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val translated = checkNotNull(owner.translate(key(x, 10, action)) { false })
                assertEquals(KeyEvent.KEYCODE_BUTTON_Y, translated.keyCode)
                assertEquals(action, translated.action)
                assertEquals(known.deviceId, translated.deviceId)
            }
            assertNull(owner.translate(key(x, 20, device = fresh.deviceId)) { false })
            assertNull(owner.questionToken)
            assertNull(owner.translate(key(x, 20, KeyEvent.ACTION_UP, fresh.deviceId)) { true })
            assertNull(owner.questionToken)
            assertNull(owner.translate(key(x, 30, device = fresh.deviceId)) { true })
            assertEquals(fresh.digest, owner.asking)
            owner.retireQuestion()
        }
    }

    @Test fun enlargedRtlQuestionScrollsByDpadAndDismissesOnlyOnRelease() {
        openQuestion()
        val pinned = checkDismissal()
        val title = context.getString(R.string.controller_title)
        val body = context.getString(R.string.controller_body)
        ui.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed().assertWholeLabel(title)
        ui.onNodeWithText("Y", useUnmergedTree = true).assertWholeLabel("Y")
        val instructions = ui.onNodeWithText(body, useUnmergedTree = true)
        instructions.assertWholeLabel(body)
        ui.runOnIdle {
            val scroll = checkNotNull(owner.questionScroll)
            assertTrue(scroll.viewportSize > 0 && scroll.maxValue in 1 until Int.MAX_VALUE)
            assertEquals(0, scroll.value)
            owner.dismiss(key(KeyEvent.KEYCODE_DPAD_DOWN, 9))
            owner.dismiss(key(KeyEvent.KEYCODE_DPAD_DOWN, 11, canceled = true))
            owner.dismiss(key(KeyEvent.KEYCODE_DPAD_DOWN, 12, device = 2))
            assertEquals(0, scroll.value)
            val steps = 2 + 2 * scroll.maxValue / scroll.viewportSize
            repeat(steps) { pressDirection(KeyEvent.KEYCODE_DPAD_DOWN, 20L + it) }
            assertEquals(scroll.maxValue, scroll.value)
            assertNotNull(owner.questionToken)
        }
        val bottom = instructions.assertIsDisplayed().fetchSemanticsNode()
        assertEquals(bottom.positionInRoot.y + bottom.size.height, bottom.boundsInRoot.bottom, 1f)
        assertEquals(pinned, checkDismissal(), 0f)
        ui.runOnIdle {
            val scroll = checkNotNull(owner.questionScroll)
            val end = scroll.value
            pressDirection(KeyEvent.KEYCODE_DPAD_UP, 100)
            assertTrue(scroll.value < end)
            assertFalse(owner.dismiss(key(KeyEvent.KEYCODE_DPAD_CENTER, 110)))
            assertNotNull(owner.questionToken)
            assertTrue(owner.dismiss(key(KeyEvent.KEYCODE_DPAD_CENTER, 110, KeyEvent.ACTION_UP)))
            assertNull(owner.questionScroll)
        }
        ui.onNodeWithText(notNow).assertDoesNotExist()
    }

    @Test fun enlargedRtlQuestionKeepsTouchDismissalAvailableBeforeScrolling() {
        openQuestion()
        checkDismissal()
        ui.onNodeWithText(notNow).performTouchInput { click() }
        ui.onNodeWithText(notNow).assertDoesNotExist()
        ui.runOnIdle { assertNull(owner.questionToken) }
    }

    private fun checkDismissal(): Float {
        ui.onNodeWithText(notNow, useUnmergedTree = true).assertWholeLabel(notNow)
        val button = ui.onNodeWithText(notNow).assertIsFocused().assertIsDisplayed().fetchSemanticsNode()
        val bounds = button.boundsInRoot
        assertTrue(bounds.height >= theme.metric(MetricRole.ACTION) - 1f)
        assertEquals(button.size.height.toFloat(), bounds.height, 1f)
        assertEquals(button.size.width.toFloat(), bounds.width, 1f)
        assertTrue(ui.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.bottom <= bounds.top)
        return bounds.top
    }

    private fun pressDirection(code: Int, time: Long) {
        assertFalse(owner.dismiss(key(code, time)))
        assertFalse(owner.dismiss(key(code, time, KeyEvent.ACTION_UP)))
    }

    private fun key(code: Int, time: Long, action: Int = KeyEvent.ACTION_DOWN, device: Int = 1,
        canceled: Boolean = false) = KeyEvent(time, time, action, code, 0, 0, device, 0,
        if (canceled) KeyEvent.FLAG_CANCELED else 0, InputDevice.SOURCE_GAMEPAD)

    private fun openQuestion() {
        val drawn = AtomicBoolean()
        val pad = ControllerLearningDevice(1, ControllerLayouts.digest("prompt-layout"))
        val access = object : ControllerLearningAccess {
            override suspend fun all() = emptyMap<String, Int>()
            override suspend fun learn(digest: String, yKeyCode: Int) = error("Dismissal must not save a layout")
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val learning = remember {
                ControllerLearning.forTesting(scope, access, { pad }, { it.deviceId.takeIf { id -> id == 1 } })
            }
            SideEffect { owner = learning }
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    ControllerQuestionLayer(
                        theme, learning.questionToken, questionScroll = learning.questionScroll,
                        onShown = { learning.shown(it); drawn.set(true) },
                        onNotNow = { learning.notNow(it) }, foreground = { true },
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        ui.runOnIdle { owner.translate(key(KeyEvent.KEYCODE_BUTTON_X, 10)) }
        ui.waitUntil(10_000) { drawn.get() }
    }
}
