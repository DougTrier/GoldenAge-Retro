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
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual activity callback ownership and framework key dispatch (baseline 100; INV-213/302/331).
 * These are host-subscription regressions; BbsPageTest exercises the real paced call and physical-pad tests remain separate.
 */
@RunWith(AndroidJUnit4::class)
class BbsHostTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test fun disposingAnOlderScreenCannotRemoveItsReplacement() {
        activity.scenario.onActivity { screen ->
            var oldPresses = 0
            var newPresses = 0
            val closeOld = screen.bindAnyButton { oldPresses++; true }
            val closeNew = screen.bindAnyButton { newPresses++; true }
            try {
                closeOld()
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN))
                assertEquals(0, oldPresses)
                assertEquals(1, newPresses)
            } finally {
                closeNew()
            }
            assertNull(screen.anyButton)
        }
    }

    @Test fun replacingWithTheSameHandlerStillHasANewOwner() {
        activity.scenario.onActivity { screen ->
            var presses = 0
            val handler = { presses++; true }
            val closeOld = screen.bindAnyButton(handler)
            val closeNew = screen.bindAnyButton(handler)
            try {
                closeOld()
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN))
                assertEquals(1, presses)
            } finally {
                closeNew()
            }
            assertNull(screen.anyButton)
        }
    }

    @Test fun aDisposedSubscriptionDoesNotTakeAnotherPress() {
        activity.scenario.onActivity { screen ->
            var presses = 0
            val close = screen.bindAnyButton { presses++; true }
            screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN))
            close()
            close()
            screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN))
            assertEquals(1, presses)
            assertNull(screen.anyButton)
        }
    }
}
