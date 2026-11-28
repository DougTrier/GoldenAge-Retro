/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Binds what was reviewed; values are read only from the retained immutable snapshot. */
internal data class ApplyPresetCommand(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val presetId: UUID,
    val presetRevision: Long,
    val snapshotId: UUID,
    val fields: List<PresetFieldExpectation>,
) {
    fun digest(): String {
        require(epoch > 0 && presetRevision > 0 && operationId != presetId && operationId != snapshotId)
        require(fields.size in 1..64 && fields.map { it.key }.distinct().size == fields.size)
        require(fields.all { it.revision >= 0 })
        return scopedDigest("apply-preset-v1", generation, epoch, operationId) {
            writeUTF(presetId.toString()); writeLong(presetRevision); writeUTF(snapshotId.toString())
            writeInt(fields.size)
            fields.sortedBy { it.key.wire }.forEach { writeUTF(it.key.wire); writeLong(it.revision) }
        }
    }
}

/** Explicit complete scope; ordinary EditCommand owner restrictions are never relaxed. */
internal data class ScopedUndoCommand(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val targetOperationId: UUID,
    val targetRevision: Long,
    val fields: List<SettingKey>,
    val action: EditAction = EditAction.Undo,
) {
    fun digest(): String {
        require(epoch > 0 && targetRevision > 0 && operationId != targetOperationId)
        require(action == EditAction.Undo || action == EditAction.DiscardUndo)
        require(fields.size in 1..64 && fields.distinct().size == fields.size)
        return scopedDigest("scoped-undo-v1", generation, epoch, operationId) {
            writeUTF(targetOperationId.toString()); writeLong(targetRevision); writeUTF(action.wire)
            writeInt(fields.size); fields.sortedBy { it.wire }.forEach { writeUTF(it.wire) }
        }
    }
}

private fun scopedDigest(kind: String, generation: UUID, epoch: Long, operationId: UUID,
    payload: DataOutputStream.() -> Unit): String {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use {
        it.writeUTF(kind); it.writeUTF(generation.toString()); it.writeLong(epoch)
        it.writeUTF(operationId.toString()); it.writeUTF("global"); it.payload()
    }
    require(bytes.size() <= 16 * 1024)
    return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
