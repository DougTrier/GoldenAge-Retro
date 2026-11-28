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
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.ControllerLayouts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ControllerLearningQuestionTest {

    private lateinit var fixture: GenreEditorFixture
    private lateinit var scope: CoroutineScope
    private val digest = ControllerLayouts.digest("test-descriptor")
    private val deviceData = ControllerLearningDevice(1, digest)

    @Before
    fun setup() {
        fixture = GenreEditorFixture(1)
        scope = CoroutineScope(Dispatchers.Main + Job())
    }

    @After
    fun teardown() {
        scope.cancel()
        fixture.close()
    }

    private fun main(action: () -> Unit) = fixture.main(action)
    private fun <T> mainResult(action: () -> T): T = fixture.main(action)

    private fun createLearning(access: ControllerLearningAccess? = null, deviceFn: (KeyEvent) -> ControllerLearningDevice? = { deviceData }): ControllerLearning {
        val a = access ?: controllerLearningAccess(fixture.context)
        return ControllerLearning.forTesting(scope, a, deviceFn)
    }

    private fun keyEvent(action: Int, keyCode: Int, deviceId: Int = 1, downTime: Long = 0L, isCanceled: Boolean = false, repeatCount: Int = 0, source: Int = InputDevice.SOURCE_GAMEPAD): KeyEvent {
        val flags = if (isCanceled) KeyEvent.FLAG_CANCELED else 0
        return KeyEvent(downTime, 100L, action, keyCode, repeatCount, 0, deviceId, 0, flags, source)
    }

    private class RecordingAccess(val loadReturn: Map<String, Int> = emptyMap()) : ControllerLearningAccess {
        val writes = AtomicInteger(0)
        val learned = CompletableDeferred<Pair<String, Int>>()

        override suspend fun all(): Map<String, Int> = loadReturn

        override suspend fun learn(digest: String, yKeyCode: Int) {
            writes.incrementAndGet()
            learned.complete(digest to yKeyCode)
        }
    }

    /** Join already-submitted children before observing no writes; never infer completion from a counter race. */
    private suspend fun assertNoWrites(access: RecordingAccess) {
        withTimeout(20_000) {
            scope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        }
        assertEquals(0, access.writes.get())
    }

    @Test
    fun testUnchangedNonControllerPolicy() = runBlocking {
        val access = RecordingAccess()
        main {
            val learning = createLearning(access, deviceFn = { null })
            val cases = listOf(
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X),
                keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, source = InputDevice.SOURCE_KEYBOARD),
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, isCanceled = true)
            )
            for (event in cases) {
                val result = learning.translate(event)
                assertEquals(event, result)
            }
        }
        assertNoWrites(access)
    }

    @Test
    fun testKnownTranslation() = runBlocking {
        val access = RecordingAccess(mapOf(digest to KeyEvent.KEYCODE_BUTTON_X))
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            val yEvent = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y)
            val translated = learning.translate(yEvent)
            assertEquals(KeyEvent.KEYCODE_BUTTON_X, translated?.keyCode)

            val xEvent = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X)
            val translatedX = learning.translate(xEvent)
            assertEquals(KeyEvent.KEYCODE_BUTTON_Y, translatedX?.keyCode)
        }
        assertNoWrites(access)
    }

    @Test
    fun testOpeningDownUpCannotLearn() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            val down = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L)
            assertNull(learning.translate(down))
            assertNotNull(learning.asking)

            learning.shown(learning.questionToken!!)

            val up = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L)
            assertNull(learning.translate(up))
            assertNotNull(learning.asking)
        }
        assertNoWrites(access)
    }

    @Test
    fun testPreShownAnswer() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))

            val newDown = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 20L)
            assertNull(learning.translate(newDown))
            val newUp = keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 20L)
            assertNull(learning.translate(newUp))

            assertNotNull(learning.asking)
        }
        assertNoWrites(access)
    }

    @Test
    fun testShownFreshPairLearns() = runBlocking {
        val validAnswers = listOf(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
        for (ans in validAnswers) {
            val access = RecordingAccess()
            val learning = mainResult { createLearning(access) }
            withTimeout(20_000) { learning.initialRead.join() }

            main {
                learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
                learning.shown(learning.questionToken!!)
                learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))

                assertNull(learning.translate(keyEvent(KeyEvent.ACTION_DOWN, ans, downTime = 20L)))
                assertNull(learning.translate(keyEvent(KeyEvent.ACTION_UP, ans, downTime = 20L)))
                assertNull(learning.asking)
            }

            val (d, k) = withTimeout(20_000) { access.learned.await() }
            assertEquals(digest, d)
            assertEquals(ans, k)
            assertEquals(1, access.writes.get())
        }
    }

    @Test
    fun testCanceledOrphanWrongDeviceAndRepeat() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning.shown(learning.questionToken!!)
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))

            val cases = listOf(
                keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 20L), // Orphan UP
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 30L, repeatCount = 1), // Repeat DOWN
                keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 40L, isCanceled = true) // Canceled DOWN
            )
            for (c in cases) {
                learning.translate(c)
                assertNotNull(learning.asking)
            }

            // A canceled answer release must never learn.
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 45L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 45L, isCanceled = true))
            assertNotNull(learning.asking)

            // Mismatch downTime UP
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 50L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 51L))
            assertNotNull(learning.asking)

            // Wrong device completely swallowed
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, deviceId = 99, downTime = 60L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, deviceId = 99, downTime = 60L))
            assertNotNull(learning.asking)
        }
        assertNoWrites(access)
    }

    @Test
    fun testDuplicateDrawCallbackObsoleteToken() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            val oldToken = learning.questionToken!!

            learning.retireQuestion()

            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 20L))
            val newToken = learning.questionToken!!
            assertNotSame(oldToken, newToken)

            // Late old shown + opening UP + fresh answer pair does not learn
            learning.shown(oldToken)
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 20L))
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 30L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 30L))
            assertNotNull(learning.asking) // Did not learn, still asking

            // Shown new twice, then fresh pair -> learns once
            learning.shown(newToken)
            learning.shown(newToken)
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 40L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 40L))
            assertNull(learning.asking)
        }

        val (d, k) = withTimeout(20_000) { access.learned.await() }
        assertEquals(digest, d)
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, k)
        assertEquals(1, access.writes.get())
    }

    @Test
    fun testRetirementNotNowAndTargetSpecific() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            assertNotNull(learning.asking)

            // Wrong device retirement attempt
            learning.retireQuestion(deviceId = 99)
            assertNotNull(learning.asking)

            // Target specific
            learning.retireQuestion(deviceId = 1)
            assertNull(learning.asking)
            assertNull(learning.questionToken)

            // Not now test
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 20L))
            assertNotNull(learning.asking)
            learning.notNow()
            assertNull(learning.asking)
        }
        assertNoWrites(access)
    }

    @Test
    fun testNewerExplicitAnswerSurvivesDelayedLoad() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Map<String, Int>>()
        val learned = CompletableDeferred<Pair<String, Int>>()
        val writes = AtomicInteger(0)

        val testAccess = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> {
                entered.complete(Unit)
                return release.await()
            }
            override suspend fun learn(digest: String, yKeyCode: Int) {
                writes.incrementAndGet()
                learned.complete(digest to yKeyCode)
            }
        }

        val learning = mainResult { createLearning(testAccess) }

        withTimeout(20_000) { entered.await() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning.shown(learning.questionToken!!)
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 20L))
            learning.translate(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_Y, downTime = 20L))

            assertNull(learning.asking)
        }

        val (d, k) = withTimeout(20_000) { learned.await() }
        assertEquals(digest, d)
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, k)
        assertEquals(1, writes.get())

        // Release the old map now (which had X instead of Y)
        release.complete(mapOf(digest to KeyEvent.KEYCODE_BUTTON_X))
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            // Y is still mapped to Y because newer answer overrides old map load
            val event = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 30L)
            val result = learning.translate(event)
            assertEquals(KeyEvent.KEYCODE_BUTTON_Y, result?.keyCode)

            val eventX = keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 40L)
            val resultX = learning.translate(eventX)
            assertEquals(KeyEvent.KEYCODE_BUTTON_X, resultX?.keyCode)
        }
    }
}
