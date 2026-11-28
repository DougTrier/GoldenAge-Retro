/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Profiling probe (IMP-06.09, baseline 48): what one checked read costs on a device, split into statement preparation
 * and execution, so publication work is aimed at the real cost rather than a guess.
 */
@RunWith(AndroidJUnit4::class)
class QueryCostProbeTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    @Test fun probe() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = ByteArray(32 * 1024)
            f.flatFiles = (0 until 200).associate { "Game $it.gbc" to bytes }
            f.roots(1)
            val result = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue("$result", result is LibraryScanStatus.Published)
            f.store.assetTransaction {
                val build = usePrepared("SELECT buildId FROM library_projection_head") { check(it.step()); it.getText(0) }
                val games = usePrepared("SELECT gameId FROM library_projection_entry WHERE buildId=?") {
                    it.bindText(1, build); buildList { while (it.step()) add(it.getText(0)) }
                }
                val rounds = 1000
                fun ms(start: Long) = (System.nanoTime() - start) / 1_000_000
                // Warm up the JIT and caches so the first measured variant is not charged for them.
                repeat(rounds) { LibraryProjectionQueries.entry(this, build, games[it % games.size]) }
                var start = System.nanoTime()
                repeat(rounds) { LibraryProjectionQueries.entry(this, build, games[it % games.size]) }
                val checked = ms(start)
                start = System.nanoTime()
                repeat(rounds) { i ->
                    usePrepared("SELECT * FROM library_projection_entry WHERE buildId=? AND gameId=?") {
                        it.bindText(1, build); it.bindText(2, games[i % games.size]); it.step()
                    }
                }
                val plain = ms(start)
                start = System.nanoTime()
                repeat(rounds) { usePrepared("SELECT * FROM library_projection_entry WHERE buildId=? AND gameId=?") { } }
                val prepareOnly = ms(start)
                start = System.nanoTime()
                usePrepared("SELECT * FROM library_projection_entry WHERE buildId=? AND gameId=?") { st ->
                    repeat(rounds) { i -> st.reset(); st.clearBindings(); st.bindText(1, build); st.bindText(2, games[i % games.size]); st.step() }
                }
                val reused = ms(start)
                start = System.nanoTime()
                repeat(rounds) { i ->
                    usePrepared("SELECT * FROM library_projection_entry WHERE buildId=? AND gameId=?") {
                        it.bindText(1, build); it.bindText(2, games[i % games.size]); it.step()
                        for (c in 0 until 13) if (!it.isNull(c)) it.getText(c)
                    }
                }
                val plainRead13 = ms(start)
                val projection = listOf("buildId","gameId","rootId","documentId","generationId","candidateGameId","disposition","classification",
                    "platformId","mappingId","mappingRevision","unavailable","reason").joinToString(",") {
                    "CASE WHEN typeof($it) IN ('text','integer') AND length(CAST($it AS BLOB))<=16384 THEN $it ELSE NULL END,typeof($it)" }
                start = System.nanoTime()
                repeat(rounds) { i ->
                    usePrepared("SELECT $projection FROM library_projection_entry WHERE buildId=? AND gameId=? LIMIT 2") {
                        it.bindText(1, build); it.bindText(2, games[i % games.size]); it.step()
                        for (c in 0 until 26) if (!it.isNull(c)) it.getText(c)
                    }
                }
                val checkedSqlRead26 = ms(start)
                start = System.nanoTime()
                repeat(rounds) { i ->
                    usePrepared("SELECT $projection FROM library_projection_entry WHERE buildId=? AND gameId=? LIMIT 2") {
                        it.bindText(1, build); it.bindText(2, games[i % games.size]); it.step()
                    }
                }
                val checkedSqlNoRead = ms(start)
                val columns = listOf("buildId","gameId","rootId","documentId","generationId").map { ObservedOutcomeRows.text(it, 36) } +
                    listOf(ObservedOutcomeRows.text("candidateGameId", 36, nullable = true), ObservedOutcomeRows.text("disposition", 32),
                        ObservedOutcomeRows.text("classification", 64), ObservedOutcomeRows.text("platformId", 256, nullable = true),
                        ObservedOutcomeRows.text("mappingId", 36, nullable = true), ObservedOutcomeRows.number("mappingRevision", nullable = true),
                        ObservedOutcomeRows.number("unavailable"), ObservedOutcomeRows.text("reason", 64, nullable = true))
                start = System.nanoTime()
                repeat(rounds) { i ->
                    ObservedOutcomeRows(this, kotlinx.coroutines.currentCoroutineContext()).read("library_projection_entry", columns,
                        "buildId=? AND gameId=?", listOf(build, games[i % games.size]), 1)
                }
                val observedRaw = ms(start)
                start = System.nanoTime()
                var sink = 0
                repeat(rounds) {
                    sink += columns.joinToString(",") { column ->
                        val type = if (column.textLimit == null) "integer" else "text"
                        val size = column.textLimit?.let { " AND length(CAST(${column.name} AS BLOB))<=${it * 4}" }.orEmpty()
                        "CASE WHEN typeof(${column.name})='$type'$size THEN ${column.name} ELSE NULL END,typeof(${column.name})"
                    }.length
                }
                val buildString = ms(start)
                start = System.nanoTime()
                repeat(rounds) { LibraryProjectionQueries.entry(this, build, games[it % games.size]) }
                val checkedAgain = ms(start)
                Log.i("GoldenageScan", "query-cost checkedAgain=${checkedAgain}ms observedRaw=${observedRaw}ms buildProjectionString=${buildString}ms sink=$sink")
                Log.i("GoldenageScan", "query-cost rounds=$rounds checked=${checked}ms plain=${plain}ms prepareOnly=${prepareOnly}ms " +
                    "reusedStatement=${reused}ms plainRead13=${plainRead13}ms checkedSqlRead26=${checkedSqlRead26}ms checkedSqlNoRead=${checkedSqlNoRead}ms")
            }
        }
    }
}
