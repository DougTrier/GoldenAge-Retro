/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for TASK-022 (U-024 / GA-FA-12):
 * stop() followed immediately by start() during blocking I/O must never overlap two hash passes.
 */
class ContentHashWorkOverlapTest {
    @Test fun rapidStopAndStartDuringBlockingWorkNeverOverlapsPasses() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val runner = SerialPassRunner(scope)
            val enteredFirst = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val completed = AtomicInteger(0)

            fun recordEnter() {
                val now = active.incrementAndGet()
                maxConcurrent.accumulateAndGet(now, ::maxOf)
            }

            // Pass 1 enters blocking I/O that cannot observe cancellation immediately.
            runner.start {
                recordEnter()
                try {
                    enteredFirst.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                } finally {
                    active.decrementAndGet()
                }
            }
            assertTrue(enteredFirst.await(5, TimeUnit.SECONDS))

            // Cancel pass 1 and immediately start pass 2 while pass 1 is still unwinding blocking I/O.
            runner.stop()
            val second = runner.start {
                recordEnter()
                try {
                    completed.incrementAndGet()
                } finally {
                    active.decrementAndGet()
                }
            }
            // Give pass 2 a chance to race if serialization were broken.
            Thread.sleep(60)
            assertEquals("second pass must wait for cancelled first pass to unwind", 0, completed.get())
            releaseFirst.countDown()
            second.join()

            assertEquals("at most one pass may execute at a time", 1, maxConcurrent.get())
            assertEquals("second pass completes cleanly after first unwinds", 1, completed.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun duplicateStartWhileActiveCoalescesAndRestartAfterCompletionWorks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val runner = SerialPassRunner(scope)
            val gate = CountDownLatch(1)
            val runs = AtomicInteger(0)
            val first = runner.start {
                runs.incrementAndGet()
                gate.await(5, TimeUnit.SECONDS)
            }
            val dup = runner.start { runs.incrementAndGet() }
            assertEquals("duplicate start while active returns the same job", first, dup)
            gate.countDown()
            runner.awaitCurrentPass()
            assertEquals(1, runs.get())

            // Restart after clean finish runs a fresh pass.
            val again = runner.start { runs.incrementAndGet() }
            again.join()
            assertEquals(2, runs.get())
        } finally {
            scope.cancel()
        }
    }
}
