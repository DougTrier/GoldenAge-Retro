/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID

/** Reviewed portable scalar choices only; never raw tables, assets, drafts or runtime authorization (baseline817). */
object PortableSettingsBackup {
    private const val MAX_WIRE_CHARACTERS = 16384
    private val keys = listOf(SettingKey.ReelSystemsOff, SettingKey.CoverStyle)
    /** Fresh public names, not a mutable authority over the private typed allowlist. */
    val names: Set<String> get() = keys.map { it.wire }.toSet()

    /** Exact durable values: unset is omitted, explicit empty SystemSet retained. Read failures propagate. */
    suspend fun read(context: Context): Map<String, String> {
        val snapshot = store(context).snapshot()
        return buildMap {
            for (key in this@PortableSettingsBackup.keys) {
                val value = snapshot.fields.getValue(key).value
                check(key.accepts(value))
                value.encoded()?.let { put(key.wire, it) }
            }
        }
    }

    /** Pure bounded validation using the existing strict codecs, before any destination mutation. */
    fun valid(name: String, wire: String): Boolean = decoded(name, wire) != null

    /** One current-revision typed write; only this exact operation's durable receipt counts as success. */
    suspend fun restore(context: Context, name: String, wire: String): Boolean {
        val (key, value) = decoded(name, wire) ?: return false
        val store = store(context)
        val queue = store.edits()
        val snapshot = store.snapshot()
        val operation = UUID.randomUUID()
        val plan = EditPlan(snapshot.generation, snapshot.epoch, operation, UUID.randomUUID(), key.owner,
            listOf(PlannedField(key, RevisionCondition.At(snapshot.fields.getValue(key).revision), value)))
        return when (val admission = queue.submit(plan)) {
            is EditAdmission.Rejected -> false
            is EditAdmission.Accepted -> (admission.ticket.await().result as? EditResult.Durable)
                ?.operationId == operation
        }
    }

    private fun decoded(name: String, wire: String): Pair<SettingKey, FieldValue>? {
        val key = keys.firstOrNull { it.wire == name }
        val value = if (key != null && wire.length <= MAX_WIRE_CHARACTERS) {
            runCatching { key.decode(wire) }.getOrNull()
        } else null
        return if (key == null || value == null) null else key to value
    }

    private suspend fun store(context: Context): DurableStore =
        DurableStore.open(context.applicationContext, "goldenage-retro.db")
}
