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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ControllerLearningDismissTest {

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

    private fun keyEvent(action: Int, keyCode: Int, deviceId: Int = 1, downTime: Long = 0L, isCanceled: Boolean = false, repeatCount: Int = 0, source: Int = InputDevice.SOURCE_GAMEPAD): KeyEvent {
        val flags = if (isCanceled) KeyEvent.FLAG_CANCELED else 0
        return KeyEvent(downTime, 100L, action, keyCode, repeatCount, 0, deviceId, 0, flags, source)
    }

    private class RecordingAccess(val loadReturn: Map<String, Int> = emptyMap()) : ControllerLearningAccess {
        val writes = AtomicInteger(0)
        override suspend fun all(): Map<String, Int> = loadReturn
        override suspend fun learn(digest: String, yKeyCode: Int) {
            writes.incrementAndGet()
        }
    }

    private fun createLearning(access: ControllerLearningAccess? = null, deviceFn: (KeyEvent) -> ControllerLearningDevice? = { deviceData }, commandDevice: (KeyEvent) -> Int? = { it.deviceId }): ControllerLearning {
        val a = access ?: RecordingAccess()
        return ControllerLearning.forTesting(scope, a, deviceFn, commandDevice)
    }

    private suspend fun verifyNoWrites(access: RecordingAccess) {
        withTimeout(20_000) {
            scope.coroutineContext[Job]?.children?.forEach { it.join() }
        }
        assertEquals(0, access.writes.get())
    }

    @Test
    fun testCurrentDrawTouchCallbackToken() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            val oldToken = learning.questionToken!!
            assertNotNull(learning.asking)

            // notNow requires being drawn and exact token
            learning.notNow(oldToken)
            assertNotNull(learning.asking) // Was not drawn yet

            learning.shown(oldToken)
            // Instead of completing it with notNow, which sets declined = true, we retire it manually
            // so we can test the token again on a fresh opening.
            learning.retireQuestion()
            assertNull(learning.asking)

            // Start a new question
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 20L))
            val newToken = learning.questionToken!!
            learning.shown(newToken)

            // Old token notNow does nothing
            learning.notNow(oldToken)
            assertNotNull(learning.asking)

            learning.notNow(newToken)
            assertNull(learning.asking)
        }
        verifyNoWrites(access)
    }

    @Test
    fun testFreshCommandPairsNoLearn() = runBlocking {
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BACK)) {
            val access = RecordingAccess()
            val learning = mainResult { createLearning(access) }
            withTimeout(20_000) { learning.initialRead.join() }

            main {
                learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
                learning.shown(learning.questionToken!!)

                assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, code, downTime = 20L)))
                assertTrue(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, code, downTime = 20L)))
                assertNull(learning.asking)
            }
            verifyNoWrites(access)
        }
    }

    @Test
    fun testForeignCommandDevice() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }
        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning.shown(learning.questionToken!!)

            // Device 1 DOWN
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, deviceId = 1, downTime = 20L)))

            // Device 2 UP against existing owner DOWN cannot complete/clear
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, deviceId = 2, downTime = 30L)))

            // Legitimate owner UP works
            assertTrue(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, deviceId = 1, downTime = 20L)))
            assertNull(learning.asking)
        }

        // Second independent test: Foreign DOWN+UP from another validated command device IS allowed
        val access2 = RecordingAccess()
        val learning2 = mainResult { createLearning(access2) }
        withTimeout(20_000) { learning2.initialRead.join() }
        main {
            learning2.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            learning2.shown(learning2.questionToken!!)

            assertFalse(learning2.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, deviceId = 2, downTime = 20L)))
            assertTrue(learning2.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, deviceId = 2, downTime = 20L)))
            assertNull(learning2.asking)
        }

        verifyNoWrites(access)
        verifyNoWrites(access2)
    }

    @Test
    fun testCanceledRepeatedMismatchedCommands() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))

            // Pre-drawn commands rejected
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, downTime = 15L)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, downTime = 15L)))
            assertNotNull(learning.asking)

            learning.shown(learning.questionToken!!)

            // Unsupported code
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_C, downTime = 20L)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_C, downTime = 20L)))

            // Canceled DOWN
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 30L, isCanceled = true)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 30L)))

            // Canceled UP
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 40L)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 40L, isCanceled = true)))

            // Repeated DOWN
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 50L, repeatCount = 1)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 50L)))

            // Mismatched release time
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 60L)))
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 61L)))

            // Null/mismatched-ID rejection (Removed device)
            val noCmdLearning = createLearning(access, commandDevice = { null })
            noCmdLearning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 70L))
            noCmdLearning.shown(noCmdLearning.questionToken!!)
            assertFalse(noCmdLearning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 80L)))
            assertFalse(noCmdLearning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 80L)))
            assertNotNull(noCmdLearning.asking)

            val mismatched = createLearning(access, commandDevice = { it.deviceId + 1 })
            mismatched.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 70L))
            mismatched.shown(mismatched.questionToken!!)
            assertFalse(mismatched.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 80L)))
            assertFalse(mismatched.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 80L)))
            assertNotNull(mismatched.asking)

            // Target invalidation
            // arm device 2 while question 1 active
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, deviceId = 2, downTime = 90L)))

            // retireQuestion(2) invalidates device 2
            learning.retireQuestion(deviceId = 2)

            // reject device 2 UP since it was invalidated
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, deviceId = 2, downTime = 90L)))

            // prove question still active
            assertNotNull(learning.asking)

            // independent fresh allowed pair
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, deviceId = 1, downTime = 100L)))
            assertTrue(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, deviceId = 1, downTime = 100L)))
            assertNull(learning.asking)
        }
        verifyNoWrites(access)
    }

    @Test
    fun testOldCallbacksForegroundRetirementNewQuestion() = runBlocking {
        val access = RecordingAccess()
        val learning = mainResult { createLearning(access) }
        withTimeout(20_000) { learning.initialRead.join() }

        main {
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_X, downTime = 10L))
            val oldToken = learning.questionToken!!
            learning.shown(oldToken)

            // Start dismiss down
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, downTime = 20L)))

            // Foreground retirement manually
            learning.retireQuestion()
            assertNull(learning.asking)

            // Old dismiss UP shouldn't work
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, downTime = 20L)))

            // Late draw shouldn't revive
            learning.shown(oldToken)
            assertNull(learning.asking)

            // New question
            learning.translate(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y, downTime = 30L))
            val newToken = learning.questionToken!!
            learning.shown(newToken)

            // Dismiss works on new question
            assertFalse(learning.dismiss(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, downTime = 40L)))
            assertTrue(learning.dismiss(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, downTime = 40L)))
            assertNull(learning.asking)
        }
        verifyNoWrites(access)
    }
}
