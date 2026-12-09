/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.ManualTopic
import com.goldenageretro.launcher.apps.AppsStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [RecoveryViewModel] admission tokens, lifecycle retirement, and async read cleanup. */
class RecoveryViewModelTest {
    @Test fun tryAdmitActionIsSingleUseAndRejectsStaleTokensOrModes() {
        val vm = RecoveryViewModel.factory(initialWindowFocus = true, initialResumed = true)
            .create(RecoveryViewModel::class.java)
        val snap = vm.current

        // Wrong mode is refused without consuming the token.
        assertFalse(
            vm.tryAdmitAction(
                alive = true, hasWindowFocus = true, resumed = true,
                renderedActionToken = snap.actionToken, renderedViewToken = snap.viewToken,
                renderedMode = RecoveryMode.HELP,
            ),
        )
        assertEquals(snap.actionToken, vm.current.actionToken)

        // Exact matching snapshot is admitted once and rotates actionToken synchronously.
        assertTrue(
            vm.tryAdmitAction(
                alive = true, hasWindowFocus = true, resumed = true,
                renderedActionToken = snap.actionToken, renderedViewToken = snap.viewToken,
                renderedMode = RecoveryMode.MAIN,
            ),
        )
        assertNotEquals(snap.actionToken, vm.current.actionToken)

        // Replaying the same rendered token is refused (single-use admission).
        assertFalse(
            vm.tryAdmitAction(
                alive = true, hasWindowFocus = true, resumed = true,
                renderedActionToken = snap.actionToken, renderedViewToken = snap.viewToken,
                renderedMode = RecoveryMode.MAIN,
            ),
        )
    }

    @Test fun focusLossAndLifecycleEventsRetireActionAndArmedPress() {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
        vm.openMode(RecoveryMode.HELP)
        val press = ArmedPress(code = 4, deviceId = 1, downTime = 100L, viewToken = vm.current.viewToken)
        vm.armKeyPress(press)
        assertEquals(press, vm.takeArmedPress())
        assertNull(vm.takeArmedPress())

        vm.armKeyPress(press)
        val tokenBeforePause = vm.current.actionToken
        vm.onLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        assertFalse(vm.current.resumed)
        assertNull(vm.current.activeArmedPress)
        assertNotEquals(tokenBeforePause, vm.current.actionToken)

        vm.onLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertTrue(vm.current.resumed)

        val tokenBeforeBlur = vm.current.actionToken
        vm.onWindowFocusChanged(false)
        assertFalse(vm.current.hasWindowFocus)
        assertNotEquals(tokenBeforeBlur, vm.current.actionToken)

        val viewBeforeStop = vm.current.viewToken
        vm.onLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(vm.current.resumed)
        assertNotEquals(viewBeforeStop, vm.current.viewToken)
    }

    @Test fun returnToMainResetsModeAndArmsFocusReturnWhenRequested() {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
        vm.openMode(RecoveryMode.APPS)
        assertEquals(RecoveryMode.APPS, vm.current.mode)

        val newViewToken = vm.returnToMain(armFocusReturn = true)
        assertEquals(RecoveryMode.MAIN, vm.current.mode)
        assertTrue(vm.current.focusReturnFrameArmed)
        assertEquals(newViewToken, vm.current.focusReturnViewToken)

        vm.cancelFocusReturn()
        assertFalse(vm.current.focusReturnFrameArmed)
        assertEquals(0L, vm.current.focusReturnViewToken)
    }

    @Test fun runAppsReadPublishesSnapshotAndClearsJobOnFailureOrRetirement() = runBlocking {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
        vm.openMode(RecoveryMode.APPS)
        val snapshot = RecoveryAppsSnapshot(items = emptyList(), status = AppsStatus.Complete)

        vm.runAppsRead(this, isLiveForeground = { true }) { snapshot }
        yield()
        assertEquals(snapshot, vm.current.appsSnapshot)
        assertFalse(vm.current.appsLoading)
        assertFalse(vm.hasAppsLoadJob())

        // Exception inside reader must still clear appsLoading and appsLoadJob via finally so retries aren't wedged.
        val failScope = CoroutineScope(coroutineContext + SupervisorJob())
        vm.runAppsRead(failScope, isLiveForeground = { true }) { throw IllegalStateException("pm died") }
        yield()
        assertFalse(vm.current.appsLoading)
        assertFalse(vm.hasAppsLoadJob())
        failScope.cancel()

        // Retiring an in-flight read cancels job and ignores stale output.
        val gate = CompletableDeferred<RecoveryAppsSnapshot>()
        val staleScope = CoroutineScope(coroutineContext + Job())
        vm.runAppsRead(staleScope, isLiveForeground = { true }) { gate.await() }
        assertTrue(vm.hasAppsLoadJob())
        assertTrue(vm.current.appsLoading)
        vm.retireAppsRead()
        assertFalse(vm.hasAppsLoadJob())
        assertFalse(vm.current.appsLoading)
        staleScope.cancel()
    }

    @Test fun runHelpReadPublishesTopicsAndClearsJobOnFailureAndReset() = runBlocking {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
        vm.openMode(RecoveryMode.HELP)
        val topics = listOf(ManualTopic("id-1", "Safe mode", "Recovery instructions"))

        vm.runHelpRead(this, isLiveForeground = { true }) { topics }
        yield()
        assertEquals(topics, vm.current.helpTopics)
        assertFalse(vm.current.helpLoading)
        assertFalse(vm.hasHelpLoadJob())

        // Exception inside help loader clears helpLoading and helpLoadJob via finally.
        val failScope = CoroutineScope(coroutineContext + SupervisorJob())
        vm.runHelpRead(failScope, isLiveForeground = { true }) { throw IllegalStateException("io failed") }
        yield()
        assertFalse(vm.current.helpLoading)
        assertFalse(vm.hasHelpLoadJob())
        failScope.cancel()

        // resetForExit + syncEntryIfNeeded restores clean initial state.
        vm.resetForExit()
        vm.syncEntryIfNeeded(hasWindowFocus = true, resumed = true)
        assertTrue(vm.current.hasWindowFocus)
        assertTrue(vm.current.resumed)
        assertEquals(RecoveryMode.MAIN, vm.current.mode)
        assertNull(vm.current.helpTopics)
    }
}
