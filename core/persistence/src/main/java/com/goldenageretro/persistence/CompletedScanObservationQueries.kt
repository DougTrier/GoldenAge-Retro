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

internal class CompletedObservationRejected(val result: CompletedObservationPageResult) : RuntimeException()

/** Shared bounded typed metadata reads; callers supply current root/action/store authority. */
internal object CompletedScanObservationQueries {
    suspend fun root(db: PooledConnection, receipt: ScanPublicationReceipt): RootScopeObservation {
        val budget = DescriptorClosurePlans.StringBudget()
        return db.usePrepared("SELECT ${textColumn("androidProfile",256)},${textColumn("providerAuthority",256)},${textColumn("treeDocumentId",4096)} FROM library_root WHERE rootId=?") {
            it.bindText(1, receipt.rootId)
            if (!it.step()) refuse(CompletedObservationPageResult.Changed)
            val profile = text(it,0,256,false,budget) ?: refuse(CompletedObservationPageResult.Ineligible)
            val authority = text(it,2,256,false,budget) ?: refuse(CompletedObservationPageResult.Ineligible)
            val tree = text(it,4,4096,false,budget) ?: refuse(CompletedObservationPageResult.Ineligible)
            RootScopeObservation(receipt.rootId,receipt.rootAvailabilityRevision,RootScopeDescriptor(profile,authority,tree))
        }
    }

    suspend fun page(db: PooledConnection, receipt: ScanPublicationReceipt, after: String?): List<CompletedScanObservation> =
        rows(db,receipt,after,false)

    suspend fun current(db: PooledConnection, receipt: ScanPublicationReceipt, documentId: String): CompletedScanObservation? =
        rows(db,receipt,documentId,true).singleOrNull()

    /** Indexed exclusive successor for one atomic preparation item; never materializes a full page. */
    suspend fun next(db: PooledConnection, receipt: ScanPublicationReceipt, after: String?): CompletedScanObservation? =
        rows(db,receipt,after,false,true).singleOrNull()

    private suspend fun rows(db: PooledConnection, receipt: ScanPublicationReceipt, after: String?, exact: Boolean, one: Boolean = false): List<CompletedScanObservation> {
        val seek = if (after == null) "" else if (exact) " AND o.documentId=?" else " AND o.documentId>?"
        val sql = "SELECT ${textColumn("o.documentId",4096)},${textColumn("o.parentDocumentId",4096)}," +
            "${textColumn("o.mimeType",512)},${textColumn("o.displayName",4096)}," +
            "o.sizeBytes,typeof(o.sizeBytes),o.lastModifiedMillis,typeof(o.lastModifiedMillis),o.flags,typeof(o.flags)," +
            "${textColumn("j.evidenceDigest",64)},${textColumn("j.grammar",32)} " +
            "FROM scan_observation o LEFT JOIN scan_descriptor_observation j ON j.generationId=o.generationId AND j.documentId=o.documentId " +
            "WHERE o.generationId=?$seek ORDER BY o.documentId LIMIT ${if (exact || one) 1 else CompletedScanObservationPages.PAGE_SIZE + 1}"
        val budget = DescriptorClosurePlans.StringBudget()
        return db.usePrepared(sql) {
            it.bindText(1,receipt.generationId.toString()); after?.let { cursor -> it.bindText(2,cursor) }
            buildList {
                while (it.step()) {
                    val id = text(it,0,4096,false,budget) ?: refuse(CompletedObservationPageResult.Ineligible)
                    val parent = text(it,2,4096,false,budget)
                    val mime = text(it,4,512,true,budget)
                    val name = text(it,6,4096,true,budget)
                    val row = ScanObservation(id,parent,mime,name,number(it,8),number(it,10),number(it,12))
                    val digest = text(it,14,64,false,budget)
                    val grammar = text(it,16,32,false,budget)
                    val format = name?.let(DescriptorEligibility::grammarForDisplayName)
                    if (format == null) {
                        if (digest != null || grammar != null) refuse(CompletedObservationPageResult.Ineligible)
                    } else if (grammar != format.name || digest != descriptorObservationEvidenceDigest(id,parent,mime,name,row.sizeBytes,row.lastModifiedMillis,row.flags)) {
                        refuse(CompletedObservationPageResult.Ineligible)
                    }
                    add(CompletedScanObservation(row,format))
                }
            }
        }
    }

    private fun text(row: SQLiteStatement, index: Int, limit: Int, allowEmpty: Boolean, budget: DescriptorClosurePlans.StringBudget): String? {
        if (row.getText(index+1) == "null") return null
        if (row.getText(index+1) != "text" || row.isNull(index)) refuse(CompletedObservationPageResult.Ineligible)
        return row.getText(index).also { if (!budget.text(it,limit,allowEmpty)) refuse(CompletedObservationPageResult.Ineligible) }
    }

    private fun number(row: SQLiteStatement, index: Int): Long? {
        if (row.getText(index+1) == "null") return null
        if (row.getText(index+1) != "integer") refuse(CompletedObservationPageResult.Ineligible)
        return row.getLong(index).also { if (it < 0) refuse(CompletedObservationPageResult.Ineligible) }
    }

    private fun refuse(result: CompletedObservationPageResult): Nothing = throw CompletedObservationRejected(result)
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit * 4} THEN $name ELSE NULL END,typeof($name)"
}
