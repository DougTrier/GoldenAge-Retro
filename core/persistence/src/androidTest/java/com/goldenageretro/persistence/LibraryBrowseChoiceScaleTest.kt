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
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable query-only fixture: exact aggregate SQL, joined title/letter shapes, no provider/UI claim. */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseChoiceScaleTest {
    private data class Case(val label: String, val sql: String, val index: String,
        val expectedRows: Int, val bind: (SQLiteStatement) -> Unit,
        val verify: (SQLiteStatement) -> Unit = {})

    @Test fun sparseFavoritesAndHeavyHiddenAtTenFiftyAndHundredThousand() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="browse-choice-scale-${UUID.randomUUID()}.db"
        val file=context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            BundledSQLiteDriver().open(file.path).use { db ->
                schema(db)
                var inserted=0
                for(target in listOf(10_000,50_000,100_000)) {
                    insert(db,inserted,target)
                    inserted=target
                    for(case in cases(target)) {
                        val plan=db.prepare("EXPLAIN QUERY PLAN ${case.sql}").use { statement ->
                            case.bind(statement)
                            buildList { while(statement.step()) add(statement.getText(3)) }.joinToString(" ")
                        }
                        assertTrue("${case.label}: $plan",plan.contains(case.index))
                        assertFalse("${case.label}: $plan",plan.contains("TEMP B-TREE"))
                        query(db,case)
                        val nanos=LongArray(21) {
                            val start=SystemClock.elapsedRealtimeNanos()
                            query(db,case)
                            SystemClock.elapsedRealtimeNanos()-start
                        }.sorted()
                        val pages=singleLong(db,"PRAGMA page_count")
                        val pageBytes=singleLong(db,"PRAGMA page_size")
                        InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply {
                            putString("stream","\nBROWSE_CHOICE_QUERY_ONLY rows=$target distribution=favorite2pct_hidden90pct " +
                                "query=${case.label} samples=21 p50Nanos=${nanos[10]} p95Nanos=${nanos[19]} " +
                                "p99Nanos=${nanos[20]} maxNanos=${nanos[20]} " +
                                "mainBytes=${file.length()} pages=$pages pageBytes=$pageBytes\n")
                        })
                    }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun schema(db: SQLiteConnection) {
        execute(db,"CREATE TABLE library_browse_entry (browseId TEXT NOT NULL,gameId TEXT NOT NULL,originBuildId TEXT NOT NULL,sourceGenerationId TEXT NOT NULL,sourceDocumentId TEXT NOT NULL,platformId TEXT,classification TEXT NOT NULL,unavailable INTEGER NOT NULL,displayTitle TEXT,titleOrigin TEXT NOT NULL,normalizedTitle TEXT,alphaGroup TEXT,unknownOrder INTEGER NOT NULL,sortKey BLOB,PRIMARY KEY(browseId,gameId))")
        execute(db,"CREATE INDEX index_library_browse_entry_browseId_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,unknownOrder,sortKey,gameId)")
        execute(db,"CREATE INDEX index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ON library_browse_entry(browseId,platformId,unknownOrder,sortKey,gameId,unavailable)")
        execute(db,"CREATE INDEX index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,alphaGroup,unknownOrder,sortKey,gameId)")
        execute(db,"CREATE TABLE game_identity (gameId TEXT NOT NULL PRIMARY KEY,kind TEXT NOT NULL,canonicalGameId TEXT,linkRevision INTEGER NOT NULL,tombstoned INTEGER NOT NULL)")
        execute(db,"CREATE TABLE library_game_state (gameId TEXT NOT NULL PRIMARY KEY,favorite INTEGER,hidden INTEGER,identityLinkRevision INTEGER NOT NULL,favoriteRevision INTEGER NOT NULL,hiddenRevision INTEGER NOT NULL,stateRevision INTEGER NOT NULL)")
    }

    private fun insert(db: SQLiteConnection, from: Int, to: Int) {
        execute(db,"BEGIN IMMEDIATE")
        try {
            db.prepare("INSERT INTO library_browse_entry VALUES ('b',?,'o','g','d',?,'classified',?,?,'source-label',?,?,0,?)").use { entry ->
                db.prepare("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)").use { identity ->
                    db.prepare("INSERT INTO library_game_state VALUES (?,?,?,1,?,1,1)").use { state ->
                        for(index in from until to) {
                            val id=id(index); val title="Game-$id"
                            entry.bindText(1,id)
                            entry.bindText(2,if(index%5==1) "snes" else "psx")
                            entry.bindLong(3,if(index%17==0) 1 else 0)
                            entry.bindText(4,title); entry.bindText(5,title)
                            entry.bindText(6,if(index%2==0) "E" else "F")
                            entry.bindBlob(7,key(index)); entry.step(); entry.reset()
                            identity.bindText(1,id); identity.step(); identity.reset()
                            state.bindText(1,id)
                            if(index%100==0 || index%100==3) state.bindLong(2,1) else state.bindNull(2)
                            state.bindLong(3,if(index%10==0) 0 else 1)
                            state.bindLong(4,if(index%100==0 || index%100==3) 1 else 0)
                            state.step(); state.reset()
                        }
                    }
                }
            }
            execute(db,"COMMIT")
        } catch(failure: Throwable) { execute(db,"ROLLBACK"); throw failure }
    }

    private fun cases(target: Int): List<Case> {
        val scope=LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE
        val allIndex="index_library_browse_entry_browseId_unknownOrder_sortKey_gameId"
        val platformIndex="index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable"
        val letterIndex="index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId"
        val predicate=LibraryBrowseFilteredCounts.predicate(scope)
        val countAll=Case("count_all",LibraryBrowseFilteredCounts.sql(scope,null),allIndex,1,
            { it.bindText(1,"b") },{
                assertEquals(target.toLong(),it.getLong(0))
                assertEquals(target/100L,it.getLong(3))
                assertEquals(0L,it.getLong(6))
            })
        val countPlatform=Case("count_psx",LibraryBrowseFilteredCounts.sql(scope,"psx"),platformIndex,1,
            { it.bindText(1,"b"); it.bindText(2,"psx") },
            {
                assertEquals(target*4/5L,it.getLong(0))
                assertEquals(target/100L,it.getLong(3))
                assertEquals(0L,it.getLong(6))
            })
        val join="LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId "
        val select="SELECT e.gameId,e.unavailable,e.platformId,s.favorite,s.hidden,i.kind "
        val firstSql=select+"FROM library_browse_entry e INDEXED BY $allIndex $join"+
            "WHERE e.browseId=? AND ($predicate) ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 49"
        val deepSql=select+"FROM library_browse_entry e INDEXED BY $allIndex $join"+
            "WHERE e.browseId=? AND ($predicate) AND (e.unknownOrder,e.sortKey,e.gameId)>(0,?,?) " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 49"
        val letterSql=select+"FROM library_browse_entry e INDEXED BY $letterIndex $join"+
            "WHERE e.browseId=? AND e.alphaGroup=? AND ($predicate) " +
            "ORDER BY e.unknownOrder,e.sortKey,e.gameId LIMIT 1"
        val validChoice: (SQLiteStatement) -> Unit = {
            assertEquals(1L,it.getLong(3)); assertEquals(0L,it.getLong(4))
        }
        val first=Case("first_favorite_visible",firstSql,allIndex,49,{ it.bindText(1,"b") },validChoice)
        val after=target/3
        val deep=Case("deep_favorite_visible",deepSql,allIndex,49,
            { it.bindText(1,"b"); it.bindBlob(2,key(after)); it.bindText(3,id(after)) },validChoice)
        val letterPresent=Case("letter_E_present",letterSql,letterIndex,1,
            { it.bindText(1,"b"); it.bindText(2,"E") },validChoice)
        val letterAbsent=Case("letter_F_filtered_out",letterSql,letterIndex,0,
            { it.bindText(1,"b"); it.bindText(2,"F") })
        return listOf(countAll,countPlatform,first,deep,letterPresent,letterAbsent)
    }

    private fun query(db: SQLiteConnection, case: Case) {
        db.prepare(case.sql).use { statement ->
            case.bind(statement)
            var count=0
            while(statement.step()) {
                case.verify(statement)
                count++
            }
            assertEquals(case.label,case.expectedRows,count)
        }
    }

    private fun execute(db: SQLiteConnection,sql: String) { db.prepare(sql).use { it.step() } }
    private fun singleLong(db: SQLiteConnection,sql: String) = db.prepare(sql).use {
        assertTrue(it.step()); it.getLong(0)
    }
    private fun id(value: Int)="%036d".format(value)
    private fun key(value: Int) = byteArrayOf((value ushr 24).toByte(),(value ushr 16).toByte(),
        (value ushr 8).toByte(),value.toByte())
}
