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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import java.util.UUID

/**
 * Explicit user evidence only; this scope never assigns a candidate or creates a library row. `Source` is one file,
 * identified by its document ID in the same source root and stored in the `ancestorDocumentId` column; it is the most
 * specific scope for a flat file (IMPLEMENTATION-BASELINE-23). `AncestorExtension` is a folder plus one file extension:
 * "Apply to all" for a Needs review group, which also covers matching files added to that folder later (Doug chose
 * this, September 25). Appended, so stored names never change.
 */
internal enum class ManualMappingScope { ContentSet, Ancestor, Root, Source, AncestorExtension }

internal data class ManualMappingChange(
    val operationId: UUID,
    val mappingId: UUID,
    val sourceRootId: UUID,
    val scope: ManualMappingScope,
    val scopeTargetDigest: String,
    val contentSetId: UUID?,
    val ancestorDocumentId: String?,
    val selectedPlatformId: String?,
    val expectedRevision: Long?,
    val extension: String? = null,
)

internal data class ManualMappingRecord(
    val mappingId: UUID,
    val sourceRootId: UUID,
    val scope: ManualMappingScope,
    val scopeTargetDigest: String,
    val contentSetId: UUID?,
    val ancestorDocumentId: String?,
    val selectedPlatformId: String?,
    val cleared: Boolean,
    val revision: Long,
    val extension: String? = null,
)

internal sealed interface ManualMappingResult {
    data class Recorded(val value: ManualMappingRecord) : ManualMappingResult
    data class AlreadyRecorded(val value: ManualMappingRecord) : ManualMappingResult
    data class Conflict(val existing: ManualMappingRecord? = null) : ManualMappingResult
    data object ScopeIneligible : ManualMappingResult
    data object CapacityRefused : ManualMappingResult
    data object ConstraintRefused : ManualMappingResult
    data object StoreChanged : ManualMappingResult
    data object Cancelled : ManualMappingResult
}

internal sealed interface ManualMappingCurrent {
    data class Found(val value: ManualMappingRecord) : ManualMappingCurrent
    data object Absent : ManualMappingCurrent
    data object StoreChanged : ManualMappingCurrent
    data object Unavailable : ManualMappingCurrent
}

internal data class MappingResolutionContext(
    val sourceRootId: UUID,
    val contentSetId: UUID?,
    /** Ordered nearest-first and already proven in the same durable source root. */
    val ancestorDocumentIds: List<String>,
)

internal sealed interface ManualMappingResolution {
    data class Resolved(val value: ManualMappingRecord) : ManualMappingResolution
    data object None : ManualMappingResolution
    data object Unavailable : ManualMappingResolution
    data object Conflict : ManualMappingResolution
}

/** Store-owned immutable mapping history. It deliberately has no classification or projection authority. */
internal class ManualMappings internal constructor(private val store: DurableStore, internal val ownerGeneration: UUID,
    private val checkpoint: (String) -> Unit = {}) {
    private class Refused(val result: ManualMappingResult = ManualMappingResult.ConstraintRefused) : RuntimeException()

    suspend fun record(change: ManualMappingChange): ManualMappingResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        if (!valid(change)) ManualMappingResult.ScopeIneligible else store.assetTransaction { meta ->
            recordInTransaction(this, meta, change)
        }
    } catch (refused: Refused) { refused.result }
      catch (_: CancellationException) { ManualMappingResult.Cancelled }
      catch (_: android.database.SQLException) { ManualMappingResult.ConstraintRefused }

    /** Executes [record] inside an active [store.assetTransaction] so Clear/Undo remains atomic (INV-5D-01). */
    internal suspend fun recordInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        change: ManualMappingChange,
    ): ManualMappingResult = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        if (!valid(change)) return ManualMappingResult.ScopeIneligible
        if (meta.generation != ownerGeneration.toString()) return ManualMappingResult.StoreChanged
        caller.ensureActive()
        val digest = digest(change)
        val prior = db.operation(change.operationId)
        if (prior != null) {
            caller.ensureActive()
            return if (exact(prior, change, digest)) ManualMappingResult.AlreadyRecorded(prior.value)
                else ManualMappingResult.Conflict(prior.value)
        }
        val source = db.source(change) ?: return ManualMappingResult.ScopeIneligible
        val existing = db.mapping(change.mappingId)
        val revision = if (change.expectedRevision == null) {
            if (existing != null || db.targetExists(change)) return ManualMappingResult.Conflict(existing)
            val count = db.usePrepared("SELECT COUNT(*) FROM manual_mapping") { check(it.step()); it.getLong(0) }
            if (count >= MAX_MAPPINGS) return ManualMappingResult.CapacityRefused
            db.insertParent(change); wroteOne(db); checkpoint("parent"); caller.ensureActive()
            1L
        } else {
            if (existing == null || !sameTarget(existing, change) || existing.revision != change.expectedRevision)
                return ManualMappingResult.Conflict(existing)
            if (existing.revision == Long.MAX_VALUE) return ManualMappingResult.CapacityRefused
            existing.revision + 1
        }
        db.insertRevision(change, revision, digest); wroteOne(db); checkpoint("revision"); caller.ensureActive()
        val expected = record(change, revision)
        if (db.mapping(change.mappingId) != expected || db.operation(change.operationId)?.let { exact(it, change, digest) } != true)
            throw Refused()
        if (db.source(change) != source) throw Refused(ManualMappingResult.ScopeIneligible)
        if (!db.usePrepared("SELECT 1 FROM store_meta WHERE id=1 AND generation=?") { it.bindText(1, ownerGeneration.toString()); it.step() })
            throw Refused(ManualMappingResult.StoreChanged)
        checkpoint("commit"); caller.ensureActive()
        ManualMappingResult.Recorded(expected)
    } catch (refused: Refused) { refused.result }
      catch (_: CancellationException) { ManualMappingResult.Cancelled }
      catch (_: android.database.SQLException) { ManualMappingResult.ConstraintRefused }

    /** The latest record for one mapping, or null when it does not exist; malformed history refuses (baseline 24). */
    suspend fun current(mappingId: UUID): ManualMappingCurrent = try {
        store.assetTransaction { meta ->
            currentInTransaction(this, meta, mappingId)
        }
    } catch (_: Refused) { ManualMappingCurrent.Unavailable }
      catch (_: android.database.SQLException) { ManualMappingCurrent.Unavailable }

    internal suspend fun currentInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        mappingId: UUID,
    ): ManualMappingCurrent = try {
        if (meta.generation != ownerGeneration.toString()) ManualMappingCurrent.StoreChanged
        else db.mapping(mappingId)?.let { ManualMappingCurrent.Found(it) } ?: ManualMappingCurrent.Absent
    } catch (_: Refused) { ManualMappingCurrent.Unavailable }
      catch (_: android.database.SQLException) { ManualMappingCurrent.Unavailable }

    /** Read-only bounded resolver; caller owns the durable same-root ancestor proof. Corruption is never None. */
    suspend fun resolve(context: MappingResolutionContext): ManualMappingResolution = try {
        val caller = currentCoroutineContext(); caller.ensureActive()
        store.assetTransaction { meta ->
            caller.ensureActive()
            if (meta.generation != ownerGeneration.toString() || !valid(context) || !rootAvailable(context.sourceRootId))
                return@assetTransaction ManualMappingResolution.Unavailable
            if (context.contentSetId != null && !contentSetInRoot(context.contentSetId, context.sourceRootId))
                return@assetTransaction ManualMappingResolution.Unavailable
            val rows = activeMappings(context.sourceRootId)
            caller.ensureActive()
            val content = context.contentSetId?.let { id -> rows.filter { it.scope == ManualMappingScope.ContentSet && it.contentSetId == id } }.orEmpty()
            choose(content)?.let { return@assetTransaction it }
            for (ancestor in context.ancestorDocumentIds) {
                val matches = rows.filter { it.scope == ManualMappingScope.Ancestor && it.ancestorDocumentId == ancestor }
                choose(matches)?.let { return@assetTransaction it }
            }
            choose(rows.filter { it.scope == ManualMappingScope.Root }) ?: ManualMappingResolution.None
        }
    } catch (_: Refused) { ManualMappingResolution.Unavailable }
      catch (_: android.database.SQLException) { ManualMappingResolution.Unavailable }

    private fun choose(rows: List<ManualMappingRecord>): ManualMappingResolution? = when (rows.size) {
        0 -> null
        1 -> ManualMappingResolution.Resolved(rows.single())
        else -> ManualMappingResolution.Conflict
    }

    /** Complete bounded latest records, including clears, for a store-owned source reconciliation read. */
    internal suspend fun reconciliationRecords(db: PooledConnection, roots: Set<String>, descriptors: Set<String>): List<ManualMappingRecord>? = try {
        require(descriptors.size in 1..128 && roots.size in 1..17)
        val placeholders = descriptors.joinToString(",") { "?" }
        val rootPlaceholders = roots.joinToString(",") { "?" }
        db.usePrepared("SELECT $RECONCILIATION_COLUMNS FROM manual_mapping m LEFT JOIN manual_mapping_revision r ON r.mappingId=m.mappingId " +
            "WHERE (m.sourceRootId IN ($rootPlaceholders) OR m.contentSetId IN (SELECT setId FROM content_member WHERE ordinal=0 AND documentIdentity IN ($placeholders))) " +
            "AND (r.mappingRevision=(SELECT MAX(last.mappingRevision) FROM manual_mapping_revision last WHERE last.mappingId=m.mappingId) OR r.mappingId IS NULL) " +
            "ORDER BY m.mappingId LIMIT ${MAX_MAPPINGS + 1}") {
            roots.forEachIndexed { index, id -> it.bindText(index+1,id) }
            descriptors.forEachIndexed { index, id -> it.bindText(index+roots.size+1,id) }
            val budget = DescriptorClosurePlans.StringBudget()
            buildList { while (it.step()) {
                if (size >= MAX_MAPPINGS) throw Refused()
                add(decode(it,0,budget))
            } }
        }
    } catch (_: Refused) { null }

    private suspend fun PooledConnection.operation(id: UUID): Operation? = usePrepared(
        "SELECT r.operationDigest,$COLUMNS FROM manual_mapping_revision r JOIN manual_mapping m ON m.mappingId=r.mappingId WHERE r.operationId=?",
    ) { it.bindText(1,id.toString()); if (!it.step()) null else {
        val digest = it.getText(0)
        if (!digest.hex()) throw Refused()
        Operation(digest, decode(it, 1, DescriptorClosurePlans.StringBudget()))
    } }

    private suspend fun PooledConnection.mapping(id: UUID): ManualMappingRecord? = usePrepared(
        "SELECT $COLUMNS FROM manual_mapping m LEFT JOIN manual_mapping_revision r ON r.mappingId=m.mappingId WHERE m.mappingId=? ORDER BY r.mappingRevision DESC LIMIT 1",
    ) { it.bindText(1,id.toString()); if (!it.step()) null else decode(it,0,DescriptorClosurePlans.StringBudget()) }

    private suspend fun PooledConnection.activeMappings(root: UUID): List<ManualMappingRecord> = usePrepared(
        "SELECT $COLUMNS FROM manual_mapping m LEFT JOIN manual_mapping_revision r ON r.mappingId=m.mappingId WHERE m.sourceRootId=? " +
            "AND (r.mappingRevision=(SELECT MAX(last.mappingRevision) FROM manual_mapping_revision last WHERE last.mappingId=m.mappingId) OR r.mappingId IS NULL) " +
            "ORDER BY m.mappingId LIMIT ${MAX_MAPPINGS + 1}",
    ) {
        it.bindText(1,root.toString())
        val budget = DescriptorClosurePlans.StringBudget()
        val rows = buildList { while (it.step()) {
            if (size >= MAX_MAPPINGS) throw Refused()
            add(decode(it,0,budget))
        } }
        rows.filterNot { row -> row.cleared }
    }

    private fun decode(row: SQLiteStatement, offset: Int, budget: DescriptorClosurePlans.StringBudget): ManualMappingRecord {
        fun text(index: Int, limit: Int = 4096): String {
            if (row.isNull(offset+index)) throw Refused()
            return row.getText(offset+index).also { if (!budget.text(it,limit)) throw Refused() }
        }
        fun nullable(index: Int, limit: Int = 4096) = if (row.isNull(offset+index)) null else text(index,limit)
        fun uuid(value: String): UUID = try { UUID.fromString(value).takeIf { it.toString()==value } ?: throw Refused() }
            catch (_: IllegalArgumentException) { throw Refused() }
        if (text(9,16)!="integer" || text(10,16)!="integer" || text(11,16)!="User") throw Refused()
        uuid(text(12,36))
        if (!text(13,64).hex()) throw Refused()
        val cleared = row.getLong(offset+7); val revision = row.getLong(offset+8)
        if (cleared !in 0L..1L || revision <= 0) throw Refused()
        val scope = try { ManualMappingScope.valueOf(text(2,32)) } catch (_: IllegalArgumentException) { throw Refused() }
        val value = ManualMappingRecord(uuid(text(0,36)),uuid(text(1,36)),scope,text(3,64),nullable(4,36)?.let(::uuid),
            nullable(5),nullable(6,256),cleared==1L,revision,nullable(14,16))
        if (!value.scopeTargetDigest.hex() || (value.selectedPlatformId==null)!=value.cleared ||
            value.selectedPlatformId?.isBlank()==true || !validScope(value.scope,value.contentSetId,value.ancestorDocumentId,value.extension)) throw Refused()
        return value
    }

    private data class Source(val root: List<String?>, val content: List<String?>?)
    private suspend fun PooledConnection.source(change: ManualMappingChange): Source? {
        val root = usePrepared("SELECT desiredPlatformId,grantUri,availabilityRevision,androidProfile,providerAuthority,treeDocumentId,typeof(availabilityRevision) FROM library_root WHERE rootId=? AND availability='available'") {
            it.bindText(1,change.sourceRootId.toString())
            if (!it.step() || it.getText(6)!="integer" || it.getLong(2)<=0) null
            else (0..5).map { index -> if (it.isNull(index)) null else it.getText(index) }
        } ?: return null
        val content = change.contentSetId?.let { id -> usePrepared("SELECT gameId,rootId,relationshipVersion,typeof(relationshipVersion) FROM content_set WHERE setId=? AND rootId=?") {
            it.bindText(1,id.toString()); it.bindText(2,change.sourceRootId.toString())
            if (!it.step() || it.getText(3)!="integer") null
            else (0..2).map { index -> if (it.isNull(index)) null else it.getText(index) }
        } }
        if (change.contentSetId != null && content == null) return null
        val budget = DescriptorClosurePlans.StringBudget()
        if ((root + content.orEmpty()).any { it != null && !budget.text(it, 16_384, allowEmpty = true) }) return null
        return Source(root,content)
    }
    private suspend fun PooledConnection.rootAvailable(root: UUID): Boolean = usePrepared("SELECT 1 FROM library_root WHERE rootId=? AND availability='available'") {
        it.bindText(1,root.toString()); it.step()
    }
    private suspend fun PooledConnection.contentSetInRoot(set: UUID, root: UUID): Boolean = usePrepared("SELECT 1 FROM content_set WHERE setId=? AND rootId=?") {
        it.bindText(1,set.toString()); it.bindText(2,root.toString()); it.step()
    }
    private suspend fun PooledConnection.targetExists(change: ManualMappingChange): Boolean = usePrepared("SELECT 1 FROM manual_mapping WHERE sourceRootId=? AND scopeKind=? AND scopeTargetDigest=?") {
        it.bindText(1,change.sourceRootId.toString()); it.bindText(2,change.scope.name); it.bindText(3,change.scopeTargetDigest); it.step()
    }
    private suspend fun PooledConnection.insertParent(change: ManualMappingChange) = usePrepared("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin,extension) VALUES (?, ?, ?, ?, ?, ?, 'User', ?)") {
        it.bindText(1,change.mappingId.toString()); it.bindText(2,change.sourceRootId.toString()); it.bindText(3,change.scope.name); it.bindText(4,change.scopeTargetDigest)
        if (change.contentSetId==null) it.bindNull(5) else it.bindText(5,change.contentSetId.toString())
        if (change.ancestorDocumentId==null) it.bindNull(6) else it.bindText(6,change.ancestorDocumentId)
        if (change.extension==null) it.bindNull(7) else it.bindText(7,change.extension)
        it.step()
    }
    private suspend fun PooledConnection.insertRevision(change: ManualMappingChange, revision: Long, digest: String) = usePrepared("INSERT INTO manual_mapping_revision VALUES (?, ?, ?, ?, ?, ?)") {
        it.bindText(1,change.mappingId.toString()); it.bindLong(2,revision); it.bindText(3,change.operationId.toString()); it.bindText(4,digest)
        if (change.selectedPlatformId==null) it.bindNull(5) else it.bindText(5,change.selectedPlatformId)
        it.bindLong(6,if (change.selectedPlatformId==null) 1 else 0); it.step()
    }
    private suspend fun wroteOne(db: PooledConnection) {
        if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }!=1L) throw Refused()
    }
    private fun exact(prior: Operation, change: ManualMappingChange, digest: String) = prior.digest==digest &&
        prior.value==record(change,prior.value.revision) && change.expectedRevision==(if (prior.value.revision==1L) null else prior.value.revision-1)
    private fun record(change: ManualMappingChange, revision: Long) = ManualMappingRecord(change.mappingId,change.sourceRootId,change.scope,change.scopeTargetDigest,change.contentSetId,change.ancestorDocumentId,change.selectedPlatformId,change.selectedPlatformId==null,revision,change.extension)
    private fun sameTarget(existing: ManualMappingRecord, change: ManualMappingChange) = existing.sourceRootId==change.sourceRootId && existing.scope==change.scope && existing.scopeTargetDigest==change.scopeTargetDigest && existing.contentSetId==change.contentSetId && existing.ancestorDocumentId==change.ancestorDocumentId && existing.extension==change.extension
    private fun validScope(scope: ManualMappingScope, content: UUID?, ancestor: String?, extension: String?) = when (scope) {
        ManualMappingScope.ContentSet -> content!=null && ancestor==null && extension==null
        ManualMappingScope.Ancestor -> content==null && !ancestor.isNullOrBlank() && extension==null
        ManualMappingScope.Root -> content==null && ancestor==null && extension==null
        ManualMappingScope.Source -> content==null && !ancestor.isNullOrBlank() && extension==null
        ManualMappingScope.AncestorExtension -> content==null && !ancestor.isNullOrBlank() && extension!=null && EXTENSION.matches(extension)
    }
    private fun valid(change: ManualMappingChange): Boolean {
        val budget = DescriptorClosurePlans.StringBudget()
        return change.scopeTargetDigest.hex() && (change.selectedPlatformId?.let { it.isNotBlank() && budget.text(it,256) }!=false) &&
            (change.ancestorDocumentId?.let { budget.text(it) }!=false) && change.expectedRevision?.let { it>0 }!=false &&
            (change.expectedRevision!=null || !change.selectedPlatformId.isNullOrBlank()) && validScope(change.scope,change.contentSetId,change.ancestorDocumentId,change.extension)
    }
    private fun valid(context: MappingResolutionContext): Boolean {
        val budget = DescriptorClosurePlans.StringBudget()
        return context.ancestorDocumentIds.size<=128 && context.ancestorDocumentIds.all { it.isNotBlank() && budget.text(it) } &&
            context.ancestorDocumentIds.distinct().size==context.ancestorDocumentIds.size
    }
    // Preserve existing operation digests; exact() additionally verifies unambiguous retained semantic fields.
    private fun digest(change: ManualMappingChange): String = MessageDigest.getInstance("SHA-256").digest(listOf(change.mappingId,change.sourceRootId,change.scope,change.scopeTargetDigest,change.contentSetId,change.ancestorDocumentId,change.selectedPlatformId,change.expectedRevision).plus(listOfNotNull(change.extension)).joinToString("|").toByteArray()).joinToString("") { "%02x".format(it) }
    private fun String.hex() = length==64 && all { it in '0'..'9' || it in 'a'..'f' }
    private data class Operation(val digest: String, val value: ManualMappingRecord)
    private companion object {
        const val MAX_MAPPINGS = 1024L
        /** The lower-case extension form `PlatformRecognition.extensionOf` produces. */
        val EXTENSION = Regex("\\.[a-z0-9]{1,15}")
        const val COLUMNS = "m.mappingId,m.sourceRootId,m.scopeKind,m.scopeTargetDigest,m.contentSetId,m.ancestorDocumentId,r.selectedPlatformId,r.cleared,r.mappingRevision,typeof(r.cleared),typeof(r.mappingRevision),m.origin,r.operationId,r.operationDigest,m.extension"
        // A bounded invalid-text sentinel remains distinguishable from a legitimate nullable field.
        val RECONCILIATION_COLUMNS = COLUMNS.split(',').mapIndexed { index, column ->
            val limit = when(index) { 0,1,4,12 -> 36; 2,11 -> 32; 3,13 -> 64; 5 -> 4096; 6 -> 256; 14 -> 16; else -> null }
            if(limit==null) column else "CASE WHEN typeof($column)='null' OR (typeof($column)='text' AND length(CAST($column AS BLOB))<=${limit*4}) THEN $column ELSE CAST(X'00' AS TEXT) END"
        }.joinToString(",")
    }
}
