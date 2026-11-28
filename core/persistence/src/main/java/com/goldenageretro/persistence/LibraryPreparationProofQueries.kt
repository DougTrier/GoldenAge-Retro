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
import com.goldenageretro.persistence.LibraryPreparationQueries.refuse
import com.goldenageretro.persistence.LibraryPreparationQueries.uuid
import com.goldenageretro.persistence.LibraryPreparationQueries.wroteOne

/** Bounded derived facts and pending slots; only the enclosing live writer can authorize verification. */
internal object LibraryPreparationProofQueries {
    private val claimColumns = listOf("actionId","firstRootId","secondRootId","attemptId","claimId")
    private val claimProjection = claimColumns.mapIndexed { i, name -> textColumn(name,if(i in 1..2) 256 else 36) }.joinToString(",")
    private val factProjection = listOf("actionId","firstRootId","secondRootId","attemptId","relation","proofKind")
        .mapIndexed { i, name -> textColumn(name,when(i) { 1,2 -> 256; 4,5 -> 32; else -> 36 }) }.joinToString(",") +
        ",firstAvailabilityRevision,typeof(firstAvailabilityRevision),secondAvailabilityRevision,typeof(secondAvailabilityRevision),proofRevision,typeof(proofRevision)"

    suspend fun claim(db: PooledConnection, action: String, first: String, second: String): LibraryPreparationProofClaimRow? =
        db.usePrepared("SELECT $claimProjection FROM library_preparation_proof_claim WHERE actionId=? AND firstRootId=? AND secondRootId=?") {
            bind(it,listOf(action,first,second)); if(it.step()) claimRow(it) else null
        }

    suspend fun pending(db: PooledConnection, state: LibraryPreparationRow): LibraryPreparationProofClaimRow? =
        db.usePrepared("SELECT $claimProjection FROM library_preparation_proof_claim WHERE actionId=? AND attemptId=? LIMIT 2") {
            bind(it,listOf(state.actionId,state.attemptId))
            if(!it.step()) null else claimRow(it).also { _ -> if(it.step()) refuse(LibraryPreparationResult.ConstraintRefused) }
        }

    suspend fun requireNoPending(db: PooledConnection, state: LibraryPreparationRow) {
        val row = pending(db,state) ?: return
        if (fact(db,row.actionId,row.firstRootId,row.secondRootId)?.attemptId == state.attemptId) refuse(LibraryPreparationResult.ConstraintRefused)
        refuse(LibraryPreparationResult.VerificationInterrupted(state))
    }

    suspend fun fact(db: PooledConnection, action: String, first: String, second: String): LibraryPreparationProofRow? =
        db.usePrepared("SELECT $factProjection FROM library_preparation_proof WHERE actionId=? AND firstRootId=? AND secondRootId=?") {
            bind(it,listOf(action,first,second)); if(!it.step()) return@usePrepared null
            val strings = DescriptorClosurePlans.StringBudget()
            val a=text(it,0,36,strings); val f=text(it,2,256,strings); val s=text(it,4,256,strings); val attempt=text(it,6,36,strings)
            identifiers(a,f,s,attempt)
            val relation=text(it,8,32,strings); val kind=text(it,10,32,strings)
            if (RootScopeRelation.entries.none { value -> value.name == relation } || RootScopeProofKind.entries.none { value -> value.name == kind }) refuse()
            val revision=if(it.getText(17)=="null") null else positive(it,16)
            if ((relation == RootScopeRelation.Unknown.name) != (revision == null)) refuse()
            LibraryPreparationProofRow(a,f,s,attempt,relation,kind,positive(it,12),positive(it,14),revision)
        }

    /** Two bounded indexed inputs, one bounded union; an overlapping claim/fact occupies one pair slot. */
    suspend fun capacity(db: PooledConnection, action: String, hasSlot: Boolean) {
        val keys=listOf("firstRootId","secondRootId").joinToString(",") { name ->
            "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=1024 THEN $name ELSE NULL END AS $name"
        }
        val count=db.usePrepared("WITH facts AS (SELECT $keys FROM library_preparation_proof WHERE actionId=? LIMIT 1025)," +
            "claims AS (SELECT $keys FROM library_preparation_proof_claim WHERE actionId=? LIMIT 1025)," +
            "pairs AS (SELECT firstRootId,secondRootId FROM facts UNION SELECT firstRootId,secondRootId FROM claims LIMIT 1025) " +
            "SELECT COUNT(*),COALESCE(MIN(firstRootId IS NOT NULL AND secondRootId IS NOT NULL),1) FROM pairs") {
            bind(it,listOf(action,action)); check(it.step())
            if(it.getLong(1) != 1L) refuse()
            it.getLong(0)
        }
        if(count > 1024 || (!hasSlot && count == 1024L)) refuse(LibraryPreparationResult.CapacityRefused)
    }

    suspend fun reserve(db: PooledConnection, row: LibraryPreparationProofClaimRow) {
        identifiers(row.actionId,row.firstRootId,row.secondRootId,row.attemptId); uuid(row.claimId)
        db.usePrepared("INSERT INTO library_preparation_proof_claim VALUES (?,?,?,?,?) ON CONFLICT(actionId,firstRootId,secondRootId) " +
            "DO UPDATE SET attemptId=excluded.attemptId,claimId=excluded.claimId WHERE library_preparation_proof_claim.attemptId<>excluded.attemptId") {
            bind(it,listOf(row.actionId,row.firstRootId,row.secondRootId,row.attemptId,row.claimId)); it.step()
        }
        wroteOne(db)
        if(claim(db,row.actionId,row.firstRootId,row.secondRootId) != row) refuse(LibraryPreparationResult.ConstraintRefused)
    }

    suspend fun complete(db: PooledConnection, row: LibraryPreparationProofRow) {
        db.usePrepared("INSERT INTO library_preparation_proof VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT(actionId,firstRootId,secondRootId) " +
            "DO UPDATE SET attemptId=excluded.attemptId,relation=excluded.relation,proofKind=excluded.proofKind," +
            "firstAvailabilityRevision=excluded.firstAvailabilityRevision,secondAvailabilityRevision=excluded.secondAvailabilityRevision," +
            "proofRevision=excluded.proofRevision WHERE library_preparation_proof.attemptId<>excluded.attemptId") {
            bind(it,listOf(row.actionId,row.firstRootId,row.secondRootId,row.attemptId,row.relation,row.proofKind))
            it.bindLong(7,row.firstAvailabilityRevision); it.bindLong(8,row.secondAvailabilityRevision)
            row.proofRevision?.let { revision -> it.bindLong(9,revision) } ?: it.bindNull(9)
            it.step()
        }
        wroteOne(db)
        if(fact(db,row.actionId,row.firstRootId,row.secondRootId) != row) refuse(LibraryPreparationResult.ConstraintRefused)
    }

    suspend fun release(db: PooledConnection, row: LibraryPreparationProofClaimRow) {
        db.usePrepared("DELETE FROM library_preparation_proof_claim WHERE actionId=? AND firstRootId=? AND secondRootId=? AND attemptId=? AND claimId=?") {
            bind(it,listOf(row.actionId,row.firstRootId,row.secondRootId,row.attemptId,row.claimId)); it.step()
        }
        wroteOne(db)
        if(claim(db,row.actionId,row.firstRootId,row.secondRootId) != null) refuse(LibraryPreparationResult.ConstraintRefused)
    }

    private fun claimRow(row: SQLiteStatement): LibraryPreparationProofClaimRow {
        val strings=DescriptorClosurePlans.StringBudget()
        val result=LibraryPreparationProofClaimRow(text(row,0,36,strings),text(row,2,256,strings),text(row,4,256,strings),
            text(row,6,36,strings),text(row,8,36,strings))
        identifiers(result.actionId,result.firstRootId,result.secondRootId,result.attemptId); uuid(result.claimId)
        return result
    }
    private fun identifiers(action: String, first: String, second: String, attempt: String) {
        uuid(action); uuid(attempt)
        if(RootScopeRelationQueries.canonical(first,second) != first to second) refuse()
    }
    private fun positive(row: SQLiteStatement, index: Int): Long {
        if(row.getText(index+1) != "integer") refuse()
        return row.getLong(index).also { if(it <= 0) refuse() }
    }
    private fun text(row: SQLiteStatement, index: Int, limit: Int, strings: DescriptorClosurePlans.StringBudget): String {
        if(row.getText(index+1) != "text" || row.isNull(index)) refuse()
        return row.getText(index).also { if(!strings.text(it,limit)) refuse() }
    }
    private fun bind(row: SQLiteStatement, values: List<String>) = values.forEachIndexed { index, value -> row.bindText(index+1,value) }
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END,typeof($name)"
}
