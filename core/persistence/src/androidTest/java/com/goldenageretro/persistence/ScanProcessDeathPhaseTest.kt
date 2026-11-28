/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T08 real process death (baseline 513). Root runs [killTheScanAtTheSelectedCut] with instrumentation
 * arguments `imp0606Phase=kill`, `imp0606Cut=<cut>` and `imp0606Session=<uuid>`: it publishes a library of real files,
 * adds files, starts a second scan and ends its own process with [Process.killProcess] at the cut, after writing an
 * fsynced marker (the instrumentation run then reports a crash, which is the expected outcome of that phase). Root then
 * runs [verifyAfterTheKill] with `imp0606Phase=verify` and the same cut and session in a new process: every published
 * head is the old whole library or the complete new one, counts agree with rows, the source files are byte-identical to
 * the marker's digest, and the user's Continue publishes every game exactly once. An aggregate class run skips both
 * phases by assumption and is never process-death evidence; [everyCutIsReachedByAScanOfTheSameLibrary] runs always and
 * proves each cut is still on the scan's path, so a phase run can never pass by missing its cut.
 */
@RunWith(AndroidJUnit4::class)
class ScanProcessDeathPhaseTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()

    /** Three folders of eight games, published first; then 140 more, enough for more than one preparation batch. */
    private fun library(f: OwnedFolderScanFixture) {
        for (folder in listOf("A", "B", "C")) repeat(8) { f.cartridge("System $folder/Game $folder$it.gbc", "$folder$it") }
    }
    private fun addition(f: OwnedFolderScanFixture) = repeat(ADDED) { f.cartridge("System D/New ${it.toString().padStart(3, '0')}.gbc", "NEW$it") }

    /**
     * The controller for one cut: the shipped stages, with [at] called at the cut point. Cuts inside a transaction
     * (preparation item, projection entry, projection head switch) leave uncommitted work; the others fall between
     * committed steps (walk listing, after a committed preparation batch, after the projection commit before the first
     * browse page).
     */
    private suspend fun controller(f: OwnedFolderScanFixture, cut: String, at: () -> Unit): LibraryScanController {
        val items = AtomicInteger(); val committed = AtomicBoolean()
        val unifiedCut = cut == UNIFIED_BEFORE || cut == UNIFIED_AFTER
        if (cut == WALK) f.beforeQuery = { directory, _ -> if (directory.endsWith("/System D")) at() }
        val preparation: suspend () -> LibraryPreparationWork = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(f.store, inline = true, checkpoint = { _, label ->
                when (cut) {
                    PREPARATION_ITEM -> if (label == "item" && items.incrementAndGet() == 2) at()
                    PREPARATION_COMMITTED -> if (committed.get()) at() else if (label == "commit") committed.set(true)
                }
            }), { SourceObservationDiscovery.forStore(f.store) }, OwnedFolderScanFixture.SINGLE)
        }
        val publication: suspend () -> LibraryPublicationWork = {
            LibraryPublicationCoordinator.forTesting(LibraryProjectionProgress.forTesting(f.store, checkpoint = { _, label ->
                if ((cut == PROJECTION_ENTRY && label == "entry") || (cut == PROJECTION_HEAD && label == "head")) at()
            }), { LibraryPublishedReader.forStore(f.store) },
                { locale -> LibraryBrowseProgress.forTesting(f.store, locale) { page -> if (cut == BROWSE_PAGE && page == 0) at() } },
                { locale -> LibraryBrowseReader.forStore(f.store, locale) },
                unifiedWriterFactory = if (unifiedCut) ({ locale ->
                    UnifiedLibraryPublicationProgress.forStore(f.store, locale) { page ->
                        val finalPage = (24 + ADDED - 1) / UnifiedLibrarySourceQueries.PAGE_SIZE
                        if (cut == UNIFIED_BEFORE && page == finalPage) at()
                    }
                }) else null,
                unifiedReaderFactory = if (unifiedCut) ({ locale ->
                    // The caller opens the reader only after a successful durable head commit.
                    if (cut == UNIFIED_AFTER) at()
                    UnifiedLibraryBrowseReader.forStore(f.store, locale)
                }) else null)
        }
        return f.controller(preparation = preparation, publication = publication)
    }

    /** INV-08 (T08): each cut is reached by the second scan of this library, so a kill run cannot miss its cut. */
    @Test fun everyCutIsReachedByAScanOfTheSameLibrary() = runBlocking {
        for (cut in CUTS) withOwnedFolderScanFixture { f ->
            library(f); f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            addition(f)
            val reached = AtomicBoolean()
            val status = controller(f, cut) { reached.set(true) }.scanGames()
            assertTrue("cut $cut is on the scan's path (the scan returned $status)", reached.get())
            assertTrue("[$cut] without a kill the scan finishes: $status", OwnedFolderScanFixture.claimsComplete(status))
        }
    }

    /** INV-08, INV-01 (T08, T01): kill phase. Ends this process at the selected cut; never returns normally. */
    @Test fun killTheScanAtTheSelectedCut() { runBlocking { kill() } }

    private suspend fun kill(): Nothing {
        assumeTrue("Root selects imp0606Phase=kill for its joined run", arguments.getString(PHASE) == "kill")
        val session = session(); val cut = cut()
        val marker = marker(session); val name = storeName(session)
        check(!marker.exists() && !DatabaseGenerations.directory(context, name).exists()) { "this session already ran" }
        val store = DurableStore.open(context, name)
        val f = OwnedFolderScanFixture(context, store, folder(session), name)
        try {
            check(f.directory.list().isNullOrEmpty()) { "this session's folder already holds files" }
            library(f); f.register()
            val first = f.scan()
            check(OwnedFolderScanFixture.claimsComplete(first)) { "the first library did not publish: $first" }
            val ids = f.projectedGameIds()
            addition(f)
            val evidence = JSONObject().put("format", 1).put("session", session.toString()).put("cut", cut)
                .put("pid", Process.myPid()).put("ids", JSONArray(ids)).put("projection", f.projectionHead())
                .put("browse", f.browseHead()).put("source", OwnedFolderScanFixture.digest(f.snapshot())).put("reached", false)
            save(marker, evidence)
            val status = controller(f, cut) {
                save(marker, evidence.put("reached", true))
                trace("CUT_REACHED session=$session cut=$cut pid=${Process.myPid()}")
                Process.killProcess(Process.myPid())
                // The signal is asynchronous: wait for it here rather than unwinding into the cleanup below.
                Thread.sleep(KILL_WAIT)
                error("Process.killProcess returned")
            }.scanGames()
            error("cut $cut was not reached; the scan returned $status")
        } catch (failure: Throwable) {
            // Only a failure before the kill reaches here: leave nothing behind for a rerun.
            try { f.delete() } finally { store.close(); deleteTestDatabase(context, name); marker.delete() }
            throw failure
        }
    }

    /**
     * INV-08, INV-02, INV-03, INV-01 (T08, T02, T03, T01): verify phase in a new process. Heads are whole (old or complete
     * new), counts agree with rows, the source is unchanged, and Continue publishes every game exactly once.
     */
    @Test fun verifyAfterTheKill() = runBlocking {
        assumeTrue("Root selects imp0606Phase=verify for its joined run", arguments.getString(PHASE) == "verify")
        val session = session(); val cut = cut()
        val marker = marker(session); val name = storeName(session)
        check(marker.isFile && marker.length() in 1..MAX_MARKER_BYTES) { "no kill marker for this session" }
        val evidence = JSONObject(marker.readText(Charsets.UTF_8))
        check(evidence.getInt("format") == 1 && evidence.getString("session") == session.toString() && evidence.getString("cut") == cut)
        check(evidence.getBoolean("reached")) { "the kill phase never reached its cut" }
        assertNotEquals("verification runs in a new process", Process.myPid(), evidence.getInt("pid"))
        val before = (0 until evidence.getJSONArray("ids").length()).map { evidence.getJSONArray("ids").getString(it) }
        val store = DurableStore.open(context, name)
        val f = OwnedFolderScanFixture(context, store, folder(session), name)
        try {
            assertEquals("the kill changed no source file", evidence.getString("source"), OwnedFolderScanFixture.digest(f.snapshot()))
            val complete = before.size + ADDED
            val projected = f.projectedGameIds()
            assertEquals("no game is multiplied [$cut]", projected.size, projected.distinct().size)
            assertTrue("the projection head is the old library or the complete new one [$cut]: ${projected.size}",
                projected == before || (projected.size == complete && projected.containsAll(before)))
            val shown = f.browseCards().map { it.gameId.toString() }.sorted()
            assertTrue("the shown library is the old library or the complete new one [$cut]: ${shown.size}",
                shown == before || (shown.size == complete && shown.containsAll(before)))
            assertTrue("shown counts agree with shown rows [$cut]", f.countsAgree())
            if (cut == UNIFIED_BEFORE || cut == UNIFIED_AFTER) {
                val unified = unifiedIds(store)
                assertEquals(unified.distinct().size, unified.size)
                if (cut == UNIFIED_BEFORE) assertEquals(before, unified)
                else {
                    assertEquals(complete, unified.size)
                    assertTrue(unified.containsAll(before))
                }
            }

            // As the app does after a restart: read the recovery state, then the user's Continue.
            assertNotEquals(LibraryScanStatus.Failed, f.controller().recover())
            // A folder read cut by the death is queued again after its retry delay (1 s, doubling to at most 30 s), so a
            // Continue before then waits for it; the user's next Continue publishes (root, API 37, 2026-10-10: the walk cut).
            // One controller, as the app keeps one per process. Each Continue is waited for at most 60 s, apart from this
            // test, so a Continue that never answers fails here instead of holding the run (INV-433: on API 37 the second
            // Continue after a death at the walk cut never answered).
            val scans = f.controller()
            val apart = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            suspend fun continued(): LibraryScanStatus {
                val call = apart.async { scans.scanGames(false) }
                return kotlinx.coroutines.withTimeoutOrNull(60_000) { call.await() }
                    ?: throw AssertionError("Continue after the kill never answered within 60 s [$cut] (INV-433)")
            }
            var status = continued()
            val until = SystemClock.elapsedRealtime() + 120_000
            while (status == LibraryScanStatus.WaitingForProvider && SystemClock.elapsedRealtime() < until) {
                android.util.Log.i("IMP0606_DEATH", "continue [$cut] -> $status")
                SystemClock.sleep(2_000)
                status = continued()
            }
            android.util.Log.i("IMP0606_DEATH", "continue [$cut] ended -> $status")
            assertTrue("Continue after the kill publishes the whole library [$cut]: $status", OwnedFolderScanFixture.claimsComplete(status))
            assertEquals(complete.toLong(), (status as LibraryScanStatus.Published).gameCount)
            val after = f.projectedGameIds()
            assertEquals("every game once [$cut]", complete, after.distinct().size)
            assertEquals(complete, after.size)
            assertTrue("no published game was lost [$cut]", after.containsAll(before))
            assertEquals(after, f.browseCards().map { it.gameId.toString() }.sorted())
            if (cut == UNIFIED_BEFORE || cut == UNIFIED_AFTER) assertEquals(after, unifiedIds(store))
            assertTrue(f.countsAgree())
            assertEquals("Continue changed no source file", evidence.getString("source"), OwnedFolderScanFixture.digest(f.snapshot()))
            trace("VERIFIED session=$session cut=$cut oldPid=${evidence.getInt("pid")} newPid=${Process.myPid()} games=$complete")
        } finally {
            try { f.delete() } finally { store.close(); deleteTestDatabase(context, name); marker.delete() }
        }
    }

    private suspend fun unifiedIds(store: DurableStore): List<String> = store.assetTransaction {
        usePrepared("SELECT e.gameId FROM unified_library_head h JOIN unified_library_entry e " +
            "ON e.indexId=h.indexId WHERE h.scopeKind='unified_library' ORDER BY e.gameId") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
    }

    private fun session(): UUID {
        val text = requireNotNull(arguments.getString(SESSION)) { "imp0606Session is required" }
        return UUID.fromString(text).also { check(it.toString() == text) }
    }
    private fun cut(): String = requireNotNull(arguments.getString(CUT)).also { check(it in CUTS) { "unknown cut $it" } }
    private fun storeName(session: UUID) = "persistence-test-imp0606-death-$session.db"
    private fun folder(session: UUID) = "imp0606-death-$session"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "imp0606-death-$session.json")

    private fun save(file: File, value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= MAX_MARKER_BYTES)
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }

    /** One line in the raw instrumentation output Root joins; logcat alone is not evidence. */
    private fun trace(line: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", "IMP0606_DEATH $line\n") })

    private companion object {
        const val PHASE = "imp0606Phase"
        const val CUT = "imp0606Cut"
        const val SESSION = "imp0606Session"
        const val ADDED = 140
        const val MAX_MARKER_BYTES = 64 * 1024L
        const val KILL_WAIT = 30_000L
        const val WALK = "walk"
        const val PREPARATION_ITEM = "preparationItem"
        const val PREPARATION_COMMITTED = "preparationCommitted"
        const val PROJECTION_ENTRY = "projectionEntry"
        const val PROJECTION_HEAD = "projectionHead"
        const val BROWSE_PAGE = "browsePage"
        const val UNIFIED_BEFORE = "unifiedBeforeActivation"
        const val UNIFIED_AFTER = "unifiedAfterActivation"
        val CUTS = listOf(WALK, PREPARATION_ITEM, PREPARATION_COMMITTED, PROJECTION_ENTRY, PROJECTION_HEAD, BROWSE_PAGE,
            UNIFIED_BEFORE, UNIFIED_AFTER)
    }
}
