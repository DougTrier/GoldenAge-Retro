/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.ScanActionTransactions.row
import com.goldenageretro.persistence.ScanActionTransactions.update
import java.util.UUID
import androidx.room.PooledConnection
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Saved progress only. A loaded action cannot resume provider work by itself. */
internal data class ScanActionSnapshot(val actionId: UUID, val registryRevision: Long, val phase: String,
    val afterRootId: String?, val revision: Long)

internal sealed interface ScanActionMembershipResult {
    data class Found(val action: ScanActionSnapshot) : ScanActionMembershipResult
    data class Busy(val actionId: UUID) : ScanActionMembershipResult
    data class Changed(val action: ScanActionSnapshot) : ScanActionMembershipResult
    data object Missing : ScanActionMembershipResult
    data object RegistryChanged : ScanActionMembershipResult
    data object Ineligible : ScanActionMembershipResult
    data object StoreChanged : ScanActionMembershipResult
    data object Cancelled : ScanActionMembershipResult
}

/** Bounded membership capture; it never starts a scan, provider, timer, result projection or restart. */
internal class ScanActionMembership private constructor(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
    private val checkpoint: () -> Unit,
) {
    companion object {
        const val PAGE_SIZE = 128
        suspend fun forStore(store: DurableStore): ScanActionMembership = ScanActionMembership(store, store.snapshot().generation, {})
        internal suspend fun forStoreWithCheckpoint(store: DurableStore, checkpoint: () -> Unit): ScanActionMembership =
            ScanActionMembership(store, store.snapshot().generation, checkpoint)
    }

    /** Whether this action's library build was published (a finished scan still holding the active slot). */
    suspend fun published(actionId: UUID): Boolean = store.assetTransaction { meta ->
        meta.generation == ownerGeneration.toString() && usePrepared(
            "SELECT 1 FROM library_projection_build WHERE actionId=? AND phase='published'") { it.bindText(1, actionId.toString()); it.step() }
    }

    /** Whether a stopped scan kept prepared results the next scan carries (INV-176); null when the store changed. */
    suspend fun stoppedWorkKept(): Boolean? = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) null else usePrepared(PreparationCarry.STOPPED_WORK_SQL) { it.step() }
    }

    /** Records that this action was started with Start fresh scan (IMPLEMENTATION-BASELINE-35). */
    suspend fun markFresh(actionId: UUID): Boolean = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction false
        val exists = usePrepared("SELECT 1 FROM scan_action WHERE actionId=?") { it.bindText(1, actionId.toString()); it.step() }
        if (exists) ScanActionFresh.mark(this, actionId.toString())
        exists
    }

    suspend fun begin(actionId: UUID): ScanActionMembershipResult = mutate { caller -> store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction ScanActionMembershipResult.StoreChanged
        row(actionId)?.let { return@assetTransaction result(it) }
        val active = usePrepared("SELECT actionId FROM scan_action WHERE activeSlot=1") { if (it.step()) it.getText(0) else null }
        if (active != null) return@assetTransaction runCatching { ScanActionMembershipResult.Busy(UUID.fromString(active)) }
            .getOrDefault(ScanActionMembershipResult.Ineligible)
        val epoch = RootRegistryEpoch.current(this) ?: return@assetTransaction ScanActionMembershipResult.Ineligible
        val nextSequence=ScanAdmissionSequence.initializeForAction(this)
        usePrepared("INSERT INTO scan_action(actionId,registryRevision,phase,afterRootId,actionRevision,activeSlot) VALUES (?,?,'collecting',NULL,1,1)") {
            it.bindText(1, actionId.toString()); it.bindLong(2, epoch); it.step()
        }
        wroteOne(this)
        val created = ScanActionSnapshot(actionId, epoch, "collecting", null, 1)
        verifyAction(this, created, true)
        if (usePrepared("SELECT 1 FROM scan_action_root WHERE actionId=? LIMIT 1") { it.bindText(1,actionId.toString()); it.step() }) reject()
        verifyOwner(this)
        if(ScanAdmissionSequence.observe(this)!=nextSequence) reject()
        if (RootRegistryEpoch.current(this) != epoch) reject(ScanActionMembershipResult.RegistryChanged)
        caller.ensureActive()
        ScanActionMembershipResult.Found(created)
    } }

    suspend fun read(actionId: UUID): ScanActionMembershipResult = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) ScanActionMembershipResult.StoreChanged
        else row(actionId)?.let(::result) ?: ScanActionMembershipResult.Missing
    }

    /** Saved active slot only; discovering it never restarts capture, traversal or reconciliation. */
    suspend fun active(): ScanActionMembershipResult = store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction ScanActionMembershipResult.StoreChanged
        val raw = usePrepared("SELECT actionId FROM scan_action WHERE activeSlot=1") { if (it.step()) it.getText(0) else null }
            ?: return@assetTransaction ScanActionMembershipResult.Missing
        val id = runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw }
            ?: return@assetTransaction ScanActionMembershipResult.Ineligible
        row(id)?.let(::result) ?: ScanActionMembershipResult.Ineligible
    }

    suspend fun captureNext(actionId: UUID, expectedRevision: Long): ScanActionMembershipResult = mutate { caller ->
        val outcome = store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction ScanActionMembershipResult.StoreChanged
            val row = row(actionId) ?: return@assetTransaction ScanActionMembershipResult.Missing
            val snapshot = row.snapshot() ?: return@assetTransaction ScanActionMembershipResult.Ineligible
            if (snapshot.revision != expectedRevision) return@assetTransaction ScanActionMembershipResult.Changed(snapshot)
            if (snapshot.phase != "collecting" || row.activeSlot != 1L || expectedRevision == Long.MAX_VALUE) return@assetTransaction ScanActionMembershipResult.Ineligible
            val epoch = RootRegistryEpoch.current(this) ?: return@assetTransaction ScanActionMembershipResult.Ineligible
            if (snapshot.registryRevision != epoch) return@assetTransaction ScanActionMembershipResult.RegistryChanged
            caller.ensureActive()
            val predicate = " WHERE ${LibraryFolderScopeQueries.NOT_MEMBER}" + if (snapshot.afterRootId == null) "" else " AND rootId>?"
            val roots = usePrepared("SELECT ${textColumn("rootId",256)},CASE WHEN typeof(availabilityRevision)='integer' THEN availabilityRevision ELSE NULL END,${textColumn("availability",64)} FROM library_root$predicate ORDER BY rootId LIMIT ${PAGE_SIZE + 1}") {
                snapshot.afterRootId?.let { cursor -> it.bindText(1, cursor) }
                buildList { while (it.step()) {
                    if ((0..2).any(it::isNull)) reject()
                    add(CapturedRoot(it.getText(0), it.getLong(1), it.getText(2)))
                } }
            }
            val strings = DescriptorClosurePlans.StringBudget()
            if (roots.any { !strings.text(it.id,256) || it.revision <= 0 || !strings.text(it.availability,64) }) {
                return@assetTransaction ScanActionMembershipResult.Ineligible
            }
            val members = roots.take(PAGE_SIZE)
            for (root in members) {
                checkpoint()
                caller.ensureActive()
                usePrepared("INSERT INTO scan_action_root(actionId,rootId,availabilityRevision,availability,phase,requestedGenerationId,receiptRevision) VALUES (?,?,?,?,'captured',NULL,NULL)") { statement ->
                    statement.bindText(1, actionId.toString()); statement.bindText(2, root.id)
                    statement.bindLong(3, root.revision); statement.bindText(4, root.availability)
                    statement.step()
                }
                wroteOne(this)
            }
            verifyMembers(this, actionId, snapshot.afterRootId, members)
            verifyAction(this, snapshot, true)
            val next = snapshot.copy(phase = if (roots.size > PAGE_SIZE) "collecting" else "sealed",
                afterRootId = members.lastOrNull()?.id ?: snapshot.afterRootId, revision = expectedRevision + 1)
            update(next, active = true)
            wroteOne(this); verifyAction(this, next, true); verifyOwner(this)
            if (RootRegistryEpoch.current(this) != epoch) reject(ScanActionMembershipResult.RegistryChanged)
            caller.ensureActive()
            ScanActionMembershipResult.Found(next)
        }
        caller.ensureActive()
        outcome
    }

    /** Explicit stop preserves every captured member and releases only the active-action slot. */
    suspend fun stop(actionId: UUID, expectedRevision: Long): ScanActionMembershipResult = mutate { caller -> store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction ScanActionMembershipResult.StoreChanged
        val row = row(actionId) ?: return@assetTransaction ScanActionMembershipResult.Missing
        val snapshot = row.snapshot() ?: return@assetTransaction ScanActionMembershipResult.Ineligible
        if (snapshot.phase == "stopped") return@assetTransaction ScanActionMembershipResult.Found(snapshot)
        if (snapshot.revision != expectedRevision) return@assetTransaction ScanActionMembershipResult.Changed(snapshot)
        if (row.activeSlot != 1L || expectedRevision == Long.MAX_VALUE) return@assetTransaction ScanActionMembershipResult.Ineligible
        val stopped = snapshot.copy(phase = "stopped", revision = expectedRevision + 1)
        update(stopped, active = false)
        wroteOne(this); verifyAction(this, stopped, false); verifyOwner(this); caller.ensureActive()
        ScanActionMembershipResult.Found(stopped)
    } }

    private suspend fun verifyMembers(db: PooledConnection, action: UUID, after: String?, expected: List<CapturedRoot>) {
        val seek = if (after == null) "" else " AND rootId>?"
        val actual = db.usePrepared("SELECT ${textColumn("rootId",256)},CASE WHEN typeof(availabilityRevision)='integer' THEN availabilityRevision ELSE NULL END," +
            "${textColumn("availability",64)},phase,requestedGenerationId,receiptRevision FROM scan_action_root WHERE actionId=?$seek ORDER BY rootId LIMIT ${PAGE_SIZE + 1}") {
            it.bindText(1, action.toString()); after?.let { cursor -> it.bindText(2,cursor) }
            buildList { while (it.step()) {
                if ((0..2).any(it::isNull) || it.getText(3) != "captured" || !it.isNull(4) || !it.isNull(5)) reject()
                add(CapturedRoot(it.getText(0),it.getLong(1),it.getText(2)))
            } }
        }
        if (actual != expected) reject()
    }
    private suspend fun verifyAction(db: PooledConnection, expected: ScanActionSnapshot, active: Boolean) {
        val row = db.row(expected.actionId) ?: reject()
        if (row.snapshot() != expected || row.activeSlot != if (active) 1L else null) reject()
    }
    private suspend fun verifyOwner(db: PooledConnection) {
        val owned = db.usePrepared("SELECT ${textColumn("generation",36)} FROM store_meta WHERE id=1") {
            it.step() && !it.isNull(0) && it.getText(0) == ownerGeneration.toString()
        }
        if (!owned) reject(ScanActionMembershipResult.StoreChanged)
    }
    private suspend fun wroteOne(db: PooledConnection) {
        if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L) reject()
    }
    private fun textColumn(name: String, limit: Int) = "CASE WHEN typeof($name)='text' AND length(CAST($name AS BLOB))<=${limit*4} THEN $name ELSE NULL END"
    private class Rejected(val result: ScanActionMembershipResult) : RuntimeException()
    private fun reject(result: ScanActionMembershipResult = ScanActionMembershipResult.Ineligible): Nothing = throw Rejected(result)
    private suspend fun mutate(block: suspend (CoroutineContext) -> ScanActionMembershipResult): ScanActionMembershipResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        block(caller).also { caller.ensureActive() }
    } catch (failure: Rejected) { failure.result }
      catch (_: CancellationException) { ScanActionMembershipResult.Cancelled }
      catch (_: android.database.SQLException) { ScanActionMembershipResult.Ineligible }
      catch (_: ScanSequenceRejected) { ScanActionMembershipResult.Ineligible }

    private fun result(row: ScanActionStateRow): ScanActionMembershipResult = row.snapshot()?.let(ScanActionMembershipResult::Found)
        ?: ScanActionMembershipResult.Ineligible

    private data class CapturedRoot(val id: String, val revision: Long, val availability: String)
}
