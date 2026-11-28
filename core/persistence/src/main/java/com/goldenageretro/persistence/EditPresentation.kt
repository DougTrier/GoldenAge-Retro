/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

internal sealed interface WriteStatus {
    data object Kept : WriteStatus
    data class Pending(val operationId: UUID) : WriteStatus
    data class Failed(val operationId: UUID, val reason: EditResult) : WriteStatus
}

/** Immutable per-field state; it never performs writes or substitutes an effective fallback for intent. */
internal data class EditPresentation(
    val generation: UUID,
    val key: SettingKey,
    val desired: FieldValue,
    val durable: FieldState,
    val status: WriteStatus,
) {
    companion object {
        fun from(snapshot: StoreSnapshot, key: SettingKey): EditPresentation {
            val field = snapshot.fields.getValue(key)
            return EditPresentation(snapshot.generation, key, field.value, field, WriteStatus.Kept)
        }
    }

    fun pending(operationId: UUID, value: FieldValue): EditPresentation {
        require(key.accepts(value))
        return copy(desired = value, status = WriteStatus.Pending(operationId))
    }
    fun pending(operationId: UUID, value: Boolean?): EditPresentation = pending(operationId, FieldValue.boolean(value))

    fun rejected(operationId: UUID, reason: EditResult): EditPresentation =
        if (status == WriteStatus.Pending(operationId)) copy(status = WriteStatus.Failed(operationId, reason)) else this

    fun observe(snapshot: StoreSnapshot): EditPresentation {
        if (snapshot.generation != generation) return this
        val field = snapshot.fields.getValue(key)
        if (field.revision < durable.revision) return this
        return copy(durable = field, desired = if (status == WriteStatus.Kept) field.value else desired)
    }

    fun completed(operationId: UUID, outcome: EditOutcome): EditPresentation {
        var updated = outcome.snapshot?.let(::observe) ?: this
        val command = outcome.command
        val change = command?.changes?.firstOrNull { it.key == key }
        val validReceipt = outcome.result is EditResult.Durable && command?.generation == generation &&
            command.operationId == operationId && outcome.result.operationId == operationId && change != null
        if (validReceipt) {
            // A receipt is authoritative even if the post-commit refresh failed. Never regress revisions.
            if (outcome.result.revision > updated.durable.revision) {
                updated = updated.copy(durable = FieldState(change.value, outcome.result.revision))
            }
        }
        if (updated.status != WriteStatus.Pending(operationId)) return updated
        return if (validReceipt) {
            updated.copy(desired = updated.durable.value, status = WriteStatus.Kept)
        } else updated.copy(status = WriteStatus.Failed(operationId,
            if (outcome.result is EditResult.Durable) EditResult.InvalidCommand else outcome.result))
    }

    fun effective(defaultValue: FieldValue, unavailableFallback: FieldValue? = null): FieldValue {
        require(key.accepts(defaultValue) && (unavailableFallback == null || key.accepts(unavailableFallback)))
        return unavailableFallback ?: durable.value.takeUnless { it == FieldValue.Unset } ?: defaultValue
    }
    fun effective(defaultValue: Boolean, unavailableFallback: Boolean? = null): Boolean =
        (effective(FieldValue.BooleanValue(defaultValue), unavailableFallback?.let { FieldValue.BooleanValue(it) }) as FieldValue.BooleanValue).value
}
