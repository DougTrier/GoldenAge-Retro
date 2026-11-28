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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject
import org.junit.Assert.*

/** Test-only reconstruction of a fixture observation; no production durable request/authority codec. */
internal class VaultArchiveProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultArchiveFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.close() // Preserve exact failed fixtures; remove only after verified fresh-process recovery.
        }
    }

    private suspend fun kill(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val slot = if (request.cut.startsWith("ArchiveDirectory")) VaultControlSlot.ReplacementPending
            else VaultControlSlot.Replacement
        f.source(slot)
        val snapshot = f.observe()
        val marker = JSONObject().put("format", 1).put("session", request.session.toString())
            .put("cut", request.cut).put("pid", Process.myPid()).put("directory", slot.directory)
        fun identity(name: String, value: VaultDirectoryIdentity) {
            marker.put(name, JSONObject().put("device", value.device).put("inode", value.inode))
        }
        identity("base", snapshot.base); identity("parent", snapshot.parent!!); identity("container", snapshot.container!!)
        val coroutine = currentCoroutineContext()
        VaultReadDirectory.open(f.container).use { container ->
            val file = if (slot.directory) container.child(slot.fileName).use { stage ->
                marker.put("stage", hex(stage.metadata))
                stage.file("record.bin", 512, coroutine, capture = true)
            } else container.file(slot.fileName, 512, coroutine, capture = true)
            marker.put("file", hex(file.metadata)).put("bytes", hex(file.copyBytes()!!))
        }
        val capture = original(marker)
        assertEquals(VaultCaptureState.Ready, capture.state(snapshot))
        fun terminate() {
            val path = File(f.sandbox, "archive-death.json")
            check(path.createNewFile())
            FileOutputStream(path).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
            VaultReadDirectory.open(f.sandbox).use { it.synchronize() }
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        val prefix = if (slot.directory) "ArchiveDirectory" else "ArchiveFile"
        VaultArchiveProbe.callback = { if (request.cut == prefix + it.name) terminate() }
        success(VaultJournal.preserveControl(f.context, capture))
        if (request.cut == prefix + "AfterReply") terminate()
        error("Archive cut not reached")
    }

    private suspend fun verify(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val path = File(f.sandbox, "archive-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        val original = original(marker)
        val current = f.observe()
        val source = current.controls[original.source]
        val archive = current.controls[original.archive]
        val beforeFile = VaultControlFileObservation(bytes(marker.getString("file")), bytes(marker.getString("bytes")))
        val retained = (source ?: archive)!!.file!!
        assertEquals(beforeFile.device, retained.device); assertEquals(beforeFile.inode, retained.inode)
        assertArrayEquals(beforeFile.copyBytes(), retained.copyBytes())
        assertTrue(current.roots.isEmpty()); assertEquals(0L, current.journalBytes); assertEquals(0L, current.cipherBytes)
        if (source != null && archive != null) {
            assertNull(archive.file)
            assertEquals(VaultCaptureState.Conflict, original.state(current))
            failure(VaultJournalFailure.Conflict, VaultJournal.preserveControl(f.context, original))
            success(VaultJournal.preserveControl(f.context, f.request(original.source)))
        } else success(VaultJournal.preserveControl(f.context, original))
        val completed = f.observe()
        assertEquals(VaultCaptureState.Complete, original.state(completed))
        assertEquals(1, completed.controls.size)
        assertEquals(beforeFile.inode, completed.controls.getValue(original.archive).file!!.inode)
        success(VaultJournal.preserveControl(f.context, original))
        assertArrayEquals(f.retained, f.marker.readBytes())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} exactInode=true exactBytes=true explicitReservation=true retrySynced=true nonsecretPreserved=true")
    }

    private fun original(marker: JSONObject): VaultControlCapture {
        val directory = marker.getBoolean("directory")
        val slot = if (directory) VaultControlSlot.ReplacementPending else VaultControlSlot.Replacement
        val payload = bytes(marker.getString("bytes"))
        val metadata = bytes(marker.getString("file"))
        val file = VaultControlFileObservation(metadata, payload)
        val entry = if (directory) {
            val stamp = bytes(marker.getString("stage"))
            val frame = java.nio.ByteBuffer.wrap(stamp)
            val id = VaultDirectoryIdentity(frame.long, frame.long)
            val encoder = VaultManifestEncoder()
            encoder.directory("", stamp, 1)
            encoder.file("record.bin", metadata, VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(payload)))
            encoder.endDirectory()
            VaultControlEntry(slot, id, encoder.finish(), file, VaultControlRelocation.directory(stamp, file))
        } else VaultControlEntry(slot, null, null, file, null)
        fun identity(name: String): VaultDirectoryIdentity {
            val value = marker.getJSONObject(name)
            return VaultDirectoryIdentity(value.getLong("device"), value.getLong("inode"))
        }
        return checkNotNull(VaultControlCapture.create(VaultLayoutSnapshot(identity("base"), identity("parent"),
            identity("container"), emptyList(), mapOf(slot to entry), 0, 0, 0, payload.size.toLong()),
            slot, VaultControlSlot.Retained0))
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
