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
import com.goldenageretro.persistence.LibraryProjectionQueries.refuse
import com.goldenageretro.persistence.LibraryProjectionQueries.sum
import com.goldenageretro.persistence.LibraryProjectionQueries.uuid
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface LibraryProjectionResult {
    /** Historical on inspect; mutations return only after the current source/output/head fences pass. */
    data class Found(val state: LibraryProjectionBuildRow) : LibraryProjectionResult
    data class NeedsRetained(val state: LibraryProjectionBuildRow) : LibraryProjectionResult
    data object Missing : LibraryProjectionResult
    data object Changed : LibraryProjectionResult
    data object Ineligible : LibraryProjectionResult
    data object StoreChanged : LibraryProjectionResult
    data object CapacityRefused : LibraryProjectionResult
    data object ConstraintRefused : LibraryProjectionResult
    data object Unavailable : LibraryProjectionResult
    data object Busy : LibraryProjectionResult
    data object Closed : LibraryProjectionResult
    data object Cancelled : LibraryProjectionResult
}

/** Store-derived bounded staging and atomic publication. No provider calls; format2 selects coherent retained groups before publication. */
internal class LibraryProjectionProgress private constructor(private val store: DurableStore, private val generation: UUID,
    private val budget: ReconciliationGrowthBudget, private val checkpoint: suspend (PooledConnection,String) -> Unit,
    entryWriter: LibraryProjectionEntries, private val projectionVersion: Long, clock: () -> Long = System::nanoTime) {
    private val active=AtomicBoolean(false)
    private val closed=AtomicBoolean(false)
    private val stages=LibraryProjectionStages(entryWriter,LibraryProjectionCoverage(store,generation),clock)
    private data class Frame(val action: ScanActionSnapshot, val preparation: LibraryPreparationRow,
        val head: LibraryProjectionHeadRow?, val output: Long)

    fun close() { closed.set(true) }

    suspend fun inspect(buildId: UUID): LibraryProjectionResult = operation { live ->
        store.assetTransaction {
            live(); owner(this)
            val row=LibraryProjectionQueries.read(this,buildId)
            live()
            row?.let(LibraryProjectionResult::Found) ?: LibraryProjectionResult.Missing
        }
    }

    /** Read-only active-build discovery. A returned row is historical until begin/restart rechecks it. */
    suspend fun inspectActive(): LibraryProjectionResult = operation { live ->
        store.assetTransaction {
            live(); owner(this)
            val row=LibraryProjectionQueries.active(this)
            live()
            row?.let(LibraryProjectionResult::Found) ?: LibraryProjectionResult.Missing
        }
    }

    suspend fun begin(actionId: UUID): LibraryProjectionResult = start(actionId,null,null)

    /** The foreground owner must first quiesce prior work. Persisted progress never authorizes automatic restart. */
    suspend fun restart(actionId: UUID, previousBuild: UUID, revision: Long): LibraryProjectionResult = start(actionId,previousBuild,revision)

    private suspend fun start(actionId: UUID, expected: UUID?, revision: Long?): LibraryProjectionResult = operation { live ->
        val allowance=budget.capture(null,ADDITIONAL_PEAK_BYTES)
        live()
        store.assetTransaction {
            live(); owner(this)
            val prior=LibraryProjectionQueries.active(this)
            if(expected!=null && (prior==null || prior.buildId!=expected.toString() || prior.buildRevision!=revision)) refuse(LibraryProjectionResult.Changed)
            val frame=frame(this,actionId)
            if(prior!=null && expected==null) {
                current(prior,frame); live()
                return@assetTransaction LibraryProjectionResult.Found(prior)
            }
            val p=frame.preparation
            val fresh=LibraryProjectionBuildRow(UUID.randomUUID().toString(),generation.toString(),p.actionId,p.attemptId,
                p.actionRevision,p.registryRevision,p.nextScanSequence,p.evidenceRevision,p.preparationRevision,
                frame.head?.buildId,frame.head?.revision ?: 0,1,1,"roots",1,null,null,null,null,null,0,0,0,0,0,0,
                if(frame.action.phase=="ready") 1 else 0,projectionVersion)
            val abandoned=prior?.copy(phase="abandoned",activeSlot=null,buildRevision=sum(prior.buildRevision,1),outputRevision=sum(frame.output,1))
            commit(this,frame,fresh,true,allowance,live,abandoned=abandoned)
        }
    }

    suspend fun advance(buildId: UUID, revision: Long): LibraryProjectionResult = operation { live ->
        val caller=currentCoroutineContext()
        val allowance=budget.capture(null,ADDITIONAL_PEAK_BYTES)
        live()
        ProjectionTrace.transaction { store.assetTransaction { meta ->
            live(); owner(this)
            val prior=LibraryProjectionQueries.read(this,buildId) ?: refuse(LibraryProjectionResult.Missing)
            ProjectionTrace.phase(prior.phase)
            if(prior.buildRevision!=revision || LibraryProjectionQueries.active(this)!=prior) refuse(LibraryProjectionResult.Changed)
            val frame=ProjectionTrace.time("ownership.before") { frame(this,uuid(prior.actionId)).also { current(prior,it) } }
            if(prior.projectionVersion==1L && prior.phase=="retained" && prior.priorBuildId!=null) {
                live(); return@assetTransaction LibraryProjectionResult.NeedsRetained(prior)
            }
            val page=ScanTrace.time("proj.page") { stages.page(this,meta,caller,frame.action,frame.preparation,prior,live) }
            val next=page.state.copy(buildRevision=sum(prior.buildRevision,1))
            ProjectionTrace.time("write_and_verify") {
                commit(this,frame,next,false,allowance,live,page.roots,page.inputs,newEntries=page.newEntries,stamps=page.stamps,
                    entries=page.entries,coverage=page.coverage,suppressed=page.suppressed,counts=page.counts,
                    publishedHead=page.head,selected=page.selected,selectedEdges=page.selectedEdges)
            }
        } }
    }

    private suspend fun commit(db: PooledConnection, frame: Frame, proposed: LibraryProjectionBuildRow, insert: Boolean,
        allowance: ReconciliationGrowthAllowance, live: () -> Unit, roots: List<LibraryProjectionRootRow> = emptyList(),
        inputs: List<LibraryProjectionInputRow> = emptyList(), abandoned: LibraryProjectionBuildRow? = null,
        newEntries: List<LibraryProjectionEntryRow> = emptyList(), stamps: List<LibraryProjectionEntryEvidenceRow> = emptyList(),
        entries: List<LibraryProjectionEntryRow> = emptyList(),
        coverage: List<LibraryProjectionCoverageRow> = emptyList(), suppressed: List<LibraryProjectionEntryRow> = emptyList(),
        counts: List<LibraryProjectionCounts.Change> = emptyList(), publishedHead: LibraryProjectionHeadRow? = null,
        selected: List<LibraryProjectionSelections.Change> = emptyList(), selectedEdges: List<LibraryProjectionSelectedCoverageRow> = emptyList()): LibraryProjectionResult {
        val writes=1L+roots.size+inputs.size+newEntries.size+coverage.size+suppressed.size+counts.size+selected.size+selectedEdges.size+
            (if(abandoned==null) 0 else 1)+(if(publishedHead==null) 0 else 1)
        val output=sum(frame.output,writes)
        // Every output row also advances the publication clock (two changes). Evidence stamps are the writer's own
        // provenance for reuse, read only inside this writer, so they are outside the clock: one change each (baseline 48).
        val changes=sum(LibraryProjectionQueries.totalChanges(db),sum(writes*2,stamps.size.toLong()))
        if(output==Long.MAX_VALUE || !allowance.allowsGrowth()) refuse(LibraryProjectionResult.CapacityRefused)
        val next=proposed.copy(outputRevision=output)
        checkpoint(db,"validated"); live()
        if(abandoned!=null) { LibraryProjectionQueries.write(db,abandoned,false); checkpoint(db,"abandoned"); live() }
        // The new build must exist before its child rows. Start never includes root/input rows.
        if(insert) { LibraryProjectionQueries.write(db,next,true); checkpoint(db,"state"); live() }
        for(root in roots) { live(); LibraryProjectionQueries.insertRoot(db,root); checkpoint(db,"root"); live() }
        ScanTrace.time("c.inputs") { for(input in inputs) { live(); LibraryProjectionQueries.insertInput(db,input); checkpoint(db,"input"); live() } }
        ScanTrace.time("c.entries") { for(entry in newEntries) { live(); LibraryProjectionQueries.insertEntry(db,entry); checkpoint(db,"entry"); live() } }
        ScanTrace.time("c.stamps") { for(stamp in stamps) { live(); LibraryProjectionEvidenceStamp.insert(db,stamp); checkpoint(db,"stamp"); live() } }
        for(row in coverage) { live(); LibraryProjectionQueries.insertCoverage(db,row); checkpoint(db,"coverage"); live() }
        for(entry in suppressed) { live(); LibraryProjectionQueries.suppressEntry(db,entry); checkpoint(db,"suppressed"); live() }
        ScanTrace.time("c.selected") { for(change in selected) { live(); LibraryProjectionSelections.write(db,change); checkpoint(db,"selection"); live() } }
        for(row in selectedEdges) { live(); LibraryProjectionSelections.writeEdge(db,row); checkpoint(db,"selectedCoverage"); live() }
        ScanTrace.time("c.counts") { for(count in counts) { live(); LibraryProjectionCounts.write(db,count); checkpoint(db,"count"); live() } }
        if(!insert) { LibraryProjectionQueries.write(db,next,false); checkpoint(db,"state"); live() }
        if(publishedHead!=null) {
            if(frame.head==null) LibraryProjectionQueries.execute(db,"INSERT INTO library_projection_head(sourceKind,buildId,revision) VALUES (?,?,?)",
                listOf(publishedHead.sourceKind,publishedHead.buildId,publishedHead.revision))
            else LibraryProjectionQueries.execute(db,"UPDATE library_projection_head SET buildId=?,revision=? WHERE sourceKind=? AND buildId=? AND revision=?",
                listOf(publishedHead.buildId,publishedHead.revision,publishedHead.sourceKind,frame.head.buildId,frame.head.revision))
            checkpoint(db,"head"); live()
        }
        checkpoint(db,"commit"); live(); owner(db)
        if(ScanTrace.time("c.frame") { ProjectionTrace.time("ownership.after") { frame(db,uuid(next.actionId)) } }!=frame.copy(output=output,head=publishedHead ?: frame.head) || LibraryProjectionQueries.totalChanges(db)!=changes ||
            LibraryProjectionQueries.read(db,uuid(next.buildId))!=next ||
            LibraryProjectionQueries.active(db)!=(if(publishedHead==null) next else null)) refuse(LibraryProjectionResult.ConstraintRefused)
        if(abandoned!=null && LibraryProjectionQueries.read(db,uuid(abandoned.buildId))!=abandoned) refuse(LibraryProjectionResult.ConstraintRefused)
        for(root in roots) { live(); LibraryProjectionQueries.exactRoot(db,root) }
        ScanTrace.time("c.exactInputs") { for(input in inputs) { live(); LibraryProjectionQueries.exactInput(db,input) } }
        ScanTrace.time("c.exactEntries") { for(entry in entries) { live(); LibraryProjectionQueries.exactEntry(db,entry) } }
        for(stamp in stamps) { live(); LibraryProjectionEvidenceStamp.exact(db,stamp) }
        for(row in coverage) { live(); LibraryProjectionQueries.exactCoverage(db,row) }
        ScanTrace.time("c.exactSelected") { for(change in selected) { live(); LibraryProjectionSelections.exact(db,change.next) } }
        for(row in selectedEdges) { live(); LibraryProjectionSelections.exactEdge(db,row) }
        for(count in counts) { live(); LibraryProjectionCounts.exact(db,count.next) }
        if(!allowance.allowsGrowth()) refuse(LibraryProjectionResult.CapacityRefused)
        live()
        return LibraryProjectionResult.Found(next)
    }

    private suspend fun frame(db: PooledConnection, actionId: UUID): Frame {
        val action=DescriptorBatchTransactions.action(db,actionId)
        val p=LibraryPreparationQueries.read(db,actionId) ?: refuse()
        if(action.phase !in setOf("ready","partial") || action.phase=="partial" && projectionVersion!=2L ||
            p.phase!="complete" || p.completedRootCount!=p.capturedRootCount) refuse()
        ScanActionScopeQueries.requireTerminalPhase(db,action)
        if(p.ownerGeneration!=generation.toString()) refuse(LibraryProjectionResult.StoreChanged)
        if(p.actionRevision!=action.revision || p.registryRevision!=action.registryRevision || RootRegistryEpoch.current(db)!=p.registryRevision ||
            ScanAdmissionSequence.observe(db)!=p.nextScanSequence || ProjectionEvidenceEpoch.current(db)!=p.evidenceRevision) refuse(LibraryProjectionResult.Changed)
        LibraryPreparationProofQueries.requireNoPending(db,p)
        return Frame(action,p,LibraryProjectionQueries.head(db),LibraryProjectionEpoch.current(db) ?: refuse())
    }

    private fun current(s: LibraryProjectionBuildRow, f: Frame) {
        val p=f.preparation
        if(s.ownerGeneration!=generation.toString()) refuse(LibraryProjectionResult.StoreChanged)
        if(s.completeScope!=(if(f.action.phase=="ready") 1L else 0L) || s.activeSlot!=1 || s.actionId!=p.actionId || s.preparationAttemptId!=p.attemptId || s.actionRevision!=p.actionRevision ||
            s.registryRevision!=p.registryRevision || s.nextScanSequence!=p.nextScanSequence || s.sourceEvidenceRevision!=p.evidenceRevision ||
            s.preparationRevision!=p.preparationRevision || s.outputRevision!=f.output || s.priorBuildId!=f.head?.buildId ||
            s.priorHeadRevision!=(f.head?.revision ?: 0)) refuse(LibraryProjectionResult.Changed)
    }

    private suspend fun owner(db: PooledConnection) = LibraryProjectionQueries.owner(db,generation)

    private suspend fun operation(block: suspend (() -> Unit) -> LibraryProjectionResult): LibraryProjectionResult {
        if(closed.get()) return LibraryProjectionResult.Closed
        if(!active.compareAndSet(false,true)) return LibraryProjectionResult.Busy
        val caller=currentCoroutineContext()
        try {
            val live={ caller.ensureActive(); if(closed.get()) throw CancellationException("Projection closed") }
            live()
            return block(live)
        } catch(failure: LibraryProjectionRejected) {
            ScanTrace.ended("projection-refused", "${failure.result} at ${failure.stackTrace.take(4).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }}")
            return failure.result
        }
        catch(_: LibraryPreparationRejected) { return LibraryProjectionResult.Ineligible }
        catch(_: LocalLibraryIdentityRejected) { return LibraryProjectionResult.Ineligible }
        catch(_: ObservedOutcomeInvalid) { return LibraryProjectionResult.Ineligible }
        catch(_: CompletedObservationRejected) { return LibraryProjectionResult.Ineligible }
        catch(_: DescriptorBatchRejected) { return LibraryProjectionResult.Changed }
        catch(_: ScanSequenceRejected) { return LibraryProjectionResult.Ineligible }
        catch(_: CancellationException) { return LibraryProjectionResult.Cancelled }
        catch(_: android.database.SQLException) { return LibraryProjectionResult.ConstraintRefused }
        catch(_: java.io.IOException) { return LibraryProjectionResult.Unavailable }
        finally { active.set(false) }
    }

    companion object {
        internal const val ADDITIONAL_PEAK_BYTES=16L*1024*1024
        suspend fun forStore(store: DurableStore)=create(store,ReconciliationGrowthBudget.forStore(store),2,{ _, _ -> })
        internal suspend fun forTesting(store: DurableStore, budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            projectionVersion: Long = 2, clock: () -> Long = System::nanoTime,
            checkpoint: suspend (PooledConnection,String) -> Unit = { _, _ -> }) = create(store,budget,projectionVersion,checkpoint,clock)
        private suspend fun create(store: DurableStore,budget: ReconciliationGrowthBudget,version: Long,checkpoint: suspend (PooledConnection,String) -> Unit,
            clock: () -> Long = System::nanoTime): LibraryProjectionProgress {
            require(version in 1..2)
            val generation=store.snapshot().generation
            return LibraryProjectionProgress(store,generation,budget,checkpoint,LibraryProjectionEntries.forStore(store,generation),version,clock)
        }
    }
}
