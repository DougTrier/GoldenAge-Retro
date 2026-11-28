/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader's own input wins over a reading position still waiting to be applied (baseline 171 C1;
 * INV-19/21/51/52/90/96): a press or a key completed before the page is measured gives the position up, and both
 * still reach the page's own controls untouched; a scroll already under way at the first draw keeps its place; and a
 * listener whose view was detached never restores later. The real owner, input observer and pre-draw listener are
 * hosted in the activity's view with exact pixel heights (624 px viewport over 765 px: range 141).
 *
 * Keys (baseline 173): a press control is only keyboard-focusable once the window has left touch mode, so the key
 * cases first take the window out of touch mode with a real Android D-pad key on an empty page (the project's proven
 * route, as FoundationTest and GameCardTest), then show the waiting page, give the control focus and assert it really
 * has it, the window's focus and that nothing was retired or counted, and only then inject the real key. The touch
 * mode is restored afterwards.
 */
@RunWith(AndroidJUnit4::class)
class ManualReadingInputTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val viewport = mutableIntStateOf(0)
    private val content = mutableIntStateOf(0)
    private val taps = AtomicInteger()
    private val keys = AtomicInteger()
    private lateinit var scope: CoroutineScope
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var priorTouchMode: Boolean? = null

    @After fun restoreTouchMode() {
        priorTouchMode?.let {
            instrumentation.setInTouchMode(it)
            instrumentation.waitForIdleSync()
        }
    }

    private fun met(condition: () -> Boolean) = try {
        ui.waitUntil(WAIT_MS) { condition() }
        true
    } catch (_: ComposeTimeoutException) { false }

    private fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }
    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /**
     * Takes the window out of touch mode before the waiting page exists: on an empty page, with the window focused,
     * through a real Android D-pad key, so nothing on the waiting page can see that key.
     */
    private fun keyboardMode() {
        ui.runOnUiThread { ui.activity.setContent { } }
        assertTrue("prerequisite: the activity's window has focus", met { windowFocused() })
        priorTouchMode = inTouchMode()
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
        assertFalse("prerequisite: the window has left touch mode", inTouchMode())
    }

    private fun Modifier.heightPx(px: Int) = layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
        layout(placeable.width, px) { placeable.place(0, 0) }
    }

    @Composable
    private fun Host(reading: ManualReading) {
        SettleManualReading(reading)
        scope = rememberCoroutineScope()
        Box(Modifier.fillMaxSize().readerIntent(reading)) {
            Column(Modifier.fillMaxWidth().heightPx(viewport.intValue).verticalScroll(reading.scroll)) {
                Box(Modifier.fillMaxWidth().heightPx(content.intValue))
            }
            Box(Modifier.size(CONTROL.dp).testTag(CONTROL_TAG)
                .onKeyEvent {
                    if (it.type == KeyEventType.KeyDown) keys.incrementAndGet()
                    false
                }
                .clickable { taps.incrementAndGet() })
        }
    }

    /** The owner waiting: an unmeasured page (no viewport, no content), so the scroll sits at 0. */
    private fun waiting(): ManualReading {
        val reading = ManualReading(141)
        ui.runOnUiThread { ui.activity.setContent { Host(reading) } }
        ui.waitForIdle()
        assertFalse("prerequisite: the position is still waiting", reading.restore.settled)
        return reading
    }

    private fun measure() {
        ui.runOnIdle { viewport.intValue = VIEWPORT; content.intValue = CONTENT }
        ui.waitForIdle()
    }

    private fun press() = ui.onNodeWithTag(CONTROL_TAG).performTouchInput { down(center); up() }

    /** Gives the page's own control keyboard focus, proven, then injects one real key press and release. */
    private fun key(reading: ManualReading) {
        ui.onNodeWithTag(CONTROL_TAG).performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        val focused = ui.onNodeWithTag(CONTROL_TAG).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused)
        assertTrue("prerequisite: the page's own control has keyboard focus", focused == true)
        assertTrue("prerequisite: the activity's window still has focus", windowFocused())
        assertFalse("prerequisite: focusing alone retired nothing", reading.restore.settled)
        assertEquals("prerequisite: focusing alone sent no key", 0, keys.get())
        ui.onNodeWithTag(CONTROL_TAG).performKeyInput { pressKey(Key.DirectionDown) }
        ui.waitForIdle()
    }

    // 01
    @Test fun aPressCompletedWhileWaitingGivesThePositionUp() {
        val reading = waiting()
        press()
        assertTrue("a completed press gives the waiting position up", reading.restore.settled)
        measure()
        assertEquals("nothing old is applied over it once measured", 0, reading.scroll.value)
    }

    // 02
    @Test fun aKeyCompletedWhileWaitingGivesThePositionUp() {
        keyboardMode()
        val reading = waiting()
        key(reading)
        assertTrue("a completed key gives the waiting position up", reading.restore.settled)
        measure()
        assertEquals("nothing old is applied over it once measured", 0, reading.scroll.value)
    }

    // 03
    @Test fun aPressStillReachesThePagesOwnControl() {
        waiting()
        press()
        assertEquals("the press still reaches the page's own control, once", 1, taps.get())
    }

    // 04
    @Test fun aKeyStillReachesThePagesOwnControl() {
        keyboardMode()
        key(waiting())
        assertEquals("the key still reaches the page's own control, once", 1, keys.get())
    }

    // 05
    @Test fun aScrollUnderWayAtTheFirstDrawKeepsItsPlace() {
        val reading = waiting()
        val held = CompletableDeferred<Unit>()
        try {
            ui.runOnIdle {
                scope.launch(start = CoroutineStart.UNDISPATCHED) { reading.scroll.scroll { held.await() } }
                viewport.intValue = VIEWPORT
                content.intValue = CONTENT
            }
            ui.waitForIdle()
            assertTrue("prerequisite: the scroll is under way", reading.scroll.isScrollInProgress)
            assertTrue("a scroll under way gives the waiting position up", reading.restore.settled)
            assertEquals("and nothing old is applied over it", 0, reading.scroll.value)
        } finally {
            held.complete(Unit)
        }
    }

    // 06
    @Test fun aDetachedViewsListenerNeverRestoresLater() {
        val reading = ManualReading(141)
        lateinit var frame: FrameLayout
        lateinit var compose: ComposeView
        ui.runOnUiThread {
            frame = FrameLayout(ui.activity)
            compose = ComposeView(ui.activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(ui.activity))
                setContent { Host(reading) }
            }
            frame.addView(compose)
            ui.activity.setContentView(frame)
        }
        ui.waitForIdle()
        assertFalse("prerequisite: the position is still waiting", reading.restore.settled)
        ui.runOnUiThread { frame.removeView(compose) }
        ui.runOnUiThread { viewport.intValue = VIEWPORT; content.intValue = CONTENT }
        ui.runOnUiThread { frame.addView(compose) }
        ui.waitForIdle()
        assertTrue("prerequisite: the page is measured again", reading.scroll.viewportSize == VIEWPORT)
        assertEquals("a listener retired on detach never restores later", 0, reading.scroll.value)
    }

    private companion object {
        const val VIEWPORT = 624
        const val CONTENT = 765
        const val CONTROL = 96
        const val CONTROL_TAG = "manual reading control"
        const val WAIT_MS = 5_000L
    }
}
