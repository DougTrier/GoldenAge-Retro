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

internal enum class PresetAction { Create, Update, Rename, Delete }
internal data class PresetFieldExpectation(val key: SettingKey, val revision: Long)
internal data class PresetCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val presetId: UUID, val action: PresetAction, val expectedRevision: Long,
    val name: String? = null, val fields: List<PresetFieldExpectation> = emptyList()) {
    fun digest(): String {
        require(epoch > 0 && expectedRevision >= 0)
        require(if (action == PresetAction.Create) presetId == operationId && expectedRevision == 0L
            else presetId != operationId && expectedRevision > 0)
        require(if (action in setOf(PresetAction.Create, PresetAction.Rename)) name != null && validPresetName(name) else name == null)
        require(if (action in setOf(PresetAction.Create, PresetAction.Update)) fields.size in 1..64 else fields.isEmpty())
        require(fields.all { it.revision >= 0 } && fields.map { it.key }.distinct().size == fields.size)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) { val encoded = value.toByteArray(); out.writeInt(encoded.size); out.write(encoded) }
            text("named-preset-v1"); text(generation.toString()); out.writeLong(epoch); text(operationId.toString())
            text(presetId.toString()); text(action.name); out.writeLong(expectedRevision)
            out.writeBoolean(name != null); name?.let(::text)
            out.writeInt(fields.size)
            for (field in fields.sortedBy { it.key.wire }) { text(field.key.wire); out.writeLong(field.revision) }
        }
        require(bytes.size() <= 16 * 1024)
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal fun validPresetName(name: String): Boolean = name.length in 1..160 && name.isNotBlank() &&
    name.codePointCount(0, name.length) <= 80 && name.none { Character.isISOControl(it) } &&
    name.toByteArray(Charsets.UTF_8).let { it.size <= 320 && String(it, Charsets.UTF_8) == name }

internal data class NamedSnapshot(val id: UUID, val capturedRevision: Long, val fields: Map<SettingKey, FieldState>)
internal data class NamedPreset(val id: UUID, val name: String, val revision: Long,
    val current: NamedSnapshot, val previous: NamedSnapshot?)
internal data class PresetSummary(val id: UUID, val name: String, val revision: Long)
internal sealed interface PresetResult {
    data class Durable(val operationId: UUID, val revision: Long) : PresetResult
    data class Conflict(val actualRevision: Long?) : PresetResult
    data class CurrentChanged(val key: SettingKey, val actualRevision: Long) : PresetResult
    data object Invalid : PresetResult
    data object WrongGeneration : PresetResult
    data object OutcomeExpired : PresetResult
    data object OperationIdReused : PresetResult
    data object Capacity : PresetResult
    data object Busy : PresetResult
    data object Closed : PresetResult
    data object RecoveryRequired : PresetResult
    data object OutcomeUnknown : PresetResult
}

/** All mutations run inside the store's qualified FULL writer transaction. */
internal object Presets {
    suspend fun mutate(db: PooledConnection, meta: StoreMeta, command: PresetCommand, digest: String): PresetResult {
        if (meta.generation != command.generation.toString()) return PresetResult.WrongGeneration
        OperationReceipts.find(db, command.operationId)?.let {
            return if (it.digest == digest) PresetResult.Durable(command.operationId, it.revision) else PresetResult.OperationIdReused
        }
        if (!OperationReceipts.admit(db, meta, command.epoch)) return PresetResult.OutcomeExpired
        val old = header(db, command.presetId)
        check(old == null || old.revision <= meta.revision)
        if (command.action == PresetAction.Create) {
            if (old != null) return PresetResult.Conflict(old.revision)
            val count = db.usePrepared("SELECT COUNT(*) FROM preset") { check(it.step()); it.getLong(0) }
            if (count >= 1000) return PresetResult.Capacity
        } else {
            if (old == null || old.revision != command.expectedRevision) return PresetResult.Conflict(old?.revision)
            read(db, command.presetId) // Validate pointer ownership before releasing any named references.
        }
        val captured = linkedMapOf<SettingKey, FieldState>()
        for (expected in command.fields.sortedBy { it.key.wire }) {
            val actual = db.usePrepared("SELECT type, value, revision FROM user_field WHERE fieldKey = ? AND scope = 'global'") {
                it.bindText(1, expected.key.wire)
                if (!it.step()) FieldState(FieldValue.Unset, 0) else {
                    check(it.getText(0) == expected.key.type)
                    FieldState(expected.key.decode(if (it.isNull(1)) null else it.getText(1)), it.getLong(2))
                }
            }
            check(actual.revision in 0..meta.revision)
            if (actual.revision != expected.revision) return PresetResult.CurrentChanged(expected.key, actual.revision)
            captured[expected.key] = actual
        }
        val revision = Math.addExact(meta.revision, 1L)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        when (command.action) {
            PresetAction.Create -> {
                db.usePrepared("INSERT INTO preset VALUES (?, ?, ?, ?, NULL)") {
                    it.bindText(1, command.presetId.toString()); it.bindText(2, requireNotNull(command.name))
                    it.bindLong(3, revision); it.bindText(4, command.operationId.toString()); it.step()
                }
                capture(db, command, meta.revision, captured)
            }
            PresetAction.Update -> {
                requireNotNull(old).previous?.let {
                    removeSnapshot(db, it)
                    TransactionProbe.reached(TransactionStep.AfterRetainedRemoval)
                }
                capture(db, command, meta.revision, captured)
                db.usePrepared("UPDATE preset SET revision = ?, currentSnapshot = ?, previousSnapshot = ? WHERE presetId = ?") {
                    it.bindLong(1, revision); it.bindText(2, command.operationId.toString()); it.bindText(3, old.current.toString())
                    it.bindText(4, command.presetId.toString()); it.step()
                }
            }
            PresetAction.Rename -> db.usePrepared("UPDATE preset SET name = ?, revision = ? WHERE presetId = ?") {
                it.bindText(1, requireNotNull(command.name)); it.bindLong(2, revision); it.bindText(3, command.presetId.toString()); it.step()
            }
            PresetAction.Delete -> {
                removeSnapshot(db, requireNotNull(old).current)
                old.previous?.let { removeSnapshot(db, it) }
                db.usePrepared("DELETE FROM preset WHERE presetId = ?") { it.bindText(1, command.presetId.toString()); it.step() }
            }
        }
        OperationReceipts.record(db, command.operationId, digest, meta.epoch, revision)
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        return PresetResult.Durable(command.operationId, revision)
    }

    private suspend fun capture(db: PooledConnection, command: PresetCommand, revision: Long, fields: Map<SettingKey, FieldState>) {
        db.usePrepared("INSERT INTO preset_snapshot VALUES (?, ?, ?)") {
            it.bindText(1, command.operationId.toString()); it.bindText(2, command.presetId.toString()); it.bindLong(3, revision); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        for ((key, state) in fields) {
            db.usePrepared("INSERT INTO preset_field VALUES (?, ?, ?, ?, ?)") {
                it.bindText(1, command.operationId.toString()); it.bindText(2, key.wire); it.bindText(3, key.type)
                state.value.encoded()?.let { value -> it.bindText(4, value) } ?: it.bindNull(4)
                it.bindLong(5, state.revision); it.step()
            }
            (state.value as? FieldValue.Asset)?.let { asset ->
                db.usePrepared("INSERT INTO asset_reference VALUES ('Named', ?, ?, ?)") {
                    it.bindText(1, command.operationId.toString()); it.bindText(2, key.wire); it.bindText(3, asset.id.toString()); it.step()
                }
            }
        }
    }

    private suspend fun removeSnapshot(db: PooledConnection, id: UUID) {
        db.usePrepared("DELETE FROM asset_reference WHERE ownerKind = 'Named' AND ownerId = ?") { it.bindText(1, id.toString()); it.step() }
        db.usePrepared("DELETE FROM preset_snapshot WHERE snapshotId = ?") { it.bindText(1, id.toString()); it.step() }
    }

    private data class Header(val name: String, val revision: Long, val current: UUID, val previous: UUID?)
    private suspend fun header(db: PooledConnection, id: UUID): Header? =
        db.usePrepared("SELECT name, revision, currentSnapshot, previousSnapshot FROM preset WHERE presetId = ?") {
            it.bindText(1, id.toString())
            if (!it.step()) null else Header(it.getText(0), it.getLong(1), UUID.fromString(it.getText(2)),
                if (it.isNull(3)) null else UUID.fromString(it.getText(3))).also { value ->
                check(validPresetName(value.name) && value.revision > 0 && value.current != value.previous)
            }
        }

    suspend fun read(db: PooledConnection, id: UUID): NamedPreset? {
        val row = header(db, id) ?: return null
        val retained = db.usePrepared("SELECT snapshotId FROM preset_snapshot WHERE presetId = ? LIMIT 3") {
            it.bindText(1, id.toString()); buildSet { while (it.step()) add(UUID.fromString(it.getText(0))) }
        }
        check(retained == setOfNotNull(row.current, row.previous))
        suspend fun snapshot(snapshot: UUID): NamedSnapshot {
            val captured = db.usePrepared("SELECT capturedRevision FROM preset_snapshot WHERE snapshotId = ? AND presetId = ?") {
                it.bindText(1, snapshot.toString()); it.bindText(2, id.toString()); check(it.step()); it.getLong(0)
            }
            check(captured >= 0)
            val fields = db.usePrepared("SELECT fieldKey, type, value, sourceRevision FROM preset_field WHERE snapshotId = ? ORDER BY fieldKey LIMIT 65") {
                it.bindText(1, snapshot.toString())
                buildMap {
                    while (it.step()) {
                        check(size < 64)
                        val key = SettingKey.entries.single { key -> key.wire == it.getText(0) }
                        check(key.type == it.getText(1) && it.getLong(3) in 0..captured)
                        put(key, FieldState(key.decode(if (it.isNull(2)) null else it.getText(2)), it.getLong(3)))
                    }
                    check(isNotEmpty())
                }
            }
            return NamedSnapshot(snapshot, captured, fields)
        }
        return NamedPreset(id, row.name, row.revision, snapshot(row.current), row.previous?.let { snapshot(it) })
    }

    suspend fun list(db: PooledConnection, after: UUID?, limit: Int): List<PresetSummary> {
        require(limit in 1..100)
        return db.usePrepared("SELECT presetId, name, revision FROM preset WHERE presetId > ? ORDER BY presetId LIMIT ?") {
            it.bindText(1, after?.toString() ?: ""); it.bindLong(2, limit.toLong())
            buildList { while (it.step()) {
                check(validPresetName(it.getText(1)) && it.getLong(2) > 0)
                add(PresetSummary(UUID.fromString(it.getText(0)), it.getText(1), it.getLong(2)))
            } }
        }
    }
}
