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
import com.goldenageretro.security.VaultJournalFixture.LegacySetupStep
import com.goldenageretro.security.VaultJournalFixture.LegacyStage
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Actual fixture/Room/driver lifetime; callbacks simulate setup failures, not native close or storage failures. */
class VaultLegacyOwnershipTest {
    private class SetupFailure : RuntimeException("controlled legacy setup failure")

    /** The terminal guard is observed before any fixture cleanup; a wrongly admitted probe connection closes itself. */
    private fun assertRetired(driver: OwnedSqliteDriver?) {
        assertNotNull("the real lifetime driver was observed", driver)
        val failure = runCatching { checkNotNull(driver).open(":memory:").use { Unit } }.exceptionOrNull()
        assertTrue("the actual legacy driver is retired", failure is IllegalStateException)
        assertEquals("retirement is the driver's own terminal guard",
            "Owned database driver is closed", failure?.message)
    }

    /** L01: the real empty legacy schema survives while its native owner retires before the helper returns. */
    @Test fun l01EmptyLegacySchemaKeepsItsShapeAndRetiresTheActualDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val steps = mutableListOf<LegacySetupStep>()
            fixture.createLegacyVault(LegacyStage.NoRows) { step, driver ->
                captured = driver
                steps += step
            }
            assertEquals("both real setup boundaries were reached", LegacySetupStep.entries, steps)
            assertRetired(captured)
            assertEquals("the original empty epoch shape remains", 0L, fixture.count("admission_epochs"))
        }
    }

    /** L02: the keyed legacy data and returned vault identity remain original, with a retired actual driver. */
    @Test fun l02KeyedLegacyShapeKeepsItsIdentityAndRetiresTheActualDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val vault = fixture.createLegacyVault(LegacyStage.RowsWithKey) { _, driver -> captured = driver }
            assertRetired(captured)
            assertEquals("the original keyed epoch remains", 1L, fixture.count("admission_epochs"))
            val stored: UUID = fixture.query { db ->
                db.prepare("SELECT vaultId FROM vault_meta WHERE id=1").use {
                    check(it.step())
                    VaultSql.id(it.getBlob(0))
                }
            }
            assertEquals("the returned identity matches the original native row", vault, stored)
        }
    }

    /** L03: a controlled failure before Room construction retains its own identity and retires the actual owner. */
    @Test fun l03FailureBeforeRoomConstructionKeepsItsIdentityAndRetiresTheDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val failure = SetupFailure()
            val thrown = runCatching {
                fixture.createLegacyVault(LegacyStage.NoRows) { step, driver ->
                    captured = driver
                    if (step == LegacySetupStep.DriverReady) throw failure
                }
            }.exceptionOrNull()
            assertSame("the pre-Room setup failure keeps its original identity", failure, thrown)
            assertRetired(captured)
        }
    }

    /** L04: a controlled failure inside the real writer leaves the original schema but retires both resources. */
    @Test fun l04FailureInsideTheRealWriterKeepsItsIdentityAndRetiresTheDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val failure = SetupFailure()
            val thrown = runCatching {
                fixture.createLegacyVault(LegacyStage.NoRows) { step, driver ->
                    captured = driver
                    if (step == LegacySetupStep.BeforeRows) throw failure
                }
            }.exceptionOrNull()
            assertSame("the real-writer setup failure keeps its original identity", failure, thrown)
            assertRetired(captured)
            assertEquals("no epoch rows were inserted after the controlled failure", 0L,
                fixture.count("admission_epochs"))
        }
    }

    /**
     * The legacy rows exactly as `bootstrap()` committed them, read natively and independently of the fixture writer:
     * one epoch at ordinal 1 in [state], and vault_meta pointing at it for [vault] with [revision].
     */
    private fun assertLegacyRows(fixture: VaultJournalFixture, vault: UUID, state: Int, revision: Long) {
        assertEquals("exactly one legacy epoch", 1L, fixture.count("admission_epochs"))
        val (epoch, ordinal, stored) = fixture.query { db ->
            db.prepare("SELECT epoch, ordinal, state FROM admission_epochs").use {
                check(it.step())
                Triple(VaultSql.id(it.getBlob(0)), it.getLong(1), it.getLong(2))
            }
        }
        assertEquals("the epoch's original ordinal", 1L, ordinal)
        assertEquals("the stage's original epoch state", state.toLong(), stored)
        val meta = fixture.query { db ->
            db.prepare("SELECT schemaVersion, vaultId, admissionEpoch, revision, nextOrdinal, retiredThrough, " +
                "recoveryState FROM vault_meta WHERE id=1").use {
                check(it.step())
                listOf(it.getLong(0), VaultSql.id(it.getBlob(1)), VaultSql.id(it.getBlob(2)), it.getLong(3),
                    it.getLong(4), it.getLong(5), it.getLong(6))
            }
        }
        assertEquals("the returned identity is the stored vault", vault, meta[1])
        assertEquals("vault_meta points at that epoch", epoch, meta[2])
        assertEquals("the stage's original revision", revision, meta[3])
        assertEquals("the original schema, nextOrdinal, retiredThrough and recoveryState", listOf(3L, 2L, 0L, 0L),
            listOf(meta[0], meta[4], meta[5], meta[6]))
    }

    /** L05: RowsWithoutKey keeps its Preparing rows with a reserved, never-provisioned key; the driver retires. */
    @Test fun l05RowsWithoutKeyKeepPreparingRowsWithNoProvisionedKeyAndRetireTheDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val vault = fixture.createLegacyVault(LegacyStage.RowsWithoutKey) { _, driver -> captured = driver }
            assertRetired(captured)
            assertLegacyRows(fixture, vault, VaultSql.PREPARING, revision = 0L)
            val inspected = KeystoreRequestMac(fixture.context).inspect(fixture.epochKey())
            assertEquals("the reserved admission key was never provisioned", CryptoFailure.MissingKey,
                (inspected as? VaultCryptoResult.Failure)?.reason)
        }
    }

    /** L06: RowsOpenWithKey keeps its Open epoch at revision 1 with its provisioned key; the driver retires. */
    @Test fun l06RowsOpenWithKeyKeepTheOpenEpochAndItsKeyAndRetireTheDriver() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            var captured: OwnedSqliteDriver? = null
            val vault = fixture.createLegacyVault(LegacyStage.RowsOpenWithKey) { _, driver -> captured = driver }
            assertRetired(captured)
            assertLegacyRows(fixture, vault, VaultSql.OPEN, revision = 1L)
            assertTrue("the open epoch's admission key is provisioned and usable",
                KeystoreRequestMac(fixture.context).inspect(fixture.epochKey()) is VaultCryptoResult.Success)
        }
    }
}
