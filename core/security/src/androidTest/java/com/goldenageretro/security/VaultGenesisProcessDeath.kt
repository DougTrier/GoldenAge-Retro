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
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/**
 * Actual process termination between genesis's durable steps, then independent recovery.
 *
 * The cuts are deliberately *between* admitted operations rather than inside them: each step of
 * the replacement protocol already has its own in-step death matrix, and repeating those here
 * would re-prove the protocol instead of proving genesis. What is unproven is whether a fresh
 * process can resume a half-built fresh vault from each durable boundary, and whether any of
 * those boundaries can be mistaken for a finished one.
 *
 * The property that must hold at every cut: the layout is **never classified Selected** before
 * the completion control is durable, and `VaultGenesis.ensure` completes from whatever survived.
 */
internal class VaultGenesisProcessDeath(private val trace: (String) -> Unit) {

    suspend fun run(request: JournalDeathRequest) {
        val fixture = VaultJournalFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(fixture, request) else {
            verify(fixture, request)
            fixture.close() // Only successful verification authorizes this exact synthetic cleanup.
        }
    }

    private suspend fun kill(f: VaultJournalFixture, request: JournalDeathRequest) {
        val reached = advance(f.context, request.cut)
        assertTrue("Genesis cut not reached: ${request.cut}", reached)
        // Record what the killed process believed, so the fresh one compares rather than assumes.
        val marker = JSONObject().put("format", 1).put("session", request.session.toString())
            .put("cut", request.cut).put("pid", Process.myPid())
            .put("classified", classify(f.context)?.name ?: "null")
            .put("roots", roots(f).size)
        val file = File(f.sandbox, "genesis-death.json")
        check(file.createNewFile())
        FileOutputStream(file).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
        VaultReadDirectory.open(f.sandbox).use { it.synchronize() }
        trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
        Process.killProcess(Process.myPid()); error("Process kill returned")
    }

    /**
     * Drives genesis to the named durable boundary and stops. Each call is a separately admitted
     * operation, so stopping between them leaves exactly the state a crash would.
     */
    private suspend fun advance(context: Context, cut: String): Boolean {
        if (VaultFiles.createGenesisContainer(context) !is VaultFileResult.Success) return false
        if (cut == CONTAINER) return true

        val fresh = layout(context)
        val intent = VaultControlRecord.Replacement(
            UUID.randomUUID(), VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()),
            VaultNamespaceObservation(fresh.base, checkNotNull(fresh.parent), checkNotNull(fresh.container)),
            VaultControlObservation(null), VaultControlObservation(null), fresh.roots)
        val publication = VaultIntentPublication.create(fresh, intent) ?: return false
        if (VaultJournal.publishReplacementIntent(context, publication) !is VaultJournalResult.Success) return false
        if (cut == INTENT) return true

        val allocation = VaultCandidateAllocation.create(layout(context), intent) ?: return false
        if (VaultJournal.allocateReplacementCandidate(context, allocation) !is VaultJournalResult.Success) return false
        if (cut == ALLOCATED) return true

        val preparation = VaultCandidatePreparation.create(layout(context), intent) ?: return false
        if (VaultJournal.prepareReplacementCandidate(context, preparation) !is VaultJournalResult.Success) return false
        if (cut == PREPARED) return true

        if (!publishPhase(context, intent, VaultPhaseKind.Selection)) return false
        if (cut == SELECTED) return true

        if (!publishPhase(context, intent, VaultPhaseKind.Completion)) return false
        return cut == COMPLETED
    }

    private suspend fun publishPhase(
        context: Context, intent: VaultControlRecord.Replacement, kind: VaultPhaseKind,
    ): Boolean {
        val request = VaultPhasePublication.create(layout(context), intent, kind) ?: return false
        return VaultJournal.publishReplacementPhase(context, request) is VaultJournalResult.Success
    }

    private suspend fun verify(f: VaultJournalFixture, request: JournalDeathRequest) {
        val marker = JSONObject(File(f.sandbox, "genesis-death.json").readText())
        assertEquals(request.cut, marker.getString("cut"))
        assertEquals(request.session.toString(), marker.getString("session"))

        val before = classify(f.context)
        if (request.cut == COMPLETED) {
            assertEquals("a completed genesis is Selected", VaultStartupSelection.Kind.Selected, before)
        } else {
            // The property this whole matrix exists for: no partial genesis may look finished.
            assertNotEquals("an unfinished genesis must never classify Selected",
                VaultStartupSelection.Kind.Selected, before)
            assertTrue("every unfinished genesis boundary must be resumable",
                before == VaultStartupSelection.Kind.Fresh || VaultGenesis.resuming(observe(f.context)))
        }

        assertTrue("resume must complete from ${request.cut}",
            VaultGenesis.ensure(f.context) is VaultJournalResult.Success)
        assertEquals(VaultStartupSelection.Kind.Selected, classify(f.context))
        assertEquals("resume must leave exactly one root", 1, roots(f).size)
        assertFalse("genesis must never create v1", File(f.sandbox, "credential-vault/v1").exists())

        val killedPid = marker.getInt("pid")
        assertNotEquals("recovery must run in a different process", killedPid, Process.myPid())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=$killedPid " +
            "freshPid=${Process.myPid()} classifiedBefore=${before?.name ?: "null"}")
    }

    private fun roots(f: VaultJournalFixture): List<File> =
        File(f.sandbox, "credential-vault/v2").listFiles()?.filter { child ->
            child.isDirectory && runCatching { UUID.fromString(child.name).toString() == child.name }
                .getOrDefault(false)
        }.orEmpty()

    private suspend fun observe(context: Context) =
        (VaultStartupInspection.inspect(context) as VaultFileResult.Success).value

    private suspend fun classify(context: Context) = VaultStartupSelection.inspect(observe(context))?.kind

    private suspend fun layout(context: Context) =
        (VaultJournal.inspectRecoveryLayout(context) as VaultJournalResult.Success).value

    companion object {
        const val CONTAINER = "GenesisContainerCreated"
        const val INTENT = "GenesisIntentPublished"
        const val ALLOCATED = "GenesisCandidateAllocated"
        const val PREPARED = "GenesisCandidatePrepared"
        const val SELECTED = "GenesisSelectionPublished"
        const val COMPLETED = "GenesisCompletionPublished"
        val cuts = setOf(CONTAINER, INTENT, ALLOCATED, PREPARED, SELECTED, COMPLETED)
    }
}
