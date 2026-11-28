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
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext

internal class LibraryProjectionRejected(val result: LibraryProjectionResult) : RuntimeException()

/** Typed, bounded stage records. Historical reads never grant current scan or publication authority. */
internal object LibraryProjectionQueries {
    private val buildColumns = listOf(text("buildId",36),text("ownerGeneration",36),text("actionId",36),
        text("preparationAttemptId",36),number("actionRevision"),number("registryRevision"),number("nextScanSequence"),
        number("sourceEvidenceRevision"),number("preparationRevision"),text("priorBuildId",36,true),number("priorHeadRevision"),
        number("buildRevision"),number("outputRevision"),text("phase",32),number("activeSlot",true),text("afterRootId",256,true),
        text("afterDocumentId",4096,true),text("afterGameId",36,true),text("currentGameId",36,true),number("afterOrdinal",true),
        number("rootCount"),number("inputCount"),number("entryCount"),number("coverageCount"),number("reviewCount"),
        number("processedCount"),number("completeScope"),number("projectionVersion"))
    private val rootColumns = listOf(text("buildId",36),text("rootId",256),text("generationId",36,true),
        number("availabilityRevision"),number("receiptRevision",true),text("availability",32),text("disposition",32))
    private val inputColumns = listOf(text("buildId",36),text("rootId",256),text("documentId"),text("generationId",36),
        number("rootAvailabilityRevision"),number("receiptRevision"),text("kind",32),text("reason",64,true),
        text("gameId",36,true),text("ownerRootId",256,true))
    private val entryColumns = listOf(text("buildId",36),text("gameId",36),text("rootId",256),text("documentId"),text("generationId",36),
        text("candidateGameId",36,true),text("disposition",32),text("classification",64),text("platformId",256,true),
        text("mappingId",36,true),number("mappingRevision",true),number("unavailable"),text("reason",64,true))
    private val coverageColumns = listOf(text("buildId",36),text("parentGameId",36),number("ordinal"),text("documentId"),
        text("targetGameId",36,true),text("childCandidateGameId",36,true),text("role",32),number("qualified"))

    suspend fun read(db: PooledConnection, id: UUID): LibraryProjectionBuildRow? =
        builds(db,"buildId=? OR buildId=CAST(? AS BLOB)",listOf(id.toString(),id.toString())).singleOrNull()

    suspend fun active(db: PooledConnection): LibraryProjectionBuildRow? = builds(db,"activeSlot IS NOT NULL",emptyList()).singleOrNull()

    private suspend fun builds(db: PooledConnection, where: String, args: List<String>): List<LibraryProjectionBuildRow> =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_build",buildColumns,where,args,1).map { r ->
            LibraryProjectionBuildRow(r.text(0),r.text(1),r.text(2),r.text(3),r.number(4),r.number(5),r.number(6),r.number(7),
                r.number(8),r.optionalText(9),r.number(10),r.number(11),r.number(12),r.text(13),
                r.optionalNumber(14)?.let { if(it != 1L) refuse(); 1 },r.optionalText(15),r.optionalText(16),r.optionalText(17),
                r.optionalText(18),r.optionalNumber(19),r.number(20),r.number(21),r.number(22),r.number(23),r.number(24),
                r.number(25),r.number(26),r.number(27)).also(::validate)
        }

    private fun validate(s: LibraryProjectionBuildRow) {
        listOfNotNull(s.buildId,s.ownerGeneration,s.actionId,s.preparationAttemptId,s.priorBuildId,s.afterGameId,s.currentGameId).forEach(::uuid)
        if(s.projectionVersion !in 1..2) refuse()
        validateRevisions(s)
        validateTotals(s)
        if((s.activeSlot==null)!=(s.phase in setOf("published","abandoned"))) refuse()
        when(s.phase) {
            "roots","inputs","entries" -> validateInputPhase(s)
            "coverage","suppress","retained" -> validateEvidencePhase(s)
            "select_seed","select_expand","select_graph","select_validate" -> validateSelectionPhase(s)
            "counts","ready","published" -> validateCountPhase(s)
            "abandoned" -> Unit // Historical stages keep the cursor shape of their original phase.
            else -> refuse()
        }
    }

    private fun validateRevisions(s: LibraryProjectionBuildRow) {
        if(s.actionRevision<=0 || s.registryRevision<0 || s.nextScanSequence<=0 || s.preparationRevision<=0) refuse()
        if(s.sourceEvidenceRevision !in 0 until Long.MAX_VALUE || s.outputRevision !in 1 until Long.MAX_VALUE) refuse()
        if(s.buildRevision<=0 || s.priorHeadRevision<0 || (s.priorBuildId==null)!=(s.priorHeadRevision==0L)) refuse()
    }

    private fun validateTotals(s: LibraryProjectionBuildRow) {
        val selectedPhase=s.projectionVersion==2L && s.phase in setOf(
            "select_seed","select_expand","select_graph","select_validate","counts","ready","published","abandoned")
        if(listOf(s.rootCount,s.inputCount,s.entryCount,s.coverageCount,s.reviewCount,s.processedCount).any { it<0 }) refuse()
        if(s.reviewCount>s.inputCount || !selectedPhase && s.entryCount>s.inputCount || s.completeScope !in 0..1 ||
            s.projectionVersion==1L && s.completeScope!=1L) refuse()
    }

    private fun validateInputPhase(s: LibraryProjectionBuildRow) {
        if(s.afterGameId!=null || s.currentGameId!=null || s.afterOrdinal!=null || s.coverageCount!=0L) refuse()
        if(s.phase in setOf("roots","inputs") && s.entryCount!=0L) refuse()
        when(s.phase) {
            "roots" -> {
                if(s.inputCount!=0L || s.reviewCount!=0L || s.processedCount!=0L) refuse()
                if(s.afterDocumentId!=null || (s.afterRootId==null)!=(s.rootCount==0L)) refuse()
            }
            "inputs" -> if(sum(s.reviewCount,s.processedCount)>s.inputCount) refuse()
            "entries" -> if(s.processedCount>s.inputCount || s.entryCount>s.processedCount) refuse()
        }
    }

    private fun validateEvidencePhase(s: LibraryProjectionBuildRow) {
        completedScope(s)
        orderedGameCursor(s)
        if(s.phase=="coverage") coverageCursor(s) else noCoverageCursor(s)
        if(s.phase=="retained" && (s.afterGameId!=null || s.processedCount!=0L)) refuse()
    }

    private fun validateSelectionPhase(s: LibraryProjectionBuildRow) {
        if(s.projectionVersion!=2L) refuse()
        completedScope(s)
        if(s.phase=="select_expand") {
            if(s.afterGameId!=null) refuse()
            noCoverageCursor(s)
        } else {
            orderedGameCursor(s)
            if(s.phase=="select_graph") coverageCursor(s) else noCoverageCursor(s)
        }
    }

    private fun validateCountPhase(s: LibraryProjectionBuildRow) {
        completedScope(s)
        noCoverageCursor(s)
        if(s.phase=="counts") orderedGameCursor(s)
        else if(s.afterGameId!=null || s.processedCount!=s.entryCount) refuse()
    }

    private fun completedScope(s: LibraryProjectionBuildRow) {
        if(s.afterRootId!=null || s.afterDocumentId!=null || s.processedCount>s.entryCount) refuse()
    }

    private fun orderedGameCursor(s: LibraryProjectionBuildRow) {
        if((s.afterGameId==null)!=(s.processedCount==0L)) refuse()
    }

    private fun coverageCursor(s: LibraryProjectionBuildRow) {
        if((s.currentGameId==null)!=(s.afterOrdinal==null)) refuse()
        if(s.afterOrdinal?.let { it !in 0 until DescriptorClosurePlans.MAX_OBSERVATIONS.toLong() }==true) refuse()
        if(s.currentGameId!=null && s.afterGameId?.let { s.currentGameId<=it }==true) refuse()
    }

    private fun noCoverageCursor(s: LibraryProjectionBuildRow) {
        if(s.currentGameId!=null || s.afterOrdinal!=null) refuse()
    }

    suspend fun owner(db: PooledConnection, generation: UUID) {
        val matches=db.usePrepared("SELECT id,typeof(id),CASE WHEN typeof(generation)='text' AND length(CAST(generation AS BLOB))=36 THEN generation ELSE NULL END FROM store_meta ORDER BY id LIMIT 2") {
            it.step() && it.getText(1)=="integer" && it.getLong(0)==1L && !it.isNull(2) && it.getText(2)==generation.toString() && !it.step()
        }
        if(!matches) refuse(LibraryProjectionResult.StoreChanged)
    }

    suspend fun head(db: PooledConnection): LibraryProjectionHeadRow? {
        val rows=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_head",
            listOf(text("sourceKind",64),text("buildId",36),number("revision")),
            "sourceKind=? OR sourceKind=CAST(? AS BLOB)",listOf("local_library","local_library"),1)
        val r=rows.singleOrNull() ?: return null
        if(r.text(0)!="local_library" || r.number(2)<=0) refuse()
        val build=read(db,uuid(r.text(1))) ?: refuse()
        if(build.phase!="published" || build.activeSlot!=null) refuse()
        return LibraryProjectionHeadRow(r.text(0),r.text(1),r.number(2))
    }

    suspend fun write(db: PooledConnection, s: LibraryProjectionBuildRow, insert: Boolean) {
        validate(s)
        val values=listOf(s.buildId,s.ownerGeneration,s.actionId,s.preparationAttemptId,s.actionRevision,s.registryRevision,
            s.nextScanSequence,s.sourceEvidenceRevision,s.preparationRevision,s.priorBuildId,s.priorHeadRevision,s.buildRevision,
            s.outputRevision,s.phase,s.activeSlot?.toLong(),s.afterRootId,s.afterDocumentId,s.afterGameId,s.currentGameId,s.afterOrdinal,
            s.rootCount,s.inputCount,s.entryCount,s.coverageCount,s.reviewCount,s.processedCount,s.completeScope,s.projectionVersion)
        val sql=if(insert) "INSERT INTO library_projection_build(${buildColumns.joinToString(",") { it.name }}) VALUES (${values.joinToString(",") { "?" }})"
            else "UPDATE library_projection_build SET ${buildColumns.joinToString(",") { "${it.name}=?" }} WHERE buildId=?"
        execute(db,sql,if(insert) values else values+s.buildId)
        if(read(db,uuid(s.buildId))!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    suspend fun insertRoot(db: PooledConnection, root: LibraryProjectionRootRow) {
        execute(db,"INSERT INTO library_projection_root(${rootColumns.joinToString(",") { it.name }}) VALUES (?,?,?,?,?,?,?)",
            listOf(root.buildId,root.rootId,root.generationId,root.availabilityRevision,root.receiptRevision,root.availability,root.disposition))
        exactRoot(db,root)
    }

    suspend fun exactRoot(db: PooledConnection, expected: LibraryProjectionRootRow) {
        val row=roots(db,expected.buildId,"rootId=?",listOf(expected.rootId),1).singleOrNull()
        if(row!=expected) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    suspend fun nextRoot(db: PooledConnection, s: LibraryProjectionBuildRow): LibraryProjectionRootRow? =
        roots(db,s.buildId,if(s.afterRootId==null) "1" else "rootId>?",listOfNotNull(s.afterRootId),1).singleOrNull()

    suspend fun root(db: PooledConnection, buildId: String, rootId: String): LibraryProjectionRootRow =
        roots(db,buildId,"rootId=?",listOf(rootId),1).singleOrNull() ?: refuse()

    suspend fun findRoot(db: PooledConnection, build: String, root: String): LibraryProjectionRootRow? =
        roots(db,build,"rootId=?",listOf(root),1).singleOrNull()

    private suspend fun roots(db: PooledConnection, build: String, where: String, args: List<String>, limit: Int) =
        page(db,"library_projection_root",rootColumns,"buildId=? AND $where",listOf(build)+args,"rootId",limit).map { r ->
            val value=LibraryProjectionRootRow(r.text(0),r.text(1),r.optionalText(2),r.number(3),r.optionalNumber(4),r.text(5),r.text(6))
            validateRoot(db,value)
            value
        }

    private suspend fun validateRoot(db: PooledConnection, value: LibraryProjectionRootRow) {
        uuid(value.buildId)
        if(value.availabilityRevision<=0) refuse()
        when(value.disposition) {
            "replace" -> {
                if(value.generationId==null || value.receiptRevision==null || value.receiptRevision<=0 || value.availability!="available") refuse()
                uuid(value.generationId)
            }
            "retain" -> {
                if(value.generationId!=null || value.receiptRevision!=null) refuse()
                val owner=read(db,uuid(value.buildId)) ?: refuse()
                if(owner.projectionVersion!=2L || owner.completeScope!=0L) refuse()
            }
            else -> refuse()
        }
    }

    /** Incomplete roots have no new source inputs, including leftovers from earlier preparation attempts. */
    suspend fun requireNoRetainedInputs(db: PooledConnection, s: LibraryProjectionBuildRow, root: String) {
        for((table,key,value) in listOf(Triple("library_preparation_item","actionId",s.actionId),
            Triple("library_projection_input","buildId",s.buildId))) {
            if(db.usePrepared("SELECT 1 FROM $table WHERE $key=? AND rootId=? LIMIT 1") {
                it.bindText(1,value); it.bindText(2,root); it.step()
            }) refuse()
        }
    }

    /** Same indexed ordering as observations, including old-attempt rows so they cannot disappear silently. */
    suspend fun preparedInputs(db: PooledConnection, s: LibraryProjectionBuildRow, receipt: ScanPublicationReceipt): List<LibraryProjectionInputRow> {
        val columns=listOf(text("actionId",36),text("attemptId",36))+inputColumns.drop(1)
        val rows=page(db,"library_preparation_item",columns,
            "actionId=? AND rootId=?"+if(s.afterDocumentId==null) "" else " AND documentId>?",
            listOfNotNull(s.actionId,receipt.rootId,s.afterDocumentId),"documentId",CompletedScanObservationPages.PAGE_SIZE+1)
        return rows.map { r ->
            if(r.text(0)!=s.actionId || r.text(1)!=s.preparationAttemptId) refuse()
            val value=LibraryProjectionInputRow(s.buildId,r.text(2),r.text(3),r.text(4),r.number(5),r.number(6),r.text(7),
                r.optionalText(8),r.optionalText(9),r.optionalText(10))
            validateInput(value)
            if(value.rootId!=receipt.rootId || value.generationId!=receipt.generationId.toString() ||
                value.rootAvailabilityRevision!=receipt.rootAvailabilityRevision || value.receiptRevision!=receipt.receiptRevision) refuse()
            value
        }
    }

    private fun validateInput(s: LibraryProjectionInputRow) {
        uuid(s.buildId); uuid(s.generationId); s.gameId?.let(::uuid)
        if(s.rootAvailabilityRevision<=0 || s.receiptRevision<=0) refuse()
        when(s.kind) {
            "directory" -> if(s.reason!=null || s.gameId!=null || s.ownerRootId!=null) refuse()
            "bound" -> if(s.reason!=null || s.gameId==null || s.ownerRootId==null) refuse()
            "unresolved" -> if(s.gameId!=null || s.ownerRootId!=null || LibraryPreparationUnresolvedReason.entries.none { it.name==s.reason }) refuse()
            else -> refuse()
        }
    }

    suspend fun insertInput(db: PooledConnection, s: LibraryProjectionInputRow) {
        validateInput(s)
        execute(db,"INSERT INTO library_projection_input(${inputColumns.joinToString(",") { it.name }}) VALUES (?,?,?,?,?,?,?,?,?,?)",
            listOf(s.buildId,s.rootId,s.documentId,s.generationId,s.rootAvailabilityRevision,s.receiptRevision,s.kind,s.reason,s.gameId,s.ownerRootId))
        exactInput(db,s)
    }

    suspend fun exactInput(db: PooledConnection, s: LibraryProjectionInputRow) {
        val r=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_input",inputColumns,
            "buildId=? AND rootId=? AND documentId=?",listOf(s.buildId,s.rootId,s.documentId),1).singleOrNull()
            ?: refuse(LibraryProjectionResult.ConstraintRefused)
        val actual=LibraryProjectionInputRow(r.text(0),r.text(1),r.text(2),r.text(3),r.number(4),r.number(5),r.text(6),
            r.optionalText(7),r.optionalText(8),r.optionalText(9))
        validateInput(actual)
        if(actual!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    suspend fun inputs(db: PooledConnection, s: LibraryProjectionBuildRow, root: String): List<LibraryProjectionInputRow> =
        page(db,"library_projection_input",inputColumns,"buildId=? AND rootId=?"+if(s.afterDocumentId==null) "" else " AND documentId>?",
            listOfNotNull(s.buildId,root,s.afterDocumentId),"documentId",LibraryProjectionStages.PAGE+1).map(::input)

    suspend fun peers(db: PooledConnection, build: String, game: String): List<LibraryProjectionInputRow> =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_input INDEXED BY index_library_projection_input_gameId",inputColumns,"gameId=? AND buildId=?",
            listOf(game,build),17,"rootId,documentId").map(::input)

    private fun input(r: ObservedOutcomeRows.Row) = LibraryProjectionInputRow(r.text(0),r.text(1),r.text(2),r.text(3),r.number(4),
        r.number(5),r.text(6),r.optionalText(7),r.optionalText(8),r.optionalText(9)).also(::validateInput)

    suspend fun input(db: PooledConnection, build: String, root: String, document: String): LibraryProjectionInputRow =
        findInput(db,build,root,document) ?: refuse()

    suspend fun findInput(db: PooledConnection, build: String, root: String, document: String): LibraryProjectionInputRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_input",inputColumns,
            "buildId=? AND rootId=? AND documentId=?",listOf(build,root,document),1).singleOrNull()?.let(::input)

    suspend fun entryPage(db: PooledConnection, s: LibraryProjectionBuildRow, limit: Int): List<LibraryProjectionEntryRow> =
        entryPage(db,s.buildId,s.afterGameId,limit)

    suspend fun entryPage(db: PooledConnection, build: String, after: String?, limit: Int): List<LibraryProjectionEntryRow> {
        require(limit in 1..LibraryProjectionStages.PAGE+1)
        return page(db,"library_projection_entry",entryColumns,"buildId=?"+if(after==null) "" else " AND gameId>?",
            listOfNotNull(build,after),"gameId",limit).map(::entry)
    }

    /** Entries by (build, game) for one page, in one checked read; each key names at most one row (baseline 51). */
    suspend fun entries(db: PooledConnection, keys: Collection<Pair<String, String>>): Map<Pair<String, String>, LibraryProjectionEntryRow> {
        if(keys.isEmpty()) return emptyMap()
        val distinct=keys.distinct()
        return ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_entry",entryColumns,
            "(buildId,gameId) IN (${distinct.joinToString(",") { "(?,?)" }})",distinct.flatMap { listOf(it.first,it.second) },distinct.size)
            .map(::entry).associateBy { it.buildId to it.gameId }
    }

    /** Inputs by (build, root, document) for one page, in one checked read; each key names at most one row (baseline 51). */
    suspend fun inputs(db: PooledConnection, keys: Collection<Triple<String, String, String>>):
        Map<Triple<String, String, String>, LibraryProjectionInputRow> {
        if(keys.isEmpty()) return emptyMap()
        val distinct=keys.distinct()
        return ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_input",inputColumns,
            "(buildId,rootId,documentId) IN (${distinct.joinToString(",") { "(?,?,?)" }})",
            distinct.flatMap { listOf(it.first,it.second,it.third) },distinct.size)
            .map(::input).associateBy { Triple(it.buildId,it.rootId,it.documentId) }
    }

    suspend fun entry(db: PooledConnection, build: String, game: String): LibraryProjectionEntryRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_entry",entryColumns,"buildId=? AND gameId=?",
            listOf(build,game),1).singleOrNull()?.let(::entry)

    private fun entry(r: ObservedOutcomeRows.Row)=LibraryProjectionEntryRow(r.text(0),r.text(1),r.text(2),r.text(3),r.text(4),r.optionalText(5),r.text(6),r.text(7),
        r.optionalText(8),r.optionalText(9),r.optionalNumber(10),r.number(11),r.optionalText(12)).also(::validateEntry)

    private fun validateEntry(s: LibraryProjectionEntryRow) {
        listOfNotNull(s.buildId,s.gameId,s.generationId,s.candidateGameId,s.mappingId).forEach(::requireCanonicalUuid)
        if(s.disposition !in setOf("visible","review","suppressed","ignored") || s.unavailable!=0L ||
            s.reason!=null && DescriptorUnresolvedReason.entries.none { it.name==s.reason }) refuse()
        when(s.classification) {
            "ManualMapping" -> if(s.platformId==null || s.mappingId==null || (s.mappingRevision ?: 0)<=0) refuse()
            "MappingUnavailable" -> if(s.platformId!=null || s.mappingId==null || (s.mappingRevision ?: 0)<=0) refuse()
            // Pinned reader evidence resolved a flat source, or an assembled cue sheet by its own first data track, which
            // keeps its candidate ID as a folder-decided disc does (INV-791); there is no mapping to reference.
            "ValidatedReader" -> if(s.platformId==null || s.mappingId!=null || s.mappingRevision!=null || s.reason!=null) refuse()
            // A descriptor-assembled game keeps its candidate ID; folder and extension decided it (baseline 20).
            // FolderMismatch: the extension decided inside another system's folder; playable, awaiting confirmation (baseline 22).
            "FolderAndExtension","SingleSystemExtension","FolderMismatch" -> if(s.platformId==null || s.mappingId!=null || s.mappingRevision!=null ||
                s.reason!=null) refuse()
            "NeedsPlatform","MappingConflict" -> if(s.platformId!=null || s.mappingId!=null || s.mappingRevision!=null) refuse()
            // A listed non-game file: no platform, no mapping, no reason (IMPLEMENTATION-BASELINE-19).
            "NonGameFile" -> if(s.platformId!=null || s.mappingId!=null || s.mappingRevision!=null || s.candidateGameId!=null ||
                s.reason!=null) refuse()
            // The user's mapping stays in effect while contradicting reader evidence awaits their review.
            "MappingDisputed" -> if(s.platformId==null || s.mappingId==null || (s.mappingRevision ?: 0)<=0 || s.candidateGameId!=null) refuse()
            else -> refuse()
        }
        if(s.disposition!="suppressed" && (s.disposition=="review")!=(s.reason!=null || s.classification in setOf("MappingConflict","MappingUnavailable","MappingDisputed"))) refuse()
        if(s.disposition=="suppressed" && s.reason!=null) refuse()
        // Ignored exactly when a non-game file is not a suppressed relation member.
        if((s.disposition=="ignored")!=(s.classification=="NonGameFile" && s.disposition!="suppressed")) refuse()
        if(s.candidateGameId!=null && s.reason!=null) refuse()
    }

    suspend fun insertEntry(db: PooledConnection, s: LibraryProjectionEntryRow) {
        validateEntry(s)
        execute(db,"INSERT INTO library_projection_entry(${entryColumns.joinToString(",") { it.name }}) VALUES (${entryColumns.joinToString(",") { "?" }})",
            listOf(s.buildId,s.gameId,s.rootId,s.documentId,s.generationId,s.candidateGameId,s.disposition,s.classification,s.platformId,
                s.mappingId,s.mappingRevision,s.unavailable,s.reason))
        exactEntry(db,s)
    }

    suspend fun exactEntry(db: PooledConnection, s: LibraryProjectionEntryRow) {
        if(entry(db,s.buildId,s.gameId)!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    suspend fun suppressEntry(db: PooledConnection, s: LibraryProjectionEntryRow) {
        validateEntry(s)
        if(s.disposition!="suppressed") refuse()
        execute(db,"UPDATE library_projection_entry SET disposition=? WHERE buildId=? AND gameId=?",
            listOf(s.disposition,s.buildId,s.gameId))
        exactEntry(db,s)
    }

    private fun coverage(r: ObservedOutcomeRows.Row)=LibraryProjectionCoverageRow(r.text(0),r.text(1),r.number(2),r.text(3),
        r.optionalText(4),r.optionalText(5),r.text(6),r.number(7)).also(::validateCoverage)

    private fun validateCoverage(s: LibraryProjectionCoverageRow) {
        listOfNotNull(s.buildId,s.parentGameId,s.targetGameId,s.childCandidateGameId).forEach(::uuid)
        if(s.ordinal !in 0 until DescriptorClosurePlans.MAX_OBSERVATIONS.toLong() || s.role !in setOf("descriptor","member") ||
            s.qualified !in 0..1 || s.parentGameId==s.targetGameId || s.qualified==1L && s.targetGameId==null ||
            s.role=="member" && s.childCandidateGameId!=null || s.role=="descriptor" && s.qualified==1L && s.childCandidateGameId==null ||
            s.childCandidateGameId!=null && s.targetGameId==null) refuse()
    }

    suspend fun incomingCoverage(db: PooledConnection, build: String, game: String): LibraryProjectionCoverageRow? =
        page(db,"library_projection_coverage",coverageColumns,"buildId=? AND targetGameId=? AND qualified=1",
            listOf(build,game),"parentGameId,ordinal",1).singleOrNull()?.let(::coverage)

    suspend fun coverage(db: PooledConnection, build: String, parent: String, ordinal: Long): LibraryProjectionCoverageRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_coverage",coverageColumns,
            "buildId=? AND parentGameId=? AND ordinal=?",listOf(build,parent,ordinal.toString()),1).singleOrNull()?.let(::coverage)

    suspend fun coveragePage(db: PooledConnection, build: String, parent: String, after: Long?): List<LibraryProjectionCoverageRow> =
        page(db,"library_projection_coverage",coverageColumns,"buildId=? AND parentGameId=?"+if(after==null) "" else " AND ordinal>?",
            listOfNotNull(build,parent,after?.toString()),"ordinal",33).map(::coverage)

    suspend fun hasUnqualified(db: PooledConnection, build: String, parent: String): Boolean =
        page(db,"library_projection_coverage",coverageColumns,"buildId=? AND parentGameId=? AND qualified=0",
            listOf(build,parent),"ordinal",1).map(::coverage).isNotEmpty()

    suspend fun insertCoverage(db: PooledConnection, s: LibraryProjectionCoverageRow) {
        validateCoverage(s)
        execute(db,"INSERT INTO library_projection_coverage(${coverageColumns.joinToString(",") { it.name }}) VALUES (?,?,?,?,?,?,?,?)",
            listOf(s.buildId,s.parentGameId,s.ordinal,s.documentId,s.targetGameId,s.childCandidateGameId,s.role,s.qualified))
        exactCoverage(db,s)
    }

    suspend fun exactCoverage(db: PooledConnection, s: LibraryProjectionCoverageRow) {
        val actual=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_coverage",coverageColumns,
            "buildId=? AND parentGameId=? AND ordinal=?",listOf(s.buildId,s.parentGameId,s.ordinal.toString()),1).singleOrNull()?.let(::coverage)
        if(actual!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    /** The inner indexed LIMIT permits normal lookahead without the strict reader interpreting a next page as corruption. */
    internal suspend fun page(db: PooledConnection, table: String, columns: List<ObservedOutcomeRows.Column>, where: String,
        args: List<String>, order: String, limit: Int): List<ObservedOutcomeRows.Row> =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("(SELECT * FROM $table WHERE $where ORDER BY $order LIMIT $limit)",
            columns,"1",args,limit,order)

    internal suspend fun execute(db: PooledConnection, sql: String, values: List<Any?>) {
        db.usePrepared(sql) { row ->
            values.forEachIndexed { i,value -> when(value) {
                null -> row.bindNull(i+1)
                is String -> row.bindText(i+1,value)
                is Long -> row.bindLong(i+1,value)
                else -> error("Unexpected projection field")
            } }
            row.step()
        }
        if(db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }!=1L) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    suspend fun totalChanges(db: PooledConnection): Long = db.usePrepared("SELECT total_changes()") {
        check(it.step()); it.getLong(0).also { value -> if(value<0) refuse(LibraryProjectionResult.CapacityRefused) }
    }
    fun sum(a: Long,b: Long): Long = try { Math.addExact(a,b) } catch(_: ArithmeticException) { refuse(LibraryProjectionResult.CapacityRefused) }
    /**
     * Exactly the strings [uuid] accepts (a UUID's own lowercase canonical form), checked without parsing. Parsing every
     * identifier of every row read cost about 0.1 ms per row on the Odin (IMPLEMENTATION-BASELINE-48).
     */
    fun canonicalUuid(value: String): Boolean {
        if(value.length!=36) return false
        for(i in 0 until 36) {
            val c=value[i]
            if(i==8 || i==13 || i==18 || i==23) { if(c!='-') return false }
            else if(c !in '0'..'9' && c !in 'a'..'f') return false
        }
        return true
    }
    fun requireCanonicalUuid(value: String) { if(!canonicalUuid(value)) refuse() }
    fun uuid(value: String): UUID = try { UUID.fromString(value).takeIf { it.toString()==value } ?: refuse() }
        catch(_: IllegalArgumentException) { refuse() }
    fun refuse(result: LibraryProjectionResult = LibraryProjectionResult.Ineligible): Nothing = throw LibraryProjectionRejected(result)
}
