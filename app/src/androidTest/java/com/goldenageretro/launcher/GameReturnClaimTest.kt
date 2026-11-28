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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T70 (INV-70).
/**
 * The launcher's return claim (baseline 117; INV-11/12/21/177): GameLauncher.returned delegates to the journal's single
 * acknowledged claim and never dispatches, replays or invents a return. Exercised through the real GameLauncher over a
 * uniquely named disposable journal; never the user's app database. Faults are real SQL triggers.
 */
@RunWith(AndroidJUnit4::class)
class GameReturnClaimTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = JournalFixture(context)
    private val starts = AtomicInteger()
    private val canary = "zq-launcher-claim-canary-8e1"

    @After fun removeFixture() = runBlocking { journal.delete() }

    /** The real launcher on the fixture journal; [start] counts any dispatch, and none may happen here. */
    private fun launcher(at: Long = 9_000) = GameLauncher(context, journal.launches, start = { _: Intent -> starts.incrementAndGet() },
        now = { at })
    private fun request(surface: String = RETURN_VOICE, query: String? = null) =
        LaunchRequest(UUID.randomUUID().toString(), "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", surface, query)
    private suspend fun sent(req: LaunchRequest = request(), at: Long = 1_000): LaunchRecord {
        val record = journal.launches.prepare(req, at)
        assertTrue(journal.launches.dispatched(record.launchId))
        return requireNotNull(journal.launches.latest())
    }

    @Test fun anOrdinaryReturnDelegatesSuppliesNowAndGivesTheExactIdentityOnce() = runBlocking {
        val sent = sent()
        assertEquals(sent, launcher(at = 9_000).returned())
        assertNull("claimed once", launcher(at = 10_000).returned())
        val back = requireNotNull(journal.launches.latest())
        assertEquals(LaunchState.Returned, back.state)
        assertEquals("the launcher's own time was supplied", 9_000L, back.returnedMillis)
        assertEquals("a return never dispatches", 0, starts.get())
    }

    @Test fun anIgnoredStateUpdateGivesNoProjectionAndTheRowStaysClaimable() = runBlocking {
        val sent = sent()
        journal.sql("CREATE TRIGGER ignore_return BEFORE UPDATE OF state ON launch_record WHEN NEW.state='returned' " +
            "BEGIN SELECT RAISE(IGNORE); END")
        assertNull("an unacknowledged move is never shown", launcher().returned())
        assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
        journal.sql("DROP TRIGGER ignore_return")
        assertEquals(sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    @Test fun anAbortedStateUpdateIsNullAtTheFaultBoundaryWithRowsIntactAndARetrySucceeds() = runBlocking {
        val sent = sent()
        val before = journal.rows()
        journal.sql("CREATE TRIGGER abort_return BEFORE UPDATE OF state ON launch_record WHEN NEW.state='returned' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture return failure'); END")
        assertNull(launcher().returned())
        assertEquals("rolled back", before, journal.rows())
        journal.sql("DROP TRIGGER abort_return")
        assertEquals(sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    @Test fun aFailedVoiceCleanupGivesNoProjectionOrTransition() = runBlocking {
        sent()
        // A query an earlier version stored with a voice launch; the real journal never writes one now.
        journal.sql("UPDATE launch_record SET returnQuery='$canary'")
        val before = journal.rows()
        journal.sql("CREATE TRIGGER abort_cleanup BEFORE UPDATE OF returnQuery ON launch_record " +
            "BEGIN SELECT RAISE(ABORT, 'fixture cleanup failure'); END")
        assertNull(launcher().returned())
        assertEquals("nothing claimed or cleared", before, journal.rows())
        journal.sql("DROP TRIGGER abort_cleanup")
        assertNull("the claimed record carries no words", requireNotNull(launcher().returned()).returnQuery)
        assertEquals(0, starts.get())
    }

    @Test fun sixteenConcurrentLauncherCallersGetOneAcknowledgedProjection() = runBlocking {
        val sent = sent()
        val results = coroutineScope { (1..16).map { async(Dispatchers.Default) { launcher().returned() } }.awaitAll() }
        assertEquals(listOf(sent), results.filterNotNull())
        assertEquals(listOf("returned"), journal.rows().map { it[STATE] })
        assertEquals(0, starts.get())
    }

    @Test fun aNewlyOpenedJournalOwnerNeverReplaysAConsumedReturn() = runBlocking {
        val sent = sent()
        assertEquals(sent, launcher().returned())
        journal.reopen()
        assertNull("a new owner never replays it", launcher().returned())
        assertEquals(LaunchState.Returned, journal.launches.latest()?.state)
        assertEquals(0, starts.get())
    }

    @Test fun eligibilitySurfaceAndQueryKeepTheirMeaning() = runBlocking {
        val refused = journal.launches.prepare(request(), 1_000)
        assertTrue(journal.launches.refused(refused.launchId, "EmulatorRefused"))
        assertNull("a refused newest launch", launcher().returned())
        sent(at = 2_000)
        journal.launches.prepare(request(), 3_000)
        assertNull("a newer undispatched launch hides the older dispatched one", launcher().returned())
        val library = sent(request(surface = "library", query = "Star Racer ✓ ナ"), at = 4_000)
        val back = requireNotNull(launcher().returned())
        assertEquals(library, back)
        assertEquals("library", back.returnSurface)
        assertEquals("Star Racer ✓ ナ", back.returnQuery)
        assertEquals("nothing navigates or dispatches", 0, starts.get())
    }

    @Test fun cancellationPropagatesAndDoesNotConsumeTheReturn() = runBlocking {
        val sent = sent()
        var thrown: Throwable? = null
        coroutineScope {
            launch {
                cancel()
                try { launcher().returned() } catch (failure: Throwable) { thrown = failure; throw failure }
            }.join()
        }
        assertTrue("cancellation propagates through the launcher: $thrown", thrown is CancellationException)
        assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
        assertEquals("still claimable", sent, launcher().returned())
        assertEquals(0, starts.get())
    }

    private companion object { const val STATE = 6 }
}

/**
 * Test-only bridge to the persistence module's disposable journal, by reflection on its internal store (production
 * visibility unchanged; the reviewed fixture pattern). Raw SQL runs with the platform's SQLite on the closed store's own
 * active file, never while the store has it open, and never on the user's app database.
 */
private class JournalFixture(private val context: Context) {
    private val name = "launcher-test-claim-${UUID.randomUUID()}.db"
    private val storeClass = Class.forName("com.goldenageretro.persistence.DurableStore")
    private val generations = Class.forName("com.goldenageretro.persistence.DatabaseGenerations").getField("INSTANCE").get(null)!!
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
