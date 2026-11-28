/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * The two binding budgets are counted separately — 32 encrypted drafts and 128 credential or
 * peer bindings — and separateness is the property worth testing. Both counts read the same
 * table and differ only by a `purpose` filter, so a filter dropped from either query would let
 * one budget consume the other: a user with 32 drafts open would find credentials refused, or
 * a full credential store would silently deny drafts.
 *
 * Reaching the bound honestly would mean provisioning 128 real Keystore keys. The rows are
 * therefore inserted directly and the *last* admission is a real staged request, so the
 * production capacity check runs against a genuinely full table.
 */
@RunWith(AndroidJUnit4::class)
class BindingBudgetTest {
    private val drafts = 32
    private val credentials = 128
    private val pending = 24

    /** Filler bindings with no generation; the capacity check counts rows, not key material. */
    private fun fill(f: VaultJournalFixture, purpose: Int, count: Int) {
        for (index in 1..count) {
            val hex = "%032x".format(java.math.BigInteger.valueOf(purpose * 1_000_000L + index))
            f.execute("INSERT INTO secret_bindings(binding,purpose,bindingRevision,currentGeneration,secretRevision) " +
                "VALUES (X'$hex',$purpose,1,NULL,0)")
        }
    }

    private suspend fun draft(f: VaultJournalFixture) = f.stage(f.request(
        purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft))

    /**
     * Fills the table with no owner holding the database, then reopens.
     *
     * Writing the filler rows from a second connection while the owner is open raced the WAL
     * writer and produced `database is locked` on the larger fill only — a failure that depends
     * on how long the loop takes. A busy timeout or a retry would have hidden it rather than
     * removed it; the deterministic fix is for exactly one connection to be writing.
     */
    private suspend fun fillBetweenSessions(f: VaultJournalFixture, purpose: Int, count: Int) {
        success(f.open())
        f.closeOwner()
        fill(f, purpose, count)
        success(f.open())
    }

    @Test fun afullDraftBudgetRefusesDraftsAndStillAdmitsACredential() = runBlocking {
        VaultJournalFixture().use { f ->
            fillBetweenSessions(f, SecretPurpose.SecretDraft.wire.toInt(), drafts)
            assertEquals(drafts.toLong(), f.count("secret_bindings"))

            failure(VaultJournalFailure.BudgetExceeded, draft(f))
            // The separation: a full draft store must not deny an unrelated credential.
            success(f.stage(f.request()))
            f.closeOwner()
        }
    }

    @Test fun afullCredentialBudgetRefusesCredentialsAndStillAdmitsADraft() = runBlocking {
        VaultJournalFixture().use { f ->
            fillBetweenSessions(f, SecretPurpose.ProviderCredential.wire.toInt(), credentials)
            assertEquals(credentials.toLong(), f.count("secret_bindings"))

            failure(VaultJournalFailure.BudgetExceeded, f.stage(f.request()))
            // The mirror image: a full credential store must not deny an unrelated draft.
            success(draft(f))
            f.closeOwner()
        }
    }

    @Test fun peerBindingsShareTheCredentialBudgetRatherThanTheDraftOne() = runBlocking {
        VaultJournalFixture().use { f ->
            // Purposes 1 and 2 are counted together, so peers alone can exhaust the budget.
            fillBetweenSessions(f, SecretPurpose.RememberedPeer.wire.toInt(), credentials)

            failure(VaultJournalFailure.BudgetExceeded, f.stage(f.request()))
            success(draft(f))
            f.closeOwner()
        }
    }

    /**
     * INV-383. The fillers above have no receipts, so they never reach the pending-operation budget;
     * these are thirty-two real saves, each leaving the open receipt a saved draft keeps. A saved draft
     * is the person's kept text, not work in flight, so a full draft budget must leave all24 in-flight
     * slots to credentials — and those24 slots must still be the limit for the work they exist to bound.
     */
    @Test fun savedDraftsFillTheirOwnBudgetAndNeverThePendingOne() = runBlocking {
        VaultJournalFixture().use { f ->
            success(f.open())
            repeat(drafts) { index ->
                f.request(purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft).use {
                    val saved = f.stage(it)
                    assertTrue("saved draft ${index + 1} of $drafts: $saved", saved is VaultJournalResult.Success)
                }
            }
            assertEquals("every saved draft keeps its open receipt", drafts.toLong(), f.query { db ->
                db.prepare("SELECT COUNT(*) FROM secret_operations WHERE terminalResult IS NULL").use { check(it.step()); it.getLong(0) }
            })
            // The draft budget itself is unchanged: the 33rd draft refuses.
            f.request(purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft).use {
                failure(VaultJournalFailure.BudgetExceeded, f.stage(it))
            }
            // Every in-flight slot is still free for credentials, staged and not yet referenced.
            repeat(pending) { index ->
                f.request().use {
                    val staged = f.stage(it)
                    assertTrue("credential ${index + 1} of $pending: $staged", staged is VaultJournalResult.Success)
                }
            }
            // ...and the in-flight cap still holds for the work it bounds.
            f.request().use { failure(VaultJournalFailure.BudgetExceeded, f.stage(it)) }
            f.closeOwner()
        }
    }
}
