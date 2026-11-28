/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.database.SQLException
import android.system.ErrnoException
import android.system.Os
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real SQLite recovery classification; no Room migration, key creation or selected authority. */
class VaultCandidateInitializationTest {
    @Test fun emptyExistingDatabaseIsUninitializedOnlyWithoutAnyAnchor() {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultArchiveFixture.write(VaultSeedExperiment.path(f), byteArrayOf())
            assertSame(VaultCandidateJournal.Uninitialized, recover(f, seed))
            for (anchor in listOf(VaultCandidateJournal.Anchor.Partial, VaultCandidateJournal.Anchor.Sealed)) {
                refused { recover(f, seed, anchor) }
            }
            assertEquals(0L, VaultSeedExperiment.path(f).length())
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun missingAndFinalLinkedDatabaseNeverCreateOrFollow() {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            try { recover(f, seed); fail("Missing file became a database") } catch (_: SQLException) { }
            assertFalse(VaultSeedExperiment.path(f).exists())
            val target = File(f.sandbox, "synthetic-target.db")
            VaultArchiveFixture.write(target, byteArrayOf())
            Os.symlink(target.path, VaultSeedExperiment.path(f).path)
            // Preserve the final link in this path: canonicalPath would resolve it before SQLite.
            val linked = File(f.sandbox.canonicalFile, "seed.db").path
            try {
                VaultCandidateJournal.recoverInitialization(linked, seed.vault,
                    VaultCandidateJournal.Anchor.Absent, EmptyCoroutineContext)
                fail("Final symlink accepted")
            } catch (_: SQLException) { }
            assertEquals(0L, target.length())
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun allCallbackRollbacksAreRecognizedBeforeAnyReinitialization() = runBlocking<Unit> {
        for (cut in listOf("BeforeRows", "AfterEpochRow", "AfterRows")) VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            try {
                VaultSeedExperiment.create(f, seed) { step, _ -> if (step == cut) throw IOException("synthetic cut") }
                fail("Callback did not fail")
            } catch (_: IOException) { }
            assertSame(VaultCandidateJournal.Uninitialized, recover(f, seed))
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun committedPreparingSeedRetainsExactIdsWithoutProvisioning() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultSeedExperiment.create(f, seed)
            val before = VaultSeedExperiment.path(f).readBytes()
            for (anchor in VaultCandidateJournal.Anchor.entries) {
                val observed = recover(f, seed, anchor) as VaultCandidateJournal.Observation
                assertTrue(observed.preparing)
                assertEquals(seed.vault, observed.status.vault)
                assertEquals(seed.epoch, observed.status.epoch)
                assertEquals(seed.key, observed.key.id)
                assertEquals(0L, observed.status.revision)
                assertEquals("VaultCandidateJournalObservation", observed.toString())
                assertEquals(CryptoFailure.MissingKey,
                    (KeystoreRequestMac(f.context).inspect(observed.key) as VaultCryptoResult.Failure).reason)
            }
            assertArrayEquals(before, VaultSeedExperiment.path(f).readBytes())
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun foreignSchemaZeroAndDamagedBytesAreNeverUninitialized() {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultArchiveFixture.write(VaultSeedExperiment.path(f), byteArrayOf())
            VaultSeedExperiment.existing(f).use { it.execSQL("CREATE TABLE foreign_data(value TEXT)") }
            val before = VaultSeedExperiment.path(f).readBytes()
            refused { recover(f, seed) }
            assertArrayEquals(before, VaultSeedExperiment.path(f).readBytes())
            VaultSeedExperiment.path(f).writeBytes(ByteArray(256) { 7 })
            try { recover(f, seed); fail("Corrupt bytes accepted") } catch (_: SQLException) { }
            assertArrayEquals(ByteArray(256) { 7 }, VaultSeedExperiment.path(f).readBytes())
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun schemaIdentityMissingRowsAndAuthorityCannotBecomeFresh() = runBlocking<Unit> {
        val edits = listOf(
            "DELETE FROM vault_meta", "DELETE FROM admission_epochs", "PRAGMA user_version=2",
            "UPDATE room_master_table SET identity_hash='wrong'", "CREATE TABLE extra(value TEXT)",
            "INSERT INTO provider_authority VALUES(1,'synthetic-foreign-owner')",
            "INSERT INTO secret_bindings VALUES(randomblob(16),1,0,NULL,0)",
        )
        for (edit in edits) seeded { f, seed ->
            VaultSeedExperiment.existing(f).use { it.execSQL(edit) }
            unchangedRefusal(f, seed)
        }
    }

    @Test fun typedCountersEpochStatesAndNonzeroIdentitiesAreRequired() = runBlocking<Unit> {
        val edits = listOf(
            "UPDATE vault_meta SET revision=-1", "UPDATE vault_meta SET revision=1.5",
            "UPDATE vault_meta SET revision=9223372036854775807", "UPDATE vault_meta SET nextOrdinal=3",
            "UPDATE vault_meta SET retiredThrough=1", "UPDATE vault_meta SET recoveryState=1",
            "UPDATE vault_meta SET vaultId=zeroblob(16)", "UPDATE vault_meta SET admissionEpoch=zeroblob(16)",
            "UPDATE admission_epochs SET keyId=zeroblob(16)", "UPDATE admission_epochs SET ordinal=1.5",
            "UPDATE admission_epochs SET state=1.5", "UPDATE admission_epochs SET state=3",
            "UPDATE admission_epochs SET state=2", // Open cannot retain initial revision0.
        )
        for (edit in edits) seeded { f, seed ->
            VaultSeedExperiment.existing(f).use { it.execSQL(edit) }
            unchangedRefusal(f, seed)
        }
    }

    @Test fun wrongExpectedVaultAndZeroExpectedVaultRefuse() = runBlocking<Unit> {
        seeded { f, seed ->
            unchangedRefusal(f, seed.copy(vault = UUID.randomUUID()))
            unchangedRefusal(f, seed.copy(vault = VaultRootIdentity.ZERO))
        }
    }

    @Test fun readyAndRepairedOpenEpochsRequireSealedAnchorAndKeepActualKeys() = runBlocking<Unit> {
        for (repaired in listOf(false, true)) VaultCandidateFixture.create(repaired).use { f ->
            for (anchor in listOf(VaultCandidateJournal.Anchor.Absent, VaultCandidateJournal.Anchor.Partial)) {
                refused { VaultCandidateJournal.recoverInitialization(f.database.canonicalPath,
                    f.status.vault, anchor, EmptyCoroutineContext) }
            }
            val observed = VaultCandidateJournal.recoverInitialization(f.database.canonicalPath, f.status.vault,
                VaultCandidateJournal.Anchor.Sealed, EmptyCoroutineContext) as VaultCandidateJournal.Observation
            assertFalse(observed.preparing)
            assertEquals(f.status.epoch, observed.status.epoch)
            assertEquals(f.status.revision, observed.status.revision)
            assertEquals(f.key.id, observed.key.id)
            assertTrue(KeystoreRequestMac(f.context).inspect(f.key) is VaultCryptoResult.Success)
        }
    }

    @Test fun readinessStillRefusesPreparingAndRollbackMode() = runBlocking<Unit> {
        seeded { f, seed ->
            refused { VaultCandidateJournal.inspect(VaultSeedExperiment.path(f).canonicalPath,
                seed.vault, EmptyCoroutineContext) }
            VaultSeedExperiment.existing(f).use { it.execSQL("PRAGMA journal_mode=WAL") }
            refused { VaultCandidateJournal.inspect(VaultSeedExperiment.path(f).canonicalPath,
                seed.vault, EmptyCoroutineContext) }
            assertTrue((recover(f, seed) as VaultCandidateJournal.Observation).preparing)
        }
    }

    @Test fun cancellationBeforeAcquisitionPreservesFileAndClosesNothingUnowned() = runBlocking<Unit> {
        seeded { f, seed ->
            val before = VaultSeedExperiment.path(f).readBytes()
            val cancelled = Job().also { it.cancel() }
            try {
                VaultCandidateJournal.recoverInitialization(VaultSeedExperiment.path(f).canonicalPath,
                    seed.vault, VaultCandidateJournal.Anchor.Absent, cancelled)
                fail("Cancelled acquisition ran")
            } catch (_: CancellationException) { }
            assertArrayEquals(before, VaultSeedExperiment.path(f).readBytes())
            assertEquals(0, descriptors(f))
            FileInputStream(f.marker).use { assertTrue(descriptors(f) > 0) }
            assertEquals(0, descriptors(f))
        }
    }

    private suspend fun seeded(block: suspend (VaultArchiveFixture, VaultSeedExperiment.Seed) -> Unit) {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultSeedExperiment.create(f, seed)
            block(f, seed)
            assertEquals(0, descriptors(f))
        }
    }

    private fun recover(f: VaultArchiveFixture, seed: VaultSeedExperiment.Seed,
        anchor: VaultCandidateJournal.Anchor = VaultCandidateJournal.Anchor.Absent) =
        VaultCandidateJournal.recoverInitialization(VaultSeedExperiment.path(f).canonicalPath,
            seed.vault, anchor, EmptyCoroutineContext)

    private fun unchangedRefusal(f: VaultArchiveFixture, seed: VaultSeedExperiment.Seed) {
        val before = VaultSeedExperiment.path(f).readBytes()
        refused { recover(f, seed) }
        assertArrayEquals(before, VaultSeedExperiment.path(f).readBytes())
        assertEquals(0, descriptors(f))
    }

    private fun refused(block: () -> Unit) {
        try { block(); fail("Unsafe initialization accepted") }
        catch (error: VaultJournalProblem) { assertEquals(VaultJournalFailure.RecoveryRequired, error.reason) }
    }

    private fun descriptors(f: VaultArchiveFixture): Int {
        val prefix = f.sandbox.canonicalPath + "/"
        return checkNotNull(File("/proc/self/fd").list()).count { name ->
            try { Os.readlink("/proc/self/fd/$name").startsWith(prefix) } catch (_: ErrnoException) { false }
        }
    }
}
