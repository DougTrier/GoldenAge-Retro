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
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

internal class TransferIntentRefused1200(val refusal: FolderRefusal1200) : RuntimeException()

internal fun intentRequires1200(condition: Boolean, refusal: FolderRefusal1200 = FolderRefusal1200.InvalidIntent) {
    if (!condition) throw TransferIntentRefused1200(refusal)
}

internal fun intentSource1200(cursor: Cursor): TransferSource1200 =
    TransferSource1200(cursor.getString(0), cursor.getLong(1), cursor.getLong(2),
        cursor.getString(SOURCE_SHA_COLUMN1200))

internal fun intentValues1200(source: TransferSource1200): ContentValues = ContentValues().apply {
    put("path", source.path)
    put("folded", TransferManifest1200.nameKey(source.path))
    put("sort_key", source.path.toByteArray(Charsets.UTF_16BE))
    put("bytes", source.size)
    put("modified", source.modified)
    put("sha", source.sha256)
}

/** Bounded declaration pages only. No page creates media or publishes a file. Caller owns the receiving writer. */
internal class TransferIntentPreparation1200(private val database: TransferIntentDatabase1200,
    private val canPrepare: (Long) -> Boolean) {
    private val sql get() = database.sql

    fun stage(owner: String, nonce: String, expected: Int, offset: Int,
        input: List<TransferSource1200>, activity: () -> Unit): Int {
        intentRequires1200(KEY.matches(owner) && KEY.matches(nonce))
        intentRequires1200(expected in 1..TransferStore.MAX_ITEMS && input.size in 1..PAGE_ROWS)
        intentRequires1200(offset >= 0 && offset <= expected - input.size)
        val (page, refusal) = TransferManifest1200.validate(input)
        val valid = page ?: throw TransferIntentRefused1200(checkNotNull(refusal))
        return database.transaction {
            draft(owner, nonce, expected, offset)
            val seen = count(nonce)
            val duplicate = duplicate(nonce, offset, valid)
            if (!duplicate) {
                intentRequires1200(seen == offset)
                intentRequires1200(totalRows() + valid.files.size <= TransferStore.MAX_ITEMS,
                    FolderRefusal1200.TooMany)
                intentRequires1200(canPrepare(estimatedIntentWrite1200(valid.files)), FolderRefusal1200.NoRoom)
                valid.files.forEach { source -> insert(nonce, source); activity() }
                val values = ContentValues().apply {
                    put("nonce", nonce); put("start", offset)
                    put("count", valid.files.size); put("fingerprint", valid.id)
                }
                sql.insertOrThrow("intent_page", null, values)
            }
            count(nonce)
        }
    }

    fun ready(owner: String, nonce: String): String {
        intentRequires1200(KEY.matches(owner) && KEY.matches(nonce))
        val expected = sql.rawQuery("SELECT expected FROM intent_draft WHERE nonce=? AND owner=?",
            arrayOf(nonce, owner)).use { cursor ->
            intentRequires1200(cursor.moveToFirst())
            cursor.getInt(0)
        }
        intentRequires1200(count(nonce) == expected)
        val hash = TransferIntentHash1200()
        sql.rawQuery("SELECT path, bytes, modified,sha FROM intent_source WHERE nonce=? ORDER BY sort_key",
            arrayOf(nonce)).use { cursor -> while (cursor.moveToNext()) hash.add(intentSource1200(cursor)) }
        return hash.finish()
    }

    fun abandon(owner: String, nonce: String) {
        intentRequires1200(KEY.matches(owner) && KEY.matches(nonce))
        database.transaction { sql.delete("intent_draft", "owner=? AND nonce=?", arrayOf(owner, nonce)) }
    }

    fun estimatedSeal(nonce: String): Long = MIN_METADATA_BYTES + METADATA_WRITE_FACTOR *
        TransferIntentDatabase1200.number(sql,
        """SELECT COALESCE(SUM(length(CAST(path AS BLOB))+length(CAST(folded AS BLOB))+
            length(sort_key)+length(sha)+640), 0) FROM intent_source WHERE nonce=?""".trimIndent(), arrayOf(nonce))

    fun clearObsoleteOwners(owner: String) {
        intentRequires1200(KEY.matches(owner))
        database.transaction { sql.delete("intent_draft", "owner<>?", arrayOf(owner)) }
    }

    private fun draft(owner: String, nonce: String, expected: Int, offset: Int) {
        sql.rawQuery("SELECT owner,expected FROM intent_draft WHERE nonce=?", arrayOf(nonce)).use { cursor ->
            if (cursor.moveToFirst()) {
                intentRequires1200(cursor.getString(0) == owner && cursor.getInt(1) == expected)
            } else {
                intentRequires1200(offset == 0)
                val values = ContentValues().apply {
                    put("nonce", nonce); put("owner", owner); put("expected", expected)
                }
                sql.insertOrThrow("intent_draft", null, values)
            }
        }
    }

    private fun duplicate(nonce: String, offset: Int, page: TransferManifest1200): Boolean =
        sql.rawQuery("SELECT count,fingerprint FROM intent_page WHERE nonce=? AND start=?",
            arrayOf(nonce, offset.toString())).use { cursor ->
            val found = cursor.moveToFirst()
            if (found) intentRequires1200(cursor.getInt(0) == page.files.size && cursor.getString(1) == page.id)
            found
        }

    private fun insert(nonce: String, source: TransferSource1200) {
        val folded = TransferManifest1200.nameKey(source.path)
        val prefixes = ArrayList<String>().apply {
            add(folded)
            folded.indices.filter { folded[it] == '/' }.forEach { add(folded.substring(0, it)) }
        }
        val slots = prefixes.joinToString(",") { "?" }
        val parent = exists("SELECT 1 FROM intent_source WHERE nonce=? AND folded IN($slots) LIMIT 1",
            arrayOf(nonce, *prefixes.toTypedArray()))
        val child = exists("SELECT 1 FROM intent_source WHERE nonce=? AND folded>=? AND folded<? LIMIT 1",
            arrayOf(nonce, "$folded/", "${folded}0"))
        intentRequires1200(!parent && !child, FolderRefusal1200.NameConflict)
        sql.insertOrThrow("intent_source", null, intentValues1200(source).apply { put("nonce", nonce) })
    }

    private fun exists(query: String, args: Array<String>): Boolean =
        sql.rawQuery(query, args).use { it.moveToFirst() }

    private fun count(nonce: String): Int = TransferIntentDatabase1200.number(sql,
        "SELECT COUNT(*) FROM intent_source WHERE nonce=?", arrayOf(nonce)).toInt()

    private fun totalRows(): Long = TransferIntentDatabase1200.number(sql, "SELECT COUNT(*) FROM intent_source")

    companion object {
        const val MIN_METADATA_BYTES = 1_048_576L
        const val METADATA_WRITE_FACTOR = 4L
        const val PAGE_ROWS = 2_000
        const val PAGE_BODY_BYTES = 256 * 1024
        private val KEY = Regex("[0-9a-f]{32}")
    }
}

private const val SOURCE_SHA_COLUMN1200 = 3
private const val METADATA_ROW_ALLOWANCE1200 = 640L

private fun estimatedIntentWrite1200(files: List<TransferSource1200>): Long =
    TransferIntentPreparation1200.MIN_METADATA_BYTES + files.sumOf { source ->
        val path = source.path
        val pathBytes = path.toByteArray(Charsets.UTF_8).size.toLong()
        val foldedBytes = TransferManifest1200.nameKey(path).toByteArray(Charsets.UTF_8).size
        val rowBytes = pathBytes + foldedBytes + path.length * 2L + METADATA_ROW_ALLOWANCE1200
        rowBytes * TransferIntentPreparation1200.METADATA_WRITE_FACTOR
    }
