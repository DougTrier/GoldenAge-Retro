/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.ThreadPoolExecutor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Operator-owned synthetic existing-owner seam; no actual service/listener/TLS qualification. */
@RunWith(AndroidJUnit4::class)
class TransferQueuedStartGuardTest {
    private data class Submission(val callback: Runnable?, val deadline: Long)
    private class RecordingHandler : Handler(Looper.getMainLooper()) {
        val submissions = mutableListOf<Submission>()
        override fun sendMessageAtTime(message: Message, uptimeMillis: Long): Boolean {
            submissions += Submission(message.callback, uptimeMillis)
            return super.sendMessageAtTime(message, uptimeMillis)
        }
    }
    private fun field(type: Class<*>, name: String) = type.getDeclaredField(name).apply { isAccessible = true }

    @Test fun duplicateActionStartPreservesExactSeededOwnerWithoutPlatformOrListenerWork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("explicit fresh owned fixture", "fresh-avd-transfer-guard-v1",
            InstrumentationRegistry.getArguments().getString("transfer_guard_fixture"))
        assertTrue("bounded endpoint APIs", Build.VERSION.SDK_INT in setOf(30, 37))
        assertTrue("disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("isolated app copy only", context.packageName in
            setOf("com.goldenageretro.launcher.debug", "com.goldenageretro.launcher.proof"))
        assertEquals(context.applicationInfo.uid, android.os.Process.myUid())
        assertEquals(context.packageName + ".test", instrumentation.context.packageName)
        val journalField = field(Transfer::class.java, "journal")
        assertNull("fresh process has no server", Transfer.server)
        assertSame("fresh process is Off", Receiving.Off, Transfer.now.value)
        assertNull("fresh process has no journal", journalField.get(Transfer))
        val trustFiles = listOf("transfer-remembered.json", "transfer-remembered.json.bak", "transfer-remembered.json.new")
            .map { File(context.filesDir, it) }
        assertTrue("no remembered trust or AtomicFile recovery files in fresh sandbox", trustFiles.none { it.exists() })
        assertFalse("no ordinary journal in fresh sandbox", File(context.filesDir, "transfer-journal.jsonl").exists())
        assertTrue("no transfer accept thread", Thread.getAllStackTraces().keys.none {
            it.isAlive && it.name == "goldenage-transfer"
        })
        val scratch = File(context.cacheDir, "transfer-guard-${UUID.randomUUID()}")
        assertTrue("exclusive owned scratch", scratch.mkdir())
        val failures = mutableListOf<Throwable>()
        fun check(block: () -> Unit) { try { block() } catch (failure: Throwable) { failures += failure } }
        var owned: TransferServer? = null
        var handler: RecordingHandler? = null
        var priorHandler: Handler? = null
        var cleanupSafe = false
        try {
            val store = TransferStore(context, File(scratch, "journal.jsonl"))
            // Construction only: pool has no workers; no start(), sockets, keys, remembered read/pair or store.plan().
            val server = TransferServer(context, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), store) {
                throw AssertionError("unstarted fixture cannot receive activity")
            }
            owned = server
            field(TransferServer::class.java, "fingerprint").set(server, "SYNTHETIC-UNSTARTED-FINGERPRINT")
            val code = server.code
            val origin = server.origin
            val fingerprint = server.fingerprint
            val state = Receiving.Open(origin, code, fingerprint)
            val pool = field(TransferServer::class.java, "pool").get(server) as ThreadPoolExecutor
            assertEquals(0, pool.poolSize)
            assertEquals(0, server.port)
            assertNull(field(TransferServer::class.java, "server").get(server))
            instrumentation.runOnMainSync {
                try {
                    val instance = TransferService()
                    assertNull("unattached base makes notification/platform access unavailable", instance.baseContext)
                    val handlerField = field(TransferService::class.java, "handler")
                    priorHandler = handlerField.get(instance) as Handler
                    val recording = RecordingHandler()
                    handler = recording
                    handlerField.set(instance, recording)
                    assertSame("own handler reflection must succeed", recording, handlerField.get(instance))
                    val idle = field(TransferService::class.java, "lastActivity")
                    val originalActivity = 123456789L
                    idle.setLong(instance, originalActivity)
                    val watchdog = Runnable { throw AssertionError("seeded future watchdog must not run") }
                    val due = SystemClock.uptimeMillis() + 30 * 60_000L
                    assertTrue(recording.postAtTime(watchdog, due))
                    Transfer.server = server
                    journalField.set(Transfer, store)
                    Transfer.set(state)
                    var result: Int? = null
                    var invocationFailure: Throwable? = null
                    try {
                        // Direct in-process callback, no Context.startService/startForegroundService submission.
                        result = instance.onStartCommand(Intent().setAction(TransferService.ACTION_START), 0, 2)
                    } catch (failure: Throwable) { invocationFailure = failure }
                    // Every preservation probe still runs after an exception; no Throwable counts as success.
                    check { assertSame("exact first server", server, Transfer.server) }
                    check { assertSame("exact first Open object", state, Transfer.now.value) }
                    check { assertEquals("first code", code, server.code); assertEquals(code, state.code) }
                    check { assertEquals("first fingerprint", fingerprint, server.fingerprint); assertEquals(fingerprint, state.fingerprint) }
                    check { assertEquals("first origin", origin, server.origin); assertEquals(origin, state.address) }
                    check { assertSame("exact first journal", store, journalField.get(Transfer)) }
                    check { assertEquals("idle deadline anchor", originalActivity, idle.getLong(instance)) }
                    check { assertSame("same handler", recording, handlerField.get(instance)) }
                    check { assertTrue("original watchdog remains queued", recording.hasCallbacks(watchdog)) }
                    check { assertEquals("no new or replacement watchdog submission", 1, recording.submissions.size) }
                    check { assertSame(watchdog, recording.submissions.single().callback) }
                    check { assertEquals("original watchdog scheduled instant", due, recording.submissions.single().deadline) }
                    check { assertEquals("no bound listener", 0, server.port); assertNull(field(TransferServer::class.java, "server").get(server)) }
                    check { assertEquals("no worker created", 0, pool.poolSize); assertEquals(0L, pool.taskCount) }
                    check { assertTrue("no remembered trust created", trustFiles.none { it.exists() }) }
                    check { assertFalse("journal untouched", File(scratch, "journal.jsonl").exists()); assertTrue(store.all().isEmpty()) }
                    val failure = invocationFailure
                    if (failure != null) {
                        val stack = failure.stackTrace
                        val notificationBoundary = failure is NullPointerException &&
                            stack.any { it.className == TransferService::class.java.name && it.methodName == "notification" } &&
                            stack.any { it.className == TransferService::class.java.name && it.methodName == "open" } &&
                            stack.any { it.className == TransferService::class.java.name && it.methodName == "onStartCommand" }
                        val witness = if (notificationBoundary) "ORIGINAL_BOUNDARY: duplicate reached notification with unattached base"
                            else "UNEXPECTED_FAILURE: not the planned forced-red boundary"
                        failures += AssertionError("$witness; successful duplicate must return without any exception", failure)
                    } else check { assertEquals("ordinary callback contract", Service.START_NOT_STICKY, result) }
                } catch (failure: Throwable) { failures += failure }
            }
        } catch (failure: Throwable) { failures += failure }
        finally {
            check { instrumentation.runOnMainSync {
                handler?.removeCallbacksAndMessages(null)
                priorHandler?.removeCallbacksAndMessages(null)
                val server = owned
                kotlin.check(Transfer.server == null || Transfer.server === server) {
                    "CLEANUP_ERROR: unexpected owner; no global restoration; HOST_PROCESS_RETIREMENT_REQUIRED"
                }
                server?.stop() // Never started: closes no socket; terminates its zero-worker executor.
                val pool = server?.let { field(TransferServer::class.java, "pool").get(it) as ThreadPoolExecutor }
                kotlin.check(pool == null || pool.isTerminated) { "CLEANUP_ERROR: owned unstarted pool not terminated" }
                Transfer.server = null
                journalField.set(Transfer, null)
                Transfer.set(Receiving.Off)
                cleanupSafe = true
            } }
            if (cleanupSafe) check { assertTrue("delete only exclusive owned scratch", scratch.deleteRecursively()) }
            else failures += AssertionError("CLEANUP_ERROR: scratch/globals retained for mandatory host retirement")
        }
        if (failures.isNotEmpty()) {
            val first = failures.first()
            failures.drop(1).forEach { if (it !== first) first.addSuppressed(it) }
            throw first
        }
    }
}
