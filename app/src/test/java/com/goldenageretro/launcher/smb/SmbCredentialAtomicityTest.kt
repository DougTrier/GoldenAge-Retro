/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import com.goldenageretro.launcher.smb.SmbCredentialAtomicity.Saved
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Positive and negative regression tests for GA-IND-010 and Claude N8:
 * - JSON persistence failure during new share add rolls back the saved vault credential (no orphaned secret).
 * - Updating an existing share does not delete its credential on transient JSON write error.
 * - `forgetLogin` treats an already-absent credential as idempotent success while failing closed on real errors.
 * - Codex release re-audit 16, finding 16-05: a registration on storage after a failed read-back keeps its credential,
 *   and one that cannot be read back keeps it and says so; a refused vault save is taken back (15-02).
 */
class SmbCredentialAtomicityTest {

    @Test fun normalAddPersistsVaultAndJsonWithoutRollback() = runBlocking {
        var vaultStored = false
        var jsonWritten = false
        var rollbacks = 0
        val ok = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { vaultStored = true; true },
            writeJson = { jsonWritten = true },
            rollbackVault = { rollbacks++; vaultStored = false; true },
            published = { false },
        )
        assertEquals(Saved.KEPT, ok)
        assertTrue(vaultStored)
        assertTrue(jsonWritten)
        assertEquals(0, rollbacks)
    }

    @Test fun jsonWriteFailureDuringNewShareAddRollsBackVaultCredential() = runBlocking {
        var vaultStored = false
        var rollbacks = 0
        val ok = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { vaultStored = true; true },
            writeJson = { throw IOException("disk full") },
            rollbackVault = { rollbacks++; vaultStored = false; true },
            published = { false },
        )
        assertEquals(Saved.NOT_KEPT, ok)
        assertEquals(1, rollbacks)
        assertFalse("vault credential must not be orphaned after JSON failure", vaultStored)
    }

    @Test fun jsonWriteFailureDuringExistingShareUpdatePreservesExistingCredential() = runBlocking {
        var rollbacks = 0
        val ok = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = false,
            saveVault = { true },
            writeJson = { throw IOException("transient write error") },
            rollbackVault = { rollbacks++; true },
            published = { false },
        )
        assertEquals(Saved.NOT_KEPT, ok)
        assertEquals(0, rollbacks)
    }

    /** 16-05: the row is on storage, only its read-back failed; its credential is never forgotten under it. */
    @Test fun aRegistrationOnStorageAfterAFailedReadBackKeepsItsCredential() = runBlocking {
        var vaultStored = false
        var rollbacks = 0
        val ok = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { vaultStored = true; true },
            writeJson = { throw IOException("read-back denied") },
            rollbackVault = { rollbacks++; vaultStored = false; true },
            published = { true },
        )
        assertEquals(Saved.KEPT, ok)
        assertEquals(0, rollbacks)
        assertTrue(vaultStored)
    }

    @Test fun aRegistrationThatCannotBeReadBackKeepsItsCredentialAndSaysSo() = runBlocking {
        var vaultStored = false
        var rollbacks = 0
        val ok = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { vaultStored = true; true },
            writeJson = { throw IOException("read-back denied") },
            rollbackVault = { rollbacks++; vaultStored = false; true },
            published = { null },
        )
        assertEquals(Saved.UNCONFIRMED, ok)
        assertEquals(0, rollbacks)
        assertTrue(vaultStored)
    }

    @Test fun aCredentialThatCannotBeTakenBackIsSaidAndARefusedSaveIsTakenBack() = runBlocking {
        val left = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { true },
            writeJson = { throw IOException("disk full") },
            rollbackVault = { false },
            published = { false },
        )
        assertEquals(Saved.KEY_LEFT, left)
        var rollbacks = 0
        val refused = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = { false },
            writeJson = { throw AssertionError("no row is written for a refused sign-in") },
            rollbackVault = { rollbacks++; true },
            published = { false },
        )
        assertEquals(Saved.NOT_KEPT, refused)
        assertEquals("a refused save's pending change is taken back", 1, rollbacks)
    }

    /**
     * Codex release re-audit 17, finding 17-04: the domain a sign-in is for is kept with its password, so a
     * connection's domain and password always come from one update; a sign-in kept before, with no domain of its own,
     * is for the row's domain.
     */
    @Test fun aSignInCarriesItsOwnDomainAndAnEarlierOneTakesTheRows() {
        assertEquals("NEW" to "player", SmbCredentialAtomicity.signIn(SmbCredentialAtomicity.vaultUser("NEW", "player"),
            "OLD"))
        assertEquals("an empty domain is its own, never the row's", "" to "player",
            SmbCredentialAtomicity.signIn(SmbCredentialAtomicity.vaultUser("", "player"), "OLD"))
        assertEquals("OLD" to "player", SmbCredentialAtomicity.signIn("player", "OLD"))
    }

    @Test fun forgetIdempotentSucceedsWhenCredentialAlreadyAbsentAndFailsClosedOnVaultError() = runBlocking {
        var forgetCalls = 0
        // Retry after partial forget where vault entry was already deleted.
        assertTrue(SmbCredentialAtomicity.forgetIdempotent(hasCredential = false) { forgetCalls++; false })
        assertEquals(0, forgetCalls)

        // Live credential deleted cleanly.
        assertTrue(SmbCredentialAtomicity.forgetIdempotent(hasCredential = true) { forgetCalls++; true })
        assertEquals(1, forgetCalls)

        // Genuine vault error while credential exists must fail closed.
        assertFalse(SmbCredentialAtomicity.forgetIdempotent(hasCredential = true) { forgetCalls++; false })
        assertEquals(2, forgetCalls)
    }
}
