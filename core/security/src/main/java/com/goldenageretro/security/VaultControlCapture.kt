/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Pure exact-effect classification; Ready is not a filesystem capability or user approval. */
internal enum class VaultCaptureState { Ready, Complete, Conflict }

/**
 * One fixed source/destination and its complete original observation. No retargeting or cleanup.
 * Actual mutation must reacquire opening admission and qualify rename/fsync/lost replies separately.
 */
internal class VaultControlCapture private constructor(
    private val before: VaultLayoutSnapshot,
    val source: VaultControlSlot,
    val archive: VaultControlSlot,
) {
    fun state(current: VaultLayoutSnapshot): VaultCaptureState {
        if (!sameSurroundings(current)) return VaultCaptureState.Conflict
        val old = before.controls.getValue(source)
        val live = current.controls[source]
        val target = current.controls[archive]
        return when {
            sameEntry(old, live) && sameEntry(before.controls[archive], target) -> VaultCaptureState.Ready
            // A recreated source is newer work, even when the old archive effect can still be found.
            live != null || target == null -> VaultCaptureState.Conflict
            relocated(old, target) -> VaultCaptureState.Complete
            else -> VaultCaptureState.Conflict
        }
    }

    /** Only a live writer retaining the newly created directory capability may use this projection. */
    fun withOwnedReservation(current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity): VaultControlCapture? {
        val target = current.controls[archive]
        val unchanged = sameSurroundings(current) && sameEntry(before.controls[source], current.controls[source])
        val eligible = !source.directory && before.controls[archive] == null
        val ownsEmpty = target?.stage == owned && target.file == null
        return if (eligible && unchanged && ownsEmpty) VaultControlCapture(current, source, archive) else null
    }

    private fun sameSurroundings(current: VaultLayoutSnapshot): Boolean =
        before.base == current.base && before.parent == current.parent && before.container == current.container &&
            before.journalBytes == current.journalBytes && before.cipherBytes == current.cipherBytes &&
            before.bundles == current.bundles && before.controlBytes == current.controlBytes &&
            before.roots.size == current.roots.size && before.roots.zip(current.roots).all { (a, b) ->
                a.identity == b.identity && a.device == b.device && a.inode == b.inode && a.manifest == b.manifest
            } && VaultControlSlot.entries.filter { it != source && it != archive }.all {
                sameEntry(before.controls[it], current.controls[it])
            }

    private fun relocated(old: VaultControlEntry, target: VaultControlEntry): Boolean {
        if (old.stage != null) return old.stage == target.stage && old.relocation == target.relocation
        val originalDirectory = before.controls[archive]?.stage
        if (originalDirectory != null && target.stage != originalDirectory) return false
        return old.file?.relocation == target.file?.relocation && target.file != null
    }

    override fun toString(): String = "VaultControlCapture"

    companion object {
        private val archives = setOf(VaultControlSlot.Retained0, VaultControlSlot.Retained1, VaultControlSlot.Retained2)

        /** Explicitly names an empty destination reservation where one was already observed. */
        fun create(
            snapshot: VaultLayoutSnapshot, source: VaultControlSlot, archive: VaultControlSlot,
        ): VaultControlCapture? {
            val namespacePresent = snapshot.parent != null && snapshot.container != null
            val validSlots = source !in archives && archive in archives
            if (!namespacePresent || !validSlots) return null
            val original = snapshot.controls[source] ?: return null
            val destination = snapshot.controls[archive]
            if (destination != null && (original.stage != null || destination.file != null)) return null
            if (!source.directory && validFinal(source, original.file?.record())) return null
            return VaultControlCapture(snapshot, source, archive)
        }

        private fun validFinal(slot: VaultControlSlot, record: VaultControlRecord?): Boolean = when (slot) {
            VaultControlSlot.Selected -> record is VaultControlRecord.Selection
            VaultControlSlot.Replacement -> record is VaultControlRecord.Replacement
            VaultControlSlot.Completed -> record is VaultControlRecord.Completion
            else -> false
        }

        private fun sameEntry(a: VaultControlEntry?, b: VaultControlEntry?): Boolean = when {
            a == null || b == null -> a == null && b == null
            else -> a.slot == b.slot && a.stage == b.stage && a.stageManifest == b.stageManifest &&
                a.file?.digest == b.file?.digest && a.relocation == b.relocation
        }
    }
}
