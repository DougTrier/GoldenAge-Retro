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
 * Disposable whole-read-transaction fixture in WAL mode: one deferred transaction performs the
 * count the reader consumes and the first visible page, the way a Library page read does.
 *
 * Measured warm, and again on a freshly reopened connection so SQLite's own page cache starts
 * empty. The operating system file cache is not dropped, so "reopen" is an empty-connection-cache
 * observation and not a device cold boot. This covers SQL cost only: no Room, session, provider,
 * UI or frame overhead is included, and nothing here qualifies a requirement.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseWholeReadScaleTest {
    private val scope = LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE
    private val pageSize = 49

    @Test fun wholeReadTransactionAtTenFiftyAndHundredThousandInWalMode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "browse-whole-read-scale-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            var inserted = 0
            for (target in listOf(10_000, 50_000, 100_000)) {
                BundledSQLiteDriver().open(file.path).use { db ->
                    if (inserted == 0) { execute(db, "PRAGMA journal_mode=WAL"); schema(db) }
                    insert(db, inserted, target)
                    inserted = target
                    project(db, target)
                    assertEquals("WAL expected", "wal", singleText(db, "PRAGMA journal_mode"))
                    val counts = wholeRead(db)
                    assertEquals(target.toLong(), counts.first)
                    assertEquals(pageSize, counts.second)
                    val warm = LongArray(21) {
                        val start = SystemClock.elapsedRealtimeNanos()
                        wholeRead(db)
                        SystemClock.elapsedRealtimeNanos() - start
                    }.sortedArray()
                    report(db, file, target, "whole_read_warm", warm)
                }
                // Each sample opens a new connection, so the connection page cache starts empty.
                val cold = LongArray(11) {
                    BundledSQLiteDriver().open(file.path).use { db ->
                        val start = SystemClock.elapsedRealtimeNanos()
                        wholeRead(db)
                        SystemClock.elapsedRealtimeNanos() - start
                    }
                }.sortedArray()
                BundledSQLiteDriver().open(file.path).use { db ->
                    report(db, file, target, "whole_read_reopened", cold)
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    /** One deferred transaction: the projected count the reader consumes, then the first page. */
    private fun wholeRead(db: SQLiteConnection): Pair<Long, Int> {
        execute(db, "BEGIN DEFERRED")
        try {
            val source = db.prepare(
                "SELECT sourceCount,favoriteCount,favoriteHiddenCount FROM library_browse_choice_count " +
                    "WHERE browseId=? AND scopeKind=? AND scopeId=?").use { statement ->
                statement.bindText(1, "b"); statement.bindText(2, "all"); statement.bindText(3, "")
                assertTrue(statement.step())
                statement.getLong(0)
            }
            val rows = db.prepare(
                "SELECT e.gameId,e.unavailable,e.platformId,s.favorite,s.hidden,i.kind " +
                    "FROM library_browse_entry e INDEXED BY " +
                    "index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
                    "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
                    "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
                    "WHERE e.browseId=? AND (${LibraryBrowseFilteredCounts.predicate(scope)}) " +
                    "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT $pageSize").use { statement ->
                statement.bindText(1, "b")
                var count = 0
                while (statement.step()) count++
                count
            }
            execute(db, "COMMIT")
            return source to rows
        } catch (failure: Throwable) { execute(db, "ROLLBACK"); throw failure }
    }

    private fun report(db: SQLiteConnection, file: java.io.File, target: Int, label: String,
        nanos: LongArray) {
        val pages = singleLong(db, "PRAGMA page_count")
        val pageBytes = singleLong(db, "PRAGMA page_size")
        val last = nanos.size - 1
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nBROWSE_WHOLE_READ_WAL rows=$target " +
                "distribution=favorite2pct_hidden90pct query=$label samples=${nanos.size} " +
                "p50Nanos=${nanos[nanos.size / 2]} p95Nanos=${nanos[(last * 95) / 100]} " +
                "p99Nanos=${nanos[last]} maxNanos=${nanos[last]} " +
                "mainBytes=${file.length()} pages=$pages pageBytes=$pageBytes\n")
        })
    }

    private fun project(db: SQLiteConnection, target: Int) {
        execute(db, "DELETE FROM library_browse_choice_count")
        execute(db, "INSERT INTO library_browse_choice_count " +
            "SELECT 'b','all','',0,COUNT(*)," +
            "COALESCE(SUM(CASE WHEN e.unavailable=1 THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN e.platformId IS NULL THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 THEN 1 ELSE 0 END),0),0,0," +
            "COALESCE(SUM(CASE WHEN s.hidden=1 THEN 1 ELSE 0 END),0),0,0," +
            "COALESCE(SUM(CASE WHEN s.favorite=1 AND s.hidden=1 THEN 1 ELSE 0 END),0),0,0 " +
            "FROM library_browse_entry e LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "WHERE e.browseId='b'")
        assertEquals(target.toLong(), singleLong(db,
            "SELECT sourceCount FROM library_browse_choice_count WHERE scopeKind='all'"))
    }

    private fun schema(db: SQLiteConnection) {
        execute(db, "CREATE TABLE library_browse_entry (browseId TEXT NOT NULL,gameId TEXT NOT NULL,originBuildId TEXT NOT NULL,sourceGenerationId TEXT NOT NULL,sourceDocumentId TEXT NOT NULL,platformId TEXT,classification TEXT NOT NULL,unavailable INTEGER NOT NULL,displayTitle TEXT,titleOrigin TEXT NOT NULL,normalizedTitle TEXT,alphaGroup TEXT,unknownOrder INTEGER NOT NULL,sortKey BLOB,PRIMARY KEY(browseId,gameId))")
        execute(db, "CREATE INDEX index_library_browse_entry_browseId_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,unknownOrder,sortKey,gameId)")
        execute(db, "CREATE TABLE game_identity (gameId TEXT NOT NULL PRIMARY KEY,kind TEXT NOT NULL,canonicalGameId TEXT,linkRevision INTEGER NOT NULL,tombstoned INTEGER NOT NULL)")
        execute(db, "CREATE TABLE library_game_state (gameId TEXT NOT NULL PRIMARY KEY,favorite INTEGER,hidden INTEGER,identityLinkRevision INTEGER NOT NULL,favoriteRevision INTEGER NOT NULL,hiddenRevision INTEGER NOT NULL,stateRevision INTEGER NOT NULL)")
        execute(db, "CREATE TABLE library_browse_choice_count (browseId TEXT NOT NULL,scopeKind TEXT NOT NULL,scopeId TEXT NOT NULL,choiceEpoch INTEGER NOT NULL,sourceCount INTEGER NOT NULL,sourceUnavailable INTEGER NOT NULL,sourceUnclassified INTEGER NOT NULL,favoriteCount INTEGER NOT NULL,favoriteUnavailable INTEGER NOT NULL,favoriteUnclassified INTEGER NOT NULL,hiddenCount INTEGER NOT NULL,hiddenUnavailable INTEGER NOT NULL,hiddenUnclassified INTEGER NOT NULL,favoriteHiddenCount INTEGER NOT NULL,favoriteHiddenUnavailable INTEGER NOT NULL,favoriteHiddenUnclassified INTEGER NOT NULL,PRIMARY KEY(browseId,scopeKind,scopeId))")
    }

    private fun insert(db: SQLiteConnection, from: Int, to: Int) {
        if (from >= to) return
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
                            state.bindLong(2, 1)
                            state.bindLong(3, if (index % 10 == 0) 1 else 0)
                            state.bindLong(4, 1)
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
    private fun singleText(db: SQLiteConnection, sql: String) = db.prepare(sql).use {
        assertTrue(it.step()); it.getText(0)
    }
    private fun id(value: Int) = "%036d".format(value)
    private fun key(value: Int) = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte())
}
