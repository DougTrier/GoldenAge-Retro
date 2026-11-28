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
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The historical byte framing of DatabaseGenerations.fingerprint (baseline 138; INV-36–41/89/90/166): each table's
 * name, then a 1 and each column value per row in ORDER BY order, then a 0. A value is its four-byte big-endian UTF-8
 * length (-1 for NULL) followed by those bytes, refused past its column's byte bound before any of it is digested.
 * Binary columns are read as hexadecimal of their raw bytes, so embedded NUL and every byte are kept; every other
 * column is read as text. Every expression, bound and message is exactly the one the fingerprint always used.
 */
internal object GenerationFingerprintEncoding {
    private const val KIB = 1024

    /** The byte bound of an ordinary value. */
    const val DEFAULT_LIMIT = 16 * KIB
    private const val HEX_DRAFT_LIMIT = 32 * KIB
    private const val HEX_PAYLOAD_LIMIT = 64 * KIB
    private const val HEX_CONFIGURATION_LIMIT = 2 * KIB
    private const val HEX_ORIGIN_LIMIT = LocalLibraryBindingGuards.MAX_ORIGIN_BYTES * 2
    private const val HEX_SORT_KEY_LIMIT = 32 * KIB
    private const val HEX_GAME_LOCATOR_LIMIT = 8 * KIB
    private const val ROW = 1
    private const val END = 0

    /**
     * Digests [value] as its length and UTF-8 bytes; NULL is the length -1 alone. More than [limit] bytes is refused
     * before anything of it is digested.
     */
    fun text(digest: MessageDigest, value: String?, limit: Int = DEFAULT_LIMIT) {
        val bytes = value?.toByteArray()
        val length = bytes?.size ?: -1
        if (length > limit) throw DatabaseRecoveryRequired("Unbounded field in migration source")
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(length).array())
        if (bytes != null) digest.update(bytes)
    }

    /** The SELECT expression that reads [column] of [table]. */
    fun expression(table: String, column: String): String = when {
        // Draft input preserves all UTF-8 bytes, including embedded NUL. Earlier schema fingerprints stay identical.
        table == "editor_draft_field" && column == "raw" ->
            "CASE WHEN raw IS NULL THEN NULL ELSE hex(substr(CAST(raw AS BLOB),1,16385)) END"
        table == "navigation_checkpoint" && column == "payload" ->
            "CASE WHEN payload IS NULL THEN NULL ELSE hex(substr(CAST(payload AS BLOB),1,32769)) END"
        table == "provider_connection" && column == "configuration" ->
            "CASE WHEN configuration IS NULL THEN NULL ELSE hex(substr(CAST(configuration AS BLOB),1,1025)) END"
        table == "local_library_source_identity" && column == "origin" ->
            "hex(substr(CAST(origin AS BLOB),1,${LocalLibraryBindingGuards.MAX_ORIGIN_BYTES + 1}))"
        (table == "library_browse_entry" || table == "unified_library_entry") && column == "sortKey" ->
            "CASE WHEN sortKey IS NULL THEN NULL ELSE hex(substr(CAST(sortKey AS BLOB),1,16385)) END"
        table == "game_provider_target" && column == "locator" ->
            "hex(substr(CAST(locator AS BLOB),1,4097))"
        else -> "substr(CAST($column AS TEXT),1,16385)"
    }

    /** The byte bound of the value read for [column] of [table]. */
    fun limit(table: String, column: String): Int = when {
        table == "editor_draft_field" && column == "raw" -> HEX_DRAFT_LIMIT
        table == "navigation_checkpoint" && column == "payload" -> HEX_PAYLOAD_LIMIT
        table == "provider_connection" && column == "configuration" -> HEX_CONFIGURATION_LIMIT
        table == "local_library_source_identity" && column == "origin" -> HEX_ORIGIN_LIMIT
        (table == "library_browse_entry" || table == "unified_library_entry") && column == "sortKey" -> HEX_SORT_KEY_LIMIT
        table == "game_provider_target" && column == "locator" -> HEX_GAME_LOCATOR_LIMIT
        else -> DEFAULT_LIMIT
    }

    /**
     * Digests [table] of [connection] as defined by [definition]: its name, each row in order streamed from one cursor,
     * then the end marker. A missing table or column, a read failure or an unbounded value propagates.
     */
    fun table(connection: SQLiteConnection, digest: MessageDigest, table: String, definition: FingerprintQuery) {
        text(digest, table)
        val (columns, order) = definition
        val expressions = columns.joinToString { expression(table, it) }
        connection.prepare("SELECT $expressions FROM $table ORDER BY $order").use { statement ->
            while (statement.step()) {
                digest.update(ROW.toByte())
                columns.indices.forEach {
                    text(digest, if (statement.isNull(it)) null else statement.getText(it), limit(table, columns[it]))
                }
            }
        }
        digest.update(END.toByte())
    }
}
