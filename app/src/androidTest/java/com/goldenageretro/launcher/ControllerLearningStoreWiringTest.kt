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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Real public layout persistence in an owned fixture; device identity/draw signals are controlled, not physical proof. */
@RunWith(AndroidJUnit4::class)
class ControllerLearningStoreWiringTest {
    private val deviceId = 31
    private val digest = ControllerLayouts.digest("fictional-controller291")
    private val x = KeyEvent.KEYCODE_BUTTON_X
    private val y = KeyEvent.KEYCODE_BUTTON_Y

    private fun event(key: Int, action: Int, time: Long) = KeyEvent(time, time + 1, action, key, 0,
        0, deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD)

    private fun identity(event: KeyEvent): ControllerLearningDevice? =
        if (event.deviceId == deviceId) ControllerLearningDevice(deviceId, digest) else null

    @Test fun onlyAFreshAnswerReachesTheRealLayoutAndAReopenedReader() = runBlocking {
        val fixture = GenreEditorFixture(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val real = controllerLearningAccess(fixture.context)
            val other = ControllerLayouts.digest("unrelated-controller291")
            withContext(Dispatchers.IO) { real.learn(other, y) }
            val written = CompletableDeferred<Unit>()
            val access = object : ControllerLearningAccess {
                override suspend fun all(): Map<String, Int> = real.all()
                override suspend fun learn(digest: String, yKeyCode: Int) {
                    try { real.learn(digest, yKeyCode); written.complete(Unit) }
                    catch (failure: Exception) { written.completeExceptionally(failure); throw failure }
                }
            }
            val learning = withContext(Dispatchers.Main) { ControllerLearning.forTesting(scope, access, ::identity) }
            withTimeout(20_000) { learning.initialRead.join() }
            withContext(Dispatchers.Main) {
                assertNull(learning.translate(event(x, KeyEvent.ACTION_DOWN, 10)))
                val token = learning.questionToken
                assertNotNull(token)
                assertNull(learning.translate(event(x, KeyEvent.ACTION_UP, 10)))
                assertEquals(digest, learning.asking)
                learning.shown(checkNotNull(token))
            }
            assertEquals(mapOf(other to y), withContext(Dispatchers.IO) { real.all() })
            withContext(Dispatchers.Main) {
                assertNull(learning.translate(event(x, KeyEvent.ACTION_DOWN, 20)))
                assertNull(learning.translate(event(x, KeyEvent.ACTION_UP, 20)))
                assertNull(learning.asking)
                assertNull(learning.questionToken)
            }
            withTimeout(20_000) { written.await() }
            assertEquals(mapOf(other to y, digest to x), withContext(Dispatchers.IO) { real.all() })
            fixture.drain()
            val reopenedAccess = withContext(Dispatchers.IO) { controllerLearningAccess(fixture.context) }
            val reopened = withContext(Dispatchers.Main) {
                ControllerLearning.forTesting(scope, reopenedAccess, ::identity)
            }
            withTimeout(20_000) { reopened.initialRead.join() }
            withContext(Dispatchers.Main) {
                assertEquals(y, checkNotNull(reopened.translate(event(x, KeyEvent.ACTION_DOWN, 30))).keyCode)
                assertNull(reopened.asking)
            }
        } finally { scope.cancel(); fixture.close() }
    }

    @Test fun anObsoleteDrawCallbackCannotAuthorizeAReplacementQuestionWrite() = runBlocking {
        val fixture = GenreEditorFixture(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val access = controllerLearningAccess(fixture.context)
            val learning = withContext(Dispatchers.Main) { ControllerLearning.forTesting(scope, access, ::identity) }
            withTimeout(20_000) { learning.initialRead.join() }
            withContext(Dispatchers.Main) {
                learning.translate(event(x, KeyEvent.ACTION_DOWN, 10))
                val old = checkNotNull(learning.questionToken)
                learning.retireQuestion(deviceId)
                assertNull(learning.translate(event(x, KeyEvent.ACTION_UP, 10)))
                assertNull(learning.asking)
                learning.translate(event(y, KeyEvent.ACTION_DOWN, 20))
                val current = checkNotNull(learning.questionToken)
                check(current !== old)
                learning.translate(event(y, KeyEvent.ACTION_UP, 20))
                learning.shown(old)
                assertNull(learning.translate(event(x, KeyEvent.ACTION_DOWN, 30)))
                assertNull(learning.translate(event(x, KeyEvent.ACTION_UP, 30)))
                assertEquals(digest, learning.asking)
                assertEquals(current, learning.questionToken)
                learning.retireQuestion()
            }
            assertEquals(emptyMap<String, Int>(), withContext(Dispatchers.IO) { access.all() })
        } finally { scope.cancel(); fixture.close() }
    }
}
