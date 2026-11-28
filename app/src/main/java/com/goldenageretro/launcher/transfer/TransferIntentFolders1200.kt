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
import java.util.UUID

internal data class ReceivingFolder1200(val id: String, val destination: String)
internal data class DeclaredFolder1200(val intentId: String, val folder: ReceivingFolder1200)

/** Indexed durable source-to-destination bindings. No caller-selected destination or file publication authority. */
internal class TransferIntentFolders1200(private val database: TransferIntentDatabase1200,
    private val preparation: TransferIntentPreparation1200) {
    private val sql get() = database.sql
    private val matching = TransferFolderMatch1200(database)

    fun receipt(nonce: String): DeclaredFolder1200? =
        sql.rawQuery("""SELECT r.intent,f.id,f.destination FROM receiving_receipt r
            JOIN receiving_intent i ON i.id=r.intent
            JOIN receiving_folder f ON f.id=i.folder WHERE r.nonce=?""".trimIndent(), arrayOf(nonce)).use { cursor ->
            if (cursor.moveToFirst()) DeclaredFolder1200(cursor.getString(0),
                checkedReceivingFolder1200(cursor.getString(1), cursor.getString(2))) else null
        }

    fun seal(owner: String, nonce: String, separate: Boolean,
        continueIntent: String? = null): DeclaredFolder1200 = database.transaction {
        val target = continueIntent?.let {
            declared(it) ?: throw TransferIntentRefused1200(FolderRefusal1200.InvalidIntent)
        }
        intentRequires1200(!separate || target == null)
        val previous = receipt(nonce)
        if (previous != null) {
            intentRequires1200(target == null || previous.folder == target)
            previous
        } else sealNew(owner, nonce, separate, target)
    }

    fun declared(intent: String): ReceivingFolder1200? =
        sql.rawQuery("""SELECT f.id, f.destination FROM receiving_intent i
            JOIN receiving_folder f ON f.id=i.folder WHERE i.id=? AND f.blocked=0""".trimIndent(),
            arrayOf(intent)).use {
            if (it.moveToFirst()) checkedReceivingFolder1200(it.getString(0), it.getString(1)) else null
        }

    fun folder(id: String): ReceivingFolder1200? =
        sql.rawQuery("SELECT id,destination FROM receiving_folder WHERE id=? AND blocked=0", arrayOf(id)).use {
            if (it.moveToFirst()) checkedReceivingFolder1200(it.getString(0), it.getString(1)) else null
        }

    fun source(folder: String, path: String): TransferSource1200? =
        sql.rawQuery("SELECT path, bytes, modified,sha FROM receiving_member WHERE folder=? AND path=?",
            arrayOf(folder, path)).use { cursor ->
            val value = if (cursor.moveToFirst()) intentSource1200(cursor) else null
            check(value == null || TransferManifest1200.sourceRefusal(value) == null)
            value
        }

    private fun sealNew(owner: String, nonce: String, separate: Boolean,
        target: ReceivingFolder1200?): DeclaredFolder1200 {
        val fingerprint = preparation.ready(owner, nonce)
        val previous = if (separate) null else previous(fingerprint, target?.id)
        val declared = previous ?: register(nonce, fingerprint, separate, target)
        val count = TransferIntentDatabase1200.number(sql,
            "SELECT expected FROM intent_draft WHERE nonce=? AND owner=?", arrayOf(nonce, owner))
        sql.insertOrThrow("receiving_receipt", null, ContentValues().apply {
            put("nonce", nonce); put("intent", declared.intentId); put("expected", count)
        })
        sql.execSQL("""DELETE FROM receiving_receipt WHERE ordinal NOT IN
            (SELECT ordinal FROM receiving_receipt ORDER BY ordinal DESC LIMIT $RECEIPTS)""".trimIndent())
        sql.delete("intent_draft", "nonce=? AND owner=?", arrayOf(nonce, owner))
        return declared
    }

    private fun previous(fingerprint: String, folder: String?): DeclaredFolder1200? {
        val selection = if (folder == null) "" else " AND f.id=?"
        val parameters = if (folder == null) arrayOf(fingerprint) else arrayOf(fingerprint, folder)
        return sql.rawQuery("""SELECT i.id,f.id,f.destination FROM receiving_intent i
            JOIN receiving_folder f ON f.id=i.folder WHERE i.fingerprint=? AND f.blocked=0
            $selection ORDER BY i.ordinal DESC LIMIT 1""".trimIndent(), parameters).use { cursor ->
            if (cursor.moveToFirst()) DeclaredFolder1200(cursor.getString(0),
                checkedReceivingFolder1200(cursor.getString(1), cursor.getString(2))) else null
        }
    }

    fun block(folder: String) {
        database.transaction {
            sql.update("receiving_folder", ContentValues().apply { put("blocked", 1) }, "id=?", arrayOf(folder))
        }
    }

    private fun register(nonce: String, fingerprint: String, separate: Boolean,
        target: ReceivingFolder1200?): DeclaredFolder1200 {
        intentRequires1200(TransferIntentDatabase1200.number(sql,
            "SELECT COUNT(*) FROM receiving_intent") < TransferStore.MAX_ITEMS, FolderRefusal1200.TooMany)
        val scope = matching.scope(nonce)
        val compatible = if (target != null) {
            intentRequires1200(matching.compatibleMembers(nonce, target.id), FolderRefusal1200.NameConflict)
            target
        } else if (separate) null else matching.compatible(nonce, scope)
        val folder = compatible ?: ReceivingFolder1200(randomId(), "folder-${randomId()}")
        val added = TransferIntentDatabase1200.number(sql, """SELECT COUNT(*) FROM intent_source s
            LEFT JOIN receiving_member m ON m.folder=? AND m.path=s.path
            WHERE s.nonce=? AND m.path IS NULL""".trimIndent(), arrayOf(folder.id, nonce))
        intentRequires1200(TransferIntentDatabase1200.number(sql,
            "SELECT COUNT(*) FROM receiving_member") + added <= TransferStore.MAX_ITEMS, FolderRefusal1200.TooMany)
        if (compatible == null) sql.insertOrThrow("receiving_folder", null, ContentValues().apply {
            put("id", folder.id); put("scope", scope); put("destination", folder.destination)
        })
        sql.execSQL("""INSERT INTO receiving_member(folder, path, folded, sort_key, bytes, modified, sha)
            SELECT ?, s.path, s.folded, s.sort_key, s.bytes, s.modified, s.sha FROM intent_source s
            WHERE s.nonce=? AND NOT EXISTS
            (SELECT 1 FROM receiving_member m WHERE m.folder=? AND m.path=s.path)""".trimIndent(),
            arrayOf(folder.id, nonce, folder.id))
        val intent = randomId()
        sql.insertOrThrow("receiving_intent", null, ContentValues().apply {
            put("id", intent); put("fingerprint", fingerprint); put("folder", folder.id)
        })
        return DeclaredFolder1200(intent, folder)
    }

    private fun randomId(): String = UUID.randomUUID().toString().replace("-", "")

    companion object {
        private const val RECEIPTS = 128
    }
}
