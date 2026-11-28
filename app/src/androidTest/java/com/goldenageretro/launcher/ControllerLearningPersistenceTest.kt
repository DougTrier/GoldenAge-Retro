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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Controlled wrapper/store seam only: synthetic controller identity is not physical input qualification. */
@RunWith(AndroidJUnit4::class)
class ControllerLearningPersistenceTest {
    private val digest = ControllerLayouts.digest("controller-persistence1203")
    private val device = ControllerLearningDevice(31, digest)

    @Test fun aThrownWriteCancellationCancelsTheExactChildWhileItsParentRemainsActive() = runBlocking {
        val fixture = GenreEditorFixture(1)
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.Main.immediate)
        val entered = CompletableDeferred<Job>()
        val release = CompletableDeferred<Unit>()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = emptyMap()

            override suspend fun learn(digest: String, yKeyCode: Int) {
                assertEquals(this@ControllerLearningPersistenceTest.digest, digest)
                assertEquals(KeyEvent.KEYCODE_BUTTON_X, yKeyCode)
                entered.complete(checkNotNull(currentCoroutineContext()[Job]))
                release.await()
                throw CancellationException("controller1203 write cancelled")
            }
        }
        try {
            val learning = fixture.main {
                ControllerLearning.forTesting(scope, access, { device })
            }
            withTimeout(20_000) { learning.initialRead.join() }
            fixture.main { answerWithFreshDrawnPress(learning) }
            val write = withTimeout(20_000) { entered.await() }
            assertTrue("parent must be active before the injected exception", parent.isActive)
            assertTrue("captured write must be a direct child", parent.children.any { it === write })
            release.complete(Unit)
            withTimeout(20_000) { write.join() }
            assertTrue("child cancellation must not cancel its parent", parent.isActive)
            assertTrue("the thrown write cancellation must not become normal completion", write.isCancelled)
        } finally {
            release.complete(Unit)
            scope.cancel()
            try {
                withTimeout(20_000) { parent.children.toList().forEach { it.join() } }
            } finally {
                fixture.close()
            }
        }
    }

    /** The opening pair is not an answer; only a fresh matching pair after actual wrapper draw admission learns. */
    private fun answerWithFreshDrawnPress(learning: ControllerLearning) {
        assertNull(learning.translate(event(KeyEvent.ACTION_DOWN, 10)))
        val token = learning.questionToken
        assertNotNull(token)
        learning.shown(checkNotNull(token))
        assertNull(learning.translate(event(KeyEvent.ACTION_UP, 10)))
        assertEquals(digest, learning.asking)
        assertNull(learning.translate(event(KeyEvent.ACTION_DOWN, 20)))
        assertNull(learning.translate(event(KeyEvent.ACTION_UP, 20)))
        assertNull(learning.asking)
    }

    private fun event(action: Int, downTime: Long) = KeyEvent(downTime, downTime + 1, action,
        KeyEvent.KEYCODE_BUTTON_X, 0, 0, device.deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD)
}
