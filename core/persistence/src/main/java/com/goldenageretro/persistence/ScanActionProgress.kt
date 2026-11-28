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
import com.goldenageretro.persistence.ScanActionTransactions.row
import com.goldenageretro.persistence.ScanActionTransactions.update
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Durable root progress, never a live scheduler permit or permission to query a provider. */
internal data class ScanActionMember(val rootId: String, val availabilityRevision: Long, val availability: String,
    val phase: String, val requestedGenerationId: UUID?, val receiptRevision: Long?)

internal sealed interface ScanActionProgressResult {
    data class Requested(val action: ScanActionSnapshot, val request: ScanGenerationRequest) : ScanActionProgressResult
    data class Recorded(val action: ScanActionSnapshot, val member: ScanActionMember) : ScanActionProgressResult
    data class Page(val action: ScanActionSnapshot, val members: List<ScanActionMember>, val nextRootId: String?) : ScanActionProgressResult
    data class Barrier(val action: ScanActionSnapshot, val completeScope: Boolean) : ScanActionProgressResult
    data class Waiting(val action: ScanActionSnapshot) : ScanActionProgressResult
    data class Changed(val action: ScanActionSnapshot) : ScanActionProgressResult
    data object Missing : ScanActionProgressResult
    data object RegistryChanged : ScanActionProgressResult
    data object Ineligible : ScanActionProgressResult
    data object StoreChanged : ScanActionProgressResult
    data object Cancelled : ScanActionProgressResult
}

/** One explicit action's store-owned progression. Reopening this object starts no work. */
internal class ScanActionProgress private constructor(private val store: DurableStore, private val ownerGeneration: UUID,
    private val beforeCommit: () -> Unit, private val afterRecoveredReceipt: () -> Unit) {
    companion object {
        const val PAGE_SIZE = 128
        private fun textColumn(name: String, byteLimit: Int) =
            "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=$byteLimit THEN $name ELSE NULL END"
        private val MEMBER_COLUMNS = listOf(textColumn("rootId", 1024),
            "CASE WHEN typeof(availabilityRevision)='integer' THEN availabilityRevision ELSE NULL END",
            textColumn("availability", 256), textColumn("phase", 64), textColumn("requestedGenerationId", 36),
            "CASE WHEN typeof(receiptRevision)='integer' THEN receiptRevision ELSE NULL END",
            "CASE WHEN (requestedGenerationId IS NULL OR (typeof(requestedGenerationId)='text' AND length(CAST(requestedGenerationId AS BLOB))<=36)) " +
                "AND (receiptRevision IS NULL OR typeof(receiptRevision)='integer') THEN 1 ELSE 0 END").joinToString(",")
        private val ROOT_PHASES = setOf("captured", "requested", "completed", "unavailable", "failed")
        suspend fun forStore(store: DurableStore): ScanActionProgress = ScanActionProgress(store, store.snapshot().generation, {}, {})
        internal suspend fun forStoreWithCheckpoint(store: DurableStore, checkpoint: () -> Unit): ScanActionProgress =
            ScanActionProgress(store, store.snapshot().generation, checkpoint, {})
        internal suspend fun forStoreWithRecoveryCheckpoint(store: DurableStore, checkpoint: () -> Unit): ScanActionProgress =
            ScanActionProgress(store, store.snapshot().generation, {}, checkpoint)
    }

    /** Phase-indexed exclusive seek; callers keep separate cursors for separate phases. */
    suspend fun page(actionId: UUID, expectedRevision: Long, phase: String, afterRootId: String? = null): ScanActionProgressResult =
        transact(actionId, expectedRevision) { action ->
            if (phase !in ROOT_PHASES || afterRootId?.let { !validId(it) } == true) return@transact ScanActionProgressResult.Ineligible
            val seek = if (afterRootId == null) "" else " AND rootId>?"
            val members = usePrepared("SELECT $MEMBER_COLUMNS " +
                "FROM scan_action_root WHERE actionId=? AND phase=?$seek ORDER BY rootId LIMIT ${PAGE_SIZE + 1}") {
                it.bindText(1, actionId.toString()); it.bindText(2, phase)
                afterRootId?.let { cursor -> it.bindText(3, cursor) }
                buildList { while (it.step()) add(readMember(it)) }
            }
            if (members.any { it == null }) return@transact ScanActionProgressResult.Ineligible
            val page = members.filterNotNull().take(PAGE_SIZE)
            ScanActionProgressResult.Page(action, page, if (members.size > PAGE_SIZE) page.last().rootId else null)
        }

    /** One exact member lookup for comparing recovered core work with saved action membership. */
    suspend fun inspect(actionId: UUID, expectedRevision: Long, rootId: String): ScanActionProgressResult =
        transact(actionId, expectedRevision) { action ->
            if (!validId(rootId)) return@transact ScanActionProgressResult.Ineligible
            val member = member(actionId, rootId)
            if (member != null) ScanActionProgressResult.Recorded(action, member)
            else if (usePrepared("SELECT 1 FROM scan_action_root WHERE actionId=? AND rootId=?") {
                    it.bindText(1, actionId.toString()); it.bindText(2, rootId); it.step()
                }) ScanActionProgressResult.Ineligible else ScanActionProgressResult.Missing
        }

    /** First request saves its UUID before returning; retries with current CAS reuse it exactly. */
    suspend fun request(actionId: UUID, expectedRevision: Long, rootId: String): ScanActionProgressResult =
        transact(actionId, expectedRevision) { action ->
            if (action.phase != "sealed" || !validId(rootId)) return@transact ScanActionProgressResult.Ineligible
            val member = member(actionId, rootId) ?: return@transact ScanActionProgressResult.Ineligible
            if (member.phase !in setOf("captured", "requested", "unavailable")) return@transact ScanActionProgressResult.Ineligible
            val root = usePrepared("SELECT CASE WHEN typeof(availabilityRevision)='integer' THEN availabilityRevision ELSE NULL END," +
                textColumn("availability", 256) + "," + textColumn("treeDocumentId", 16384) + " FROM library_root WHERE rootId=?") {
                it.bindText(1, rootId)
                if (!it.step() || it.isNull(0) || it.isNull(1)) null else Triple(it.getLong(0), it.getText(1), if (it.isNull(2)) null else it.getText(2))
            } ?: return@transact ScanActionProgressResult.Ineligible
            if (root.first != member.availabilityRevision || root.second != member.availability) return@transact ScanActionProgressResult.Ineligible
            if (member.availability != "available") {
                val next = member.copy(phase = "unavailable")
                val advanced = if (member.phase == "unavailable") action else save(action, next)
                return@transact ScanActionProgressResult.Recorded(advanced, next)
            }
            val treeId = root.third
            if (treeId == null || !DescriptorClosurePlans.StringBudget().text(treeId, 4_096)) return@transact ScanActionProgressResult.Ineligible
            val next = member.copy(phase = "requested", requestedGenerationId = member.requestedGenerationId ?: UUID.randomUUID())
            val advanced = if (member.phase == "requested") action else save(action, next)
            ScanActionProgressResult.Requested(advanced,
                ScanGenerationRequest(checkNotNull(next.requestedGenerationId), rootId, member.availabilityRevision, treeId, 1))
        }

    /** A receipt is evidence only when its complete current root/generation still matches this member. */
    suspend fun acknowledge(actionId: UUID, expectedRevision: Long, receipt: ScanPublicationReceipt): ScanActionProgressResult =
        transact(actionId, expectedRevision, verifyReceipt = true) { action ->
            if (!validId(receipt.rootId)) return@transact ScanActionProgressResult.Ineligible
            val member = member(actionId, receipt.rootId) ?: return@transact ScanActionProgressResult.Ineligible
            if (member.phase !in setOf("requested", "completed") || member.availability != "available" ||
                member.requestedGenerationId != receipt.generationId || member.availabilityRevision != receipt.rootAvailabilityRevision ||
                receipt.receiptRevision <= 0 || !currentReceipt(receipt)) return@transact ScanActionProgressResult.Ineligible
            if (member.phase == "completed") {
                return@transact if (member.receiptRevision == receipt.receiptRevision) ScanActionProgressResult.Recorded(action, member)
                    else ScanActionProgressResult.Ineligible
            }
            if (action.phase != "sealed") return@transact ScanActionProgressResult.Ineligible
            val next = member.copy(phase = "completed", receiptRevision = receipt.receiptRevision)
            ScanActionProgressResult.Recorded(save(action, next), next)
        }

    /** Explicitly recovers only already complete saved work, with receipt and acknowledgment in one commit. */
    suspend fun recoverCompleted(actionId: UUID, expectedRevision: Long, rootId: String): ScanActionProgressResult =
        transact(actionId, expectedRevision, verifyReceipt = true) { action ->
            if (!validId(rootId)) return@transact ScanActionProgressResult.Ineligible
            val member = member(actionId, rootId) ?: return@transact ScanActionProgressResult.Ineligible
            if (member.phase !in setOf("requested", "completed")) return@transact ScanActionProgressResult.Ineligible
            val generationId = checkNotNull(member.requestedGenerationId)
            if (!completeGeneration(rootId, generationId, member.availabilityRevision)) {
                return@transact if (member.phase == "requested" && canStillWait(member)) ScanActionProgressResult.Waiting(action)
                    else ScanActionProgressResult.Ineligible
            }
            val prior = ScanPublicationReceiptTransactions.receipt(this, rootId)
            if (member.phase == "completed") {
                return@transact if (prior == ScanPublicationReceipt(rootId, generationId, member.availabilityRevision,
                        checkNotNull(member.receiptRevision))) ScanActionProgressResult.Recorded(action, member)
                    else ScanActionProgressResult.Ineligible
            }
            if (action.phase != "sealed") return@transact ScanActionProgressResult.Ineligible
            val receipt = when (val admitted = ScanPublicationReceiptTransactions.admit(this, generationId, prior?.generationId)) {
                is ScanPublicationAdmissionResult.Admitted -> admitted.receipt
                is ScanPublicationAdmissionResult.AlreadyAdmitted -> admitted.receipt
                else -> throw RecoveryRejected()
            }
            afterRecoveredReceipt()
            if (receipt.rootId != rootId || receipt.generationId != generationId ||
                receipt.rootAvailabilityRevision != member.availabilityRevision || receipt.receiptRevision <= 0 ||
                !currentReceipt(receipt)) throw RecoveryRejected()
            val next = member.copy(phase = "completed", receiptRevision = receipt.receiptRevision)
            ScanActionProgressResult.Recorded(save(action, next), next)
        }

    /** Failed traversal stays explicit; it is not an empty receipt and cannot silently restart. */
    suspend fun fail(actionId: UUID, expectedRevision: Long, rootId: String, generationId: UUID): ScanActionProgressResult =
        transact(actionId, expectedRevision) { action ->
            if (action.phase != "sealed" || !validId(rootId)) return@transact ScanActionProgressResult.Ineligible
            val member = member(actionId, rootId) ?: return@transact ScanActionProgressResult.Ineligible
            if (member.phase !in setOf("requested", "failed") || member.requestedGenerationId != generationId) return@transact ScanActionProgressResult.Ineligible
            if (!failureIsTerminal(member)) return@transact ScanActionProgressResult.Ineligible
            val next = member.copy(phase = "failed")
            ScanActionProgressResult.Recorded(if (member.phase == "failed") action else save(action, next), next)
        }

    /** Saved readiness only. Every later item must freshly validate all ownership evidence. */
    suspend fun barrier(actionId: UUID, expectedRevision: Long): ScanActionProgressResult = transact(actionId, expectedRevision) { action ->
        if (!knownPhases(actionId)) return@transact ScanActionProgressResult.Ineligible
        if (remaining(actionId, "captured") || remaining(actionId, "requested")) return@transact ScanActionProgressResult.Waiting(action)
        val partial = remaining(actionId, "unavailable") || remaining(actionId, "failed")
        val phase = if (partial) "partial" else "ready"
        if (action.phase != "sealed" && action.phase != phase) return@transact ScanActionProgressResult.Ineligible
        val next = if (action.phase == phase) action else action.copy(phase = phase, revision = action.revision + 1).also { update(it, true); wroteOne(); verifyAction(it) }
        ScanActionProgressResult.Barrier(next, completeScope = !partial)
    }

    private suspend fun transact(actionId: UUID, expectedRevision: Long, verifyReceipt: Boolean = false,
        operation: suspend PooledConnection.(ScanActionSnapshot) -> ScanActionProgressResult): ScanActionProgressResult = try {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val result = store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction ScanActionProgressResult.StoreChanged
            val row = row(actionId) ?: return@assetTransaction ScanActionProgressResult.Missing
            val action = row.snapshot() ?: return@assetTransaction ScanActionProgressResult.Ineligible
            if (action.revision != expectedRevision) return@assetTransaction ScanActionProgressResult.Changed(action)
            if (action.phase !in setOf("sealed", "ready", "partial") || action.revision == Long.MAX_VALUE) return@assetTransaction ScanActionProgressResult.Ineligible
            val epoch = RootRegistryEpoch.current(this) ?: return@assetTransaction ScanActionProgressResult.Ineligible
            if (epoch != action.registryRevision) return@assetTransaction ScanActionProgressResult.RegistryChanged
            caller.ensureActive()
            val outcome = operation(action)
            beforeCommit()
            caller.ensureActive()
            val owner = usePrepared("SELECT ${textColumn("generation", 36)} FROM store_meta WHERE id=1") {
                if (it.step() && !it.isNull(0)) it.getText(0) else null
            }
            if (owner != ownerGeneration.toString()) throw RecoveryRejected(ScanActionProgressResult.StoreChanged)
            if (RootRegistryEpoch.current(this) != action.registryRevision) throw RecoveryRejected(ScanActionProgressResult.RegistryChanged)
            verifyOutcome(outcome, action, verifyReceipt)
            caller.ensureActive()
            outcome
        }
        caller.ensureActive()
        result
    } catch (_: CancellationException) { ScanActionProgressResult.Cancelled }
        catch (failure: RecoveryRejected) { failure.result }
        catch (failure: ScanPublicationReceiptRejected) {
            if (failure.result == ScanPublicationAdmissionResult.StoreChanged) ScanActionProgressResult.StoreChanged else ScanActionProgressResult.Ineligible
        }
        catch (_: android.database.SQLException) { ScanActionProgressResult.Ineligible }

    private suspend fun PooledConnection.save(action: ScanActionSnapshot, member: ScanActionMember): ScanActionSnapshot {
        usePrepared("UPDATE scan_action_root SET phase=?,requestedGenerationId=?,receiptRevision=? WHERE actionId=? AND rootId=?") {
            it.bindText(1, member.phase)
            if (member.requestedGenerationId == null) it.bindNull(2) else it.bindText(2, member.requestedGenerationId.toString())
            if (member.receiptRevision == null) it.bindNull(3) else it.bindLong(3, member.receiptRevision)
            it.bindText(4, action.actionId.toString()); it.bindText(5, member.rootId); it.step()
        }
        wroteOne()
        if (member(action.actionId, member.rootId) != member) throw RecoveryRejected()
        verifyAction(action)
        return action.copy(revision = action.revision + 1).also { next ->
            update(next, true); wroteOne(); verifyAction(next)
            if (member(action.actionId, member.rootId) != member) throw RecoveryRejected()
        }
    }

    private suspend fun PooledConnection.member(actionId: UUID, rootId: String): ScanActionMember? = usePrepared(
        "SELECT $MEMBER_COLUMNS FROM scan_action_root WHERE actionId=? AND rootId=?",
    ) { it.bindText(1, actionId.toString()); it.bindText(2, rootId); if (it.step()) readMember(it) else null }

    private fun readMember(row: androidx.sqlite.SQLiteStatement): ScanActionMember? {
        if ((0..3).any { row.isNull(it) } || row.getLong(6) != 1L) return null
        val generation = if (row.isNull(4)) null else {
            val raw = row.getText(4)
            runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw } ?: return null
        }
        val member = ScanActionMember(row.getText(0), row.getLong(1), row.getText(2), row.getText(3), generation, if (row.isNull(5)) null else row.getLong(5))
        if (!validId(member.rootId) || member.availabilityRevision <= 0 || !DescriptorClosurePlans.StringBudget().text(member.availability, 64) ||
            member.phase !in ROOT_PHASES) return null
        val requested = member.phase in setOf("requested", "completed", "failed")
        if (requested != (generation != null) || (requested && member.availability != "available") ||
            (member.phase == "unavailable" && member.availability == "available") ||
            (member.phase == "completed" && (member.receiptRevision == null || member.receiptRevision <= 0)) ||
            (member.phase != "completed" && member.receiptRevision != null)) return null
        return member
    }

    private suspend fun PooledConnection.remaining(actionId: UUID, phase: String): Boolean = usePrepared(
        "SELECT 1 FROM scan_action_root WHERE actionId=? AND phase=? LIMIT 1",
    ) { it.bindText(1, actionId.toString()); it.bindText(2, phase); it.step() }

    /** An intent that never started, or its exact terminal failure; live traversal cannot be skipped. */
    private suspend fun PooledConnection.failureIsTerminal(member: ScanActionMember): Boolean {
        val generation = checkNotNull(member.requestedGenerationId).toString()
        val exists = usePrepared("SELECT 1 FROM scan_generation WHERE generationId=?") { it.bindText(1, generation); it.step() }
        if (!exists) return true
        return usePrepared("SELECT 1 FROM scan_generation g JOIN scan_admission_checkpoint c ON c.generationId=g.generationId AND c.rootId=g.rootId " +
            "WHERE g.generationId=? AND g.rootId=? AND g.rootAvailabilityRevision=? AND c.phase='terminal' " +
            "AND c.terminalReason IS NOT NULL AND c.terminalReason<>'' AND c.terminalReason<>'completed_frontier'") {
            it.bindText(1, generation); it.bindText(2, member.rootId); it.bindLong(3, member.availabilityRevision); it.step()
        }
    }

    /** At most six index seeks; malformed phases cannot disappear from the readiness barrier. */
    private suspend fun PooledConnection.knownPhases(actionId: UUID): Boolean {
        var after: String? = null
        repeat(ROOT_PHASES.size + 1) {
            val seek = if (after == null) "" else " AND phase>?"
            val phase = usePrepared("SELECT phase FROM scan_action_root WHERE actionId=?$seek ORDER BY phase LIMIT 1") {
                it.bindText(1, actionId.toString()); after?.let { cursor -> it.bindText(2, cursor) }
                if (it.step()) it.getText(0) else null
            } ?: return true
            if (phase !in ROOT_PHASES) return false
            after = phase
        }
        return false
    }

    private suspend fun PooledConnection.currentReceipt(receipt: ScanPublicationReceipt): Boolean {
        val exact = usePrepared("SELECT 1 FROM scan_publication_receipt WHERE rootId=? AND generationId=? AND rootAvailabilityRevision=? AND receiptRevision=?") {
            it.bindText(1, receipt.rootId); it.bindText(2, receipt.generationId.toString())
            it.bindLong(3, receipt.rootAvailabilityRevision); it.bindLong(4, receipt.receiptRevision); it.step()
        }
        return exact && completeGeneration(receipt.rootId, receipt.generationId, receipt.rootAvailabilityRevision)
    }

    private suspend fun PooledConnection.completeGeneration(rootId: String, generationId: UUID, rootRevision: Long): Boolean = usePrepared(
        "SELECT 1 FROM scan_generation g JOIN library_root root ON root.rootId=g.rootId " +
            "WHERE g.rootId=? AND g.generationId=? AND g.rootAvailabilityRevision=? " +
            "AND root.availability='available' AND root.availabilityRevision=g.rootAvailabilityRevision AND g.state='complete_staged' " +
            "AND g.rootGrantUri IS root.grantUri AND g.rootAndroidProfile IS root.androidProfile " +
            "AND g.rootProviderAuthority IS root.providerAuthority AND g.rootTreeDocumentId IS root.treeDocumentId " +
            "AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=g.generationId AND f.state IN ('pending','leased')) " +
            "AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=g.rootId AND c.generationId=g.generationId " +
            "AND c.phase='terminal' AND c.terminalReason='completed_frontier')",
    ) {
        it.bindText(1, rootId); it.bindText(2, generationId.toString()); it.bindLong(3, rootRevision); it.step()
    }

    /** Absence/nonterminal state is waiting, but superseded, mismatched or failed evidence is not. */
    private suspend fun PooledConnection.canStillWait(member: ScanActionMember): Boolean {
        val generation = checkNotNull(member.requestedGenerationId).toString()
        val exists = usePrepared("SELECT 1 FROM scan_generation WHERE generationId=?") { it.bindText(1, generation); it.step() }
        if (!exists) return true
        return usePrepared("SELECT 1 FROM scan_generation g JOIN library_root root ON root.rootId=g.rootId " +
            "JOIN scan_admission_checkpoint c ON c.rootId=g.rootId AND c.generationId=g.generationId " +
            "WHERE g.generationId=? AND g.rootId=? AND g.rootAvailabilityRevision=? " +
            "AND root.availability='available' AND root.availabilityRevision=g.rootAvailabilityRevision " +
            "AND g.rootGrantUri IS root.grantUri AND g.rootAndroidProfile IS root.androidProfile " +
            "AND g.rootProviderAuthority IS root.providerAuthority AND g.rootTreeDocumentId IS root.treeDocumentId " +
            "AND g.state IN ('staging','cleaning') AND c.phase IN ('queued','attempt_charged') AND c.terminalReason IS NULL") {
            it.bindText(1, generation); it.bindText(2, member.rootId); it.bindLong(3, member.availabilityRevision); it.step()
        }
    }

    /** A finite rejection after receipt admission must roll back the complete writer transaction. */
    private class RecoveryRejected(val result: ScanActionProgressResult = ScanActionProgressResult.Ineligible) : IllegalStateException()

    private suspend fun PooledConnection.wroteOne() {
        if (!usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L }) throw RecoveryRejected()
    }

    private suspend fun PooledConnection.verifyAction(expected: ScanActionSnapshot) {
        val saved = row(expected.actionId)
        if (saved?.snapshot() != expected || saved.activeSlot != 1L) throw RecoveryRejected()
    }

    /** A later write or commit hook must not invalidate an earlier acknowledgment in this transaction. */
    private suspend fun PooledConnection.verifyOutcome(outcome: ScanActionProgressResult, original: ScanActionSnapshot, verifyReceipt: Boolean) {
        val expected = when (outcome) {
            is ScanActionProgressResult.Requested -> outcome.action
            is ScanActionProgressResult.Recorded -> outcome.action
            is ScanActionProgressResult.Barrier -> outcome.action
            is ScanActionProgressResult.Page -> outcome.action
            is ScanActionProgressResult.Waiting -> outcome.action
            else -> original
        }
        verifyAction(expected)
        when (outcome) {
            is ScanActionProgressResult.Requested -> {
                val request = outcome.request
                val saved = member(expected.actionId, request.rootId) ?: throw RecoveryRejected()
                if (saved.phase != "requested" || saved.requestedGenerationId != request.generationId ||
                    saved.availability != "available" || saved.availabilityRevision != request.rootAvailabilityRevision) throw RecoveryRejected()
                val exactRoot = usePrepared("SELECT 1 FROM library_root WHERE rootId=? AND availability='available' " +
                    "AND typeof(availabilityRevision)='integer' AND availabilityRevision=? AND treeDocumentId=?") {
                    it.bindText(1, request.rootId); it.bindLong(2, request.rootAvailabilityRevision); it.bindText(3, request.rootDocumentId); it.step()
                }
                if (!exactRoot) throw RecoveryRejected()
            }
            is ScanActionProgressResult.Recorded -> {
                val expectedMember = outcome.member
                if (member(expected.actionId, expectedMember.rootId) != expectedMember) throw RecoveryRejected()
                if (verifyReceipt && expectedMember.phase == "completed" && !currentReceipt(ScanPublicationReceipt(expectedMember.rootId,
                        checkNotNull(expectedMember.requestedGenerationId), expectedMember.availabilityRevision,
                        checkNotNull(expectedMember.receiptRevision)))) throw RecoveryRejected()
            }
            is ScanActionProgressResult.Barrier -> {
                val id = expected.actionId
                if (!knownPhases(id) || remaining(id, "captured") || remaining(id, "requested")) throw RecoveryRejected()
                val partial = remaining(id, "unavailable") || remaining(id, "failed")
                if (outcome.completeScope == partial || expected.phase != if (partial) "partial" else "ready") throw RecoveryRejected()
            }
            else -> Unit
        }
    }

    private fun validId(value: String): Boolean = DescriptorClosurePlans.StringBudget().text(value, 256)
}
