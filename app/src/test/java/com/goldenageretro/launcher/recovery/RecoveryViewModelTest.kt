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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [RecoveryViewModel] single-use admission tokens and lifecycle retirement. */
class RecoveryViewModelTest {
    @Test fun tryAdmitActionIsSingleUseAndRejectsStaleTokensOrModes() {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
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

    @Test fun focusLossAndLifecycleStopRetireActionAndArmedPress() {
        val vm = RecoveryViewModel(initialWindowFocus = true, initialResumed = true)
        vm.openMode(RecoveryMode.HELP)
        val press = ArmedPress(code = 4, deviceId = 1, downTime = 100L, viewToken = vm.current.viewToken)
        vm.armKeyPress(press)
        val tokenBefore = vm.current.actionToken

        vm.onWindowFocusChanged(false)
        assertFalse(vm.current.hasWindowFocus)
        assertNull(vm.current.activeArmedPress)
        assertNotEquals(tokenBefore, vm.current.actionToken)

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
}
