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
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.SQLiteException
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.DirectoryIteratorException
import kotlinx.coroutines.currentCoroutineContext

/** Admitted candidate writes only; retained roots, controls and ordinary references are never rewritten. */
internal object VaultCandidatePreparer {
    suspend fun prepare(
        context: Context, request: VaultCandidatePreparation,
    ): VaultJournalResult<VaultCandidateReadiness> {
        val attempt = Attempt(context, request)
        return try { VaultJournalResult.Success(attempt.run()) }
        catch (error: VaultObservationFailure) {
            attempt.failure(when (error.reason) {
                VaultFileFailure.Conflict -> VaultJournalFailure.Conflict
                VaultFileFailure.BudgetExceeded -> VaultJournalFailure.BudgetExceeded
                VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
                else -> VaultJournalFailure.RecoveryRequired
            })
        } catch (error: VaultJournalProblem) { attempt.failure(error.reason) }
        catch (_: ErrnoException) { attempt.failure(VaultJournalFailure.TemporarilyUnavailable) }
        catch (_: IOException) { attempt.failure(VaultJournalFailure.TemporarilyUnavailable) }
        catch (_: DirectoryIteratorException) { attempt.failure(VaultJournalFailure.TemporarilyUnavailable) }
        catch (_: SQLiteException) { attempt.failure(VaultJournalFailure.TemporarilyUnavailable) }
        catch (_: SecurityException) { attempt.failure(VaultJournalFailure.TemporarilyUnavailable) }
    }

    private class Attempt(val context: Context, val request: VaultCandidatePreparation) {
        private var attempted = false
        private val database = File(context.noBackupFilesDir, "credential-vault/v2/${request.root}/journal.db")

        fun failure(reason: VaultJournalFailure) = VaultJournalResult.Failure(
            if (attempted && reason !in knownRefusals) VaultJournalFailure.OutcomeUnknown else reason)

        private suspend fun observe() = fileValue(VaultLayoutInspection.inspect(context))
        private suspend fun preserved() { demand(request.preserved(observe()), VaultFileFailure.Conflict) }

        suspend fun run(): VaultCandidateReadiness {
            val before = observe()
            demand(request.matches(before), VaultFileFailure.Conflict)
            demand(before.journalBytes <= VaultSourceInspection.MAX_JOURNAL_BYTES - VaultCandidateDatabase.WORK_BYTES &&
                StatFs(context.noBackupFilesDir.path).availableBytes >= VaultCandidateDatabase.WORK_BYTES,
                VaultFileFailure.BudgetExceeded)
            return VaultReadDirectory.openAndroidBase(context).use { base ->
                base.child("credential-vault").use { parent -> parent.child("v2").use { container ->
                    container.child(request.root.toString()).use { root ->
                        fun pinned() {
                            demand(base.identity == before.base && parent.identity == before.parent &&
                                container.identity == before.container && root.identity ==
                                VaultDirectoryIdentity(request.candidate.device, request.candidate.inode),
                                VaultFileFailure.Conflict)
                            base.revalidateIdentity(); parent.revalidateIdentity()
                            container.revalidateIdentity(); root.revalidateIdentity()
                        }
                        pinned()
                        val initial = scan(container)
                        demand(initial.manifest == request.candidate.manifest && initial.bundles == 0,
                            VaultFileFailure.Conflict)
                        demand(initial.journalBytes <= VaultCandidateDatabase.MAX_FILES_BYTES,
                            VaultFileFailure.BudgetExceeded)
                        attempted = true
                        container.synchronizeFile("replacement.bin",
                            checkNotNull(before.controls.getValue(VaultControlSlot.Replacement).file) {
                                "Replacement control file missing before intent sync"
                            })
                        container.synchronize()
                        VaultPreparationProbe.reached(VaultPreparationStep.IntentSynced)
                        demand(request.matches(observe()), VaultFileFailure.Conflict)
                        pinned()
                        withRecords(root) { records ->
                            prepare(root, container) { pinned(); records.revalidateIdentity() }
                        }
                    }
                } }
            }
        }

        private suspend fun withRecords(
            root: VaultReadDirectory, action: suspend (VaultReadDirectory) -> VaultCandidateReadiness,
        ): VaultCandidateReadiness {
            val names = root.entries(MAX_ENTRIES, currentCoroutineContext())
            val created = "records" !in names
            demand(!created || names.isEmpty(), VaultFileFailure.CorruptOrUnsafe)
            val records = if (created) root.reserveChild("records") else root.child("records")
            return records.use {
                if (created) VaultPreparationProbe.reached(VaultPreparationStep.RecordsCreated)
                demand(records.entries(1, currentCoroutineContext()).isEmpty(), VaultFileFailure.CorruptOrUnsafe)
                action(records)
            }
        }

        private fun databaseGuard(ancestry: () -> Unit): () -> Unit {
            val dbStat = Os.lstat(database.path)
            return {
                ancestry()
                val live = Os.lstat(database.path)
                demand(OsConstants.S_ISREG(live.st_mode) && live.st_dev == dbStat.st_dev &&
                    live.st_ino == dbStat.st_ino && live.st_nlink == 1L && live.st_uid == dbStat.st_uid &&
                    live.st_mode and UNSAFE_MODE == 0, VaultFileFailure.Conflict)
            }
        }

        private suspend fun prepare(
            root: VaultReadDirectory, container: VaultReadDirectory, ancestry: () -> Unit,
        ): VaultCandidateReadiness {
            val coroutine = currentCoroutineContext()
            val names = root.entries(MAX_ENTRIES, coroutine)
            val anchor = if ("journal.anchor" in names) root.file("journal.anchor", ANCHOR_BYTES.toLong(), coroutine,
                capture = true) else null
            val bytes = ByteBuffer.allocate(ANCHOR_BYTES).putInt(ANCHOR_MAGIC).put(1)
                .putLong(request.vault.mostSignificantBits).putLong(request.vault.leastSignificantBits).array()
            val anchorState = anchorState(anchor, bytes)
            if ("journal.db" !in names) {
                demand(names == listOf("records"), VaultFileFailure.CorruptOrUnsafe)
                ancestry(); preserved()
                root.createCandidateDatabase()
            }
            val pinned = databaseGuard(ancestry)
            pinned(); preserved()
            val path = database.canonicalPath
            val initialized = initialize(path, anchorState, pinned)
            synchronize(root)
            container.synchronize()
            VaultPreparationProbe.reached(VaultPreparationStep.SeedSynced)
            pinned(); preserved()
            val sealed = root.completeCandidateAnchor(bytes, anchor)
            fun anchored() {
                pinned()
                val actual = root.file("journal.anchor", ANCHOR_BYTES.toLong(), coroutine)
                demand(actual.metadata.contentEquals(sealed.metadata) && actual.digest == sealed.digest,
                    VaultFileFailure.Conflict)
            }
            anchored(); preserved()
            val status = VaultCandidateDatabase.ready(context, path, initialized.observed, initialized.seed,
                ::anchored, ::preserved)
            synchronize(root)
            container.synchronize()
            VaultPreparationProbe.reached(VaultPreparationStep.JournalSynced)
            anchored(); preserved()
            val final = scan(container)
            demand(final.bundles == 0 && final.journalBytes <= VaultCandidateDatabase.MAX_FILES_BYTES,
                VaultFileFailure.BudgetExceeded)
            val result = when (val readiness = VaultCandidateInspection.inspect(context, request.intent)) {
                is VaultJournalResult.Success -> readiness.value
                is VaultJournalResult.Failure -> VaultAdmission.reject(readiness.reason)
            }
            demand(request.preserved(result.layout) && result.status.epoch == status.epoch &&
                result.status.revision == status.revision, VaultFileFailure.Conflict)
            anchored()
            VaultPreparationProbe.reached(VaultPreparationStep.Verified)
            return result
        }

        private suspend fun scan(container: VaultReadDirectory): VaultSourceInspection.Observation =
            container.child(request.root.toString()).use { VaultSourceInspection.scan(it, currentCoroutineContext()) }

        private suspend fun synchronize(root: VaultReadDirectory) {
            val coroutine = currentCoroutineContext()
            for (name in root.entries(MAX_ENTRIES, coroutine).filter { it != "records" }) {
                root.synchronizeCandidateFile(name, root.file(name, VaultCandidateDatabase.MAX_FILES_BYTES, coroutine))
            }
            root.child("records").use { it.synchronize() }
            root.synchronize()
        }

        /** The reservation survives only this uninterrupted seed transaction; persisted rows cannot recreate it. */
        private suspend fun initialize(
            path: String, anchor: VaultCandidateJournal.Anchor, pinned: () -> Unit,
        ): Initialization {
            val coroutine = currentCoroutineContext()
            val initial = VaultCandidateJournal.recoverInitialization(path, request.vault, anchor, coroutine)
            pinned(); preserved()
            val seed = if (initial == VaultCandidateJournal.Uninitialized) {
                VaultCandidateDatabase.seed(context, path, request.vault, pinned)
            } else null
            val observed = VaultCandidateJournal.recoverInitialization(path, request.vault, anchor, coroutine)
                as? VaultCandidateJournal.Observation ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            if (seed != null) demand(observed.preparing && observed.status.epoch == seed.epoch &&
                observed.key.id == seed.reservation.key.id && observed.status.revision == 0L, VaultFileFailure.Conflict)
            return Initialization(observed, seed)
        }

        private fun anchorState(
            observed: VaultReadDirectory.ObservedFile?, expected: ByteArray,
        ): VaultCandidateJournal.Anchor {
            if (observed == null) return VaultCandidateJournal.Anchor.Absent
            val prefix = checkNotNull(observed.copyBytes())
            demand(prefix.size <= expected.size && prefix.indices.all { prefix[it] == expected[it] },
                VaultFileFailure.CorruptOrUnsafe)
            val mode = ByteBuffer.wrap(observed.metadata).getInt(MODE_OFFSET) and MODE_MASK
            val sealed = mode == SEALED_MODE && prefix.size == expected.size
            demand(sealed || mode == WRITABLE_MODE, VaultFileFailure.CorruptOrUnsafe)
            return if (sealed) VaultCandidateJournal.Anchor.Sealed else VaultCandidateJournal.Anchor.Partial
        }
    }

    private class Initialization(
        val observed: VaultCandidateJournal.Observation, val seed: VaultCandidateDatabase.Seed?,
    )

    private const val MAX_ENTRIES = 7
    private const val ANCHOR_BYTES = 21
    private const val ANCHOR_MAGIC = 0x47525649
    private const val MODE_OFFSET = 16
    private const val MODE_MASK = 511
    private const val SEALED_MODE = 256
    private const val WRITABLE_MODE = 384
    private const val UNSAFE_MODE = 3647 // 07077
    private val knownRefusals = setOf(VaultJournalFailure.BudgetExceeded, VaultJournalFailure.EpochKeyUnavailable)
}
