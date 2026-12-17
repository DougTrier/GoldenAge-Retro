/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import androidx.core.database.sqlite.transaction
import kotlin.coroutines.resume
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal object HopSearch {
    const val PAGE = 40
    const val CREATE = "CREATE VIRTUAL TABLE music_fts USING fts4(title,artist,album,album_artist,tokenize=unicode61,prefix='2,3,4')"
    const val FILL = "INSERT INTO music_fts(docid,title,artist,album,album_artist) SELECT rowid,title,artist,album,album_artist FROM net_tracks"
    // SQLite REPLACE may silently remove the old row without running DELETE triggers.
    const val BEFORE = "CREATE TRIGGER music_replace BEFORE INSERT ON net_tracks BEGIN DELETE FROM music_fts WHERE docid=(SELECT rowid FROM net_tracks WHERE root_id=new.root_id AND canonical_key=new.canonical_key); END"
    const val INSERT = "CREATE TRIGGER music_insert AFTER INSERT ON net_tracks BEGIN INSERT INTO music_fts(docid,title,artist,album,album_artist) VALUES(new.rowid,new.title,new.artist,new.album,new.album_artist); END"
    const val UPDATE = "CREATE TRIGGER music_update AFTER UPDATE OF title,artist,album,album_artist ON net_tracks BEGIN UPDATE music_fts SET title=new.title,artist=new.artist,album=new.album,album_artist=new.album_artist WHERE docid=new.rowid; END"
    const val DELETE = "CREATE TRIGGER music_delete AFTER DELETE ON net_tracks BEGIN DELETE FROM music_fts WHERE docid=old.rowid; END"
    const val LOCAL = "SELECT docid FROM music_fts WHERE music_fts MATCH ? AND docid > ? ORDER BY docid LIMIT ?"
    const val NETWORK = "SELECT n.rowid AS hit_id,n.* FROM music_fts JOIN net_tracks n ON n.rowid=music_fts.docid WHERE music_fts MATCH ? AND music_fts.docid > ? AND n.root_id IN (@roots) AND NOT EXISTS (SELECT 1 FROM net_tracks b WHERE b.canonical_key=n.canonical_key AND b.root_id IN (@roots) AND (b.root_specificity>n.root_specificity OR (b.root_specificity=n.root_specificity AND b.root_id<n.root_id))) ORDER BY music_fts.docid LIMIT ?"

    private val word = Regex("[\\p{L}\\p{N}]+")
    fun expression(input: String): String = word.findAll(input.trim().take(128))
        .joinToString(" ") { "\"" + it.value + "*\"" }

    fun install(db: SQLiteDatabase) {
        for (statement in listOf(CREATE, FILL, BEFORE, INSERT, UPDATE, DELETE)) db.execSQL(statement)
    }

    // The local crate already owns these tracks. Keep only searchable fields and their
    // positions in a disposable index, never copy remote rows into application memory.
    suspend fun localIndex(db: SQLiteDatabase, tracks: List<HopTrack>) {
        db.execSQL(CREATE)
        if (tracks.isEmpty()) return
        db.transaction {
            db.compileStatement("INSERT INTO music_fts(docid,title,artist,album,album_artist) VALUES(?,?,?,?,?)").use { insert ->
                tracks.forEachIndexed { i, track ->
                    if (i % 64 == 0) currentCoroutineContext().ensureActive()
                    insert.bindLong(1, i.toLong() + 1)
                    insert.bindString(2, track.title)
                    insert.bindString(3, track.artist)
                    insert.bindString(4, track.album)
                    insert.bindString(5, track.albumArtist)
                    insert.executeInsert()
                }
            }
        }
    }

    data class Position(val local: Long = 0, val network: Long = 0)
    data class Page(val tracks: List<HopTrack>, val next: Position?)

    suspend fun page(
        db: SQLiteDatabase,
        local: List<HopTrack>,
        linked: Set<String>,
        manager: HopNetworkLibraryManager,
        match: String,
        after: Position,
    ): Page = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        val hits = ArrayList<HopTrack>(PAGE)
        var pos = after
        if (pos.local >= 0) {
            db.rawQuery(LOCAL, arrayOf(match, pos.local.toString(), (PAGE + 1).toString()), signal).use { cursor ->
                while (cursor.moveToNext()) {
                    if (hits.size == PAGE) {
                        continuation.resume(Page(hits, pos))
                        return@suspendCancellableCoroutine
                    }
                    val id = cursor.getLong(0)
                    hits.add(local[id.toInt() - 1])
                    pos = pos.copy(local = id)
                }
            }
            pos = pos.copy(local = -1)
        }
        while (true) {
            signal.throwIfCanceled()
            val rows = manager.musicMatches(match, pos.network, signal)
            for ((id, track) in rows) {
                if (track.uri.toString() !in linked) {
                    if (hits.size == PAGE) {
                        continuation.resume(Page(hits, pos))
                        return@suspendCancellableCoroutine
                    }
                    hits.add(track)
                }
                pos = pos.copy(network = id)
            }
            if (rows.size <= PAGE) break
        }
        continuation.resume(Page(hits, null))
    }
}
