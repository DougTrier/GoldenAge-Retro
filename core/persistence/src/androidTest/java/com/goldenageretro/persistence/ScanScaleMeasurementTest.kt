/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T09/T128 query and storage evidence (baseline 513): a generated library of real sparse cartridge files is
 * scanned through the production scan path and the owned-folder provider, then measured. Scale comes from
 * instrumentation arguments so Root can run 10k/50k/100k on a device: `imp0606Games` (default 2,000),
 * `imp0606PerFolder` (default 500, kept inside the provider's per-listing bound) and `imp0606Depth` (default 12, one
 * game at the bottom of a nested chain). Every measurement is printed as one `IMP0606_MEASURE` line in the raw
 * instrumentation output; the assertions are the correctness half (exact counts, bounded pages, each game once,
 * counts agreeing with rows, one listing per folder, one read per new file, indexed lookups, no heap exhaustion).
 */
@RunWith(AndroidJUnit4::class)
class ScanScaleMeasurementTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private fun argument(name: String, default: Int, range: IntRange): Int {
        val value = arguments.getString(name)?.toIntOrNull() ?: default
        require(value in range) { "$name=$value is outside $range" }
        return value
    }

    private fun report(key: String, value: Any) {
        val line = "IMP0606_MEASURE $key=$value"
        Log.i("GoldenageScan", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", line + "\n") })
    }

    private val peakHeap = AtomicLong(); private val peakNative = AtomicLong()
    private fun sample() {
        val runtime = Runtime.getRuntime()
        peakHeap.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory()) { a, b -> maxOf(a, b) }
        peakNative.accumulateAndGet(Debug.getNativeHeapAllocatedSize()) { a, b -> maxOf(a, b) }
    }

    /**
     * INV-09, INV-128, INV-03, INV-01 (T09, T128): a generated library scans to exactly its games, pages in bounded pages
     * holding each game once, keeps counts equal to rows, lists each folder once and reads each new file once, rescans
     * unchanged without reading a file, uses indexed lookups, stays far from heap exhaustion, and changes no source file.
     */
    @Test fun aGeneratedLibraryScansToExactBoundedAndIndexedResults() = runBlocking {
        val games = argument("imp0606Games", 2_000, 1..200_000)
        val perFolder = argument("imp0606PerFolder", 500, 1..20_000)
        val depth = argument("imp0606Depth", 12, 0..64)
        // Timing, not a correctness switch: the runner's per-game cross-check doubles the published reads measured here.
        val checking = LibraryProjectionSelections.crossCheck
        LibraryProjectionSelections.crossCheck = false
        try { withOwnedFolderScanFixture { f -> measure(f, games, perFolder, depth) } }
        finally { LibraryProjectionSelections.crossCheck = checking }
    }

    private suspend fun measure(f: OwnedFolderScanFixture, games: Int, perFolder: Int, depth: Int) {
        var started = SystemClock.elapsedRealtime()
        val folders = (games + perFolder - 1) / perFolder
        repeat(games) { index ->
            val set = (index / perFolder).toString().padStart(4, '0')
            f.cartridge("Set $set/Game ${index.toString().padStart(6, '0')}.gbc", "G$index")
        }
        val deep = if (depth > 0) (1..depth).joinToString("/", prefix = "Deep/") { "d$it" } + "/Deep.gbc" else "Deep/Deep.gbc"
        f.cartridge(deep, "DEEP")
        val total = games + 1
        val directories = 1 + folders + 1 + depth
        report("games", total); report("folders", directories); report("perFolder", perFolder); report("depth", depth)
        report("generateMs", SystemClock.elapsedRealtime() - started)
        f.register()
        val sourceBefore = f.snapshot(hashEvery = maxOf(1, total / 500))

        f.beforeQuery = { _, _ -> sample() }
        val sampled: suspend () -> LibraryPreparationWork = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(f.store, inline = true, checkpoint = { _, label ->
                if (label == "commit") sample()
            }), { SourceObservationDiscovery.forStore(f.store) }, OwnedFolderScanFixture.SINGLE)
        }
        val publication: suspend () -> LibraryPublicationWork = {
            LibraryPublicationCoordinator.forTesting(LibraryProjectionProgress.forTesting(f.store, checkpoint = { _, label ->
                if (label == "commit") sample()
            }), { LibraryPublishedReader.forStore(f.store) }, { locale -> LibraryBrowseProgress.forTesting(f.store, locale) { sample() } },
                { LibraryBrowseReader.forStore(f.store, it) })
        }
        Runtime.getRuntime().gc()
        sample()
        report("heapBaselineBytes", peakHeap.get())
        started = SystemClock.elapsedRealtime()
        val first = f.controller(preparation = sampled, publication = publication).scanGames()
        report("firstScanMs", SystemClock.elapsedRealtime() - started)
        report("firstScanStatus", first)
        report("childQueries", f.childQueries.get()); report("fileOpens", f.opens.get())
        report("peakHeapBytes", peakHeap.get()); report("peakNativeBytes", peakNative.get())
        report("maxHeapBytes", Runtime.getRuntime().maxMemory())
        assertTrue("the generated library publishes complete: $first", OwnedFolderScanFixture.claimsComplete(first))
        assertEquals("every generated game, no more", total.toLong(), (first as LibraryScanStatus.Published).gameCount)
        assertEquals("each folder is listed once on a healthy provider", directories, f.childQueries.get())
        assertEquals("each new file's header is read once", total, f.opens.get())
        assertTrue("the scan stays far from heap exhaustion: ${peakHeap.get()} of ${Runtime.getRuntime().maxMemory()}",
            peakHeap.get() < Runtime.getRuntime().maxMemory() / 4 * 3)

        val ids = f.projectedGameIds()
        assertEquals(total, ids.size); assertEquals("no game is multiplied", total, ids.distinct().size)
        started = SystemClock.elapsedRealtime()
        val pageTimes = pageTimes(f, total)
        report("browsePages", pageTimes.size); report("browseReadMs", SystemClock.elapsedRealtime() - started)
        val sorted = pageTimes.sorted()
        report("pageMaxMs", sorted.last()); report("pageP95Ms", sorted[(sorted.size - 1) * 95 / 100])
        assertTrue("counts agree with rows at scale", f.countsAgree())

        val queries = f.childQueries.get(); val opens = f.opens.get()
        started = SystemClock.elapsedRealtime()
        val again = f.scan()
        report("unchangedRescanMs", SystemClock.elapsedRealtime() - started)
        assertTrue("an unchanged rescan is confirmed without rebuilding: $again", again is LibraryScanStatus.UpToDate)
        assertEquals("an unchanged rescan reads no file", opens, f.opens.get())
        assertEquals("and lists each folder once", directories, f.childQueries.get() - queries)

        storage(f, total)
        plans(f)
        started = SystemClock.elapsedRealtime()
        assertEquals("no source file changed", sourceBefore, f.snapshot(hashEvery = maxOf(1, total / 500)))
        report("sourceCompareMs", SystemClock.elapsedRealtime() - started)
    }

    /** Reads every browse page, timing each; each page is bounded and the pages hold each game exactly once. */
    private suspend fun pageTimes(f: OwnedFolderScanFixture, total: Int): List<Long> {
        val reader = LibraryBrowseReader.forStore(f.store, "en-US")
        try {
            val times = ArrayList<Long>()
            var started = SystemClock.elapsedRealtime()
            val first = reader.begin()
            var page = first as? LibraryBrowseRead.Page ?: error("no published browse page: $first")
            times += SystemClock.elapsedRealtime() - started
            assertEquals(total.toLong(), page.snapshot.visibleCount)
            val seen = HashSet<String>()
            while (true) {
                assertTrue("a page stays bounded: ${page.cards.size}", page.cards.size <= PAGE_BOUND)
                for (card in page.cards) assertTrue("a game appears on two pages", seen.add(card.gameId.toString()))
                val token = page.nextToken ?: break
                started = SystemClock.elapsedRealtime()
                val next = reader.next(token)
                page = next as? LibraryBrowseRead.Page ?: error("a later page did not read: $next")
                times += SystemClock.elapsedRealtime() - started
            }
            assertEquals("the pages hold every game", total, seen.size)
            return times
        } finally { reader.close() }
    }

    /** Database pages, free pages and file sizes after the scan, per game, for the storage budget. */
    private suspend fun storage(f: OwnedFolderScanFixture, total: Int) {
        val pragmas = f.store.assetTransaction {
            listOf("page_count", "page_size", "freelist_count").associateWith { pragma ->
                usePrepared("PRAGMA $pragma") { check(it.step()); it.getLong(0) }
            }
        }
        val bytes = pragmas.getValue("page_count") * pragmas.getValue("page_size")
        report("dbPages", pragmas.getValue("page_count")); report("dbFreePages", pragmas.getValue("freelist_count"))
        report("dbBytes", bytes); report("dbBytesPerGame", bytes / total)
        val name = f.storeName
        if (name != null) {
            val active = DatabaseGenerations.activeFile(f.context, name)
            report("dbFileBytes", active.length()); report("walBytes", File(active.path + "-wal").length())
        }
    }

    /** The production lookups a large library leans on must search an index, never scan the table. */
    private suspend fun plans(f: OwnedFolderScanFixture) {
        val queries = mapOf(
            "launchSource" to "SELECT sourceGenerationId, sourceDocumentId, platformId, displayTitle FROM library_browse_entry WHERE browseId=? AND gameId=?",
            "fastPathCount" to "SELECT count(*) FROM scan_observation WHERE generationId=?",
            "projectionByDisposition" to "SELECT gameId FROM library_projection_entry WHERE buildId=? AND disposition=?",
        )
        f.store.assetTransaction {
            for ((key, sql) in queries) {
                val plan = usePrepared("EXPLAIN QUERY PLAN $sql") { buildList { while (it.step()) add(it.getText(3)) } }
                report("plan.$key", plan.joinToString(" | "))
                assertTrue("$key must search an index: $plan", plan.isNotEmpty() && plan.all { it.startsWith("SEARCH") || "USING" in it })
            }
        }
    }

    private companion object { const val PAGE_BOUND = 50 }
}
