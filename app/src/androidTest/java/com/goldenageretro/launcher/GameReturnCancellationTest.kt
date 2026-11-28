/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LaunchRequest
import com.goldenageretro.persistence.LaunchState
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The launcher's return claim under cancellation (baseline 119; INV-11/21/89/90/162/177): a GameLauncher caller cancelled
 * before the journal's final pre-BEGIN check gets its cancellation and consumes nothing, wherever it was cancelled, and
 * never dispatches. Exercised through the real GameLauncher over a uniquely named disposable journal; the store's own
 * writer hold and TransactionProbe are reached by test-only reflection and restored in finally; no sleep decides an order.
 */
@RunWith(AndroidJUnit4::class)
class GameReturnCancellationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = CancelJournalFixture(context)
    private val starts = AtomicInteger()
    private val canary = "zq-launcher-cancel-canary-3f9"

    @After fun removeFixture() = runBlocking { journal.probe(null); journal.delete() }

    /** The real launcher on the fixture journal; [start] counts any dispatch, and none may happen here. */
    private fun launcher(at: Long = 9_000) = GameLauncher(context, journal.launches, start = { _: Intent -> starts.incrementAndGet() },
        now = { at })
    private fun request(surface: String = RETURN_VOICE) =
        LaunchRequest(UUID.randomUUID().toString(), "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", surface, null)
    private suspend fun sent(req: LaunchRequest = request(), at: Long = 1_000): LaunchRecord {
        val record = journal.launches.prepare(req, at)
        assertTrue(journal.launches.dispatched(record.launchId))
        return requireNotNull(journal.launches.latest())
    }

    /** One launcher return as its own caller job: what it delivered and what it threw, recorded inside that caller. */
    private class Caller {
        lateinit var job: Job
        @Volatile var finished = false
        @Volatile var delivered: LaunchRecord? = null
        @Volatile var thrown: Throwable? = null
        val cancelled get() = thrown is CancellationException && !finished && delivered == null
    }

    /**
     * [launcher]'s return on the IO dispatcher. UNDISPATCHED runs it on this thread up to its first suspension, and the
     * launcher's and journal's IO switches are then not dispatches: so it returns only once the caller has passed the
     * claim's entry check and waits for a held writer. LAZY waits for an explicit start.
     */
    private fun CoroutineScope.returning(launcher: GameLauncher, start: CoroutineStart = CoroutineStart.UNDISPATCHED,
        cancelFirst: Boolean = false) = Caller().also { caller ->
        caller.job = launch(Dispatchers.IO, start) {
            if (cancelFirst) cancel()
            try { caller.delivered = launcher.returned(); caller.finished = true }
            catch (failure: Throwable) { caller.thrown = failure; throw failure }
        }
    }

    /** A launcher return cancelled while it waits for the journal's held writer, then the writer released. */
    private suspend fun cancelledWhileQueued(at: Long): Caller = coroutineScope {
        journal.holdWriter()
        val caller = try {
            returning(launcher(at)).also {
                assertFalse("queued behind the held writer", it.job.isCompleted)
                it.job.cancel()
            }
        } finally { journal.releaseWriter() }
        caller.job.join()
        caller
    }

    /** A launcher return cancelled by the BeforeBegin probe: after admission and qualification, before BEGIN. */
    private suspend fun cancelledAtBeforeBegin(at: Long): Caller = coroutineScope {
        val caller = returning(launcher(at), CoroutineStart.LAZY)
        val armed = AtomicBoolean(true)
        journal.probe { step -> if (step == "BeforeBegin" && armed.compareAndSet(true, false)) caller.job.cancel() }
        try { caller.job.start(); caller.job.join() } finally { journal.probe(null) }
        assertFalse("the probe reached the claim", armed.get())
        caller
    }

    @Test fun anAlreadyCancelledLauncherCallerPropagatesAndConsumesNothing() = runBlocking {
        val sent = sent()
        val caller = coroutineScope { returning(launcher(), cancelFirst = true).also { it.job.join() } }
        assertTrue("cancellation propagates through the launcher: ${caller.thrown}", caller.cancelled)
        assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
        assertEquals("still claimable", sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    @Test fun aLauncherCallerCancelledWhileQueuedPropagatesAndConsumesNothing() = runBlocking {
        val sent = sent()
        val before = journal.rows()
        val caller = cancelledWhileQueued(5_000)
        assertTrue("cancellation propagates: ${caller.thrown}", caller.cancelled)
        assertEquals("no transition", before, journal.rows())
        assertEquals(sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    @Test fun aLauncherCallerCancelledAtBeforeBeginPropagatesAndConsumesNothing() = runBlocking {
        val sent = sent()
        val before = journal.rows()
        val caller = cancelledAtBeforeBegin(5_000)
        assertTrue("cancellation propagates: ${caller.thrown}", caller.cancelled)
        assertEquals("no transition", before, journal.rows())
        assertEquals(sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    @Test fun aLiveConcurrentLauncherAloneWinsWithoutDispatch() = runBlocking {
        val sent = sent()
        val (gone, live) = coroutineScope {
            journal.holdWriter()
            val pair = try {
                // The cancelled caller is first in line: it would win if its cancellation were ignored.
                (returning(launcher(5_000)) to returning(launcher(6_000))).also { it.first.job.cancel() }
            } finally { journal.releaseWriter() }
            pair.first.job.join(); pair.second.job.join()
            pair
        }
        assertTrue("the cancelled caller: ${gone.thrown}", gone.cancelled)
        assertEquals("the live caller alone receives it", sent, live.delivered)
        assertEquals(listOf("returned" to "6000"), journal.rows().map { it[STATE] to it[RETURNED] })
        assertEquals("a return never dispatches", 0, starts.get())
    }

    @Test fun legacyCleanupAndIdentityStayCorrectThroughACancelledAttemptAndActiveRetry() = runBlocking {
        val sent = sent()
        // A query an earlier version stored with a voice launch; the real journal never writes one now.
        journal.sql("UPDATE launch_record SET returnQuery='$canary'")
        val before = journal.rows()
        assertTrue(cancelledWhileQueued(5_000).cancelled)
        assertTrue(cancelledAtBeforeBegin(5_500).cancelled)
        assertEquals("a cancelled caller neither cleans nor claims", before, journal.rows())
        val back = requireNotNull(launcher(6_000).returned())
        assertEquals(sent.launchId, back.launchId)
        assertEquals(sent.gameId, back.gameId)
        assertNull("the claimed record carries no words", back.returnQuery)
        assertTrue("no row keeps the words", journal.rows().all { it[QUERY] == null })
        assertNull("once", launcher(7_000).returned())
        assertEquals(0, starts.get())
    }

    @Test fun reopeningAfterACancelledAdmissionLeavesOneReturnAndAfterConsumptionNone() = runBlocking {
        val sent = sent()
        assertTrue(cancelledWhileQueued(5_000).cancelled)
        journal.reopen()
        assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
        assertEquals("one eligible return after reopening", sent, launcher(6_000).returned())
        journal.reopen()
        assertNull("a consumed return is never replayed", launcher(7_000).returned())
        assertEquals(LaunchState.Returned, journal.launches.latest()?.state)
        assertEquals(6_000L, journal.launches.latest()?.returnedMillis)
        assertEquals(0, starts.get())
    }

    private companion object {
        const val STATE = 6
        const val QUERY = 9
        const val RETURNED = 12
    }
}

/**
 * Test-only bridge to the persistence module's disposable journal, its writer hold and its transaction probe, by
 * reflection on internal members (production visibility unchanged; the reviewed fixture pattern). Raw SQL runs with the
 * platform's SQLite on the closed store's own active file, never while the store has it open, and never on the user's
 * app database.
 */
private class CancelJournalFixture(private val context: Context) {
    private val name = "launcher-test-cancel-${UUID.randomUUID()}.db"
    private val storeClass = Class.forName("com.goldenageretro.persistence.DurableStore")
    private val generations = Class.forName("com.goldenageretro.persistence.DatabaseGenerations").getField("INSTANCE").get(null)!!
    private val transactionProbe = Class.forName("com.goldenageretro.persistence.TransactionProbe").getField("INSTANCE").get(null)!!
    private var store: Any = open()
    var launches: GameLaunches = launchesOn(store)
        private set

    private fun open(): Any {
        val companion = storeClass.getField("Companion").get(null)!!
        return companion.javaClass.getMethod("open", Context::class.java, String::class.java).invoke(companion, context, name)!!
    }
    private fun launchesOn(owner: Any): GameLaunches =
        GameLaunches::class.java.getDeclaredConstructor(storeClass).apply { isAccessible = true }.newInstance(owner)
    private fun file(method: String): File =
        generations.javaClass.getMethod(method, Context::class.java, String::class.java).invoke(generations, context, name) as File
    /** An internal store member, whose JVM name carries the module suffix. */
    private fun member(prefix: String) = storeClass.methods.single { it.name == prefix || it.name.startsWith("$prefix$") }

    /** Holds the writer as a background worker would, through the store's own suspend test hook. */
    suspend fun holdWriter() = suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        member("holdWriterForTesting").invoke(store, continuation)
    }
    fun releaseWriter() { member("releaseWriterForTesting").invoke(store) }

    /** Observes each transaction step by name; null restores the probe's no-op. */
    fun probe(onStep: ((String) -> Unit)?) {
        val observer: (Any?, Any?) -> Unit = { step, _ -> onStep?.invoke((step as Enum<*>).name) }
        transactionProbe.javaClass.getMethod("setOnStep", Function2::class.java).invoke(transactionProbe, observer)
    }

    /** Closes the store through its own suspend close. */
    private suspend fun close() = suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        storeClass.getMethod("close", Continuation::class.java).invoke(store, continuation)
    }

    /** A new owner of the same journal, as a new process would open it. */
    suspend fun reopen() { close(); store = open(); launches = launchesOn(store) }

    /** [statement] on the closed journal's own file, then reopened. */
    suspend fun sql(statement: String) {
        close()
        try { database().use { it.execSQL(statement) } } finally { store = open(); launches = launchesOn(store) }
    }

    /** Every launch row, every column, in sequence order. */
    suspend fun rows(): List<List<Any?>> {
        close()
        try {
            return database().use { db ->
                db.rawQuery("SELECT * FROM launch_record ORDER BY sequence", null).use { c ->
                    buildList { while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) }) }
                }
            }
        } finally { store = open(); launches = launchesOn(store) }
    }

    private fun database(): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file("activeFile").path, null, SQLiteDatabase.OPEN_READWRITE)

    /** Removes only this fixture's own database, generations and assets. */
    suspend fun delete() {
        close()
        context.deleteDatabase(name)
        val databaseRoot = file("directory")
        val assetRoot = File(context.noBackupFilesDir, "assets-${databaseRoot.name.removePrefix("database-")}")
        for (root in listOf(databaseRoot, assetRoot)) {
            check(requireNotNull(root.parentFile).canonicalFile == context.noBackupFilesDir.canonicalFile)
            if (root.exists()) Files.walk(root.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }
}
