/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.OwnedSqliteDriver

import androidx.room.RoomDatabase
import androidx.sqlite.execSQL
import android.system.Os
import android.system.ErrnoException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Runtime experiment for the candidate initialization decision, not a production preparer test. */
class VaultSeedExperimentTest {
    @Test fun predeterminedIdentityAndReservationCommitTogetherAtFull() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            val steps = mutableListOf<String>()
            VaultSeedExperiment.create(f, seed) { step, _ -> steps.add(step) }
            assertEquals(listOf("BeforeRows", "AfterEpochRow", "AfterRows", "AfterCommit"), steps)
            VaultSeedExperiment.inspect(f, seed, initialized = true)
            assertFalse(java.io.File(f.sandbox, "journal.anchor").exists())
        }
    }

    @Test fun everyCallbackExceptionRollsBackBothSchemaAndSeed() = runBlocking<Unit> {
        for (cut in listOf("BeforeRows", "AfterEpochRow", "AfterRows")) VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            try {
                VaultSeedExperiment.create(f, seed) { step, _ -> if (step == cut) throw IOException("synthetic seed cut") }
                fail("Callback failure was ignored")
            } catch (error: IOException) { assertEquals("synthetic seed cut", error.message) }
            VaultSeedExperiment.inspect(f, seed, initialized = false)
            assertEquals("Room callback failure must close database descriptors", 0, descriptors(f))
            // Experiment only: no key was provisioned. Future recovery still requires exact layout admission.
            val replacement = VaultSeedExperiment.Seed.fresh()
            VaultSeedExperiment.create(f, replacement)
            VaultSeedExperiment.inspect(f, replacement, initialized = true)
        }
    }

    @Test fun existingCreationNeverOverwritesTheCommittedSeed() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultSeedExperiment.create(f, seed)
            VaultSeedExperiment.create(f, VaultSeedExperiment.Seed.fresh()) { step, _ -> assertEquals("AfterCommit", step) }
            VaultSeedExperiment.inspect(f, seed, initialized = true)
        }
    }

    @Test fun missingMetadataInExistingSchemaIsNotRecreatedByCallback() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            VaultSeedExperiment.create(f, VaultSeedExperiment.Seed.fresh())
            VaultSeedExperiment.existing(f).use { it.execSQL("DELETE FROM vault_meta") }
            VaultSeedExperiment.create(f, VaultSeedExperiment.Seed.fresh()) { step, _ -> assertEquals("AfterCommit", step) }
            VaultSeedExperiment.existing(f).use {
                assertEquals(0L, VaultSeedExperiment.scalar(it, "SELECT COUNT(*) FROM vault_meta"))
                assertEquals(1L, VaultSeedExperiment.scalar(it, "SELECT COUNT(*) FROM admission_epochs"))
            }
        }
    }

    @Test fun walCreationCallbackActuallyUsesNormalAndCannotClaimFull() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val seed = VaultSeedExperiment.Seed.fresh()
            VaultSeedExperiment.create(f, seed, RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            VaultSeedExperiment.inspect(f, seed, initialized = true)
        }
    }

    @Test fun descriptorOracleHasPositiveControlAndExistingOpenCannotCreateMissingDatabase() {
        VaultArchiveFixture().use { f ->
            assertEquals(0, descriptors(f))
            FileInputStream(f.marker).use { assertTrue(descriptors(f) > 0) }
            assertEquals(0, descriptors(f))
            try { VaultSeedExperiment.existing(f).close(); fail("Missing database was opened") }
            catch (_: android.database.SQLException) { }
            assertFalse(VaultSeedExperiment.path(f).exists())
            assertEquals(0, descriptors(f))
        }
    }

    @Test fun actualJournalSchemaRejectionDoesNotLeakDatabaseConnections() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            VaultJournalFixture.success(f.open())
            f.closeOwner()
            f.execute("UPDATE room_master_table SET identity_hash='synthetic-wrong-identity' WHERE id=42")
            val before = f.database.readBytes()
            repeat(3) {
                val result = f.open(recovery = true)
                assertTrue(result is VaultJournalResult.Failure)
                assertEquals("Rejected production journal open leaked a connection", 0, descriptors(f.sandbox))
                assertArrayEquals(before, f.database.readBytes())
            }
        }
    }

    @Test fun driverBoundsUnpooledConnectionsAndCloseIsIdempotent() {
        VaultArchiveFixture().use { f ->
            val driver = OwnedSqliteDriver()
            try {
                val connections = (0 until 8).map { driver.open(VaultSeedExperiment.path(f).canonicalPath) }
                try { driver.open(VaultSeedExperiment.path(f).canonicalPath); fail("Ninth connection accepted") }
                catch (_: IllegalStateException) { }
                connections.first().close(); connections.first().close()
                driver.open(VaultSeedExperiment.path(f).canonicalPath).close()
                driver.close(); driver.close()
                connections.forEach { it.close() }
                assertEquals(0, descriptors(f))
                val missing = File(f.sandbox, "must-not-create.db")
                try { driver.open(missing.canonicalPath); fail("Closed driver accepted open") }
                catch (_: IllegalStateException) { }
                assertFalse(missing.exists())
            } finally { driver.close() }
        }
    }

    @Test fun concurrentDriverOpenAndShutdownCannotStrandConnections() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            repeat(25) {
                val driver = OwnedSqliteDriver()
                val start = CountDownLatch(1)
                val opener = async(Dispatchers.IO) {
                    check(start.await(5, TimeUnit.SECONDS))
                    try { driver.open(VaultSeedExperiment.path(f).canonicalPath).close() }
                    catch (error: IllegalStateException) { assertEquals("Owned database driver is closed", error.message) }
                }
                val closer = async(Dispatchers.IO) { check(start.await(5, TimeUnit.SECONDS)); driver.close() }
                start.countDown(); opener.await(); closer.await(); driver.close()
                assertEquals(0, descriptors(f))
            }
        }
    }

    private fun descriptors(f: VaultArchiveFixture): Int = descriptors(f.sandbox)

    private fun descriptors(sandbox: File): Int {
        val prefix = sandbox.canonicalPath + "/"
        return checkNotNull(File("/proc/self/fd").list()).count { name ->
            try { Os.readlink("/proc/self/fd/$name").startsWith(prefix) } catch (_: ErrnoException) { false }
        }
    }
}
