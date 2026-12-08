/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Complete read-only layout acquisition; only VaultJournal's opening guard admits production callers. */
internal object VaultLayoutInspection {
    private const val MAX_ROOTS = 4
    private const val MAX_PARENT_ENTRIES = 2
    private const val MAX_CONTROL_BYTES = 8192L
    private val slots = VaultControlSlot.entries.associateBy { it.fileName }

    suspend fun inspect(context: Context): VaultFileResult<VaultLayoutSnapshot> =
        VaultObservationBoundary.read(context) { coroutine ->
            VaultReadDirectory.openAndroidBase(context).use { base ->
                val scan = Scan(base, coroutine)
                base.optionalChild("credential-vault")?.use { parent -> scan.parent(parent) }
                base.revalidate()
                scan.snapshot()
            }
        }

    private class Scan(val base: VaultReadDirectory, val coroutine: CoroutineContext) {
        val budget = VaultSourceInspection.Budget()
        val roots = mutableListOf<VaultRootObservation>()
        val controls = mutableMapOf<VaultControlSlot, VaultControlEntry>()
        var parent: VaultDirectoryIdentity? = null
        var container: VaultDirectoryIdentity? = null
        var controlBytes = 0L

        fun parent(dir: VaultReadDirectory) {
            parent = dir.identity
            val names = dir.entries(MAX_PARENT_ENTRIES, coroutine)
            demand(names.all { it == "v1" || it == "v2" }, VaultFileFailure.CorruptOrUnsafe)
            if ("v1" in names) dir.child("v1").use { source(it, null) }
            if ("v2" in names) dir.child("v2").use { container(it) }
            unchanged(dir, names, MAX_PARENT_ENTRIES)
        }

        private fun container(dir: VaultReadDirectory) {
            container = dir.identity
            val limit = MAX_ROOTS + slots.size
            val names = dir.entries(limit, coroutine)
            val generated = names.filter { it !in slots }
            demand(generated.size + roots.size <= MAX_ROOTS, VaultFileFailure.BudgetExceeded)
            val ids = generated.map { name ->
                val id = try { UUID.fromString(name) } catch (_: IllegalArgumentException) { null }
                demand(id != null && id != VaultRootIdentity.ZERO && id.toString() == name,
                    VaultFileFailure.CorruptOrUnsafe)
                checkNotNull(id)
            }
            for (id in ids) dir.child(id.toString()).use { source(it, id) }
            for (name in names.filter { it in slots }) {
                coroutine.ensureActive()
                val slot = slots.getValue(name)
                controls[slot] = if (slot.directory) dir.child(name).use { stage(it, slot) }
                else VaultControlEntry(slot, null, null, controlFile(dir, name).first, null)
            }
            unchanged(dir, names, limit)
        }

        private fun source(dir: VaultReadDirectory, id: UUID?) {
            val observed = VaultSourceInspection.scan(dir, coroutine, budget)
            roots += VaultRootObservation(VaultRootIdentity(id, observed.vault), observed.directory.device,
                observed.directory.inode, observed.manifest)
        }

        private fun stage(dir: VaultReadDirectory, slot: VaultControlSlot): VaultControlEntry {
            val names = dir.entries(1, coroutine)
            demand(names.all { it == "record.bin" }, VaultFileFailure.CorruptOrUnsafe)
            val encoder = VaultManifestEncoder()
            encoder.directory("", dir.metadata, names.size)
            val file = if (names.isEmpty()) null else {
                val (file, observed) = controlFile(dir, "record.bin")
                encoder.file("record.bin", observed.metadata, observed.digest)
                file
            }
            unchanged(dir, names, 1)
            encoder.endDirectory()
            return VaultControlEntry(slot, dir.identity, encoder.finish(), file,
                VaultControlRelocation.directory(dir.metadata, file))
        }

        private fun controlFile(dir: VaultReadDirectory, name: String):
            Pair<VaultControlFileObservation, VaultReadDirectory.ObservedFile> {
            val limit = minOf(VaultControlFileObservation.MAX_BYTES.toLong(), MAX_CONTROL_BYTES - controlBytes)
            val observed = dir.file(name, limit, coroutine, capture = true)
            controlBytes += observed.bytes
            val bytes = checkNotNull(observed.copyBytes()) { "Captured control file bytes missing" }
            return VaultControlFileObservation(observed.metadata, bytes) to observed
        }

        private fun unchanged(dir: VaultReadDirectory, names: List<String>, limit: Int) {
            demand(names == dir.entries(limit, coroutine), VaultFileFailure.Conflict)
            dir.revalidate()
        }

        fun snapshot(): VaultLayoutSnapshot = VaultLayoutSnapshot(base.identity, parent, container, roots, controls,
            budget.journalBytes, budget.cipherBytes, budget.bundles, controlBytes)
    }
}
