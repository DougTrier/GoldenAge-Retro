/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-718 (baseline 1095): the public file route's last cleanup never lets an interrupt escape its worker thread, which
 * has no handler; the call ending interrupts that worker, and an escaped InterruptedException would end the app.
 */
@RunWith(AndroidJUnit4::class)
class RouteCleanup1095Test {
    @Test fun anInterruptWhileAwaitingCleanupAnswersInsteadOfThrowing() {
        val executor = Executors.newSingleThreadExecutor()
        val hold = CountDownLatch(1)
        executor.execute { runCatching { hold.await() } }
        executor.shutdown()
        Thread.currentThread().interrupt()
        try {
            assertFalse("still running, so not retired", awaitRetired(executor, seconds = 2))
        } finally {
            Thread.interrupted()
            hold.countDown()
        }
        assertTrue("retired once it ends", awaitRetired(executor, seconds = 5))
    }
}
