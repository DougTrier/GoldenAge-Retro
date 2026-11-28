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
import java.util.UUID

/** Actual terminal membership, including unknown scopes. A null receipt never authorizes observations. */
internal object ScanActionScopeQueries {
    data class Entry(val member: ScanActionMember, val descriptor: RootScopeDescriptor, val receipt: ScanPublicationReceipt?) {
        val rootId: String get() = member.rootId
        fun separateFrom(other: RootScopeDescriptor): Boolean =
            (descriptor.androidProfile != null && other.androidProfile != null && descriptor.androidProfile != other.androidProfile) ||
                (descriptor.providerAuthority != null && other.providerAuthority != null && descriptor.providerAuthority != other.providerAuthority)
    }

    suspend fun page(db: PooledConnection, action: ScanActionSnapshot, after: String?, limit: Int): List<Entry> =
        capturedPage(db,action,after,limit).map { qualify(db,action,it) }

    /** Bounded membership only. Each consumed member still requires qualify at its observation boundary. */
    suspend fun capturedPage(db: PooledConnection, action: ScanActionSnapshot, after: String?, limit: Int): List<ScanActionMember> {
        require(limit == 1 || limit == 129)
        requireTerminalPhase(db,action)
        val members = members(db,action,if(after == null) "" else " AND rootId>?",after,limit)
        val registered = db.usePrepared("SELECT ${textColumn("rootId",256)} FROM library_root WHERE ${LibraryFolderScopeQueries.NOT_MEMBER}" +
            "${if(after == null) "" else " AND rootId>?"} ORDER BY rootId LIMIT $limit") { row ->
            after?.let { row.bindText(1,it) }
            val budget = DescriptorClosurePlans.StringBudget()
            buildList { while(row.step()) add(text(row,0,256,budget) ?: refuse()) }
        }
        if(registered != members.map { it.rootId }) refuse()
        return members
    }

    suspend fun exact(db: PooledConnection, action: ScanActionSnapshot, rootId: String): Entry {
        requireTerminalPhase(db,action)
        val member = members(db,action," AND rootId=?",rootId,1).singleOrNull() ?: refuse()
        return qualify(db,action,member)
    }

    suspend fun requireTerminalPhase(db: PooledConnection, action: ScanActionSnapshot) {
        if(action.phase !in setOf("ready","partial")) refuse()
        val partial = db.usePrepared("SELECT 1 FROM scan_action_root WHERE actionId=? " +
            "AND phase IN ('failed','unavailable') LIMIT 1") {
            it.bindText(1,action.actionId.toString()); it.step()
        }
        if((action.phase == "partial") != partial) refuse()
    }

    private suspend fun members(db: PooledConnection, action: ScanActionSnapshot, seek: String, cursor: String?, limit: Int): List<ScanActionMember> =
        db.usePrepared("SELECT ${textColumn("rootId",256)},availabilityRevision,typeof(availabilityRevision)," +
            "${textColumn("availability",64)},${textColumn("phase",32)},${textColumn("requestedGenerationId",36)}," +
            "receiptRevision,typeof(receiptRevision) FROM scan_action_root WHERE actionId=?$seek ORDER BY rootId LIMIT $limit") { row ->
            row.bindText(1,action.actionId.toString()); cursor?.let { row.bindText(2,it) }
            val budget = DescriptorClosurePlans.StringBudget()
            buildList { while(row.step()) {
                val root = text(row,0,256,budget) ?: refuse()
                val revision = number(row,2) ?: refuse()
                val availability = text(row,4,64,budget) ?: refuse()
                val phase = text(row,6,32,budget) ?: refuse()
                val generation = text(row,8,36,budget)?.let(::uuid)
                val receipt = number(row,10)
                val completed = phase == "completed"
                if(revision <= 0 || phase !in setOf("completed","failed","unavailable") ||
                    (phase != "unavailable") != (generation != null) || completed != (receipt != null) ||
                    receipt?.let { it <= 0 } == true ||
                    (phase == "unavailable") == (availability == "available")) refuse()
                add(ScanActionMember(root,revision,availability,phase,generation,receipt))
            } }
        }

    suspend fun qualify(db: PooledConnection, action: ScanActionSnapshot, member: ScanActionMember): Entry {
        if(DescriptorBatchTransactions.action(db,action.actionId) != action) refuse(DescriptorBatchResult.Changed)
        if(action.phase !in setOf("ready","partial") || (action.phase == "ready" && member.phase != "completed")) refuse()
        if(RootRegistryEpoch.current(db) != action.registryRevision) refuse(DescriptorBatchResult.RegistryChanged)
        val descriptor = currentDescriptor(db,member)
        val receipt = if(member.phase == "completed") {
            ScanPublicationReceipt(member.rootId,requireNotNull(member.requestedGenerationId),member.availabilityRevision,
                requireNotNull(member.receiptRevision)).also {
                DescriptorBatchTransactions.fence(db,action,it)
                if(descriptor.androidProfile == null || descriptor.providerAuthority == null || descriptor.treeDocumentId == null) refuse()
            }
        } else {
            if(member.phase == "failed") requireTerminalFailure(db,member)
            null
        }
        return Entry(member,descriptor,receipt)
    }

    private suspend fun currentDescriptor(db: PooledConnection, member: ScanActionMember): RootScopeDescriptor =
        db.usePrepared("SELECT availabilityRevision,typeof(availabilityRevision),${textColumn("availability",64)}," +
            "${textColumn("androidProfile",256)},${textColumn("providerAuthority",256)},${textColumn("treeDocumentId",4096)} " +
            "FROM library_root WHERE rootId=?") { row ->
            row.bindText(1,member.rootId)
            if(!row.step()) refuse(DescriptorBatchResult.Changed)
            val budget = DescriptorClosurePlans.StringBudget()
            if(number(row,0) != member.availabilityRevision || text(row,2,64,budget) != member.availability) refuse(DescriptorBatchResult.Changed)
            RootScopeDescriptor(text(row,4,256,budget),text(row,6,256,budget),text(row,8,4096,budget))
        }
    private suspend fun requireTerminalFailure(db: PooledConnection, member: ScanActionMember) {
        val id = requireNotNull(member.requestedGenerationId).toString()
        val exists = db.usePrepared("SELECT 1 FROM scan_generation WHERE generationId=?") { it.bindText(1,id); it.step() }
        if(!exists) return
        val terminal = db.usePrepared("SELECT 1 FROM scan_generation g JOIN scan_admission_checkpoint c " +
            "ON c.generationId=g.generationId AND c.rootId=g.rootId WHERE g.generationId=? AND g.rootId=? " +
            "AND g.rootAvailabilityRevision=? AND c.phase='terminal' AND c.terminalReason IS NOT NULL " +
            "AND c.terminalReason<>'' AND c.terminalReason<>'completed_frontier'") {
            it.bindText(1,id); it.bindText(2,member.rootId); it.bindLong(3,member.availabilityRevision); it.step()
        }
        if(!terminal) refuse(DescriptorBatchResult.Changed)
    }

    private fun textColumn(name: String, limit: Int) =
        "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END,typeof($name)"
    private fun text(row: SQLiteStatement, index: Int, limit: Int, budget: DescriptorClosurePlans.StringBudget): String? {
        if(row.getText(index+1) == "null") return null
        if(row.getText(index+1) != "text" || row.isNull(index)) refuse()
        return row.getText(index).also { if(!budget.text(it,limit)) refuse() }
    }
    private fun number(row: SQLiteStatement, index: Int): Long? {
        if(row.getText(index+1) == "null") return null
        if(row.getText(index+1) != "integer") refuse()
        return row.getLong(index)
    }
    private fun uuid(value: String): UUID = try { UUID.fromString(value).takeIf { it.toString() == value } ?: refuse() }
        catch(_: IllegalArgumentException) { refuse() }
    private fun refuse(result: DescriptorBatchResult = DescriptorBatchResult.Ineligible): Nothing = throw DescriptorBatchRejected(result)
}
