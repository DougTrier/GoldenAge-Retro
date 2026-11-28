/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual bundled SQLite commits and the existing store replacement lease, on six private test databases. */
@RunWith(AndroidJUnit4::class)
class LibraryBackupCapture767Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    @Before fun setup767() {
        assertEquals("com.goldenageretro.persistence.test", context.packageName)
        name = "migration-test-backup767-" + UUID.randomUUID() + ".db"
        store = DurableStore.open(context, name)
    }
    @After fun cleanup767() { if (this::name.isInitialized) deleteTestDatabase(context, name) }

    @Test fun freshStoreAndOrdinaryReadsHaveAStableFence() = runBlocking<Unit> {
        val captured = store.backupCapture {
            val first = store.snapshot(); val second = store.snapshot()
            assertEquals(first.generation, second.generation); assertEquals(first.revision, second.revision)
            "stable767"
        }
        assertEquals("stable767", captured)
        assertEquals("again767", store.backupCapture { "again767" })
    }
    @Test fun ordinaryWriterCompletesDuringCaptureAndInvalidatesIt() = runBlocking<Unit> {
        val before = store.snapshot(); var committed = false
        val request = EditCommand(before.generation, before.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, true)))
        val failure = try {
            store.backupCapture {
                val result = withTimeout(5000) { coroutineScope { async(Dispatchers.Default) { store.edit(request) }.await() } }
                assertTrue(result is EditResult.Durable); committed = true; "never-publish767"
            }; null
        } catch (error: IOException) { error }
        assertTrue(committed); assertNotNull(failure)
        assertEquals(FieldValue.BooleanValue(true), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
        assertEquals("later767", store.backupCapture { "later767" })
    }
    @Test fun callbackFailureClosesMonitorAndReleasesLease() = runBlocking<Unit> {
        val failure = try { store.backupCapture<String> { throw IOException("callback767") }; null }
            catch (error: IOException) { error }
        assertEquals("callback767", failure!!.message)
        assertEquals(7, withTimeout(10000) { store.backupCapture { 7 } })
    }
    @Test fun actualCancellationReleasesMonitorAndLease() = runBlocking<Unit> {
        supervisorScope {
            val entered = CompletableDeferred<Unit>()
            val capture = async { store.backupCapture<Unit> { entered.complete(Unit); awaitCancellation() } }
            entered.await(); capture.cancel(CancellationException("cancel767"))
            try { capture.await(); fail("capture must remain cancelled") } catch (_: CancellationException) { }
        }
        assertEquals(8, withTimeout(10000) { store.backupCapture { 8 } })
    }
    @Test fun closeWaitsUntilTheCaptureHasReleasedItsMonitor() = runBlocking<Unit> {
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val capture = async { store.backupCapture { entered.complete(Unit); release.await(); 9 } }
            entered.await()
            val closer = async(start = CoroutineStart.UNDISPATCHED) { store.close() }
            try {
                assertNull(withTimeoutOrNull(200) { closer.await() })
                release.complete(Unit); assertEquals(9, withTimeout(10000) { capture.await() })
                withTimeout(10000) { closer.await() }
            } finally { release.complete(Unit) }
        }
    }
    @Test fun recoveryAdmissionWaitsUntilCaptureReleasesItsMonitor() = runBlocking<Unit> {
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val capture = async { store.backupCapture { entered.complete(Unit); release.await(); 10 } }
            entered.await()
            val recovery = async(start = CoroutineStart.UNDISPATCHED) { store.inspectRecovery() }
            try {
                assertNull(withTimeoutOrNull(200) { recovery.await() })
                release.complete(Unit); assertEquals(10, withTimeout(10000) { capture.await() })
                withTimeout(10000) { recovery.await() }
            } finally { release.complete(Unit) }
        }
    }
}
