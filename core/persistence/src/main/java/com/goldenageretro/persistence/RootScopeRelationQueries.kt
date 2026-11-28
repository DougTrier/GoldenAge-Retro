/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.sqlite.SQLiteStatement

internal data class RootScopeRootSnapshot(val revision: Long, val profile: String?, val authority: String?, val tree: String?)
internal data class RootScopeStoredProof(val proof: RootScopeProof, val first: RootScopeRootSnapshot, val second: RootScopeRootSnapshot)
internal class RootScopeValueRejected : RuntimeException()

/** Complete bounded typed reads. Null means absent; malformed retained rows throw until the caller chooses a finite refusal. */
internal object RootScopeRelationQueries {
    suspend fun stored(db: PooledConnection, first: String, second: String): RootScopeStoredProof? = db.usePrepared(
        "SELECT proofRevision,typeof(proofRevision),${textColumn("relation",32)},${textColumn("proofKind",32)}," +
            "firstAvailabilityRevision,typeof(firstAvailabilityRevision),secondAvailabilityRevision,typeof(secondAvailabilityRevision)," +
            "${textColumn("firstAndroidProfile",256)},${textColumn("secondAndroidProfile",256)}," +
            "${textColumn("firstProviderAuthority",256)},${textColumn("secondProviderAuthority",256)}," +
            "${textColumn("firstTreeDocumentId",4096)},${textColumn("secondTreeDocumentId",4096)} " +
            "FROM root_scope_relation WHERE firstRootId=? AND secondRootId=?",
    ) { row ->
        row.bindText(1,first); row.bindText(2,second)
        if (!row.step()) return@usePrepared null
        val strings = DescriptorClosurePlans.StringBudget()
        val revision = positive(row,0)
        val relationName = text(row,2,32,false,strings)
        val kindName = text(row,4,32,false,strings)
        val relation = RootScopeRelation.entries.firstOrNull { it.name == relationName } ?: invalid()
        val kind = RootScopeProofKind.entries.firstOrNull { it.name == kindName } ?: invalid()
        RootScopeStoredProof(RootScopeProof(first,second,relation,kind,revision),
            RootScopeRootSnapshot(positive(row,6),text(row,10,256,true,strings),text(row,14,256,true,strings),text(row,18,4096,true,strings)),
            RootScopeRootSnapshot(positive(row,8),text(row,12,256,true,strings),text(row,16,256,true,strings),text(row,20,4096,true,strings)))
    }

    suspend fun root(db: PooledConnection, id: String): RootScopeRootSnapshot? = try {
        db.usePrepared("SELECT availabilityRevision,typeof(availabilityRevision),${textColumn("androidProfile",256)}," +
            "${textColumn("providerAuthority",256)},${textColumn("treeDocumentId",4096)} FROM library_root WHERE rootId=? AND availability='available'") { row ->
            row.bindText(1,id)
            if (!row.step()) return@usePrepared null
            val strings = DescriptorClosurePlans.StringBudget()
            RootScopeRootSnapshot(positive(row,0),text(row,2,256,true,strings),text(row,4,256,true,strings),text(row,6,4096,true,strings))
        }
    } catch (_: RootScopeValueRejected) { null }

    fun canonical(first: String, second: String): Pair<String,String>? {
        val strings = DescriptorClosurePlans.StringBudget()
        if (!strings.text(first,256) || !strings.text(second,256) || first == second) return null
        return if (first < second) first to second else second to first
    }

    private fun positive(row: SQLiteStatement, index: Int): Long {
        if (row.getText(index+1) != "integer") invalid()
        return row.getLong(index).also { if (it <= 0) invalid() }
    }
    private fun text(row: SQLiteStatement, index: Int, limit: Int, optional: Boolean, strings: DescriptorClosurePlans.StringBudget): String? {
        val type = row.getText(index+1)
        if (type == "null" && optional) return null
        if (type != "text" || row.isNull(index)) invalid()
        return row.getText(index).also { if (!strings.text(it,limit,allowEmpty=optional)) invalid() }
    }
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END,typeof($name)"
    private fun invalid(): Nothing = throw RootScopeValueRejected()
}
