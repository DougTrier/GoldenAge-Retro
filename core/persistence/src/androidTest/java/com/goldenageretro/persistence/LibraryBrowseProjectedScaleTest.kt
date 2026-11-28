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
import android.os.SystemClock
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Disposable query-only comparison of the exact joined aggregate against the maintained projection
 * at the same row counts and distribution as the existing choice-scale fixture.
 *
 * This measures the two count queries only. It is not a whole read transaction, a provider, UI or
 * release claim, and it does not qualify any requirement. Both paths are asserted to produce
 * identical totals at every scale before either is timed, so a faster wrong answer cannot pass.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseProjectedScaleTest {
    private val scope = LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE

    @Test fun projectedLookupReplacesTheWholeTableAggregateAtTenFiftyAndHundredThousand() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "browse-projected-scale-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            BundledSQLiteDriver().open(file.path).use { db ->
                schema(db)
                var inserted = 0
                for (target in listOf(10_000, 50_000, 100_000)) {
                    insert(db, inserted, target)
                    inserted = target
                    project(db, target)
                    val exactSql = LibraryBrowseFilteredCounts.sql(scope, null)
                    val exact = readExact(db, exactSql)
                    val projected = readProjected(db)
                    assertEquals("totals must agree at $target rows", exact, projected)
                    assertEquals(target.toLong(), exact[0])
                    report(db, file, target, "exact_aggregate", time { readExact(db, exactSql) })
                    report(db, file, target, "projected_lookup", time { readProjected(db) })
                    // The attribute scopes filter after the ordered index, so a sparse attribute
                    // over a large library could scan far to fill one page. Measure it rather than
                    // assume it is cheap.
                    for (scope in listOf(LibraryBrowseScope.LIBRARY_UNAVAILABLE,
                        LibraryBrowseScope.LIBRARY_UNRESOLVED, LibraryBrowseScope.LOCAL_HIDDEN)) {
                        val sql = pageSql(scope)
                        val rows = readPage(db, sql)
                        report(db, file, target, "page_${scope.name.lowercase()}_rows$rows",
                            time { readPage(db, sql) })
                    }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    /** The first visible page for a scope, in the shape the reader uses. */
    private fun pageSql(scope: LibraryBrowseScope) =
        "SELECT e.gameId FROM library_browse_entry e INDEXED BY " +
            "index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE e.browseId=? AND (" + LibraryBrowseFilteredCounts.predicate(scope) + ") " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 49"

    private fun readPage(db: SQLiteConnection, sql: String): Int = db.prepare(sql).use { statement ->
        statement.bindText(1, "b")
        var count = 0
        while (statement.step()) count++
        count
    }

    private fun time(action: () -> Unit): LongArray {
        action()
        return LongArray(21) {
            val start = SystemClock.elapsedRealtimeNanos()
            action()
            SystemClock.elapsedRealtimeNanos() - start
        }.sortedArray()
    }

    private fun report(db: SQLiteConnection, file: java.io.File, target: Int, label: String,
        nanos: LongArray) {
        val pages = singleLong(db, "PRAGMA page_count")
        val pageBytes = singleLong(db, "PRAGMA page_size")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nBROWSE_PROJECTED_QUERY_ONLY rows=$target " +
                "distribution=favorite2pct_hidden90pct query=$label samples=21 " +
                "p50Nanos=${nanos[10]} p95Nanos=${nanos[19]} p99Nanos=${nanos[20]} " +
                "maxNanos=${nanos[20]} mainBytes=${file.length()} pages=$pages pageBytes=$pageBytes\n")
        })
    }

    /** Selected totals only, in the shape the reader consumes, so both paths are comparable. */
    private fun readExact(db: SQLiteConnection, sql: String): List<Long> =
        db.prepare(sql).use { statement ->
            statement.bindText(1, "b")
            assertTrue(statement.step())
            listOf(statement.getLong(0), statement.getLong(1), statement.getLong(2),
                statement.getLong(3), statement.getLong(4), statement.getLong(5),
                statement.getLong(6))
        }

    private fun readProjected(db: SQLiteConnection): List<Long> = db.prepare(
        "SELECT sourceCount,sourceUnavailable,sourceUnclassified,favoriteCount,favoriteUnavailable," +
            "favoriteUnclassified,favoriteHiddenCount,favoriteHiddenUnavailable," +
            "favoriteHiddenUnclassified FROM library_browse_choice_count " +
            "WHERE browseId=? AND scopeKind=? AND scopeId=?").use { statement ->
        statement.bindText(1, "b"); statement.bindText(2, "all"); statement.bindText(3, "")
        assertTrue(statement.step())
        val v = (0..8).map(statement::getLong)
        listOf(v[0], v[1], v[2], v[3] - v[6], v[4] - v[7], v[5] - v[8], 0L)
    }

    /** Build the projection from the same rows, the way publication accumulates it. */
    private fun project(db: SQLiteConnection, target: Int) {
        execute(db, "DELETE FROM library_browse_choice_count")
        execute(db, "INSERT INTO library_browse_choice_count " +
            "SELECT 'b','all','',0,COUNT(*)," +
            "COALESCE(SUM(CASE WHEN e.unavailable=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN e.platformId IS NULL THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND e.unavailable=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND e.platformId IS NULL THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.hidden=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.hidden=1 AND e.unavailable=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.hidden=1 AND e.platformId IS NULL THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND s.hidden=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND s.hidden=1 AND e.unavailable=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND s.hidden=1 AND e.platformId IS NULL THEN 1 ELSE 0 END),0) " +
            "FROM library_browse_entry e LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "WHERE e.browseId='b'")
        assertEquals(target.toLong(), singleLong(db,
            "SELECT sourceCount FROM library_browse_choice_count WHERE scopeKind='all'"))
    }

    private fun schema(db: SQLiteConnection) {
        execute(db, "CREATE TABLE library_browse_entry (browseId TEXT NOT NULL,gameId TEXT NOT NULL,originBuildId TEXT NOT NULL,sourceGenerationId TEXT NOT NULL,sourceDocumentId TEXT NOT NULL,platformId TEXT,classification TEXT NOT NULL,unavailable INTEGER NOT NULL,displayTitle TEXT,titleOrigin TEXT NOT NULL,normalizedTitle TEXT,alphaGroup TEXT,unknownOrder INTEGER NOT NULL,sortKey BLOB,PRIMARY KEY(browseId,gameId))")
        execute(db, "CREATE INDEX index_library_browse_entry_browseId_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,unknownOrder,sortKey,gameId)")
        execute(db, "CREATE INDEX index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ON library_browse_entry(browseId,platformId,unknownOrder,sortKey,gameId,unavailable)")
        execute(db, "CREATE TABLE game_identity (gameId TEXT NOT NULL PRIMARY KEY,kind TEXT NOT NULL,canonicalGameId TEXT,linkRevision INTEGER NOT NULL,tombstoned INTEGER NOT NULL)")
        execute(db, "CREATE TABLE library_game_state (gameId TEXT NOT NULL PRIMARY KEY,favorite INTEGER,hidden INTEGER,identityLinkRevision INTEGER NOT NULL,favoriteRevision INTEGER NOT NULL,hiddenRevision INTEGER NOT NULL,stateRevision INTEGER NOT NULL)")
        execute(db, "CREATE TABLE library_browse_choice_count (browseId TEXT NOT NULL,scopeKind TEXT NOT NULL,scopeId TEXT NOT NULL,choiceEpoch INTEGER NOT NULL,sourceCount INTEGER NOT NULL,sourceUnavailable INTEGER NOT NULL,sourceUnclassified INTEGER NOT NULL,favoriteCount INTEGER NOT NULL,favoriteUnavailable INTEGER NOT NULL,favoriteUnclassified INTEGER NOT NULL,hiddenCount INTEGER NOT NULL,hiddenUnavailable INTEGER NOT NULL,hiddenUnclassified INTEGER NOT NULL,favoriteHiddenCount INTEGER NOT NULL,favoriteHiddenUnavailable INTEGER NOT NULL,favoriteHiddenUnclassified INTEGER NOT NULL,PRIMARY KEY(browseId,scopeKind,scopeId))")
    }

    private fun insert(db: SQLiteConnection, from: Int, to: Int) {
        execute(db, "BEGIN IMMEDIATE")
        try {
            db.prepare("INSERT INTO library_browse_entry VALUES ('b',?,'o','g','d',?,'classified',?,?,'source-label',?,?,0,?)").use { entry ->
                db.prepare("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)").use { identity ->
                    db.prepare("INSERT INTO library_game_state VALUES (?,?,?,1,?,1,1)").use { state ->
                        for (index in from until to) {
                            val id = id(index); val title = "Game-$id"
                            entry.bindText(1, id)
                            entry.bindText(2, if (index % 5 == 1) "snes" else "psx")
                            entry.bindLong(3, if (index % 17 == 0) 1 else 0)
                            entry.bindText(4, title); entry.bindText(5, title)
                            entry.bindText(6, if (index % 2 == 0) "E" else "F")
                            entry.bindBlob(7, key(index)); entry.step(); entry.reset()
                            identity.bindText(1, id); identity.step(); identity.reset()
                            state.bindText(1, id)
                            if (index % 100 == 0 || index % 100 == 3) state.bindLong(2, 1) else state.bindNull(2)
                            state.bindLong(3, if (index % 10 == 0) 0 else 1)
                            state.bindLong(4, if (index % 100 == 0 || index % 100 == 3) 1 else 0)
                            state.step(); state.reset()
                        }
                    }
                }
            }
            execute(db, "COMMIT")
        } catch (failure: Throwable) { execute(db, "ROLLBACK"); throw failure }
    }

    private fun execute(db: SQLiteConnection, sql: String) { db.prepare(sql).use { it.step() } }
    private fun singleLong(db: SQLiteConnection, sql: String) = db.prepare(sql).use {
        assertTrue(it.step()); it.getLong(0)
    }
    private fun id(value: Int) = "%036d".format(value)
    private fun key(value: Int) = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte())
}
