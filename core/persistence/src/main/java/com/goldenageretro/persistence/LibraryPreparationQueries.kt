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

internal class LibraryPreparationRejected(val result: LibraryPreparationResult) : RuntimeException()

/** Bounded typed progress and exact derived writes. All authority comes from the enclosing writer. */
internal object LibraryPreparationQueries {
    const val ROOT_PAGE_SIZE = 128
    private val columns = listOf("actionId", "attemptId", "ownerGeneration", "registryRevision", "actionRevision",
        "nextScanSequence", "evidenceRevision", "preparationRevision", "phase", "afterRootId", "currentRootId",
        "currentGenerationId", "currentRootAvailabilityRevision", "currentReceiptRevision", "afterDocumentId",
        "capturedRootCount", "completedRootCount", "observationCount", "boundCount", "directoryCount", "unresolvedCount")
    private val textLimits = mapOf(0 to 36, 1 to 36, 2 to 36, 8 to 16, 9 to 256, 10 to 256, 11 to 36, 14 to 4096)
    private val projection = columns.mapIndexed { index, name -> textLimits[index]?.let { textColumn(name,it) }
        ?: "CASE WHEN typeof($name)='integer' THEN $name ELSE NULL END,typeof($name)" }.joinToString(",")

    suspend fun read(db: PooledConnection, id: UUID): LibraryPreparationRow? = db.usePrepared(
        "SELECT $projection FROM library_preparation WHERE actionId=?",
    ) { row ->
        row.bindText(1,id.toString())
        if (!row.step()) return@usePrepared null
        val strings = DescriptorClosurePlans.StringBudget()
        fun text(index: Int, optional: Boolean = false): String? {
            val type = row.getText(index*2+1)
            if (optional && type == "null") return null
            if (type != "text" || row.isNull(index*2)) refuse()
            return row.getText(index*2).also { if (!strings.text(it,requireNotNull(textLimits[index]))) refuse() }
        }
        fun number(index: Int, optional: Boolean = false): Long? {
            val type = row.getText(index*2+1)
            if (optional && type == "null") return null
            if (type != "integer" || row.isNull(index*2)) refuse()
            return row.getLong(index*2)
        }
        val state = LibraryPreparationRow(requireNotNull(text(0)),requireNotNull(text(1)),requireNotNull(text(2)),
            requireNotNull(number(3)),requireNotNull(number(4)),requireNotNull(number(5)),requireNotNull(number(6)),
            requireNotNull(number(7)),requireNotNull(text(8)),text(9,true),text(10,true),text(11,true),number(12,true),
            number(13,true),text(14,true),requireNotNull(number(15)),requireNotNull(number(16)),requireNotNull(number(17)),
            requireNotNull(number(18)),requireNotNull(number(19)),requireNotNull(number(20)))
        validate(state)
        state
    }

    private fun validate(s: LibraryPreparationRow) {
        uuid(s.actionId); uuid(s.attemptId); uuid(s.ownerGeneration)
        s.currentGenerationId?.let(::uuid)
        if (s.registryRevision < 0 || s.actionRevision <= 0 || s.nextScanSequence <= 0 || s.preparationRevision <= 0 ||
            s.evidenceRevision < 0 || s.evidenceRevision == Long.MAX_VALUE ||
            listOf(s.capturedRootCount,s.completedRootCount,s.observationCount,s.boundCount,s.directoryCount,s.unresolvedCount).any { it < 0 } ||
            s.completedRootCount > s.capturedRootCount || s.observationCount != sum(sum(s.boundCount,s.directoryCount),s.unresolvedCount)) refuse()
        if (s.phase == "observations") {
            if (s.currentRootId == null || s.currentGenerationId == null || (s.currentRootAvailabilityRevision ?: 0) <= 0 ||
                (s.currentReceiptRevision ?: 0) <= 0 || s.completedRootCount >= s.capturedRootCount) refuse()
        } else if (s.currentRootId != null || s.currentGenerationId != null || s.currentRootAvailabilityRevision != null ||
            s.currentReceiptRevision != null || s.afterDocumentId != null) refuse()
        when (s.phase) {
            "roots" -> if (s.completedRootCount != 0L || s.observationCount != 0L || (s.afterRootId == null) != (s.capturedRootCount == 0L)) refuse()
            "select_root", "observations", "complete" -> {
                if ((s.afterRootId == null) != (s.completedRootCount == 0L)) refuse()
                if (s.phase == "complete" && s.completedRootCount != s.capturedRootCount) refuse()
            }
            else -> refuse()
        }
    }

    suspend fun write(db: PooledConnection, value: LibraryPreparationRow, insert: Boolean) {
        validate(value)
        val sql = if (insert) "INSERT INTO library_preparation(${columns.joinToString(",")}) VALUES (${columns.joinToString(",") { "?" }})"
            else "UPDATE library_preparation SET ${columns.joinToString(",") { "$it=?" }} WHERE actionId=?"
        db.usePrepared(sql) { row ->
            val values = listOf(value.actionId,value.attemptId,value.ownerGeneration,value.registryRevision,value.actionRevision,
                value.nextScanSequence,value.evidenceRevision,value.preparationRevision,value.phase,value.afterRootId,value.currentRootId,
                value.currentGenerationId,value.currentRootAvailabilityRevision,value.currentReceiptRevision,value.afterDocumentId,
                value.capturedRootCount,value.completedRootCount,value.observationCount,value.boundCount,value.directoryCount,value.unresolvedCount)
            values.forEachIndexed { index, field -> when (field) {
                null -> row.bindNull(index+1)
                is String -> row.bindText(index+1,field)
                is Long -> row.bindLong(index+1,field)
                else -> error("Unexpected preparation field")
            } }
            if (!insert) row.bindText(22,value.actionId)
            row.step()
        }
        wroteOne(db)
        if (read(db,uuid(value.actionId)) != value) refuse(LibraryPreparationResult.ConstraintRefused)
    }

    /** Complete-only consumer boundary until partial publication is qualified. */
    suspend fun roots(db: PooledConnection, action: ScanActionSnapshot, after: String?, limit: Int): List<ScanPublicationReceipt> =
        ScanActionScopeQueries.page(db,action,after,limit).map { it.receipt ?: refuse() }

    suspend fun directory(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String) =
        item(db,state,receipt,document,null)

    suspend fun bound(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, binding: LocalSourceBinding) =
        item(db,state,receipt,document,owner(binding))

    /** A carried result (baseline 33): bound to its own folder, exactly as the published build bound it. */
    suspend fun carried(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, gameId: String) =
        item(db,state,receipt,document,gameId to receipt.rootId)

    suspend fun unresolved(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String,
        reason: LibraryPreparationUnresolvedReason) = item(db,state,receipt,document,null,reason)

    private fun owner(binding: LocalSourceBinding?) = binding?.let { it.identity.gameId.toString() to it.evidence.discovery.candidateReceipt.rootId }

    private suspend fun item(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, owner: Pair<String,String>?, reason: LibraryPreparationUnresolvedReason? = null) {
        db.usePrepared("INSERT INTO library_preparation_item(actionId,rootId,documentId,attemptId,generationId," +
            "rootAvailabilityRevision,receiptRevision,kind,gameId,ownerRootId,reason) VALUES (?,?,?,?,?,?,?,?,?,?,?) " +
            "ON CONFLICT(actionId,rootId,documentId) DO UPDATE SET attemptId=excluded.attemptId,generationId=excluded.generationId," +
            "kind=excluded.kind,rootAvailabilityRevision=excluded.rootAvailabilityRevision,receiptRevision=excluded.receiptRevision," +
            "reason=excluded.reason,gameId=excluded.gameId,ownerRootId=excluded.ownerRootId WHERE library_preparation_item.attemptId<>excluded.attemptId") {
            bindItem(it,state,receipt,document,owner,reason); it.step()
        }
        wroteOne(db)
        exact(db,state,receipt,document,owner,reason)
    }

    suspend fun exactItem(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, binding: LocalSourceBinding?, reason: LibraryPreparationUnresolvedReason? = null) =
        exact(db,state,receipt,document,owner(binding),reason)

    suspend fun exactCarried(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, gameId: String) =
        exact(db,state,receipt,document,gameId to receipt.rootId,null)

    private suspend fun exact(db: PooledConnection, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, owner: Pair<String,String>?, reason: LibraryPreparationUnresolvedReason?) {
        val exact = db.usePrepared("SELECT 1 FROM library_preparation_item WHERE actionId=? AND rootId=? AND documentId=? " +
            "AND attemptId=? AND generationId=? AND rootAvailabilityRevision=? AND receiptRevision=? AND kind=? AND gameId IS ? AND ownerRootId IS ? " +
            "AND typeof(rootAvailabilityRevision)='integer' AND typeof(receiptRevision)='integer' AND reason IS ?") {
            bindItem(it,state,receipt,document,owner,reason); it.step()
        }
        if (!exact) refuse(LibraryPreparationResult.ConstraintRefused)
    }

    private fun bindItem(row: SQLiteStatement, state: LibraryPreparationRow, receipt: ScanPublicationReceipt, document: String, owner: Pair<String,String>?, reason: LibraryPreparationUnresolvedReason?) {
        check(owner == null || reason == null)
        row.bindText(1,state.actionId); row.bindText(2,receipt.rootId); row.bindText(3,document); row.bindText(4,state.attemptId)
        row.bindText(5,receipt.generationId.toString()); row.bindLong(6,receipt.rootAvailabilityRevision); row.bindLong(7,receipt.receiptRevision)
        row.bindText(8,if(reason != null) "unresolved" else if(owner == null) "directory" else "bound")
        if (owner == null) { row.bindNull(9); row.bindNull(10) }
        else { row.bindText(9,owner.first); row.bindText(10,owner.second) }
        if(reason == null) row.bindNull(11) else row.bindText(11,reason.name)
    }
    suspend fun wroteOne(db: PooledConnection) {
        if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L) refuse(LibraryPreparationResult.ConstraintRefused)
    }
    suspend fun totalChanges(db: PooledConnection): Long = db.usePrepared("SELECT total_changes()") {
        check(it.step()); it.getLong(0).also { count -> if (count < 0) refuse(LibraryPreparationResult.CapacityRefused) }
    }
    fun receipt(s: LibraryPreparationRow) = ScanPublicationReceipt(requireNotNull(s.currentRootId),uuid(requireNotNull(s.currentGenerationId)),
        requireNotNull(s.currentRootAvailabilityRevision),requireNotNull(s.currentReceiptRevision))
    fun sum(a: Long, b: Long): Long = try { Math.addExact(a,b) } catch (_: ArithmeticException) { refuse(LibraryPreparationResult.CapacityRefused) }
    fun uuid(value: String): UUID = try { UUID.fromString(value).takeIf { it.toString() == value } ?: refuse() }
        catch (_: IllegalArgumentException) { refuse() }
    fun refuse(result: LibraryPreparationResult = LibraryPreparationResult.Ineligible): Nothing = throw LibraryPreparationRejected(result)
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END,typeof($name)"
}
