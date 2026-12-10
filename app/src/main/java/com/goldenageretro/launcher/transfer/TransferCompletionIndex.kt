/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.goldenageretro.persistence.DescriptorMembers

/** Derived lookup and durable completion work; the byte journal remains the item authority. */
internal class TransferCompletionIndex1200(private val database: TransferIntentDatabase1200,
    private val canPrepare: (Long) -> Boolean) {
    private val sql get() = database.sql

    fun restore(items: Collection<TransferItem>, activity: () -> Unit) = database.transaction {
        intentRequires1200(canPrepare(items.size.toLong() * ROW_BYTES), FolderRefusal1200.NoRoom)
        items.forEach { item ->
            activity()
            if (item.folderId != null) {
                bind(item)
                if (item.state == ItemState.Verified && DescriptorMembers.handles(item.path)) enqueue(item.id)
            }
        }
    }

    fun bind(item: TransferItem) {
        val folder = item.folderId ?: return
        intentRequires1200(canPrepare(ROW_BYTES), FolderRefusal1200.NoRoom)
        sql.delete("receiving_item", "folder=? AND path=? AND id<>?", arrayOf(folder, item.path, item.id))
        sql.insertWithOnConflict("receiving_item", null, ContentValues().apply {
            put("id", item.id); put("folder", folder); put("path", item.path)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        check(item(folder, item.path) == item.id)
        sql.update("receiving_item", ContentValues().apply {
            put("published", if (item.state == ItemState.Published) 1 else 0)
        }, "id=?", arrayOf(item.id))
    }

    fun references(item: TransferItem, paths: List<String>) = database.transaction {
        intentRequires1200(paths.size in 1..MAX_REFERENCES, FolderRefusal1200.InvalidIntent)
        val bytes = paths.sumOf { it.length.toLong() * 3 + ROW_BYTES } + ROW_BYTES
        intentRequires1200(canPrepare(bytes), FolderRefusal1200.NoRoom)
        bind(item)
        sql.delete("receiving_reference", "descriptor=?", arrayOf(item.id))
        paths.forEach { path ->
            sql.insertOrThrow("receiving_reference", null, ContentValues().apply {
                put("folder", item.folderId); put("descriptor", item.id); put("member", path)
            })
        }
        enqueue(item.id)
    }

    fun item(folder: String, path: String): String? =
        sql.rawQuery("SELECT id FROM receiving_item WHERE folder=? AND path=?", arrayOf(folder, path)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun enqueue(id: String) {
        intentRequires1200(canPrepare(ROW_BYTES), FolderRefusal1200.NoRoom)
        sql.insertWithOnConflict("receiving_work", null, ContentValues().apply { put("id", id) },
            SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun next(): String? = sql.rawQuery("SELECT id FROM receiving_work ORDER BY ordinal LIMIT 1", null).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    /** Publication and its dependent work survive independently of the network reply. */
    fun finish(id: String, published: TransferItem?) = database.transaction {
        if (published?.folderId != null) {
            val count = TransferIntentDatabase1200.number(sql,
                "SELECT COUNT(*) FROM receiving_reference WHERE folder=? AND member=?",
                arrayOf(published.folderId, published.path))
            intentRequires1200(canPrepare(count * ROW_BYTES), FolderRefusal1200.NoRoom)
            sql.update("receiving_item", ContentValues().apply { put("published", 1) }, "id=?", arrayOf(id))
            sql.execSQL("""INSERT OR IGNORE INTO receiving_work(id)
                SELECT r.descriptor FROM receiving_reference r JOIN receiving_item i ON i.id=r.descriptor
                WHERE r.folder=? AND r.member=? AND i.published=0""".trimIndent(),
                arrayOf(published.folderId, published.path))
        }
        sql.delete("receiving_work", "id=?", arrayOf(id))
    }

    companion object {
        private const val ROW_BYTES = 512L
        private const val MAX_REFERENCES = 64
        val SCHEMA = listOf(
            """CREATE TABLE receiving_item(id TEXT PRIMARY KEY,
                folder TEXT NOT NULL REFERENCES receiving_folder(id), path TEXT NOT NULL,
                published INTEGER NOT NULL DEFAULT 0,
                UNIQUE(folder, path))""".trimIndent(),
            """CREATE TABLE receiving_reference(folder TEXT NOT NULL REFERENCES receiving_folder(id),
                descriptor TEXT NOT NULL REFERENCES receiving_item(id) ON DELETE CASCADE,
                member TEXT NOT NULL, PRIMARY KEY(descriptor, member))""".trimIndent(),
            "CREATE INDEX receiving_reference_member ON receiving_reference(folder, member, descriptor)",
            """CREATE TABLE receiving_work(ordinal INTEGER PRIMARY KEY AUTOINCREMENT,
                id TEXT UNIQUE NOT NULL REFERENCES receiving_item(id) ON DELETE CASCADE)""".trimIndent(),
        )
    }
}
