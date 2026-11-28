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
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Durable evidence that one exact root has a complete staged observation snapshot. */
internal data class ScanPublicationReceipt(val rootId: String, val generationId: UUID,
    val rootAvailabilityRevision: Long, val receiptRevision: Long)

/** Receipt outcomes deliberately distinguish incomplete evidence from a stale caller CAS. */
internal sealed interface ScanPublicationAdmissionResult {
    data class Admitted(val receipt: ScanPublicationReceipt) : ScanPublicationAdmissionResult
    data class AlreadyAdmitted(val receipt: ScanPublicationReceipt) : ScanPublicationAdmissionResult
    data class ReceiptChanged(val receipt: ScanPublicationReceipt?) : ScanPublicationAdmissionResult
    data object GenerationIneligible : ScanPublicationAdmissionResult
    data object StoreChanged : ScanPublicationAdmissionResult
}

/** Store-owned root receipt CAS. It reads no provider and cannot mutate content identities. */
internal class ScanPublicationReceipts internal constructor(private val store: DurableStore,
    internal val ownerGeneration: UUID, private val checkpoint: (String) -> Unit = {}) {
    suspend fun receipt(rootId: String): ScanPublicationReceipt? = store.assetTransaction { meta ->
        if (owns(meta)) ScanPublicationReceiptTransactions.receipt(this, rootId) else null
    }

    suspend fun admit(generationId: UUID, expectedPriorGenerationId: UUID?): ScanPublicationAdmissionResult {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val result = try {
            store.assetTransaction { meta ->
                caller.ensureActive()
                if (!owns(meta)) return@assetTransaction ScanPublicationAdmissionResult.StoreChanged
                val result = ScanPublicationReceiptTransactions.admit(this, generationId, expectedPriorGenerationId) {
                    checkpoint(it); caller.ensureActive()
                }
                if (ScanPublicationReceiptTransactions.owner(this) != ownerGeneration.toString()) {
                    throw ScanPublicationReceiptRejected(ScanPublicationAdmissionResult.StoreChanged)
                }
                caller.ensureActive()
                result
            }
        } catch (failure: ScanPublicationReceiptRejected) { failure.result }
          catch (_: android.database.SQLException) { ScanPublicationAdmissionResult.GenerationIneligible }
        caller.ensureActive()
        return result
    }

    private fun owns(meta: StoreMeta): Boolean = meta.generation == ownerGeneration.toString()
}

/** Post-write refusal must escape the enclosing transaction, including recovery's coupled acknowledgment. */
internal class ScanPublicationReceiptRejected(val result: ScanPublicationAdmissionResult = ScanPublicationAdmissionResult.GenerationIneligible) : IllegalStateException()

internal object ScanPublicationReceiptTransactions {
    private data class Retained(val present: Boolean, val receipt: ScanPublicationReceipt?)
    private data class Source(val rootId: String, val revision: Long, val grant: String,
        val profile: String, val authority: String, val tree: String)

    suspend fun receipt(db: PooledConnection, rootId: String): ScanPublicationReceipt? = retained(db, rootId).receipt

    private suspend fun retained(db: PooledConnection, rootId: String): Retained {
        if (!DescriptorClosurePlans.StringBudget().text(rootId, 256)) return Retained(false, null)
        return db.usePrepared("SELECT ${textColumn("rootId",256)},${textColumn("generationId",36)}," +
            "CASE WHEN typeof(rootAvailabilityRevision)='integer' THEN rootAvailabilityRevision ELSE NULL END," +
            "CASE WHEN typeof(receiptRevision)='integer' THEN receiptRevision ELSE NULL END " +
            "FROM scan_publication_receipt WHERE rootId=?") {
            it.bindText(1, rootId)
            if (!it.step()) Retained(false, null)
            else if ((0..3).any(it::isNull)) Retained(true, null)
            else {
                val raw = it.getText(1)
                val generation = runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { uuid -> uuid.toString() == raw }
                if (generation == null || it.getText(0) != rootId) Retained(true, null)
                else Retained(true, ScanPublicationReceipt(rootId, generation, it.getLong(2), it.getLong(3)))
            }
        }
    }

    suspend fun admit(db: PooledConnection, generationId: UUID, expectedPriorGenerationId: UUID?,
        checkpoint: (String) -> Unit = {}): ScanPublicationAdmissionResult {
        val originalOwner = owner(db) ?: throw ScanPublicationReceiptRejected(ScanPublicationAdmissionResult.StoreChanged)
        val source = source(db, generationId) ?: return ScanPublicationAdmissionResult.GenerationIneligible
        val retained = retained(db, source.rootId)
        val current = retained.receipt
        if (retained.present && (current == null || current.rootAvailabilityRevision <= 0L || current.receiptRevision <= 0L)) {
            return ScanPublicationAdmissionResult.GenerationIneligible
        }
        if (current?.generationId == generationId) {
            if (current.rootAvailabilityRevision != source.revision) return ScanPublicationAdmissionResult.GenerationIneligible
            checkpoint("commit")
            verify(db, originalOwner, source, current)
            return ScanPublicationAdmissionResult.AlreadyAdmitted(current)
        }
        if (current?.generationId != expectedPriorGenerationId) return ScanPublicationAdmissionResult.ReceiptChanged(current)
        if (current?.receiptRevision == Long.MAX_VALUE) return ScanPublicationAdmissionResult.GenerationIneligible
        val next = ScanPublicationReceipt(source.rootId, generationId, source.revision, (current?.receiptRevision ?: 0L) + 1L)
        checkpoint("validated")
        if (current == null) {
            db.usePrepared("INSERT INTO scan_publication_receipt(rootId,generationId,rootAvailabilityRevision,receiptRevision) VALUES (?,?,?,?)") {
                it.bindText(1, next.rootId); it.bindText(2, next.generationId.toString())
                it.bindLong(3, next.rootAvailabilityRevision); it.bindLong(4, next.receiptRevision); it.step()
            }
        } else {
            db.usePrepared("UPDATE scan_publication_receipt SET generationId=?,rootAvailabilityRevision=?,receiptRevision=? " +
                "WHERE rootId=? AND generationId=? AND receiptRevision=?") {
                it.bindText(1, next.generationId.toString()); it.bindLong(2, next.rootAvailabilityRevision); it.bindLong(3, next.receiptRevision)
                it.bindText(4, next.rootId); it.bindText(5, current.generationId.toString()); it.bindLong(6, current.receiptRevision); it.step()
            }
        }
        val written = db.usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L }
        if (!written) throw ScanPublicationReceiptRejected(if (current == null) ScanPublicationAdmissionResult.GenerationIneligible
            else ScanPublicationAdmissionResult.ReceiptChanged(current))
        checkpoint("receipt")
        verify(db, originalOwner, source, next)
        checkpoint("commit")
        verify(db, originalOwner, source, next)
        return ScanPublicationAdmissionResult.Admitted(next)
    }

    private suspend fun verify(db: PooledConnection, originalOwner: String, expectedSource: Source, expected: ScanPublicationReceipt) {
        if (owner(db) != originalOwner) throw ScanPublicationReceiptRejected(ScanPublicationAdmissionResult.StoreChanged)
        if (retained(db, expected.rootId).receipt != expected || source(db, expected.generationId) != expectedSource) {
            throw ScanPublicationReceiptRejected()
        }
    }

    /** Indexed existence probes retain complete-root semantics without counting every pending row. */
    private suspend fun source(db: PooledConnection, generationId: UUID): Source? {
        val source = db.usePrepared("SELECT ${textColumn("g.rootId",256)},g.rootAvailabilityRevision," +
            "${textColumn("g.rootGrantUri",16384)},${textColumn("g.rootAndroidProfile",256)}," +
            "${textColumn("g.rootProviderAuthority",256)},${textColumn("g.rootTreeDocumentId",4096)} " +
            "FROM scan_generation g JOIN library_root root ON root.rootId=g.rootId WHERE g.generationId=? AND g.state='complete_staged' " +
            "AND typeof(g.rootAvailabilityRevision)='integer' AND typeof(root.availabilityRevision)='integer' " +
            "AND root.availability='available' AND root.availabilityRevision=g.rootAvailabilityRevision " +
            "AND g.rootGrantUri IS root.grantUri AND g.rootAndroidProfile IS root.androidProfile " +
            "AND g.rootProviderAuthority IS root.providerAuthority AND g.rootTreeDocumentId IS root.treeDocumentId") {
            it.bindText(1, generationId.toString())
            if (!it.step() || (0..5).any(it::isNull)) null
            else Source(it.getText(0), it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5))
        } ?: return null
        val strings = DescriptorClosurePlans.StringBudget()
        if (source.revision <= 0 || !strings.text(source.rootId,256) || !strings.text(source.grant,16384) ||
            !strings.text(source.profile,256) || !strings.text(source.authority,256) || !strings.text(source.tree,4096)) return null
        val pending = db.usePrepared("SELECT 1 FROM scan_frontier WHERE generationId=? AND state IN ('pending','leased') LIMIT 1") {
            it.bindText(1, generationId.toString()); it.step()
        }
        val terminal = db.usePrepared("SELECT 1 FROM scan_admission_checkpoint WHERE rootId=? AND generationId=? " +
            "AND phase='terminal' AND terminalReason='completed_frontier' LIMIT 1") {
            it.bindText(1, source.rootId); it.bindText(2, generationId.toString()); it.step()
        }
        return source.takeIf { !pending && terminal }
    }

    internal suspend fun owner(db: PooledConnection): String? = db.usePrepared("SELECT ${textColumn("generation",36)} FROM store_meta WHERE id=1") {
        if (!it.step() || it.isNull(0)) null else it.getText(0)
    }
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END"
}
