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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** [SettingPreview]: a retained choice for a reviewed non-appearance field (baseline 682), as AppearancePreview is. */
internal enum class DraftKind { IncompleteInput, AppearancePreview, SettingPreview }
internal enum class DraftProblem { Incomplete, InvalidFormat, OutOfRange, Unavailable }
internal data class DraftField(val key: SettingKey, val baseRevision: Long, val raw: String? = null,
    val problem: DraftProblem? = null, val preview: FieldValue? = null)
internal data class DraftContent(val workspaceId: UUID, val kind: DraftKind, val fields: List<DraftField>) {
    fun encoded(id: UUID, revision: Long): ByteArray {
        require(revision >= 0 && fields.size in 1..64 && fields.map { it.key }.distinct().size == fields.size)
        require(fields.all { field -> field.baseRevision >= 0 && when (kind) {
            DraftKind.IncompleteInput -> field.preview == null && field.problem != null && field.raw != null &&
                field.raw.length <= 16 * 1024 && field.raw.toByteArray(Charsets.UTF_8).let {
                    it.size <= 16 * 1024 && String(it, Charsets.UTF_8) == field.raw
                }
            DraftKind.AppearancePreview -> field.key.owner == "appearance" && field.raw == null && field.problem == null &&
                field.preview != null && field.key.accepts(field.preview)
            DraftKind.SettingPreview -> field.key.owner in SETTING_PREVIEW_OWNERS && field.raw == null &&
                field.problem == null && field.preview != null && field.key.accepts(field.preview)
        } })
        val bytes = encodedDraft {
            text("draft-record-v1"); text(id.toString()); text(workspaceId.toString()); writeLong(revision); text(kind.name)
            writeInt(fields.size)
            for (field in fields.sortedBy { it.key.wire }) {
                text(field.key.wire); text(field.key.type); text("global"); writeLong(field.baseRevision)
                when (kind) {
                    DraftKind.IncompleteInput -> { text(requireNotNull(field.raw)); text(requireNotNull(field.problem).name) }
                    DraftKind.AppearancePreview, DraftKind.SettingPreview -> value(requireNotNull(field.preview))
                }
            }
        }
        require(bytes.size <= 16 * 1024)
        return bytes
    }
}

internal data class EditorDraft(val id: UUID, val revision: Long, val content: DraftContent,
    val conflicts: Set<SettingKey>) {
    // A durable draft never conveys runtime authorization, including after recovery/reopen.
    val inspectionOnly: Boolean get() = true
}
internal data class StoreDraftCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val draftId: UUID, val expectedRevision: Long, val content: DraftContent, val rebase: Boolean = false,
    val imports: Map<SettingKey, UUID> = emptyMap()) {
    fun digest(): String {
        require(epoch > 0 && expectedRevision >= 0)
        require(if (expectedRevision == 0L) draftId == operationId && !rebase else draftId != operationId)
        val payload = content.encoded(draftId, expectedRevision)
        require(imports.size <= 64 && imports.all { (key, id) -> id != operationId &&
            content.fields.any { it.key == key && it.preview is FieldValue.Asset } })
        return hashDraft(encodedDraft {
            text("store-draft-v1"); text(generation.toString()); writeLong(epoch); text(operationId.toString())
            text(hashDraft(payload)); writeBoolean(rebase); writeInt(imports.size)
            imports.toSortedMap(compareBy { it.wire }).forEach { (key, id) -> text(key.wire); text(id.toString()) }
        })
    }
}
internal enum class FinishDraftAction { Discard, UsePreview, AcceptInput }
internal data class DraftValue(val key: SettingKey, val value: FieldValue, val importOperationId: UUID? = null)
internal data class FinishDraftCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val draftId: UUID, val workspaceId: UUID, val expectedRevision: Long, val fields: List<SettingKey>,
    val action: FinishDraftAction, val values: List<DraftValue> = emptyList()) {
    fun digest(): String {
        require(epoch > 0 && expectedRevision > 0 && operationId != draftId)
        require(fields.size in 1..64 && fields.distinct().size == fields.size)
        require(if (action == FinishDraftAction.AcceptInput) values.size == fields.size &&
            values.map { it.key }.toSet() == fields.toSet() else values.isEmpty())
        require(values.all { it.key.accepts(it.value) && (it.importOperationId == null ||
            (it.value is FieldValue.Asset && it.importOperationId != operationId)) })
        return hashDraft(encodedDraft {
            text("finish-draft-v1"); text(generation.toString()); writeLong(epoch); text(operationId.toString())
            text(draftId.toString()); text(workspaceId.toString()); writeLong(expectedRevision); text(action.name)
            writeInt(fields.size); fields.sortedBy { it.wire }.forEach { text(it.wire) }
            writeInt(values.size); values.sortedBy { it.key.wire }.forEach {
                text(it.key.wire); value(it.value); text(it.importOperationId?.toString().orEmpty())
            }
        })
    }
}
internal sealed interface DraftResult {
    data class Durable(val operationId: UUID, val revision: Long) : DraftResult
    data class Conflict(val actualRevision: Long?) : DraftResult
    data class CurrentChanged(val key: SettingKey, val actualRevision: Long) : DraftResult
    data class EditRejected(val reason: EditResult) : DraftResult
    data object Invalid : DraftResult
    data object WrongGeneration : DraftResult
    data object OutcomeExpired : DraftResult
    data object OperationIdReused : DraftResult
    data object Capacity : DraftResult
    data object Busy : DraftResult
    data object Closed : DraftResult
    data object RecoveryRequired : DraftResult
    data object OutcomeUnknown : DraftResult
}

/** The owners whose fields a [DraftKind.SettingPreview] may carry (baseline 682). */
private val SETTING_PREVIEW_OWNERS = setOf("random")

/** Whether drafts of this kind carry a ready value, applied with [FinishDraftAction.UsePreview]. */
internal val DraftKind.preview: Boolean get() = this == DraftKind.AppearancePreview || this == DraftKind.SettingPreview

private fun DataOutputStream.text(text: String) { val bytes = text.toByteArray(Charsets.UTF_8); writeInt(bytes.size); write(bytes) }
private fun DataOutputStream.value(value: FieldValue) {
    writeBoolean(value != FieldValue.Unset); value.encoded()?.let { text(it) }
}
private fun encodedDraft(write: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also {
    DataOutputStream(it).use(write)
}.toByteArray()
private fun hashDraft(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

/** Only the shared qualified transaction may mutate drafts or their asset ownership. */
internal object Drafts {
    private suspend fun admit(db: PooledConnection, meta: StoreMeta, generation: UUID, epoch: Long,
        operationId: UUID, digest: String): DraftResult? {
        if (meta.generation != generation.toString()) return DraftResult.WrongGeneration
        OperationReceipts.find(db, operationId)?.let {
            return if (it.digest == digest) DraftResult.Durable(operationId, it.revision) else DraftResult.OperationIdReused
        }
        return if (OperationReceipts.admit(db, meta, epoch)) null else DraftResult.OutcomeExpired
    }

    suspend fun read(db: PooledConnection, meta: StoreMeta, id: UUID): EditorDraft? {
        val header = db.usePrepared("SELECT workspaceId, kind, revision FROM editor_draft WHERE draftId = ?") {
            it.bindText(1, id.toString()); if (!it.step()) null else Triple(UUID.fromString(it.getText(0)),
                DraftKind.valueOf(it.getText(1)), it.getLong(2))
        } ?: return null
        check(header.third in 1..meta.revision)
        val fields = db.usePrepared("SELECT fieldKey, type, baseRevision, CAST(substr(CAST(raw AS BLOB),1,16385) AS TEXT), problem, value, length(CAST(raw AS BLOB)) FROM editor_draft_field WHERE draftId = ? ORDER BY fieldKey LIMIT 65") { sql ->
            sql.bindText(1, id.toString())
            buildList {
                while (sql.step()) {
                    check(size < 64)
                    check(sql.isNull(6) || sql.getLong(6) in 0..16384)
                    val key = SettingKey.entries.single { it.wire == sql.getText(0) }
                    check(sql.getText(1) == key.type && sql.getLong(2) in 0..header.third)
                    add(DraftField(key, sql.getLong(2), if (sql.isNull(3)) null else sql.getText(3),
                        if (sql.isNull(4)) null else DraftProblem.valueOf(sql.getText(4)),
                        if (header.second.preview) key.decode(if (sql.isNull(5)) null else sql.getText(5))
                        else { check(sql.isNull(5)); null }))
                }
            }
        }
        val content = DraftContent(header.first, header.second, fields)
        content.encoded(id, header.third)
        val expectedRefs = fields.mapNotNull { f -> (f.preview as? FieldValue.Asset)?.let { f.key.wire to it.id.toString() } }.toMap()
        val refs = db.usePrepared("SELECT slot, assetId FROM asset_reference WHERE ownerKind = 'Draft' AND ownerId = ? LIMIT 65") {
            it.bindText(1, id.toString()); buildMap { while (it.step()) { check(size < 64); put(it.getText(0), it.getText(1)) } }
        }
        check(expectedRefs == refs)
        val conflicts = mutableSetOf<SettingKey>()
        for (field in fields) if (FieldTransactions.read(db, field.key).revision != field.baseRevision) conflicts += field.key
        return EditorDraft(id, header.third, content, conflicts)
    }

    suspend fun list(db: PooledConnection, meta: StoreMeta, workspace: UUID?): List<EditorDraft> {
        val ids = db.usePrepared("SELECT draftId FROM editor_draft WHERE (? IS NULL OR workspaceId = ?) ORDER BY draftId LIMIT 33") {
            workspace?.let { value -> it.bindText(1, value.toString()); it.bindText(2, value.toString()) }
                ?: run { it.bindNull(1); it.bindNull(2) }
            buildList { while (it.step()) { check(size < 32); add(UUID.fromString(it.getText(0))) } }
        }
        return ids.map { requireNotNull(read(db, meta, it)) }
    }

    suspend fun store(db: PooledConnection, meta: StoreMeta, command: StoreDraftCommand, digest: String): DraftResult {
        admit(db, meta, command.generation, command.epoch, command.operationId, digest)?.let { return it }
        val old = read(db, meta, command.draftId)
        if ((old?.revision ?: 0) != command.expectedRevision) return DraftResult.Conflict(old?.revision)
        if (old == null) {
            val count = db.usePrepared("SELECT COUNT(*) FROM editor_draft") { check(it.step()); it.getLong(0) }
            if (count >= 32) return DraftResult.Capacity
        } else if (old.content.workspaceId != command.content.workspaceId || old.content.kind != command.content.kind ||
            old.content.fields.map { it.key }.toSet() != command.content.fields.map { it.key }.toSet()) return DraftResult.Invalid
        for (field in command.content.fields) {
            val prior = old?.content?.fields?.single { it.key == field.key }
            if (old != null && !command.rebase) {
                val priorField = checkNotNull(prior) { "Prior draft missing matching field ${field.key}" }
                if (field.baseRevision != priorField.baseRevision) return DraftResult.Invalid
            } else {
                val current = FieldTransactions.read(db, field.key)
                check(current.revision in 0..meta.revision)
                if (field.baseRevision != current.revision) return DraftResult.CurrentChanged(field.key, current.revision)
            }
        }
        val changes = command.content.fields.mapNotNull { field -> field.preview?.let {
            FieldEdit(field.key, field.baseRevision, it, command.imports[field.key])
        } }
        AssetOwnership.validate(db, meta.generation, changes)?.let { return DraftResult.EditRejected(it) }
        val revision = Math.addExact(meta.revision, 1)
        command.content.encoded(command.draftId, revision)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        if (old != null) {
            delete(db, old.id)
            TransactionProbe.reached(TransactionStep.AfterRetainedRemoval)
        }
        db.usePrepared("INSERT INTO editor_draft VALUES (?, ?, ?, ?)") {
            it.bindText(1, command.draftId.toString()); it.bindText(2, command.content.workspaceId.toString())
            it.bindText(3, command.content.kind.name); it.bindLong(4, revision); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        for (field in command.content.fields) {
            db.usePrepared("INSERT INTO editor_draft_field VALUES (?, ?, ?, ?, ?, ?, ?)") {
                it.bindText(1, command.draftId.toString()); it.bindText(2, field.key.wire); it.bindText(3, field.key.type)
                it.bindLong(4, field.baseRevision)
                field.raw?.let { value -> it.bindText(5, value) } ?: it.bindNull(5)
                field.problem?.let { value -> it.bindText(6, value.name) } ?: it.bindNull(6)
                field.preview?.encoded()?.let { value -> it.bindText(7, value) } ?: it.bindNull(7); it.step()
            }
            (field.preview as? FieldValue.Asset)?.let { asset ->
                db.usePrepared("INSERT INTO asset_reference VALUES ('Draft', ?, ?, ?)") {
                    it.bindText(1, command.draftId.toString()); it.bindText(2, field.key.wire); it.bindText(3, asset.id.toString()); it.step()
                }
            }
        }
        AssetOwnership.handoff(db, changes)
        OperationReceipts.record(db, command.operationId, digest, meta.epoch, revision)
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        return DraftResult.Durable(command.operationId, revision)
    }

    suspend fun finish(db: PooledConnection, meta: StoreMeta, command: FinishDraftCommand, digest: String): DraftResult {
        admit(db, meta, command.generation, command.epoch, command.operationId, digest)?.let { return it }
        val old = read(db, meta, command.draftId)
        if (old?.revision != command.expectedRevision) return DraftResult.Conflict(old?.revision)
        if (old.content.workspaceId != command.workspaceId || old.content.fields.map { it.key }.toSet() != command.fields.toSet()) return DraftResult.Invalid
        if (command.action == FinishDraftAction.Discard) {
            delete(db, old.id)
            val revision = Math.addExact(meta.revision, 1)
            OperationReceipts.record(db, command.operationId, digest, meta.epoch, revision)
            return DraftResult.Durable(command.operationId, revision)
        }
        if ((command.action == FinishDraftAction.UsePreview) != old.content.kind.preview) return DraftResult.Invalid
        val changes = old.content.fields.map { field ->
            val accepted = command.values.singleOrNull { it.key == field.key }
            FieldEdit(field.key, field.baseRevision, field.preview ?: requireNotNull(accepted).value, accepted?.importOperationId)
        }
        val now = UndoJournal.now(db); UndoJournal.prune(db, now)
        return when (val result = FieldTransactions.commit(db, meta, command.operationId, digest, changes, now)) {
            is EditResult.Durable -> {
                delete(db, old.id)
                TransactionProbe.reached(TransactionStep.AfterDraftDelete)
                DraftResult.Durable(result.operationId, result.revision)
            }
            else -> DraftResult.EditRejected(result)
        }
    }

    private suspend fun delete(db: PooledConnection, id: UUID) {
        db.usePrepared("DELETE FROM asset_reference WHERE ownerKind = 'Draft' AND ownerId = ?") { it.bindText(1, id.toString()); it.step() }
        db.usePrepared("DELETE FROM editor_draft WHERE draftId = ?") { it.bindText(1, id.toString()); it.step() }
    }
}
