/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Add all, its bulk Favorite run and its Undo over a whole large library, measured (IMP-07.06; IMPLEMENTATION-BASELINE-266
 * "100k targets must remain representable" and "Release qualification and performance limits remain unproven until their
 * planned tests run"; RESOURCE-EFFICIENCY "deadline/WAL/100k limits remain unmeasured"; written by baseline 512). The
 * library is the existing qualified large library (baseline 197/206: two real scans, then synthetic amplification
 * through the store's own writer), published by the normal unified publisher as baseline 442 does. Correctness is
 * asserted before any number is reported; the numbers are observations of one run, never a threshold or a pass. The
 * small control runs by default; the 100,000-game measurement runs only when the root asks for it.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkScaleMeasurementTest {
    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    /** INV-09, INV-46, INV-118: at 240 synthetic and 15 real games the measured path seals every game, adds each once and takes each back. */
    @Test fun smallControlSealsAddsAndTakesBackEveryGame() = runBlocking { measure(CONTROL, control = true) }

    /** INV-09, INV-46, INV-118: the planned 100,000-game device measurement; it runs only when the root passes bulk512Scale=100000. */
    @Test fun hundredThousandGamesCaptureRunAndUndoMeasurement() = runBlocking {
        assumeTrue("Root explicitly selects bulk512Scale=100000",
            InstrumentationRegistry.getArguments().getString("bulk512Scale") == HUNDRED_THOUSAND.toString())
        measure(HUNDRED_THOUSAND, control = false)
    }

    /** The highest Java heap in use while it runs, sampled every [SAMPLE_MILLIS] and once more when stopped. */
    private class HeapPeak(scope: CoroutineScope) {
        @Volatile private var peak = 0L
        private val sampler = scope.launch(Dispatchers.Default) { while (isActive) { sample(); delay(SAMPLE_MILLIS) } }

        private fun sample() {
            val runtime = Runtime.getRuntime()
            peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
        }

        suspend fun stop(): Long {
            sampler.cancelAndJoin()
            sample()
            return peak
        }
    }

    /** Runs one stage and reports its wall time, the store writes it began and the memory it peaked at. */
    private suspend fun <T> stage(scale: Int, name: String, action: suspend () -> T): T = coroutineScope {
        val heap = HeapPeak(this)
        val writes = AtomicInteger()
        TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.BeforeBegin) writes.incrementAndGet() }
        val started = SystemClock.elapsedRealtimeNanos()
        val result = try { action() } finally { TransactionProbe.onStep = { _, _ -> } }
        val elapsed = SystemClock.elapsedRealtimeNanos() - started
        bulk512Emit("scale=$scale stage=$name elapsedNanos=$elapsed storeWrites=${writes.get()} " +
            "javaHeapPeakBytes=${heap.stop()} nativeHeapAllocatedBytes=${Debug.getNativeHeapAllocatedSize()} pss=UNKNOWN")
        result
    }

    private suspend fun measure(scale: Int, control: Boolean) = withLargeLibraryOwners(scale) { library, _ ->
        val store = library.store
        genre442Publish(library)
        val report = LargeLibraryReport(library)
        report.environment("bulk512_prepared")
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title)
        val context = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
        val catalog = library.catalog()
        val shown = try { catalog.platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, null) } finally { catalog.close() }
        assertTrue("prerequisite: the whole library's platforms read: $shown", shown is LibraryPlatformRead.Ready)
        val displayed = shown as LibraryPlatformRead.Ready
        val games = library.shape.head.toLong()
        assertEquals("prerequisite: S synthetic and the 15 real games are shown", games, displayed.summary.visibleCount)

        // Add all, through the public capture with its existing 60 s deadline.
        val command = LibraryCaptureCommand(UUID.randomUUID(), store.librarySelections().read(context), query,
            LibraryCaptureMode.AllMatches, displayed, games)
        val captures = store.libraryBulkCapture()
        val first = stage(scale, "capture") { captures.capture(command) }
        // Only an actual Unknown permits one read-only resolution, of the identical command (baseline 478's rule).
        val result = if (first is LibraryCaptureResult.Unknown) captures.resolve(command) else first
        bulk512Emit("scale=$scale stage=capture_outcome first=${bulk512Describe(first)} final=${bulk512Describe(result)}")
        val sealed = (result as? LibraryCaptureResult.Recorded)?.snapshot?.takeIf { it.state == LibraryCaptureState.Ready }
        if (control) assertTrue("the control seals every game: ${bulk512Describe(result)}", sealed != null)
        if (sealed == null) {
            report.environment("bulk512_capture_not_ready")
            return@withLargeLibraryOwners
        }
        assertEquals("every shown game is a sealed target", games, sealed.capturedCount)

        val favorites = store.libraryFavorites()
        val started = favorites.start(LibraryFavoriteStart(UUID.randomUUID(), sealed.generation, sealed.epoch, sealed))
        assertTrue("$started", started is LibraryFavoriteResult.Recorded)
        val job = (started as LibraryFavoriteResult.Recorded).snapshot
        val ran = stage(scale, "resume") {
            favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume))
        }
        assertTrue("$ran", ran is LibraryFavoriteResult.Recorded)
        val added = (ran as LibraryFavoriteResult.Recorded).snapshot
        assertEquals(LibraryFavoriteState.Complete, added.state)
        val c = added.counts
        assertEquals("every sealed target processed once", games, c.processed)
        assertEquals("every outcome counted once", c.processed, c.added + c.alreadyFavorite + c.missing + c.conflict)
        if (control) assertEquals("the control adds every game", games, c.added)
        bulk512Emit("scale=$scale stage=resume_outcome added=${c.added} alreadyFavorite=${c.alreadyFavorite} " +
            "missing=${c.missing} conflict=${c.conflict}")
        report.environment("bulk512_after_resume")

        val reverted = stage(scale, "undo") {
            favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), added, LibraryFavoriteAction.Undo))
        }
        assertTrue("$reverted", reverted is LibraryFavoriteResult.Recorded)
        val back = (reverted as LibraryFavoriteResult.Recorded).snapshot
        val u = back.counts
        assertEquals("every addition visited once", c.added, u.undoProcessed)
        assertEquals("every Undo outcome counted once", u.undoProcessed, u.undone + u.undoMissing + u.undoConflict)
        if (control) {
            assertEquals(LibraryFavoriteState.Undone, back.state)
            assertEquals("the control takes every game back", games, u.undone)
            assertEquals(0L, library.f.count("library_game_state", "favorite=1"))
        }
        bulk512Emit("scale=$scale stage=undo_outcome state=${back.state} undone=${u.undone} " +
            "undoMissing=${u.undoMissing} undoConflict=${u.undoConflict}")
        report.environment("bulk512_after_undo")
    }

    private companion object {
        const val CONTROL = 240
        const val HUNDRED_THOUSAND = 100_000
        const val SAMPLE_MILLIS = 50L
    }
}
