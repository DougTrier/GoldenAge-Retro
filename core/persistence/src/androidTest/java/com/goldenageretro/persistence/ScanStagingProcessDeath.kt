/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.Process
import androidx.room.execSQL
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject

/** One owned-AVD process-death cut for durable scan-attempt recovery, never a provider simulation. */
internal class ScanStagingProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object { val cuts = listOf("AfterPartialRecord", "AfterFirstCleanupPage") }

    suspend fun run(session: UUID, cut: String, phase: String) {
        check(cut in cuts && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }

    private fun name(session: UUID) = "persistence-test-scan-death-$session.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "persistence-scan-death-$session.json")
    private fun save(file: File, value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 4096)
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }

    private suspend fun kill(session: UUID, cut: String) {
        val file = marker(session); check(!file.exists() && !DatabaseGenerations.directory(context, name(session)).exists())
        val store = DurableStore.open(context, name(session)); val generation = UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://provider/tree/tree-document', 'available', 4, 'personal', 'provider', 'tree-document')")
        }
        val scans = store.scans()
        check(scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)) == ScanStageBeginResult.Staged)
        val lease = requireNotNull(scans.claim(generation, 1).entries.singleOrNull())
        val partial = ScanObservation("retry-row", "tree-document", null, "Old", 1, 1, 0)
        check(scans.record(generation, lease, listOf(partial)) == ScanObservationResult.Recorded)
        if (cut == "AfterFirstCleanupPage") {
            check(scans.requeueClaimed(generation) == ScanRequeueResult.CleanupStarted)
            check(scans.requeueClaimed(generation) == ScanRequeueResult.Cleaning)
        }
        save(file, JSONObject().put("format", 1).put("cut", cut).put("session", session.toString()).put("generation", generation.toString())
            .put("lease", lease.token.toString()).put("pid", Process.myPid()))
        trace("CUT_REACHED session=$session family=ScanStagingRecovery cut=$cut pid=${Process.myPid()}")
        Process.killProcess(Process.myPid())
        error("Process.killProcess returned")
    }

    private suspend fun verify(session: UUID, cut: String) {
        val file = marker(session); check(file.isFile && file.length() in 1..4096)
        val evidence = JSONObject(file.readText(Charsets.UTF_8)); check(evidence.getInt("format") == 1 && evidence.getString("cut") == cut && evidence.getString("session") == session.toString())
        check(evidence.getInt("pid") != Process.myPid())
        val generation = UUID.fromString(evidence.getString("generation")); val oldToken = UUID.fromString(evidence.getString("lease"))
        val store = DurableStore.open(context, name(session))
        try {
            val scans = store.scans(); check(requeueFully(scans, generation) == ScanRequeueResult.Requeued)
            val fresh = requireNotNull(scans.claim(generation, 1).entries.singleOrNull()); check(fresh.token != oldToken)
            check(scans.record(generation, ScanFrontierLease(fresh.entry, oldToken), emptyList()) == ScanObservationResult.InvalidParent)
            val row = ScanObservation("retry-row", "tree-document", null, "Fresh", 2, 2, 0)
            check(scans.completeDirectory(generation, fresh, listOf(row), emptyList()) == ScanDirectoryResult.Recorded)
            store.assetTransaction {
                usePrepared("SELECT COUNT(*), displayName FROM scan_observation") {
                    check(it.step() && it.getLong(0) == 1L && it.getText(1) == "Fresh")
                }
            }
            trace("VERIFIED session=$session family=ScanStagingRecovery cut=$cut oldPid=${evidence.getInt("pid")} freshPid=${Process.myPid()} retryReplaced=true")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }

    private suspend fun requeueFully(scans: ScanStaging, generation: UUID): ScanRequeueResult {
        repeat(2_048) {
            when (val result = scans.requeueClaimed(generation)) {
                ScanRequeueResult.Requeued, ScanRequeueResult.NothingClaimed, ScanRequeueResult.GenerationMissing,
                ScanRequeueResult.GenerationNotStaging, ScanRequeueResult.RootChanged, ScanRequeueResult.StoreChanged -> return result
                ScanRequeueResult.CleanupStarted, ScanRequeueResult.Cleaning -> Unit
            }
        }
        error("Bounded retry cleanup did not settle")
    }
}
