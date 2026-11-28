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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Independent reserved-name and historical-source oracles on the same SQLite driver as the store. */
@RunWith(AndroidJUnit4::class)
class LibraryPendingSources1202Test {
    @Test fun cachedPendingIdIsIncompleteBeforeAvailableOrAwayFallback() = runBlocking {
        withBulkLibrary(1) { library ->
            val launches = GameLaunches.forTesting(library.store)
            val games = library.games()
            val pending = games.single { it.title == "game.m3u" }.gameId.toString()
            val control = games.single { it.title == "extra-0.rom" }.gameId.toString()
            assertTrue(launches.source(pending) is LaunchSource.Ready)
            assertTrue(launches.source(control) is LaunchSource.Ready)
            library.store.assetTransaction {
                usePrepared("UPDATE scan_observation SET displayName='.pending-1-game.m3u' " +
                    "WHERE (generationId,documentId) IN (SELECT sourceGenerationId,sourceDocumentId " +
                    "FROM library_browse_entry WHERE browseId=(SELECT browseId FROM library_browse_head) " +
                    "AND gameId=?)") {
                    it.bindText(1, pending); it.step()
                }
                usePrepared("SELECT changes()") { assertTrue(it.step()); assertEquals(1L, it.getLong(0)) }
            }
            assertEquals(LaunchSource.Incomplete, launches.source(pending))
            assertTrue(launches.source(control) is LaunchSource.Ready)
            library.store.assetTransaction {
                usePrepared("UPDATE library_root SET availability='away'") { it.step() }
            }
            assertEquals(LaunchSource.Incomplete, launches.source(pending))
            assertTrue(launches.source(control) is LaunchSource.FolderAway)
        }
    }

    private fun withSources(test: (SQLiteConnection) -> Unit) = BundledSQLiteDriver().open(":memory:").use { db ->
        db.execSQL("CREATE TABLE scan_observation (generationId TEXT, documentId TEXT, displayName TEXT, " +
            "PRIMARY KEY(generationId,documentId))")
        test(db)
    }

    private fun put(db: SQLiteConnection, name: String?, generation: String = "old", document: String = "doc") {
        db.prepare("INSERT INTO scan_observation VALUES (?,?,?)").use { row ->
            row.bindText(1, generation); row.bindText(2, document)
            if (name == null) row.bindNull(3) else row.bindText(3, name)
            row.step()
        }
    }

    private fun pending(db: SQLiteConnection, generation: String, document: String, local: Boolean = false): Long {
        val predicate = if (local) LibraryPendingSources1202.localEntry else LibraryPendingSources1202.entry
        val alias = if (local) "le" else "e"
        return db.prepare("SELECT $predicate FROM (SELECT ? sourceGenerationId,? sourceDocumentId) $alias").use { row ->
            row.bindText(1, generation); row.bindText(2, document); row.step(); row.getLong(0)
        }
    }

    @Test fun reservedPendingNamesAreFencedFromTheirActualSource() = withSources { db ->
        val names = listOf(".pending-1-disc.cue", ".PENDING-007-X.BIN", ".PeNdInG-93-🎮.iso",
            ".pending-1-a\n", ".pending-1-\u0000", ".pending-2-a\u0000tail")
        for ((index, name) in names.withIndex()) {
            put(db, name, document = "$index")
            assertEquals(name, 1L, pending(db, "old", "$index"))
        }
    }

    @Test fun ordinaryLookalikesAndNullDoNotDisappear() = withSources { db ->
        val names = listOf(null, "disc.cue", ".hidden.cue", "x.pending-1-disc.cue", ".pending-disc.cue",
            ".pending--disc.cue", ".pending-7x-disc.cue", ".pending-١-disc.cue", ".pending-1-",
            ".pending-1-a/b", ".pending-1-a\u0000/b", ".pending-1", ".pending-\u00001-a.cue")
        for ((index, name) in names.withIndex()) {
            put(db, name, document = "$index")
            assertEquals(name, 0L, pending(db, "old", "$index"))
        }
    }

    @Test fun anotherGenerationOrDocumentCannotFenceTheCurrentLocalSource() = withSources { db ->
        put(db, ".pending-1-disc.cue")
        put(db, "disc.cue", generation = "current")
        put(db, "track.bin", document = "other")
        assertEquals(1L, pending(db, "old", "doc"))
        assertEquals(0L, pending(db, "current", "doc", local = true))
        assertEquals(0L, pending(db, "old", "other"))
        assertEquals(0L, pending(db, "absent", "doc"))
    }

    @Test fun onlyTheCurrentHeadsPendingGameIsExcludedWithoutRewritingRows() = withSources { db ->
        db.execSQL("CREATE TABLE library_browse_head (browseId TEXT)")
        db.execSQL("CREATE TABLE library_browse_entry (browseId TEXT, gameId TEXT, sourceGenerationId TEXT, " +
            "sourceDocumentId TEXT, unknownOrder INTEGER, sortKey BLOB)")
        db.execSQL("CREATE INDEX index_library_browse_entry_browseId_unknownOrder_sortKey_gameId " +
            "ON library_browse_entry(browseId,unknownOrder,sortKey,gameId)")
        put(db, ".pending-1-disc.cue"); put(db, "track.bin", document = "other")
        db.execSQL("INSERT INTO library_browse_head VALUES ('shown')")
        db.execSQL("INSERT INTO library_browse_entry VALUES ('shown','pending','old','doc',0,X'00')")
        db.execSQL("INSERT INTO library_browse_entry VALUES ('shown','control','old','other',0,X'00')")
        db.execSQL("INSERT INTO library_browse_entry VALUES ('obsolete','obsolete','old','doc',0,X'00')")
        db.prepare(LibraryPendingSources1202.games).use { row ->
            assertEquals(true, row.step()); assertEquals("pending", row.getText(0)); assertEquals(false, row.step())
        }
        db.prepare("SELECT count(*) FROM library_browse_entry").use { row ->
            row.step(); assertEquals(3L, row.getLong(0))
        }
        db.prepare("EXPLAIN QUERY PLAN ${LibraryPendingSources1202.games}").use { row ->
            val plan = buildList { while (row.step()) add(row.getText(3)) }
            verifyIndexedPlan(plan)
        }
    }

    /** The pinned engine may label a transformed join `po EXISTS`; it must still probe the same stored key. */
    private fun verifyIndexedPlan(plan: List<String>) {
        Log.i("PendingSources1202Plan", plan.joinToString(" | "))
        assertEquals("Current-head entry index: $plan", true, plan.any {
            it.startsWith("SEARCH e USING INDEX index_library_browse_entry_") && "browseId=?" in it })
        assertEquals("Exact stored observation key: $plan", true, plan.any {
            it.startsWith("SEARCH po ") && "USING INDEX sqlite_autoindex_scan_observation_1 " in it &&
                "generationId=? AND documentId=?" in it })
        assertEquals("No all-entry or observation scan: $plan", false, plan.any {
            it == "SCAN e" || it.startsWith("SCAN e ") || it == "SCAN po" || it.startsWith("SCAN po ") })
    }

    @Test fun neitherPendingSideCanAuthorizeAnAliasCopy() = withSources { db ->
        val pairs = listOf(Triple("track.bin", "disc.cue", 1L), Triple(null, "disc.cue", 1L),
            Triple(".pending-1-track.bin", "disc.cue", 0L), Triple("track.bin", ".PENDING-9-disc.cue", 0L))
        for ((copy, kept, expected) in pairs) {
            val sql = "SELECT ${LibraryPendingSources1202.publishedAliasSources} " +
                "FROM (SELECT ? displayName) ao CROSS JOIN (SELECT ? displayName) ko"
            db.prepare(sql).use { row ->
                if (copy == null) row.bindNull(1) else row.bindText(1, copy)
                row.bindText(2, kept); row.step(); assertEquals(expected, row.getLong(0))
            }
        }
    }
}
