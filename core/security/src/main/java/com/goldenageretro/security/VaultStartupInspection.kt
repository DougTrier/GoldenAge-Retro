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
import android.system.ErrnoException
import android.system.OsConstants
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/** Read-only bounded startup metadata acquisition; no payload traversal, database/key open or repair. */
internal object VaultStartupInspection {
    private val slots = VaultControlSlot.entries.associateBy { it.fileName }
    private const val MAX_ROOTS = 4

    suspend fun inspect(context: Context): VaultFileResult<VaultStartupSnapshot> =
        VaultObservationBoundary.read(context) { coroutine ->
            val first = acquire(context, coroutine)
            val second = acquire(context, coroutine)
            demand(first.sameEvidence(second), VaultFileFailure.Conflict)
            second
        }

    private fun acquire(context: Context, coroutine: CoroutineContext): VaultStartupSnapshot =
        VaultReadDirectory.openAndroidBase(context).use { base ->
            val scan = Scan(base, coroutine)
            base.optionalChild("credential-vault")?.use { parent -> scan.parent(parent) }
            base.revalidate()
            scan.snapshot()
        }

    private class Scan(val base: VaultReadDirectory, val coroutine: CoroutineContext) {
        var parent: VaultDirectoryIdentity? = null
        var container: VaultDirectoryIdentity? = null
        val roots = mutableListOf<VaultStartupRoot>()
        val controls = mutableMapOf<VaultControlSlot, VaultControlEntry>()

        fun parent(dir: VaultReadDirectory) {
            parent = dir.identity
            val names = dir.entries(2, coroutine)
            demand(names.all { it == "v1" || it == "v2" }, VaultFileFailure.CorruptOrUnsafe)
            if ("v1" in names) dir.child("v1").use { root(it, null) }
            if ("v2" in names) dir.child("v2").use { container(it) }
            unchanged(dir, names, 2)
        }

        private fun container(dir: VaultReadDirectory) {
            container = dir.identity
            val limit = MAX_ROOTS + slots.size
            val names = dir.entries(limit, coroutine)
            val generated = names.filter { it !in slots }
            demand(generated.size + roots.size <= MAX_ROOTS, VaultFileFailure.BudgetExceeded)
            for (name in generated) {
                val id = try { UUID.fromString(name) } catch (_: IllegalArgumentException) { null }
                demand(id != null && id != VaultRootIdentity.ZERO && id.toString() == name,
                    VaultFileFailure.CorruptOrUnsafe)
                dir.child(name).use { root(it, checkNotNull(id)) }
            }
            for (name in names.filter { it in slots }) {
                val slot = slots.getValue(name)
                controls[slot] = if (slot.directory) dir.child(name).use { stage(it, slot) }
                    else VaultControlEntry(slot, null, null, file(dir, name).first, null)
            }
            unchanged(dir, names, limit)
        }

        private fun root(dir: VaultReadDirectory, id: UUID?) {
            val anchor = try { file(dir, "journal.anchor").first } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) null else throw error
            }
            val vault = anchor?.let { VaultSourceInspection.anchorIdentity(it.copyBytes()) }
            roots += VaultStartupRoot(VaultRootIdentity(id, vault), dir.identity, anchor)
            dir.revalidate()
        }

        private fun stage(dir: VaultReadDirectory, slot: VaultControlSlot): VaultControlEntry {
            val names = dir.entries(1, coroutine)
            demand(names.all { it == "record.bin" }, VaultFileFailure.CorruptOrUnsafe)
            val encoder = VaultManifestEncoder()
            encoder.directory("", dir.metadata, names.size)
            val observed = if (names.isEmpty()) null else file(dir, "record.bin")
            observed?.second?.let { encoder.file("record.bin", it.metadata, it.digest) }
            unchanged(dir, names, 1)
            encoder.endDirectory()
            return VaultControlEntry(slot, dir.identity, encoder.finish(), observed?.first,
                VaultControlRelocation.directory(dir.metadata, observed?.first))
        }

        private fun file(dir: VaultReadDirectory, name: String):
            Pair<VaultControlFileObservation, VaultReadDirectory.ObservedFile> {
            val observed = dir.file(name, VaultControlFileObservation.MAX_BYTES.toLong(), coroutine, capture = true)
            val bytes = checkNotNull(observed.copyBytes()) { "Captured startup control file bytes missing" }
            return VaultControlFileObservation(observed.metadata, bytes) to observed
        }

        private fun unchanged(dir: VaultReadDirectory, names: List<String>, limit: Int) {
            demand(names == dir.entries(limit, coroutine), VaultFileFailure.Conflict)
            dir.revalidate()
        }

        fun snapshot() = VaultStartupSnapshot(base.identity, parent, container, roots, controls)
    }
}
