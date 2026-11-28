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

// Only reviewed fields are admitted. No arbitrary key/value, path, secret or Intent storage.
internal enum class SettingKey(val wire: String, val owner: String, val type: String) {
    ManualFollow("manual.preference.follow", "manual", "boolean"),
    ReducedMotion("accessibility.reducedMotion", "settings", "boolean"),
    UiSound("accessibility.uiSound", "settings", "boolean"),
    Wallpaper("appearance.wallpaper", "appearance", "asset"),
    ManualCover("appearance.manualCover", "appearance", "asset"),
    // The one fixed-domain artwork style (baseline 283): flat, box3d or physical; unset is the bundled flat default.
    CoverStyle("appearance.coverStyle", "appearance", "cover-style"),
    // The systems a person switched off the Random game's reels (baseline 682); unset is none, every system on.
    ReelSystemsOff("random.reelSystemsOff", "random", "system-set"),
    ;

    fun accepts(value: FieldValue): Boolean = value == FieldValue.Unset ||
        (type == "boolean" && value is FieldValue.BooleanValue) || (type == "asset" && value is FieldValue.Asset) ||
        (type == "cover-style" && value is FieldValue.CoverStyleValue) ||
        (type == "system-set" && value is FieldValue.SystemSet)

    fun decode(value: String?): FieldValue = if (value == null) FieldValue.Unset else when (type) {
        "boolean" -> FieldValue.BooleanValue(when (value) { "0" -> false; "1" -> true; else -> error("Invalid boolean") })
        "asset" -> FieldValue.Asset(UUID.fromString(value).also { check(it.toString() == value) })
        // Qualified: inside this enum the bare name is the CoverStyle key, not the style type.
        "cover-style" -> FieldValue.CoverStyleValue(com.goldenageretro.persistence.CoverStyle.fromWire(value)
            ?: error("Invalid cover style"))
        "system-set" -> FieldValue.SystemSet.fromWire(value) ?: error("Invalid system set")
        else -> error("Unregistered value type")
    }
}

internal sealed interface FieldValue {
    data object Unset : FieldValue
    data class BooleanValue(val value: Boolean) : FieldValue
    data class Asset(val id: UUID) : FieldValue
    data class CoverStyleValue(val style: CoverStyle) : FieldValue

    /**
     * A set of systems by their shipped platform-table IDs (baseline 682, INV-585): only known systems, at most
     * [MAX_SYSTEMS], written sorted and comma-separated so one set always has one encoding.
     */
    class SystemSet private constructor(val systems: Set<String>) : FieldValue {
        override fun equals(other: Any?): Boolean = other is SystemSet && other.systems == systems
        override fun hashCode(): Int = systems.hashCode()
        override fun toString(): String = "SystemSet(${systems.sorted()})"

        companion object {
            const val MAX_SYSTEMS = 160
            private val KNOWN: Set<String> by lazy { PlatformTable.ENTRIES.map { it.platformId }.toSet() }

            /** The set of [systems], or null when one is not a shipped system or there are too many. */
            fun of(systems: Set<String>): SystemSet? =
                if (systems.size <= MAX_SYSTEMS && systems.all { it in KNOWN }) SystemSet(systems.toSet()) else null

            /** The set a stored [wire] value names, or null when it is not exactly one set's own encoding. */
            fun fromWire(wire: String): SystemSet? {
                val parts = if (wire.isEmpty()) emptyList() else wire.split(',')
                val set = of(parts.toSet()) ?: return null
                return set.takeIf { parts.size == set.systems.size && set.wire() == wire }
            }
        }

        fun wire(): String = systems.sorted().joinToString(",")
    }

    fun encoded(): String? = when (this) {
        Unset -> null
        is BooleanValue -> if (value) "1" else "0"
        is Asset -> id.toString()
        is CoverStyleValue -> style.wire
        is SystemSet -> wire()
    }
    companion object { fun boolean(value: Boolean?): FieldValue = value?.let(::BooleanValue) ?: Unset }
}

internal data class FieldEdit(val key: SettingKey, val expectedRevision: Long, val value: FieldValue,
    val importOperationId: UUID? = null) {
    constructor(key: SettingKey, expectedRevision: Long, value: Boolean?) : this(key, expectedRevision, FieldValue.boolean(value))
}
internal enum class EditAction(val wire: String) { SetFields("set-fields"), Undo("undo"), DiscardUndo("discard-undo") }

internal data class EditCommand(
    val generation: UUID,
    val epoch: Long,
    val operationId: UUID,
    val owner: String,
    val changes: List<FieldEdit>,
    val action: EditAction = EditAction.SetFields,
    val targetOperationId: UUID? = null,
) {
    fun canonicalDigest(): String {
        require(epoch > 0 && SettingKey.entries.any { it.owner == owner })
        require(if (action == EditAction.SetFields) targetOperationId == null && changes.size in 1..64
            else targetOperationId != null && targetOperationId != operationId && changes.isEmpty())
        require(changes.map { it.key }.distinct().size == changes.size)
        require(changes.all { it.expectedRevision >= 0 && it.key.owner == owner && it.key.accepts(it.value) &&
            (it.importOperationId == null || (it.value is FieldValue.Asset && it.importOperationId != operationId)) })
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            fun text(value: String) {
                val encoded = value.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size)
                output.write(encoded)
            }
            output.writeInt(1) // Canonical command encoding version, independent of schema version.
            text(generation.toString())
            output.writeLong(epoch)
            text(operationId.toString())
            text(owner)
            text(action.wire)
            text("global")
            if (action != EditAction.SetFields) text(requireNotNull(targetOperationId).toString())
            output.writeInt(changes.size)
            changes.sortedBy { it.key.wire }.forEach {
                text(it.key.wire)
                output.writeLong(it.expectedRevision)
                text(it.key.type)
                when (val value = it.value) {
                    FieldValue.Unset -> output.writeByte(0)
                    is FieldValue.BooleanValue -> output.writeByte(if (value.value) 2 else 1)
                    is FieldValue.Asset -> {
                        output.writeByte(3); text(value.id.toString())
                        output.writeBoolean(it.importOperationId != null)
                        it.importOperationId?.let { id -> text(id.toString()) }
                    }
                    // Appended discriminator; the bytes above for every older value are unchanged (baseline 283).
                    is FieldValue.CoverStyleValue -> { output.writeByte(4); text(value.style.wire) }
                    // Appended discriminator; every older value's bytes are unchanged (baseline 682).
                    is FieldValue.SystemSet -> { output.writeByte(5); text(value.wire()) }
                }
            }
        }
        require(bytes.size() <= 16 * 1024)
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal data class FieldState(val value: FieldValue, val revision: Long) {
    constructor(value: Boolean?, revision: Long) : this(FieldValue.boolean(value), revision)
}
internal data class StoreSnapshot(
    val generation: UUID,
    val revision: Long,
    val epoch: Long,
    val fields: Map<SettingKey, FieldState>,
    val writerPolicy: WriterPolicy,
)

internal data class WriterPolicy(val synchronous: Long, val foreignKeys: Long, val journal: String, val sqliteVersion: String)

internal sealed interface EditResult {
    data class Durable(val operationId: UUID, val revision: Long) : EditResult
    data class Conflict(val key: SettingKey, val actualRevision: Long) : EditResult
    data class PresetChanged(val actualRevision: Long?) : EditResult
    data class PredecessorFailed(val operationId: UUID) : EditResult
    data object OperationIdReused : EditResult
    data object WrongGeneration : EditResult
    data object OutcomeExpired : EditResult
    data object InvalidCommand : EditResult
    data object Busy : EditResult
    data object Closed : EditResult
    data object RecoveryRequired : EditResult
    data object UndoUnavailable : EditResult
    data object RecoveryCapacity : EditResult
    data object AssetUnavailable : EditResult
    data object ImportMismatch : EditResult
    // Includes ambiguous COMMIT errors. Resolve with the SAME operation ID; never claim rollback.
    data object OutcomeUnknown : EditResult
}
