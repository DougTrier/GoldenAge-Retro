/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Owned disposable AVD, no actual service submission/projection/encoder/network/clip. Synthetic consent never leaves the wrapper. */
@RunWith(AndroidJUnit4::class)
class CaptureStartRefusalTest {
    private lateinit var original: CaptureState
    private lateinit var originalStreams: Map<UUID, StreamStatus>
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun rememberOnlyProcessLocalState() {
        assertTrue("owned disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertFalse("no real or other test capture may be in flight", Capture.busy)
        original = Capture.now.value
        originalStreams = Capture.streams.value
    }

    @After fun restoreOnlyProcessLocalState() {
        if (!::original.isInitialized) return
        Capture.set(original)
        if (::originalStreams.isInitialized) {
            Capture.resetStreams()
            originalStreams.forEach { (id, status) -> Capture.streamStatus(id, status) }
        }
    }

    private fun submit(context: Context, record: Boolean = true) {
        submit(context, CaptureOutput(record))
    }

    private fun submit(context: Context, output: CaptureOutput) {
        Capture.start(context, 0, Intent("synthetic-no-projection"), 30, audio = false, output = output)
    }

    private fun refusing(failure: Throwable, beforeThrow: () -> Unit = {}): Context = object : ContextWrapper(context) {
        override fun startForegroundService(service: Intent): ComponentName? {
            assertEquals("actual capture service request", CaptureService::class.java.name, service.component?.className)
            assertEquals(CaptureService.ACTION_START, service.action)
            beforeThrow()
            throw failure
        }
    }

    @Test fun aRefusedSubmissionRestoresItsPriorIdleOrEndedResultAndKeepsStreamState() {
        val id = UUID.randomUUID()
        val destinations = listOf(Triple(id, checkNotNull(RtmpUrl.parse("rtmps://example.invalid/live")), "test-only-never-sent"))
        Capture.streamStatus(id, StreamStatus.Refused)
        val streamsBefore = Capture.streams.value
        val failures = mutableListOf<Throwable>(IllegalStateException("submission refused"), SecurityException("permission refused"),
            CancellationException("submission cancelled"), AssertionError("fatal submission failure"))
        if (Build.VERSION.SDK_INT >= 31) failures += ForegroundServiceStartNotAllowedException("background start refused")
        val ended = CaptureState.Ended(CaptureEnd.Saved, Uri.parse("content://synthetic.owned/previous-clip"))
        for (prior in listOf(CaptureState.Idle, ended)) for (failure in failures) {
            Capture.set(prior)
            var attempts = 0
            var rejected: CaptureState.Starting? = null
            val refused = refusing(failure) {
                attempts++
                rejected = Capture.now.value as CaptureState.Starting
            }
            repeat(2) { retry ->
                val output = CaptureOutput(record = retry == 0, destinations = destinations)
                assertSame("exact platform/cancellation/fatal identity", failure, runCatching { submit(refused, output) }.exceptionOrNull())
                assertSame("prior terminal state and clip retained", prior, Capture.now.value)
                assertFalse("no busy latch after rejection", Capture.busy)
                assertEquals("another explicit attempt reaches platform", retry + 1, attempts)
                assertSame("the caller's destination list is unchanged", destinations, output.destinations)
                assertEquals("the refused submission releases its own output", null, checkNotNull(rejected).takeOutput())
                assertSame("stream status map is unchanged", streamsBefore, Capture.streams.value)
            }
        }
    }

    @Test fun anAdmittedOutputBelongsOnlyToItsConsentAndIsReadOnce() {
        val key = "owned-fixture-key-never-sent"
        val destination = Triple(UUID.randomUUID(), checkNotNull(RtmpUrl.parse("rtmps://example.invalid/live")), key)
        var admitted: CaptureState.Starting? = null
        val accepted = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                val token = service.getStringExtra(CaptureService.EXTRA_ATTEMPT)
                admitted = checkNotNull(Capture.starting(token))
                assertFalse("output credentials never enter the service Intent", service.toUri(0).contains(key))
                return checkNotNull(service.component)
            }
        }
        // Streaming alone, streaming with a clip, and recording alone retain the output requested by that prompt.
        val outputs = listOf(
            CaptureOutput(record = false, destinations = listOf(destination)),
            CaptureOutput(record = true, destinations = listOf(destination)),
            CaptureOutput(record = true),
        )
        for (output in outputs) {
            Capture.set(CaptureState.Idle)
            submit(accepted, output)
            val starting = checkNotNull(admitted)
            submit(refusing(AssertionError("a competing request must not submit")), CaptureOutput(record = true))
            assertSame(starting, Capture.now.value)
            assertSame("the exact request supplies the service output", output, starting.takeOutput())
            assertEquals("the service cannot reuse a consumed output", null, starting.takeOutput())
        }
    }

    @Test fun recreatedCallbackRetainsOnlyItsOwnPendingOutput() {
        val check = FutureTask {
            val store = ViewModelStore()
            fun screen() = object : ViewModelStoreOwner { override val viewModelStore = store }
            fun memory(owner: ViewModelStoreOwner) =
                ViewModelProvider(owner, CaptureConsentMemory.factory)[CaptureConsentMemory::class.java]
            val record = CaptureOutput(record = true)
            val live = CaptureOutput(record = false,
                destinations = listOf(Triple(UUID.randomUUID(), checkNotNull(RtmpUrl.parse("rtmps://example.invalid/live")),
                    "owned-fixture-key-never-sent")))
            val before = memory(screen())
            try {
                assertTrue(before.offer("first", live))
                val recreated = memory(screen())
                assertFalse(recreated.offer("next", record))
                assertEquals(null, recreated.take("next"))
                assertSame(live, recreated.take("first"))
                assertTrue(recreated.offer("next", record))
                assertEquals(null, recreated.take("first"))
                assertSame(record, recreated.take("next"))
                assertTrue(recreated.offer("finishing", live))
            } finally {
                store.clear()
            }
            assertEquals("clearing the Activity owner releases its pending keys", null, before.take("finishing"))
            assertEquals("a fresh Activity store carries no pending output", null, memory(screen()).take("first"))
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check)
        check.get()
    }

    @Test fun obsoleteFailureNeverRollsBackANewerServiceState() {
        val failure = SecurityException("obsolete submission refused")
        val prior = CaptureState.Ended(CaptureEnd.NothingRecorded, null)
        val winners = listOf(CaptureState.Recording(123L, audio = false), CaptureState.Finishing,
            CaptureState.Ended(CaptureEnd.Revoked, null))
        for (winner in winners) {
            Capture.set(prior)
            val refused = refusing(failure) {
                val change = Thread { Capture.set(winner) }
                change.start()
                change.join(2_000)
                assertFalse("no Capture monitor held across platform submission", change.isAlive)
                assertSame(winner, Capture.now.value)
            }
            assertSame(failure, runCatching { submit(refused) }.exceptionOrNull())
            assertSame("newer capture state survives obsolete failure", winner, Capture.now.value)
        }
    }

    @Test fun obsoleteFailureCannotUndoANewerStartingRequestAfterAnAbaTransition() {
        val prior = CaptureState.Ended(CaptureEnd.Saved, Uri.parse("content://synthetic.owned/previous-clip"))
        Capture.set(prior)
        val attempts = AtomicInteger()
        var newerStarting: CaptureState? = null
        val newer = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                attempts.incrementAndGet()
                newerStarting = Capture.now.value
                return checkNotNull(service.component)
            }
        }
        val failure = IllegalStateException("first submission refused after newer start")
        val refused = refusing(failure) {
            Capture.set(CaptureState.Ended(CaptureEnd.Revoked, null))
            submit(newer, record = false)
            assertTrue(Capture.now.value is CaptureState.Starting)
        }
        assertSame(failure, runCatching { submit(refused) }.exceptionOrNull())
        assertEquals("new request was submitted once", 1, attempts.get())
        assertSame("new Starting must not revert to the old terminal result", newerStarting, Capture.now.value)
    }

    @Test fun anAlreadyBusyCaptureRemainsUntouchedAndSubmitsNothing() {
        for (busy in listOf(CaptureState.Starting(), CaptureState.Recording(123L, false), CaptureState.Finishing)) {
            Capture.set(busy)
            var attempts = 0
            val never = refusing(AssertionError("busy must never submit")) { attempts++ }
            submit(never)
            assertSame(busy, Capture.now.value)
            assertEquals(0, attempts)
        }
    }

    @Test fun synchronousStartingObserverPreservesANewerWriter() {
        val prior = CaptureState.Ended(CaptureEnd.NothingRecorded, null)
        val winners = listOf(CaptureState.Recording(456L, audio = false), CaptureState.Ended(CaptureEnd.Revoked, null))
        for (winner in winners) {
            Capture.set(prior)
            val observedStarting = AtomicInteger()
            val observerScope = CoroutineScope(Dispatchers.Unconfined)
            // Collect the current terminal value now, then suspend before start publishes Starting. Unconfined
            // resumes inline in that publication: this newer write happens before admission CAS returns to start.
            val observer = observerScope.launch(start = CoroutineStart.UNDISPATCHED) {
                Capture.now.collect { state ->
                    if (state is CaptureState.Starting && observedStarting.compareAndSet(0, 1)) Capture.set(winner)
                }
            }
            try {
                val failure = SecurityException("submission refused after synchronous Starting observer")
                var attempts = 0
                val refused = refusing(failure) {
                    attempts++
                    assertEquals("Starting observer ran inline before platform submission", 1, observedStarting.get())
                    assertSame("observer's newer state is already current at submission", winner, Capture.now.value)
                }
                assertSame("original failure propagates exactly", failure, runCatching { submit(refused) }.exceptionOrNull())
                assertEquals("the controlled platform boundary was reached once", 1, attempts)
                assertEquals("the observer actually saw Starting", 1, observedStarting.get())
                assertSame("admission identity cannot adopt a reentrant writer's state", winner, Capture.now.value)
            } finally {
                // No collector can observe @After restoring the prior process-local state.
                try { runBlocking { observer.cancelAndJoin() } } finally { observerScope.cancel() }
            }
        }
    }

    @Test fun synchronousObserverCanSubmitANewerStartWithoutHoldingTheCaptureMonitor() {
        Capture.set(CaptureState.Idle)
        val observed = AtomicInteger()
        var nestedAttempts = 0
        var outerAttempts = 0
        var newerStarting: CaptureState? = null
        val newer = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                nestedAttempts++
                assertFalse("nested submission is outside the Capture monitor", Thread.holdsLock(Capture))
                assertTrue(Capture.now.value is CaptureState.Starting)
                newerStarting = Capture.now.value
                return checkNotNull(service.component)
            }
        }
        val observerFailure = AtomicReference<Throwable?>()
        val observerScope = CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, failure ->
            observerFailure.compareAndSet(null, failure)
        })
        val observer = observerScope.launch(start = CoroutineStart.UNDISPATCHED) {
            Capture.now.collect { state ->
                if (state is CaptureState.Starting && observed.compareAndSet(0, 1)) {
                    Capture.set(CaptureState.Ended(CaptureEnd.NothingRecorded, null))
                    submit(newer, record = false)
                }
            }
        }
        try {
            val failure = SecurityException("outer refusal after nested observer submission")
            val refused = refusing(failure) {
                outerAttempts++
                assertEquals("nested request actually ran inline before outer submission", 1, nestedAttempts)
                assertFalse("outer submission is outside the Capture monitor", Thread.holdsLock(Capture))
                assertSame(newerStarting, Capture.now.value)
            }
            val submissionFailure = runCatching { submit(refused) }.exceptionOrNull()
            observerFailure.get()?.let { throw it }
            assertSame(failure, submissionFailure)
            assertEquals(1, observed.get())
            assertEquals(1, outerAttempts)
            assertEquals(1, nestedAttempts)
            assertSame("new request survives obsolete outer failure", newerStarting, Capture.now.value)
        } finally {
            try { runBlocking { observer.cancelAndJoin() } } finally { observerScope.cancel() }
        }
    }

    /** Facade publication only: no actual projection/codec/session is started by this control. */
    @Test fun recordingPublicationRequiresItsExactStartingAdmission() {
        Capture.set(CaptureState.Idle)
        var admitted: CaptureState.Starting? = null
        val accepted = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                val starting = Capture.now.value as CaptureState.Starting
                assertEquals("the internal service Intent names the actual admitted start", starting.token,
                    service.getStringExtra(CaptureService.EXTRA_ATTEMPT))
                admitted = starting
                return checkNotNull(service.component)
            }
        }
        submit(accepted)
        val starting = checkNotNull(admitted)
        for (winner in listOf(CaptureState.Finishing, CaptureState.Starting(),
            CaptureState.Ended(CaptureEnd.Revoked, null))) {
            Capture.set(winner)
            assertFalse("an obsolete setup cannot publish Recording over its successor",
                Capture.recording(starting, 789L, audio = false))
            assertSame("the newer phase is untouched", winner, Capture.now.value)
        }
        Capture.set(starting)
        assertTrue("its exact admitted Starting may publish once", Capture.recording(starting, 789L, audio = true))
        assertEquals(CaptureState.Recording(789L, audio = true), Capture.now.value)
        assertFalse("the same setup cannot publish a second time", Capture.recording(starting, 900L, audio = false))
        assertEquals(CaptureState.Recording(789L, audio = true), Capture.now.value)
    }

    @Test fun obsoleteServiceNonceCannotAdoptANewerStartingAdmission() {
        val old = CaptureState.Starting()
        Capture.set(old)
        assertSame("the matching internal delivery resolves its own admission", old, Capture.starting(old.token))
        assertEquals("a missing nonce grants no admission", null, Capture.starting(null))
        val newer = CaptureState.Starting()
        Capture.set(newer)
        assertEquals("an old delivery cannot adopt a newer Starting", null, Capture.starting(old.token))
        assertSame("the newer admission is retained", newer, Capture.starting(newer.token))
        Capture.set(CaptureState.Finishing)
        assertEquals("a stopped attempt cannot be readmitted", null, Capture.starting(newer.token))
        assertSame(CaptureState.Finishing, Capture.now.value)
    }
}
