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
import androidx.sqlite.SQLiteException
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Post-close evidence only. Every eventual publisher must reacquire the layout and key readiness. */
internal class VaultCandidateReadiness(
    val layout: VaultLayoutSnapshot, val status: VaultJournalStatus, val key: EpochKey,
) {
    override fun toString(): String = "VaultCandidateReadiness"
}

/** Existing empty candidate and current key; no creation/migration/repair or ordinary authority adoption. */
internal object VaultCandidateInspection {
    /** A publishing caller binds its admitted snapshot before any allowed SQLite sidecar mechanics. */
    suspend fun inspect(
        context: Context, intent: VaultControlRecord.Replacement, expected: VaultLayoutSnapshot? = null,
    ): VaultJournalResult<VaultCandidateReadiness> {
        val phases = VaultReplacementPhases(intent)
        val before = fileValue(VaultLayoutInspection.inspect(context))
        val phase = phases.inspect(before)
        requireState(phase == VaultReplacementPhase.IntentPublished ||
            phase == VaultReplacementPhase.SelectionPublished)
        if (expected != null) requireExpected(expected, before)
        val candidate = before.roots.singleOrNull { it.identity == intent.candidate }
            ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        val read = try {
            fileValue(VaultObservationBoundary.read(context) { coroutine ->
                acquire(context, intent, candidate, coroutine)
            })
        } catch (_: SQLiteException) {
            // Locked, unavailable and damaged SQLite inputs are never absence or permission to repair.
            return VaultJournalResult.Failure(VaultJournalFailure.TemporarilyUnavailable)
        }
        val after = fileValue(VaultLayoutInspection.inspect(context))
        requireState(phases.inspect(after) == phase && sameControls(before, after))
        val current = after.roots.singleOrNull { it.identity == intent.candidate }
        requireState(current?.device == candidate.device && current.inode == candidate.inode &&
            current.manifest == read.manifest)
        return VaultJournalResult.Success(VaultCandidateReadiness(after, read.status, read.key))
    }

    private fun acquire(
        context: Context, intent: VaultControlRecord.Replacement, candidate: VaultRootObservation,
        coroutine: CoroutineContext,
    ): Observed = VaultReadDirectory.openAndroidBase(context).use { base ->
        base.child("credential-vault").use { parent -> parent.child("v2").use { container ->
            container.child(checkNotNull(intent.candidate.root).toString()).use { root ->
                requireState(base.identity == intent.namespace.base && parent.identity == intent.namespace.parent &&
                    container.identity == intent.namespace.container)
                requireState(root.identity == VaultDirectoryIdentity(candidate.device, candidate.inode))
                val observed = VaultSourceInspection.scan(root, coroutine)
                requireState(observed.manifest == candidate.manifest)
                root.child("records").use { records -> requireState(records.entries(1, coroutine).isEmpty()) }
                val original = durableFiles(root, coroutine)
                val anchor = original["journal.anchor"] ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                val mode = ByteBuffer.wrap(anchor.metadata).getInt(MODE_OFFSET)
                requireState(anchor.bytes == ANCHOR_BYTES && mode and MODE_MASK == SEALED_MODE)
                requireState((original["journal.db"]?.bytes ?: 0L) >= SQLITE_HEADER_BYTES)
                base.revalidateIdentity(); parent.revalidateIdentity()
                container.revalidateIdentity(); root.revalidateIdentity()
                // Validate without following links before resolving Android's trusted /data/user alias.
                val path = File(context.noBackupFilesDir,
                    "credential-vault/v2/${intent.candidate.root}/journal.db").canonicalPath
                val journal = VaultCandidateJournal.inspect(path, checkNotNull(intent.candidate.vault), coroutine)
                coroutine.ensureActive()
                cryptoValue(KeystoreRequestMac(context).inspect(journal.key), VaultJournalFailure.EpochKeyUnavailable)
                coroutine.ensureActive()
                val current = durableFiles(root, coroutine)
                requireState(preservedFiles(original, current))
                val final = container.child(checkNotNull(intent.candidate.root).toString()).use { currentRoot ->
                    requireState(currentRoot.identity == root.identity)
                    VaultSourceInspection.scan(currentRoot, coroutine)
                }
                requireState(final.vault == intent.candidate.vault && final.bundles == 0)
                base.revalidateIdentity(); parent.revalidateIdentity()
                container.revalidateIdentity(); root.revalidateIdentity()
                Observed(journal.status, journal.key, final.manifest)
            }
        } }
    }

    private fun requireExpected(expected: VaultLayoutSnapshot, actual: VaultLayoutSnapshot) {
        requireState(expected.base == actual.base && expected.parent == actual.parent &&
            expected.container == actual.container)
        requireState(sameControls(expected, actual) && expected.controlBytes == actual.controlBytes)
        requireState(expected.journalBytes == actual.journalBytes && expected.cipherBytes == actual.cipherBytes &&
            expected.bundles == actual.bundles)
        requireState(expected.roots.size == actual.roots.size)
        expected.roots.zip(actual.roots).forEach { (old, live) ->
            requireState(old.identity == live.identity && old.manifest == live.manifest)
            requireState(old.device == live.device && old.inode == live.inode)
        }
    }

    /** Shared-memory bookkeeping is not durable journal content; all other existing files remain exact. */
    private fun durableFiles(
        root: VaultReadDirectory, coroutine: CoroutineContext,
    ): Map<String, VaultReadDirectory.ObservedFile> =
        root.entries(MAX_ROOT_ENTRIES, coroutine).filter { it != "records" && it != "journal.db-shm" }.associateWith {
            root.file(it, VaultSourceInspection.MAX_JOURNAL_BYTES, coroutine)
        }

    private fun preservedFiles(
        before: Map<String, VaultReadDirectory.ObservedFile>, after: Map<String, VaultReadDirectory.ObservedFile>,
    ): Boolean {
        val exact = before.all { (name, old) ->
            val current = after[name]
            current != null && current.metadata.contentEquals(old.metadata) && current.digest == old.digest
        }
        val added = after.keys - before.keys
        return exact && added.all { it == "journal.db-wal" && after.getValue(it).bytes == 0L }
    }

    private fun sameControls(before: VaultLayoutSnapshot, after: VaultLayoutSnapshot): Boolean =
        before.controls.keys == after.controls.keys && before.controls.all { (slot, old) ->
            val current = after.controls.getValue(slot)
            old.stage == current.stage && old.stageManifest == current.stageManifest &&
                old.file?.digest == current.file?.digest && old.relocation == current.relocation
        }

    private class Observed(val status: VaultJournalStatus, val key: EpochKey, val manifest: VaultControlDigest)
    private fun requireState(value: Boolean) = VaultSql.requireState(value)
    private const val MAX_ROOT_ENTRIES = 7
    private const val SQLITE_HEADER_BYTES = 100L
    private const val ANCHOR_BYTES = 21L
    private const val MODE_OFFSET = 16
    private const val MODE_MASK = 511 // 0777
    private const val SEALED_MODE = 256 // 0400
}
