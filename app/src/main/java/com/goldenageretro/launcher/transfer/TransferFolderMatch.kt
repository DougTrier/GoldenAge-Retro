/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

/** Streaming indexed compatibility only; no file writes or destination mutation. */
internal class TransferFolderMatch1200(private val database: TransferIntentDatabase1200) {
    private val sql get() = database.sql

    fun scope(nonce: String): String? {
        val first = sql.rawQuery("SELECT path FROM intent_source WHERE nonce=? ORDER BY sort_key LIMIT 1",
            arrayOf(nonce)).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        val scope = first.substringBefore('/', "").takeIf { it.isNotEmpty() }
        val outside = scope?.let { root -> TransferIntentDatabase1200.number(sql,
            "SELECT COUNT(*) FROM intent_source WHERE nonce=? AND NOT(path>=? AND path<?)",
            arrayOf(nonce, "$root/", "${root}0")) }
        return scope?.takeIf { outside == 0L }
    }

    fun compatible(nonce: String, scope: String?): ReceivingFolder1200? {
        var selected: ReceivingFolder1200? = null
        val query = if (scope != null) "SELECT id,destination FROM receiving_folder WHERE scope=? AND blocked=0"
        else """SELECT f.id,f.destination FROM receiving_folder f WHERE f.scope IS NULL AND f.blocked=0
            AND NOT EXISTS (SELECT 1 FROM intent_source s LEFT JOIN receiving_member m
            ON m.folder=f.id AND m.path=s.path AND m.bytes=s.bytes AND m.sha=s.sha
            WHERE s.nonce=? AND m.path IS NULL)""".trimIndent()
        sql.rawQuery(query, arrayOf(scope ?: nonce)).use { cursor ->
            while (cursor.moveToNext()) {
                val candidate = checkedReceivingFolder1200(cursor.getString(0), cursor.getString(1))
                if (compatibleMembers(nonce, candidate.id)) {
                    intentRequires1200(selected == null, FolderRefusal1200.Ambiguous)
                    selected = candidate
                }
            }
        }
        return selected
    }

    fun compatibleMembers(nonce: String, folder: String): Boolean {
        val conflict = sql.rawQuery("""SELECT 1 FROM intent_source s JOIN receiving_member m
            ON m.folder=? AND m.folded=s.folded WHERE s.nonce=?
            AND (m.path<>s.path OR m.bytes<>s.bytes OR m.sha<>s.sha) LIMIT 1""".trimIndent(),
            arrayOf(folder, nonce)).use { it.moveToFirst() }
        return !conflict && !hierarchyConflict(nonce, folder)
    }

    private fun hierarchyConflict(nonce: String, folder: String): Boolean =
        sql.rawQuery("""SELECT s.folded FROM intent_source s WHERE s.nonce=? AND NOT EXISTS
            (SELECT 1 FROM receiving_member m WHERE m.folder=? AND m.path=s.path)""".trimIndent(),
            arrayOf(nonce, folder)).use { cursor ->
            var conflict = false
            while (!conflict && cursor.moveToNext()) conflict = memberPathConflict(folder, cursor.getString(0))
            conflict
        }

    private fun memberPathConflict(folder: String, folded: String): Boolean {
        val parents = ArrayList<String>().apply {
            add(folded)
            folded.indices.filter { folded[it] == '/' }.forEach { add(folded.substring(0, it)) }
        }
        val slots = parents.joinToString(",") { "?" }
        val parent = sql.rawQuery("SELECT 1 FROM receiving_member WHERE folder=? AND folded IN($slots) LIMIT 1",
            arrayOf(folder, *parents.toTypedArray())).use { it.moveToFirst() }
        val child = sql.rawQuery("SELECT 1 FROM receiving_member WHERE folder=? AND folded>=? AND folded<? LIMIT 1",
            arrayOf(folder, "$folded/", "${folded}0")).use { it.moveToFirst() }
        return parent || child
    }

}

internal fun checkedReceivingFolder1200(id: String, destination: String): ReceivingFolder1200 {
    check(Regex("[0-9a-f]{32}").matches(id) && Regex("folder-[0-9a-f]{32}").matches(destination))
    return ReceivingFolder1200(id, destination)
}
