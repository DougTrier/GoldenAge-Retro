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
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Actual death around allocation fsync/mkdir; successful verification alone permits synthetic cleanup. */
internal class VaultAllocationProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultArchiveFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.close()
        }
    }

    private suspend fun kill(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val source = File(f.container, UUID(0, 10).toString())
        VaultArchiveFixture.mkdir(source)
        VaultArchiveFixture.write(File(source, "journal.db"), byteArrayOf(71, 19, 3))
        val intent = VaultCandidateAllocatorTest.publishIntent(f)
        val allocation = VaultCandidateAllocatorTest.allocation(f, intent)
        val root = VaultCandidateAllocatorTest.root(f, intent)
        fun terminate() {
            val stat = if (root.exists()) Os.lstat(root.path) else null
            if (stat != null) assertTrue(root.list()!!.isEmpty())
            val marker = JSONObject().put("format", 1).put("session", request.session.toString())
                .put("cut", request.cut).put("pid", Process.myPid())
                .put("intent", hex(VaultControlCodec.encode(intent)))
                .put("device", stat?.st_dev ?: 0L).put("inode", stat?.st_ino ?: 0L)
            val path = File(f.sandbox, "allocation-death.json")
            check(path.createNewFile())
            FileOutputStream(path).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
            VaultReadDirectory.open(f.sandbox).use { it.synchronize() }
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultAllocationProbe.callback = { if (request.cut == "Allocation${it.name}") terminate() }
        success(VaultJournal.allocateReplacementCandidate(f.context, allocation))
        if (request.cut == "AllocationAfterReply") terminate()
        error("Allocation cut not reached")
    }

    private suspend fun verify(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val path = File(f.sandbox, "allocation-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        val expected = marker.getString("intent").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val intent = VaultControlCodec.decode(expected) as VaultControlRecord.Replacement
        val before = f.observe()
        assertEquals(VaultReplacementPhase.IntentPublished, VaultReplacementPhases(intent).inspect(before))
        val root = VaultCandidateAllocatorTest.root(f, intent)
        val inode = marker.getLong("inode")
        if (inode == 0L) assertFalse(root.exists()) else {
            assertEquals(inode, Os.lstat(root.path).st_ino)
            assertEquals(marker.getLong("device"), Os.lstat(root.path).st_dev)
            assertTrue(root.list()!!.isEmpty())
        }
        val fresh = VaultCandidateAllocatorTest.allocation(f, intent)
        val allocated = success(VaultJournal.allocateReplacementCandidate(f.context, fresh))
        assertEquals(VaultReplacementPhase.IntentPublished, VaultReplacementPhases(intent).inspect(allocated))
        if (inode != 0L) assertEquals(inode, Os.lstat(root.path).st_ino)
        val finalInode = Os.lstat(root.path).st_ino
        success(VaultJournal.allocateReplacementCandidate(f.context, VaultCandidateAllocatorTest.allocation(f, intent)))
        assertEquals(finalInode, Os.lstat(root.path).st_ino)
        assertTrue(root.list()!!.isEmpty())
        assertArrayEquals(expected, File(f.container, "replacement.bin").readBytes())
        assertArrayEquals(byteArrayOf(71, 19, 3), File(f.container, "${UUID(0, 10)}/journal.db").readBytes())
        assertArrayEquals(f.retained, f.marker.readBytes())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} sourceExact=true intentExact=true candidateEmpty=true existingInodePreserved=true " +
            "freshExplicitObservation=true retrySynced=true")
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
