/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/*
 * Test-only parity support for GenerationFingerprintParityTest (baseline 136): the historical inventories frozen from
 * the original parent before its query construction changed, a normative reference serializer that keeps the original
 * digest serialization, byte bounds, read-only connection and transaction shape, and uniquely named disposable
 * fingerprint-shaped SQLite files. It never calls the production query helper.
 */

/** One table's ordered columns and ORDER BY text, as the golden asset records them. */
internal typealias ParityQuery = Pair<List<String>, String>

/** Every captured version's ordered inventory, read from the fixed first-party asset. */
internal val PARITY_GOLDEN: Map<Int, Map<String, ParityQuery>> by lazy {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val rows = context.assets.open("fingerprint-inventory-v1.txt").bufferedReader(Charsets.UTF_8).use { it.readLines() }
    val inventories = LinkedHashMap<Int, LinkedHashMap<String, ParityQuery>>()
    for (row in rows) {
        if (row.isEmpty() || row.startsWith("#")) continue
        val fields = row.split("|")
        check(fields.size == PARITY_FIELDS) { "a golden row has four fields" }
        val inventory = inventories.getOrPut(fields[0].toInt()) { LinkedHashMap() }
        check(inventory.put(fields[1], fields[2].split(",") to fields[3]) == null) { "a table appears once" }
    }
    inventories
}

private const val PARITY_FIELDS = 4

/** The golden inventory of [version]. */
internal fun parityGolden(version: Int): Map<String, ParityQuery> =
    checkNotNull(PARITY_GOLDEN[version]) { "version $version was captured" }

/**
 * The original fingerprint of [file] over [queries]: the serialization DatabaseGenerations.fingerprint used before
 * baseline 136, with the same bounds, read-only connection, DEFERRED transaction and ROLLBACK. Failures propagate.
 */
internal fun parityReference(file: File, queries: Map<String, ParityQuery>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    DatabaseGenerations.readOnly(file).use { connection ->
        connection.execSQL("BEGIN DEFERRED")
        try {
            for ((table, definition) in queries) parityTable(connection, digest, table, definition)
        } finally { connection.execSQL("ROLLBACK") }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** One table, exactly as the original serialization read it: its name, each row's values, then a terminator. */
private fun parityTable(connection: SQLiteConnection, digest: MessageDigest, table: String, definition: ParityQuery) {
    parityText(digest, table)
    val (columns, order) = definition
    val expressions = columns.joinToString { parityExpression(table, it) }
    connection.prepare("SELECT $expressions FROM $table ORDER BY $order").use { statement ->
        while (statement.step()) {
            digest.update(1.toByte())
            columns.indices.forEach {
                parityText(digest, if (statement.isNull(it)) null else statement.getText(it),
                    parityLimit(table, columns[it]))
            }
        }
    }
    digest.update(0.toByte())
}

/** One value, length-prefixed (-1 for NULL), refused past [limit] bytes as the original was. */
private fun parityText(digest: MessageDigest, value: String?, limit: Int = 16 * 1024) {
    val bytes = value?.toByteArray()
    val length = bytes?.size ?: -1
    if (length > limit) throw DatabaseRecoveryRequired("Unbounded field in migration source")
    digest.update(byteArrayOf((length ushr 24).toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(),
        length.toByte()))
    if (bytes != null) digest.update(bytes)
}

/** The original SELECT expression for [column] of [table]. */
private fun parityExpression(table: String, column: String): String = when {
    table == "editor_draft_field" && column == "raw" ->
        "CASE WHEN raw IS NULL THEN NULL ELSE hex(substr(CAST(raw AS BLOB),1,16385)) END"
    table == "navigation_checkpoint" && column == "payload" ->
        "CASE WHEN payload IS NULL THEN NULL ELSE hex(substr(CAST(payload AS BLOB),1,32769)) END"
    table == "provider_connection" && column == "configuration" ->
        "CASE WHEN configuration IS NULL THEN NULL ELSE hex(substr(CAST(configuration AS BLOB),1,1025)) END"
    table == "local_library_source_identity" && column == "origin" ->
        "hex(substr(CAST(origin AS BLOB),1,${LocalLibraryBindingGuards.MAX_ORIGIN_BYTES + 1}))"
    table == "library_browse_entry" && column == "sortKey" ->
        "CASE WHEN sortKey IS NULL THEN NULL ELSE hex(substr(CAST(sortKey AS BLOB),1,16385)) END"
    else -> "substr(CAST($column AS TEXT),1,16385)"
}

/** The original byte bound for [column] of [table]. */
private fun parityLimit(table: String, column: String): Int = when {
    table == "editor_draft_field" && column == "raw" -> 32 * 1024
    table == "navigation_checkpoint" && column == "payload" -> 64 * 1024
    table == "provider_connection" && column == "configuration" -> 2 * 1024
    table == "local_library_source_identity" && column == "origin" -> LocalLibraryBindingGuards.MAX_ORIGIN_BYTES * 2
    table == "library_browse_entry" && column == "sortKey" -> 32 * 1024
    else -> 16 * 1024
}

/** [test] with a uniquely named disposable SQLite file under the test's cache; the file and its journals go after. */
internal fun <T> withParityFile(test: (File) -> T): T {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val file = File(context.cacheDir, "fingerprint-parity-${UUID.randomUUID()}.db")
    try {
        return test(file)
    } finally {
        listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
    }
}

/** [block] on a writable connection to [file], closed afterwards. */
internal fun <T> parityWrite(file: File, block: (SQLiteConnection) -> T): T =
    BundledSQLiteDriver().open(file.path).use(block)

/**
 * Creates every real table of [queries] in [file], with exactly its listed columns and no others (untyped, so stored
 * values keep their own types). The sqlite_master trigger and index selections are SQLite's own and are not created.
 * [omit] leaves one column out of one table.
 */
internal fun parityCreate(file: File, queries: Map<String, ParityQuery>, omit: Pair<String, String>? = null) =
    parityWrite(file) { db ->
        for ((table, definition) in queries) {
            if (table.startsWith("sqlite_master")) continue
            val columns = definition.first.filter { omit == null || table != omit.first || it != omit.second }
            db.execSQL("CREATE TABLE \"$table\" (${columns.joinToString { "\"$it\"" }})")
        }
    }

/** Inserts one row of [values], by column name, into [table] of [file]. */
internal fun parityInsert(file: File, table: String, values: Map<String, Any?>) = parityWrite(file) { db ->
    val columns = values.keys.toList()
    db.prepare("INSERT INTO \"$table\" (${columns.joinToString { "\"$it\"" }}) " +
        "VALUES (${columns.joinToString { "?" }})").use { statement ->
        columns.forEachIndexed { index, column ->
            when (val value = values[column]) {
                null -> statement.bindNull(index + 1)
                is Long -> statement.bindLong(index + 1, value)
                is ByteArray -> statement.bindBlob(index + 1, value)
                else -> statement.bindText(index + 1, value.toString())
            }
        }
        statement.step()
    }
}

/** Runs [sql] on [file]. */
internal fun parityExecute(file: File, sql: String) = parityWrite(file) { db -> db.execSQL(sql) }

/** The fixed finite values seeded into ordinary columns: NULL, empty, integer-like, non-ASCII and separators. */
private val PARITY_VALUES: List<Any?> = listOf(null, "", 42L, "Ünïcødé ✓ ゲーム", "a,b|c;d\tend")

/**
 * Row [row] of [table]: its ORDER BY key columns get values unique to the row, and every other column one of the
 * fixed seed values, rotating with the row and column.
 */
internal fun paritySeedRow(table: String, query: ParityQuery, row: Int): Map<String, Any?> {
    val keys = query.second.split(",").map { it.trim() }.toSet()
    return query.first.withIndex().associate { (index, column) ->
        column to if (column in keys) "key-$table-$row" else PARITY_VALUES[(row + index) % PARITY_VALUES.size]
    }
}

/** Seeds every real table of [queries] in [file] with rows numbered [rows], in that order. */
internal fun paritySeed(file: File, queries: Map<String, ParityQuery>, rows: List<Int> = listOf(1, 2)) {
    for ((table, query) in queries) {
        if (table.startsWith("sqlite_master")) continue
        rows.forEach { parityInsert(file, table, paritySeedRow(table, query, it)) }
    }
}

/** The SHA-256 of [file]'s bytes. */
internal fun paritySha(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
