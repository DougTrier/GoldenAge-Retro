/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Process
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject
import org.junit.Assert.*

/** Fresh-process proof of the pinned Room creation transaction; no real key or production preparer. */
internal class VaultSeedProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultArchiveFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.close()
        }
    }

    private suspend fun kill(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val seed = VaultSeedExperiment.Seed.fresh()
        VaultSeedExperiment.create(f, seed) { step, _ ->
            if (request.cut == "Seed$step") {
                val db = Os.lstat(VaultSeedExperiment.path(f).path)
                val marker = JSONObject().put("format", 1).put("session", request.session.toString())
                    .put("cut", request.cut).put("pid", Process.myPid()).put("vault", seed.vault)
                    .put("epoch", seed.epoch).put("key", seed.key).put("device", db.st_dev).put("inode", db.st_ino)
                val path = File(f.sandbox, "seed-death.json")
                check(path.createNewFile())
                FileOutputStream(path).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
                VaultReadDirectory.open(f.sandbox).use { it.synchronize() }
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
        }
        error("Seed cut not reached")
    }

    private suspend fun verify(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val path = File(f.sandbox, "seed-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        val seed = VaultSeedExperiment.Seed(UUID.fromString(marker.getString("vault")),
            UUID.fromString(marker.getString("epoch")), UUID.fromString(marker.getString("key")))
        val before = Os.lstat(VaultSeedExperiment.path(f).path)
        assertEquals(marker.getLong("device"), before.st_dev); assertEquals(marker.getLong("inode"), before.st_ino)
        val committed = request.cut == "SeedAfterCommit"
        // Production classifier is first to touch SQLite: it must perform any actual hot-journal rollback.
        val classified = VaultCandidateJournal.recoverInitialization(VaultSeedExperiment.path(f).canonicalPath,
            seed.vault, VaultCandidateJournal.Anchor.Absent, currentCoroutineContext())
        if (committed) {
            assertTrue(classified is VaultCandidateJournal.Observation)
            val observed = classified as VaultCandidateJournal.Observation
            assertTrue(observed.preparing)
            assertEquals(seed.vault, observed.status.vault); assertEquals(seed.epoch, observed.status.epoch)
            assertEquals(seed.key, observed.key.id); assertEquals(0L, observed.status.revision)
        } else assertSame(VaultCandidateJournal.Uninitialized, classified)
        VaultSeedExperiment.inspect(f, seed, initialized = committed)
        val resumed = if (committed) seed else VaultSeedExperiment.Seed.fresh()
        VaultSeedExperiment.create(f, resumed) { step, _ -> if (committed) assertEquals("AfterCommit", step) }
        VaultSeedExperiment.inspect(f, resumed, initialized = true)
        assertEquals(before.st_ino, Os.lstat(VaultSeedExperiment.path(f).path).st_ino)
        assertArrayEquals(f.retained, f.marker.readBytes())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} schemaAndSeedAtomic=true committed=$committed inodePreserved=true " +
            "existingOnlyRollback=true productionClassifier=true noKeystore=true experimentOnly=true")
    }
}
