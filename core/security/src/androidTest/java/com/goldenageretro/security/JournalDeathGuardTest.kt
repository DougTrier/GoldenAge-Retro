/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Bundle
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Pure argument checks execute before the process-death route constructs any fixture. */
class JournalDeathGuardTest {
    @Test fun seedExperimentsCannotAliasExistingProductionCuts() {
        assertEquals(4, JournalDeathRequest.seedExperimentCuts.size)
        for (cut in JournalDeathRequest.seedExperimentCuts) for (phase in listOf("kill", "verify")) {
            val args = valid().apply { putString("cut", cut); putString("phase", phase) }
            val request = JournalDeathRequest.parse(args)
            assertTrue(request.seedExperiment)
            assertFalse(request.allocation || request.bootstrap || request.bootstrapRecovery || request.publication)
        }
        rejects(valid().apply { putString("cut", "SeedUnknown") })
    }
    @Test fun genesisCutsHaveExplicitValidatedRoutes() {
        assertEquals(6, VaultGenesisProcessDeath.cuts.size)
        for (cut in VaultGenesisProcessDeath.cuts) for (phase in listOf("kill", "verify")) {
            val args = valid().apply { putString("cut", cut); putString("phase", phase) }
            val request = JournalDeathRequest.parse(args)
            assertTrue(request.genesis)
            // Genesis drives the same protocol steps, so its between-step cuts must not alias
            // the in-step matrices that already own those boundaries.
            assertFalse(request.allocation || request.preparation || request.publication ||
                request.phasePublication || request.bootstrap || request.seedExperiment)
        }
        rejects(valid().apply { putString("cut", "GenesisUnknown") })
    }

    @Test fun allocationCutsHaveExplicitValidatedRoutes() {
        assertEquals(7, JournalDeathRequest.allocationCuts.size)
        for (cut in JournalDeathRequest.allocationCuts) for (phase in listOf("kill", "verify")) {
            val args = valid().apply { putString("cut", cut); putString("phase", phase) }
            assertTrue(JournalDeathRequest.parse(args).allocation)
        }
        rejects(valid().apply { putString("cut", "AllocationUnknown") })
    }
    @Test fun allDeclaredCutsHaveAnExplicitRoute() {
        val cuts = JournalDeathRequest.bootstrapCuts + JournalDeathRequest.stageCuts + JournalDeathRequest.fileCuts +
            JournalDeathRequest.abandonCuts + JournalDeathRequest.epochCuts + JournalDeathRequest.repairCuts
        assertEquals(43, cuts.size)
        for (cut in cuts) for (phase in listOf("kill", "verify")) {
            val args = valid().apply { putString("cut", cut); putString("phase", phase) }
            assertEquals(cut, JournalDeathRequest.parse(args).cut)
        }
    }

    /** Baseline 528: recovery replacement, draft discard/save-again and draft carry each own exactly their cuts. */
    @Test fun recoveryAndDraftCutsHaveExplicitValidatedRoutes() {
        val families = listOf(RecoveryReplacementProcessDeath.cuts, SecretDraftProcessDeath.cuts, DraftCarryProcessDeath.cuts)
        assertEquals(listOf(23, 31, 16), families.map { it.size })
        assertEquals("no cut belongs to two families", families.sumOf { it.size }, families.flatten().toSet().size)
        for (cut in families.flatten()) for (phase in listOf("kill", "verify")) {
            val request = JournalDeathRequest.parse(valid().apply { putString("cut", cut); putString("phase", phase) })
            assertEquals(cut, 1, listOf(request.recoveryReplacement, request.secretDraft, request.draftCarry).count { it })
            // These families drive their own protocol end to end; they must not alias an existing matrix's route.
            assertFalse(cut, request.genesis || request.publication || request.phasePublication || request.allocation ||
                request.preparation || request.archive || request.abandon || request.epochMaintenance || request.epochRepair ||
                request.admissionRestoration || request.lostAdmission || request.bootstrap || request.providerReplacement)
        }
        for (cut in listOf("RecoveryReplaceUnknown", "DraftDiscardUnknown", "DraftRestageUnknown", "DraftCarryUnknown")) {
            rejects(valid().apply { putString("cut", cut) })
        }
    }

    @Test fun wrongOrMissingHarnessCannotSelectKillRoute() {
        rejects(valid().apply { remove("faultHarness") })
        rejects(valid().apply { putString("faultHarness", "owned-avd-v1") })
    }

    @Test fun noncanonicalAndPathLikeSessionsAreRejected() {
        for (text in listOf("../private", "1-1-1-1-1", "FFFFFFFF-FFFF-FFFF-FFFF-FFFFFFFFFFFF", "")) {
            rejects(valid().apply { putString("session", text) })
        }
    }

    @Test fun unknownCutAndPhaseAreRejected() {
        rejects(valid().apply { putString("cut", "WriterQualified") })
        rejects(valid().apply { putString("cut", "PendingRemoved") })
        rejects(valid().apply { putString("phase", "cleanup") })
    }

    private fun valid() = Bundle().apply {
        putString("faultHarness", "owned-security-avd-v1")
        putString("session", UUID.randomUUID().toString())
        putString("cut", "StageCommitted")
        putString("phase", "kill")
    }

    private fun rejects(args: Bundle) {
        try { JournalDeathRequest.parse(args); fail("Unsafe arguments accepted") } catch (_: IllegalArgumentException) { }
    }
}
