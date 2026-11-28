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
import org.json.JSONObject
import org.junit.Assert.*

/** Real process termination; full expected intent is test evidence, never production prefix-derived authority. */
internal class VaultIntentProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val fixture = VaultArchiveFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(fixture, request) else {
            verify(fixture, request)
            fixture.close()
        }
    }

    private suspend fun kill(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val intent = VaultIntentPublisherTest.intent(f.observe())
        val expected = VaultControlCodec.encode(intent)
        val publication = VaultIntentPublisherTest.request(f, intent)
        fun terminate() {
            val final = File(f.container, "replacement.bin")
            val pending = File(f.container, "replacement.pending/record.bin")
            val current = if (final.exists()) final else pending
            val prefix = if (current.exists()) {
                check(current.length() in 0..512)
                current.readBytes()
            } else byteArrayOf()
            assertArrayEquals(expected.copyOf(prefix.size), prefix)
            val inode = if (current.exists()) Os.lstat(current.path).st_ino else 0L
            val marker = JSONObject().put("format", 1).put("session", request.session.toString())
                .put("cut", request.cut).put("pid", Process.myPid()).put("intent", hex(expected))
                .put("prefix", hex(prefix)).put("inode", inode)
            val file = File(f.sandbox, "intent-death.json")
            check(file.createNewFile())
            FileOutputStream(file).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
            VaultReadDirectory.open(f.sandbox).use { it.synchronize() }
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultPublicationProbe.callback = { if (request.cut == "Intent${it.name}") terminate() }
        success(VaultJournal.publishReplacementIntent(f.context, publication))
        if (request.cut == "IntentAfterReply") terminate()
        error("Intent cut not reached")
    }

    private suspend fun verify(f: VaultArchiveFixture, request: JournalDeathRequest) {
        val path = File(f.sandbox, "intent-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        val expected = bytes(marker.getString("intent"))
        val intent = VaultControlCodec.decode(expected) as VaultControlRecord.Replacement
        val current = f.observe()
        assertTrue(current.roots.isEmpty()); assertEquals(0L, current.journalBytes); assertEquals(0L, current.cipherBytes)
        val file = current.controls[VaultControlSlot.Replacement]?.file ?: current.controls[VaultControlSlot.ReplacementPending]?.file
        val inode = marker.getLong("inode")
        if (inode != 0L) {
            assertEquals(inode, file!!.inode)
            assertArrayEquals(bytes(marker.getString("prefix")), file.copyBytes())
        } else assertNull(file)
        val publication = VaultIntentPublisherTest.request(f, intent) // Explicit full record + fresh complete observation.
        success(VaultJournal.publishReplacementIntent(f.context, publication))
        val final = f.observe()
        assertEquals(1, final.controls.size); assertTrue(final.roots.isEmpty())
        val published = final.controls.getValue(VaultControlSlot.Replacement).file!!
        assertArrayEquals(expected, published.copyBytes())
        if (inode != 0L) assertEquals(inode, published.inode)
        success(VaultJournal.publishReplacementIntent(f.context, publication))
        assertFalse(File(f.container, "replacement.pending").exists())
        assertArrayEquals(f.retained, f.marker.readBytes())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} prefixExact=true existingInodePreserved=true explicitFullIntent=true " +
            "candidateAbsent=true stageCleaned=true retrySynced=true nonsecretPreserved=true")
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
