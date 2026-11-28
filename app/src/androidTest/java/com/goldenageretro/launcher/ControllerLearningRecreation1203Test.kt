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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.ControllerLayouts
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Activity save/recreate hook; synthetic mapping writes stay entirely in the controlled access seam. */
@RunWith(AndroidJUnit4::class)
class ControllerLearningRecreation1203Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun twoActualActivityRecreationsRetainTheFailedDesiredChoiceWithoutWritingRealLayouts() = runBlocking {
        ui.waitUntil(20_000) {
            ui.onAllNodesWithText("Manual").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        val fixture = GenreEditorFixture(1)
        val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
        val entered = CompletableDeferred<Job>()
        val calls = AtomicInteger()
        val digest = ControllerLayouts.digest("recreation1203-synthetic")
        val device = ControllerLearningDevice(31, digest)
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = emptyMap()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                calls.incrementAndGet()
                entered.complete(checkNotNull(currentCoroutineContext()[Job]))
                throw IOException("controlled write refused1203")
            }
        }
        try {
            val originalRows = controllerLearningAccess(ui.activity).all()
            val injected = fixture.main { ControllerLearning.forTesting(scope, access, { device }) }
            withTimeout(20_000) { injected.initialRead.join() }
            fixture.main {
                fun event(action: Int, time: Long) = KeyEvent(time, time + 1, action,
                    KeyEvent.KEYCODE_BUTTON_X, 0, 0, device.deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD)
                assertNull(injected.translate(event(KeyEvent.ACTION_DOWN, 10)))
                injected.shown(checkNotNull(injected.questionToken))
                assertNull(injected.translate(event(KeyEvent.ACTION_UP, 10)))
                assertEquals(digest, injected.asking)
                assertNull(injected.translate(event(KeyEvent.ACTION_DOWN, 20)))
                assertNull(injected.translate(event(KeyEvent.ACTION_UP, 20)))
            }
            withTimeout(20_000) { entered.await().join() }
            fixture.main { assertEquals(ControllerFeedback1203.WriteFailed, injected.feedback) }
            val field = MainActivity::class.java.getDeclaredField("controllers").apply { isAccessible = true }
            assertSame(ControllerLearning::class.java, field.type)
            lateinit var original: ControllerLearning
            ui.activityRule.scenario.onActivity { activity ->
                original = checkNotNull(field.get(activity)) as ControllerLearning
            }
            withTimeout(20_000) { original.initialRead.join() }
            ui.activityRule.scenario.onActivity { activity ->
                original.retireQuestion()
                assertSame(original, field.get(activity))
                field.set(activity, injected)
                assertSame(injected, field.get(activity))
            }
            var previous = injected
            repeat(2) {
                ui.activityRule.scenario.recreate()
                ui.waitUntil(20_000) {
                    var ready = false
                    ui.activityRule.scenario.onActivity { activity ->
                        val current = field.get(activity) as? ControllerLearning
                        ready = current != null && current.initialRead.isCompleted
                    }
                    ready
                }
                ui.activityRule.scenario.onActivity { activity ->
                    val current = checkNotNull(field.get(activity)) as ControllerLearning
                    assertNotSame(previous, current)
                    val restored = ControllerLearningSnapshot1203.decode(current.saveInstanceState())
                    assertEquals(1, restored.attempts.size)
                    assertEquals(digest, restored.attempts.single().digest)
                    assertEquals(KeyEvent.KEYCODE_BUTTON_X, restored.attempts.single().key)
                    assertEquals(ControllerWrite1203.Failed, restored.attempts.single().state)
                    assertEquals(ControllerFeedback1203.WriteFailed, current.feedback)
                    previous = current
                }
                ui.onNodeWithText(ui.activity.getString(R.string.controller_buttons_write_failed1203))
                    .assertIsDisplayed()
                assertEquals(1, calls.get())
                assertEquals(originalRows, controllerLearningAccess(ui.activity).all())
            }
        } finally {
            scope.cancel()
            try {
                withTimeout(20_000) { scope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
            } finally { fixture.close() }
        }
    }
}
