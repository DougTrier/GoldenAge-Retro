/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run alone in a fresh instrumentation process on an owned disposable AVD. No service is actually submitted:
 * ContextWrapper intercepts the existing platform boundary, including the applicationContext normalization.
 * End the process after a forced-red run; the original bug intentionally leaves its process-global running latch set.
 */
@RunWith(AndroidJUnit4::class)
class ScanSessionStartRefusalTest {
    @Test fun refusedServiceSubmissionReleasesTheScanAndPreservesTheExactFailure() {
        assertTrue("owned disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertFalse("fresh process has no scan", ScanSession.running.value)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Android refusing the foreground service with IllegalStateException (Android 12's
        // ForegroundServiceStartNotAllowedException is one) is absorbed by design: the scan goes on while Goldenage is in
        // front (INV-602, aa58da05), asserted on its own below (INV-697). Every other submission failure propagates.
        val failures = mutableListOf<Throwable>(
            SecurityException("service submission permission refused"),
            CancellationException("caller cancelled before submission"),
            AssertionError("fatal submission failure is never converted to success"),
        )
        val acceptedBefore = ScanSession.accepted.get()
        val finishedBefore = ScanSession.finished.value
        val peakBefore = ScanSession.peak.get()
        val inFlight = ScanSession::class.java.getDeclaredField("inFlight").apply { isAccessible = true }
            .get(ScanSession) as java.util.concurrent.atomic.AtomicInteger
        val inFlightBefore = inFlight.get()
        for (failure in failures) {
            var attempts = 0
            val refusing = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun startForegroundService(service: Intent): ComponentName? {
                    assertEquals("the actual scan service request", ScanService::class.java.name, service.component?.className)
                    assertTrue("submission owns the one-scan latch", ScanSession.running.value)
                    attempts++
                    throw failure
                }
            }
            repeat(2) { retry ->
                val observed = runCatching { ScanSession.start(refusing, fresh = retry != 0) }.exceptionOrNull()
                assertSame("the platform/cancellation/fatal failure is propagated unchanged", failure, observed)
                assertFalse("a refused submission never latches running", ScanSession.running.value)
                assertEquals("the next explicit start reaches submission", retry + 1, attempts)
                assertEquals("no scan was accepted without its foreground service", acceptedBefore, ScanSession.accepted.get())
                assertSame("no finish was invented", finishedBefore, ScanSession.finished.value)
                assertEquals("no scan coroutine entered", peakBefore, ScanSession.peak.get())
                assertEquals("no in-flight scan count drift", inFlightBefore, inFlight.get())
            }
        }
    }

    /**
     * INV-697 (batch 2, docs/evidence/BATCH-CLOSE-2026-11-01.md): ScanService.start absorbs Android's IllegalStateException
     * refusal (INV-602: the scan continues in front, never a crash) and lets every other failure through unchanged. Found
     * in batch 1: this class still expected the absorbed refusal to propagate. No scan is started here.
     */
    @Test fun androidsIllegalStateRefusalIsAbsorbedAndEveryOtherFailurePassesThrough() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun refusing(failure: Throwable) = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName? = throw failure
        }
        val refusals = mutableListOf<Throwable>(IllegalStateException("time limit spent"))
        if (Build.VERSION.SDK_INT >= 31) refusals += ForegroundServiceStartNotAllowedException("background start refused")
        for (refusal in refusals) {
            assertNull("absorbed, never thrown: ${refusal.javaClass.simpleName}",
                runCatching { ScanService.start(refusing(refusal)) }.exceptionOrNull())
        }
        val denied = SecurityException("not allowed")
        assertSame("another failure passes through unchanged", denied,
            runCatching { ScanService.start(refusing(denied)) }.exceptionOrNull())
    }
}
