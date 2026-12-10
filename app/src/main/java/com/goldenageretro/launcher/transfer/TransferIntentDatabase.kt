/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import java.io.Closeable
import java.io.File
import java.util.Locale

/** Separate receiving metadata only. A failed open never deletes, resets or substitutes an empty history. */
internal class TransferIntentDatabase1200(file: File, existingRequired: Boolean = false) : Closeable {
    val sql: SQLiteDatabase

    init {
        require(file.parentFile?.isDirectory == true)
        inspectExisting(file, existingRequired)
        val options = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(SQLiteDatabase.CREATE_IF_NECESSARY)
            .setJournalMode("WAL").setSynchronousMode("FULL")
            .setErrorHandler(::preserveCorruption).build()
        val opened = SQLiteDatabase.openDatabase(file, options)
        var ready = false
        try {
            opened.setForeignKeyConstraintsEnabled(true)
            opened.execSQL("PRAGMA cache_size=-512")
            check(text(opened, "PRAGMA journal_mode").lowercase(Locale.ROOT) == "wal")
            check(number(opened, "PRAGMA synchronous") == 2L)
            check(number(opened, "PRAGMA foreign_keys") == 1L)
            initialize(opened)
            sql = opened
            ready = true
        } finally { if (!ready) opened.close() }
    }

    private fun inspectExisting(file: File, existingRequired: Boolean) {
        if (file.isFile && (file.length() > 0 || existingRequired)) {
            val options = SQLiteDatabase.OpenParams.Builder().setOpenFlags(SQLiteDatabase.OPEN_READONLY)
                .setErrorHandler(::preserveCorruption).build()
            SQLiteDatabase.openDatabase(file, options).use { existing ->
                val empty = !existingRequired && existing.version == 0 && number(existing,
                    """SELECT COUNT(*) FROM sqlite_master
                        WHERE name NOT GLOB 'sqlite_*' AND name<>'android_metadata'""".trimIndent()) == 0L &&
                    number(existing, "PRAGMA application_id") == 0L
                check(empty || existing.version in 1..VERSION &&
                    number(existing, "PRAGMA application_id") == APPLICATION_ID)
            }
        }
    }

    private fun initialize(database: SQLiteDatabase) {
        database.beginTransaction()
        try {
            if (database.version == 0) {
                SCHEMA.forEach(database::execSQL)
                database.execSQL("PRAGMA application_id=$APPLICATION_ID")
                database.version = 1
            }
            if (database.version == 1) {
                TransferCompletionIndex1200.SCHEMA.forEach(database::execSQL)
                database.version = VERSION
            }
            check(database.version == VERSION && number(database, "PRAGMA application_id") == APPLICATION_ID)
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    fun <T> transaction(action: () -> T): T {
        sql.beginTransaction()
        return try {
            action().also { sql.setTransactionSuccessful() }
        } finally { sql.endTransaction() }
    }

    override fun close() { sql.close() }

    companion object {
        private const val VERSION = 2
        private const val APPLICATION_ID = 1_195_463_252L

        private fun preserveCorruption(database: SQLiteDatabase) {
            try { database.close() } catch (_: SQLiteException) { /* Preserve every file even if close fails. */ }
            throw SQLiteDatabaseCorruptException("Receiving folder history could not be read")
        }

        internal fun number(database: SQLiteDatabase, query: String, args: Array<String>? = null): Long =
            database.rawQuery(query, args).use { cursor -> check(cursor.moveToFirst()); cursor.getLong(0) }

        private fun text(database: SQLiteDatabase, query: String): String =
            database.rawQuery(query, null).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }

        private val SCHEMA = listOf(
            """CREATE TABLE intent_draft(
                nonce TEXT PRIMARY KEY, owner TEXT NOT NULL, expected INTEGER NOT NULL
                CHECK(expected BETWEEN 1 AND 60000))""".trimIndent(),
            """CREATE TABLE intent_source(
                nonce TEXT NOT NULL REFERENCES intent_draft(nonce) ON DELETE CASCADE,
                path TEXT NOT NULL, folded TEXT NOT NULL, sort_key BLOB NOT NULL,
                bytes INTEGER NOT NULL, modified INTEGER NOT NULL, sha TEXT NOT NULL,
                PRIMARY KEY(nonce, path), UNIQUE(nonce, folded))""".trimIndent(),
            "CREATE INDEX intent_source_order ON intent_source(nonce, sort_key)",
            """CREATE TABLE intent_page(
                nonce TEXT NOT NULL REFERENCES intent_draft(nonce) ON DELETE CASCADE,
                start INTEGER NOT NULL, count INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                PRIMARY KEY(nonce, start))""".trimIndent(),
            """CREATE TABLE receiving_folder(
                id TEXT PRIMARY KEY, scope TEXT, destination TEXT UNIQUE NOT NULL,
                blocked INTEGER NOT NULL DEFAULT 0)""".trimIndent(),
            """CREATE TABLE receiving_member(
                folder TEXT NOT NULL REFERENCES receiving_folder(id), path TEXT NOT NULL,
                folded TEXT NOT NULL, sort_key BLOB NOT NULL, bytes INTEGER NOT NULL,
                modified INTEGER NOT NULL, sha TEXT NOT NULL,
                PRIMARY KEY(folder, path), UNIQUE(folder, folded))""".trimIndent(),
            "CREATE INDEX receiving_folder_scope ON receiving_folder(scope)",
            "CREATE INDEX receiving_member_order ON receiving_member(folder, sort_key)",
            """CREATE TABLE receiving_intent(
                ordinal INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL,
                fingerprint TEXT NOT NULL, folder TEXT NOT NULL REFERENCES receiving_folder(id))""".trimIndent(),
            "CREATE INDEX receiving_intent_fingerprint ON receiving_intent(fingerprint, ordinal)",
            """CREATE TABLE receiving_receipt(
                ordinal INTEGER PRIMARY KEY AUTOINCREMENT, nonce TEXT UNIQUE NOT NULL,
                intent TEXT NOT NULL REFERENCES receiving_intent(id), expected INTEGER NOT NULL)"""
                .trimIndent(),
        )
    }
}
