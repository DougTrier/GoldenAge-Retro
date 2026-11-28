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

/** Owned-AVD crash cuts for durable admission only; no provider authority is recreated. */
internal class ScanAdmissionProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object { val cuts = listOf("AfterQueued", "AfterCharged", "AfterRetried", "AfterCompletedFrontier") }
    private fun name(session: UUID) = "persistence-test-admission-${session}.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "scan-admission-${session}.json")

    suspend fun run(session: UUID, cut: String, phase: String) {
        check(cut in cuts)
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }

    private suspend fun kill(session: UUID, cut: String) {
        val file = marker(session); check(!file.exists() && !DatabaseGenerations.directory(context, name(session)).exists())
        val store = DurableStore.open(context, name(session)); val generation = UUID.randomUUID()
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://provider/tree/tree', 'available', 1, 'personal', 'provider', 'tree')")
        }
        check(store.scans().begin(ScanGenerationRequest(generation, "root", 1, "tree", 1)) == ScanStageBeginResult.Staged)
        val admissions = store.scanAdmissions()
        var checkpoint = (admissions.request(generation) as ScanAdmissionRequestResult.Queued).checkpoint
        if (cut != "AfterQueued") checkpoint = (admissions.charge(generation, checkpoint.revision, 1_000) as ScanAdmissionMutationResult.Updated).checkpoint
        if (cut == "AfterRetried") checkpoint = (admissions.retry(generation, checkpoint.revision, 2_000) as ScanAdmissionMutationResult.Updated).checkpoint
        if (cut == "AfterCompletedFrontier") {
            val scans = store.scans(); val lease = requireNotNull(scans.claim(generation, 1).entries.singleOrNull())
            check(scans.completeDirectory(generation, lease, emptyList(), emptyList()) == ScanDirectoryResult.Recorded)
            checkpoint = (admissions.completeFrontier(generation, checkpoint.revision) as ScanAdmissionMutationResult.Updated).checkpoint
        }
        val data = JSONObject().put("format", 1).put("session", session.toString()).put("generation", generation.toString())
            .put("revision", checkpoint.revision).put("sequence", checkpoint.sequence).put("attempts", checkpoint.attemptsStarted)
            .put("delay", checkpoint.retryDelayMillis).put("pid", Process.myPid())
        FileOutputStream(file).use { it.write(data.toString().toByteArray()); it.flush(); it.fd.sync() }
        trace("CUT_REACHED session=${session} family=ScanAdmissionRecovery cut=${cut} pid=${Process.myPid()}")
        Process.killProcess(Process.myPid()); error("Process.killProcess returned")
    }

    private suspend fun verify(session: UUID, cut: String) {
        val file = marker(session); check(file.isFile)
        val data = JSONObject(file.readText()); check(data.getInt("format") == 1 && data.getString("session") == session.toString())
        check(data.getInt("pid") != Process.myPid())
        val generation = UUID.fromString(data.getString("generation")); val store = DurableStore.open(context, name(session))
        try {
            val admissions = store.scanAdmissions()
            var checkpoint = requireNotNull(admissions.checkpoint(generation))
            when (cut) {
                "AfterQueued" -> check(checkpoint.phase == ScanAdmissionCheckpoints.QUEUED && checkpoint.attemptsStarted == 0 && checkpoint.sequence == data.getLong("sequence"))
                "AfterCharged" -> {
                    checkpoint = (admissions.recoverCharged(generation, data.getLong("revision")) as ScanAdmissionMutationResult.Updated).checkpoint
                    check(checkpoint.phase == ScanAdmissionCheckpoints.QUEUED && checkpoint.attemptsStarted == 1)
                    check(checkpoint.retryDelayMillis == data.getLong("delay") && checkpoint.sequence > data.getLong("sequence"))
                }
                "AfterRetried" -> check(checkpoint.phase == ScanAdmissionCheckpoints.QUEUED && checkpoint.attemptsStarted == data.getInt("attempts") && checkpoint.retryDelayMillis == data.getLong("delay") && checkpoint.sequence == data.getLong("sequence"))
                "AfterCompletedFrontier" -> {
                    check(checkpoint.phase == ScanAdmissionCheckpoints.TERMINAL && checkpoint.terminalReason == ScanAdmissionCheckpoints.COMPLETED_FRONTIER)
                    store.assetTransaction { usePrepared("SELECT state FROM scan_generation WHERE generationId = ?") {
                        it.bindText(1, generation.toString()); check(it.step() && it.getText(0) == "complete_staged")
                    } }
                    check((admissions.nonterminal() as ScanAdmissionSnapshotResult.Available).checkpoints.isEmpty())
                    val later = UUID.randomUUID(); val scans = store.scans()
                    check(scans.begin(ScanGenerationRequest(later, "root", 1, "tree", 2)) == ScanStageBeginResult.Staged)
                    check(admissions.request(later) is ScanAdmissionRequestResult.Queued)
                }
            }
            trace("VERIFIED session=${session} family=ScanAdmissionRecovery cut=${cut} oldPid=${data.getInt("pid")} freshPid=${Process.myPid()} phase=${checkpoint.phase} attempts=${checkpoint.attemptsStarted}")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }
}
