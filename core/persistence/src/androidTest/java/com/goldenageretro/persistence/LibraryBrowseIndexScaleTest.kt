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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Query-only, disposable file fixture. It does not qualify scanning, UI latency or source durability. */
@RunWith(AndroidJUnit4::class)
class LibraryBrowseIndexScaleTest {
    @Test fun skewedPlatformTitleAndLetterQueriesAtTenFiftyAndHundredThousand() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="browse-index-scale-${java.util.UUID.randomUUID()}.db"
        val file=context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            BundledSQLiteDriver().open(file.path).use { db ->
                execute(db,"CREATE TABLE library_browse_entry (browseId TEXT NOT NULL,gameId TEXT NOT NULL,originBuildId TEXT NOT NULL,sourceGenerationId TEXT NOT NULL,sourceDocumentId TEXT NOT NULL,platformId TEXT,classification TEXT NOT NULL,unavailable INTEGER NOT NULL,displayTitle TEXT,titleOrigin TEXT NOT NULL,normalizedTitle TEXT,alphaGroup TEXT,unknownOrder INTEGER NOT NULL,sortKey BLOB,PRIMARY KEY(browseId,gameId))")
                execute(db,"CREATE INDEX index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ON library_browse_entry(browseId,platformId,unknownOrder,sortKey,gameId,unavailable)")
                execute(db,"CREATE INDEX index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,platformId,alphaGroup,unknownOrder,sortKey,gameId)")
                var inserted=0
                for(target in listOf(10_000,50_000,100_000)) {
                    execute(db,"BEGIN IMMEDIATE")
                    try {
                        db.prepare("INSERT INTO library_browse_entry VALUES ('b',?,'o','g','d',?,'classified',?,?,'source-label',?,?,0,?)").use { row ->
                            for(index in inserted until target) {
                                val id="%012d".format(index)
                                val title="Game-$id"
                                val group=if(index%2==0) "E" else "F"
                                row.bindText(1,id)
                                row.bindText(2,if(index%5==0) "snes" else "psx")
                                row.bindLong(3,if(index%17==0) 1 else 0)
                                row.bindText(4,title); row.bindText(5,title); row.bindText(6,group)
                                row.bindBlob(7,key(index))
                                row.step(); row.reset()
                            }
                        }
                        execute(db,"COMMIT")
                    } catch(failure: Throwable) { execute(db,"ROLLBACK"); throw failure }
                    inserted=target
                    val first=titleSql("")
                    val deep=titleSql(" AND (unknownOrder,sortKey,gameId)>(0,?,?)")
                    val letter="SELECT unknownOrder,sortKey,gameId FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId WHERE browseId=? AND platformId=? AND alphaGroup=? ORDER BY unknownOrder,sortKey,gameId LIMIT 1"
                    for((label,sql) in listOf("first" to first,"deep" to deep,"letter" to letter)) {
                        val index=if(label=="letter") "index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId"
                            else "index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable"
                        val plan=db.prepare("EXPLAIN QUERY PLAN $sql").use { statement ->
                            bind(statement,label,target)
                            buildList { while(statement.step()) add(statement.getText(3)) }.joinToString(" ")
                        }
                        assertTrue(plan,plan.contains(index)); assertFalse(plan,plan.contains("TEMP B-TREE"))
                        query(db,sql,label,target)
                        val nanos=LongArray(31) {
                            val start=SystemClock.elapsedRealtimeNanos()
                            query(db,sql,label,target)
                            SystemClock.elapsedRealtimeNanos()-start
                        }.sorted()
                        val pages=db.prepare("PRAGMA page_count").use { it.step(); it.getLong(0) }
                        val size=db.prepare("PRAGMA page_size").use { it.step(); it.getLong(0) }
                        InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply {
                            putString("stream","\nBROWSE_QUERY_ONLY rows=$target scope=psx query=$label p50Nanos=${nanos[15]} p95Nanos=${nanos[29]} mainBytes=${file.length()} pages=$pages pageBytes=$size\n")
                        })
                    }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun titleSql(condition: String) =
        "SELECT gameId,originBuildId,sourceGenerationId,sourceDocumentId,platformId,classification,unavailable,displayTitle,titleOrigin,normalizedTitle,alphaGroup,unknownOrder,sortKey FROM library_browse_entry INDEXED BY index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable WHERE browseId=? AND platformId=?$condition ORDER BY unknownOrder,sortKey,gameId LIMIT 49"

    private fun execute(db: SQLiteConnection,sql: String) { db.prepare(sql).use { it.step() } }

    private fun bind(statement: androidx.sqlite.SQLiteStatement,label: String,target: Int) {
        statement.bindText(1,"b"); statement.bindText(2,"psx")
        if(label=="deep") {
            val after=target*3/5
            statement.bindBlob(3,key(after)); statement.bindText(4,"%012d".format(after))
        } else if(label=="letter") statement.bindText(3,"F")
    }

    private fun query(db: SQLiteConnection,sql: String,label: String,target: Int) {
        db.prepare(sql).use { statement ->
            bind(statement,label,target)
            var count=0
            while(statement.step()) {
                if(label!="letter") {
                    assertEquals("psx",statement.getText(4))
                    statement.getBlob(12)
                }
                count++
            }
            assertEquals(if(label=="letter") 1 else 49,count)
        }
    }

    private fun key(value: Int) = byteArrayOf((value ushr 24).toByte(),(value ushr 16).toByte(),
        (value ushr 8).toByte(),value.toByte())
}
