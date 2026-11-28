/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual existing Room schema/Keystore readiness, never a directory-name-only oracle. */
class VaultCandidateInspectionTest {
    @Test fun freshExistingCandidateAndSelectedPhaseInspectWithoutCreatingAuthority() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val before = f.database.readBytes()
            val beforeNames = f.root.list()!!.sorted()
            val first = success(f.inspect())
            println("CANDIDATE_READONLY entriesBefore=$beforeNames entriesAfter=${f.root.list()!!.sorted()}")
            assertEquals(f.status.vault, first.status.vault)
            assertEquals(f.status.epoch, first.status.epoch)
            assertEquals(f.status.revision, first.status.revision)
            assertArrayEquals(before, f.database.readBytes())
            val second = success(f.inspect())
            assertEquals(first.status.revision, second.status.revision)
            val phases = VaultReplacementPhases(f.intent)
            f.layout.source(VaultControlSlot.Selected, phases.selectionBytes())
            assertEquals(f.status.epoch, success(f.inspect()).status.epoch)
            f.layout.source(VaultControlSlot.Completed, phases.completionBytes())
            assertFailure(f.inspect()) // Historical completion may already contain credentials; not this empty path.
            assertEquals("VaultCandidateReadiness", first.toString())
        }
    }

    @Test fun absentEmptyCorruptOrWrongSchemaDatabaseIsNeverCreatedOrMigrated() = runBlocking<Unit> {
        for (kind in 0..4) VaultCandidateFixture.create().use { f ->
            when (kind) {
                0 -> check(f.database.delete())
                1 -> f.database.writeBytes(byteArrayOf())
                2 -> f.database.writeBytes(ByteArray(256) { 7 })
                3 -> f.execute("PRAGMA user_version=2")
                4 -> f.execute("CREATE TABLE extra(value TEXT)")
            }
            val before = if (f.database.exists()) f.database.readBytes() else null
            assertFailure(f.inspect())
            if (before == null) assertFalse(f.database.exists()) else assertArrayEquals(before, f.database.readBytes())
        }
    }

    @Test fun metadataAndEpochFaultsCannotBeRoundedOrAdopted() = runBlocking<Unit> {
        val edits = listOf(
            "UPDATE vault_meta SET revision=0", "UPDATE vault_meta SET revision=1.5",
            "UPDATE vault_meta SET nextOrdinal=3", "UPDATE vault_meta SET retiredThrough=1",
            "UPDATE vault_meta SET recoveryState=1", "UPDATE vault_meta SET vaultId=zeroblob(16)",
            "UPDATE vault_meta SET admissionEpoch=zeroblob(16)",
            "UPDATE admission_epochs SET state=1", "UPDATE admission_epochs SET ordinal=1.5",
            "UPDATE admission_epochs SET keyId=zeroblob(16)",
            "UPDATE vault_meta SET revision=9223372036854775807",
        )
        for (sql in edits) VaultCandidateFixture.create().use { f ->
            f.execute(sql)
            val before = f.database.readBytes()
            assertFailure(f.inspect())
            assertArrayEquals(before, f.database.readBytes())
        }
    }

    @Test fun copiedRoomIdentityDoesNotHideAlteredSchemaOrOrdinaryAuthority() = runBlocking<Unit> {
        for (sql in listOf("ALTER TABLE provider_authority ADD COLUMN hidden TEXT",
            "INSERT INTO provider_authority VALUES(1,'synthetic-foreign-owner')",
            "CREATE TRIGGER unexpected AFTER UPDATE ON vault_meta BEGIN SELECT 1; END")) {
            VaultCandidateFixture.create().use { f ->
                f.execute(sql)
                val before = f.database.readBytes()
                assertFailure(f.inspect())
                assertArrayEquals(before, f.database.readBytes())
            }
        }
    }

    @Test fun missingKeyNeverRecreatesItsAlias() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val mac = KeystoreRequestMac(f.context)
            assertTrue(mac.deleteRetired(f.key) is VaultCryptoResult.Success) // Exact fixture-owned key only.
            val failure = f.inspect() as VaultJournalResult.Failure
            assertEquals(VaultJournalFailure.EpochKeyUnavailable, failure.reason)
            assertEquals(CryptoFailure.MissingKey, (mac.inspect(f.key) as VaultCryptoResult.Failure).reason)
        }
    }

    @Test fun walCommittedMetadataIsObservedInsteadOfTheOlderMainDatabase() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            BundledSQLiteDriver().open(f.database.path).use { db ->
                db.execSQL("PRAGMA wal_autocheckpoint=0")
                db.execSQL("UPDATE vault_meta SET revision=7")
                assertTrue(File(f.root, "journal.db-wal").length() > 0)
                val before = f.database.readBytes()
                val wal = File(f.root, "journal.db-wal").readBytes()
                val observed = success(f.inspect())
                assertEquals(7L, observed.status.revision)
                assertArrayEquals(before, f.database.readBytes())
                assertArrayEquals(wal, File(f.root, "journal.db-wal").readBytes())
            }
        }
    }

    @Test fun mutableAnchorAndLinkedDatabaseRefuseWithoutFollowingTheTarget() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val anchor = File(f.root, "journal.anchor")
            Os.chmod(anchor.path, 384)
            assertFailure(f.inspect())
            Os.chmod(anchor.path, 256)
            val target = File(f.layout.sandbox, "synthetic-outside.db")
            Os.rename(f.database.path, target.path)
            Os.symlink(target.path, f.database.path)
            val bytes = target.readBytes()
            assertFailure(f.inspect())
            assertArrayEquals(bytes, target.readBytes())
        }
    }

    @Test fun actualRepairedBootstrapEpochCanBeInspectedWithoutAnotherReservation() = runBlocking<Unit> {
        VaultCandidateFixture.create(repaired = true).use { f ->
            val observed = success(f.inspect())
            assertEquals(f.status.epoch, observed.status.epoch)
            assertEquals(2L, observed.status.revision)
            assertTrue(KeystoreRequestMac(f.context).inspect(f.key) is VaultCryptoResult.Success)
        }
    }

    @Test fun populatedCredentialsAndRecordsRefuseWithoutDeletingAnything() = runBlocking<Unit> {
        val edits = listOf(
            "INSERT INTO secret_bindings VALUES(randomblob(16),1,0,NULL,0)",
            "INSERT INTO secret_generations VALUES(randomblob(16),randomblob(16),1,randomblob(16)," +
                "randomblob(16),1,1,NULL,NULL,38,NULL)",
            "INSERT INTO secret_operations VALUES(randomblob(16),randomblob(16),1,1,randomblob(16)," +
                "0,0,randomblob(32),NULL,1,NULL,NULL,512)",
        )
        for (sql in edits) VaultCandidateFixture.create().use { f ->
            f.execute(sql)
            val before = f.database.readBytes()
            assertFailure(f.inspect())
            assertArrayEquals(before, f.database.readBytes())
        }
        VaultCandidateFixture.create().use { f ->
            val record = File(f.root, "records/${UUID.randomUUID()}.pending")
            VaultArchiveFixture.mkdir(record)
            VaultArchiveFixture.write(File(record, "envelope.bin"), byteArrayOf(1, 2, 3))
            assertFailure(f.inspect())
            assertArrayEquals(byteArrayOf(1, 2, 3), File(record, "envelope.bin").readBytes())
        }
    }

    @Test fun unusableExistingPlatformKeyCannotPassOnMetadataAlone() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(f.key) is VaultCryptoResult.Success)
            val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(f.key.alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(256).setKeyValidityForOriginationEnd(java.util.Date(1)).build())
            generator.generateKey() // Deliberately unusable replacement of this test's own alias, never production repair.
            assertFailure(f.inspect())
            assertEquals(CryptoFailure.CorruptOrUnsupported,
                (KeystoreRequestMac(f.context).inspect(f.key) as VaultCryptoResult.Failure).reason)
        }
    }

    @Test fun busyAndCancellationReleaseTheActualOpeningOwner() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            VaultObservationProbe.callback = { if (it == VaultObservationStep.SourceRead) {
                VaultObservationProbe.callback = null
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val worker = async(Dispatchers.IO) { f.inspect() }
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS))
                assertEquals(VaultJournalFailure.Busy, (f.inspect() as VaultJournalResult.Failure).reason)
                assertEquals(VaultJournalFailure.Busy, (VaultJournal.open(f.context) as VaultJournalResult.Failure).reason)
            } finally { release.countDown() }
            success(worker.await())
            repeat(3) {
                val job = Job()
                VaultObservationProbe.callback = { if (it == VaultObservationStep.FileChunk) {
                    VaultObservationProbe.callback = null; job.cancel()
                } }
                try { withContext(job) { f.inspect() }; fail("Cancellation returned success") }
                catch (_: CancellationException) { /* Cancellation remains cancellation, no background opener. */ }
                success(f.inspect())
            }
        }
    }

    @Test fun lateControlOrCandidateContentChangesInvalidateTheReadinessEvidence() = runBlocking<Unit> {
        for (changeControl in listOf(true, false)) VaultCandidateFixture.create().use { f ->
            var scans = 0
            VaultObservationProbe.callback = { if (it == VaultObservationStep.SourceRead && ++scans == 3) {
                VaultObservationProbe.callback = null
                if (changeControl) f.layout.source(VaultControlSlot.CompletedPending, byteArrayOf(9))
                else RandomAccessFile(f.database, "rw").use { file ->
                    file.seek(100); val value = file.readByte(); file.seek(100); file.writeByte(value.toInt() xor 1)
                }
            } }
            assertFailure(f.inspect())
            assertEquals(3, scans)
            if (changeControl) assertArrayEquals(byteArrayOf(9),
                File(f.layout.container, "completed.pending/record.bin").readBytes())
        }
    }

    @Test fun deniedDatabaseAndLinkedSidecarsRemainUnavailableWithoutTouchingTarget() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val before = f.database.readBytes()
            Os.chmod(f.database.path, 0)
            try { assertFailure(f.inspect()) } finally { Os.chmod(f.database.path, 384) }
            assertArrayEquals(before, f.database.readBytes())
            val target = File(f.layout.sandbox, "synthetic-shared-memory")
            VaultArchiveFixture.write(target, byteArrayOf(8, 9))
            Os.symlink(target.path, File(f.root, "journal.db-shm").path)
            assertFailure(f.inspect())
            assertArrayEquals(byteArrayOf(8, 9), target.readBytes())
        }
    }

    @Test fun extraMetaOrEpochRowsAndCounterExtremesAreNotValidPreparations() = runBlocking<Unit> {
        val edits = listOf(
            "INSERT INTO vault_meta SELECT 2,3,randomblob(16),admissionEpoch,1,2,0,0 FROM vault_meta",
            "INSERT INTO admission_epochs VALUES(randomblob(16),2,randomblob(16),2)",
            "UPDATE admission_epochs SET ordinal=9223372036854775807",
            "UPDATE vault_meta SET nextOrdinal=2.5", "UPDATE vault_meta SET retiredThrough=0.5",
            "UPDATE vault_meta SET admissionEpoch=zeroblob(17)",
        )
        for (sql in edits) VaultCandidateFixture.create().use { f ->
            f.execute(sql); assertFailure(f.inspect())
        }
    }

    @Test fun repeatedInspectionClosesItsOwnDirectoryAndDatabaseDescriptors() = runBlocking<Unit> {
        VaultCandidateFixture.create().use { f ->
            val scope = f.layout.sandbox.canonicalPath
            fun descriptors() = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { descriptor ->
                try { Os.readlink(descriptor.path) } catch (_: android.system.ErrnoException) { null }
            }.filter { it == scope || it.startsWith("$scope/") }.sorted()
            val before = descriptors()
            assertTrue("Fixture construction leaked owned descriptors", before.isEmpty())
            val control = Os.open(f.database.path, android.system.OsConstants.O_RDONLY, 0)
            try { assertEquals(before.size + 1, descriptors().size) } finally { Os.close(control) }
            repeat(5) { success(f.inspect()); assertEquals(before, descriptors()) }
        }
    }

    private fun assertFailure(result: VaultJournalResult<*>) { assertTrue(result.toString(), result is VaultJournalResult.Failure) }
}
