/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.media.MediaCodec
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/** New proof-owned MediaStore rows and synthetic native codec input only; no projection, microphone or user files. */
@RunWith(AndroidJUnit4::class)
class CaptureEmpty781Test {
    private lateinit var app781: Context
    private val owners781 = mutableListOf<Pair<File, CaptureMediaOwner>>()

    @Before fun admitRecovery781() {
        assumeTrue("explicit independent recovery operator781",
            InstrumentationRegistry.getArguments().getString("capture781-mode") == "operator")
        app781 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app781.packageName)
        val root781 = CaptureRecoveryFiles.root(app781)
        if (!root781.exists()) assertTrue(root781.mkdir())
        assertTrue(CaptureRecoveryFiles.sessions(app781).isEmpty())
        Capture.set(CaptureState.Idle)
    }

    @After fun removeOwnedRecovery781() {
        if (!::app781.isInitialized) return
        for ((session781, owner781) in owners781) {
            val columns781 = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME,
                MediaStore.Video.Media.GENERATION_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
            val args781 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            app781.contentResolver.query(owner781.uri, columns781, args781, null)?.use {
                if (it.moveToFirst()) {
                    assertEquals(app781.packageName, it.getString(0))
                    assertEquals(owner781.generation, it.getLong(1))
                    assertEquals("Movies/Goldenage/", it.getString(2))
                    assertFalse(it.moveToNext())
                    assertEquals(1, app781.contentResolver.delete(owner781.uri, null, null))
                }
            }
            if (session781.exists()) CaptureRecoveryFiles.retire(app781, session781)
        }
        val permit781 = File(CaptureRecoveryFiles.root(app781), "empty-retiring")
        if (permit781.exists()) {
            val uri781 = CaptureRecoveryFiles.read(permit781) {
                assertEquals(0x47434531, it.readInt())
                it.readUTF()
                CaptureMediaOwner.readCaptureOwner(it).uri
            }
            assertTrue(owners781.any { it.second.uri == uri781 })
            android.util.AtomicFile(permit781).delete()
            CaptureRecoveryFiles.syncDirectory(CaptureRecoveryFiles.root(app781))
        }
        CaptureRecovery.dismiss(app781)
        Capture.set(CaptureState.Idle)
        assertTrue(CaptureRecoveryFiles.sessions(app781).isEmpty())
        File(app781.noBackupFilesDir, "capture-native781").writeText(CaptureCodec779.summary())
    }

    private fun empty781(): Pair<File, CaptureMediaOwner> {
        val session781 = CaptureRecoveryFiles.createSession(app781)
        val owner781 = CaptureMediaOwner.create(app781, session781)
        return (session781 to owner781).also { owners781.add(it) }
    }

    private fun encoded781(): Pair<File, CaptureMediaOwner> {
        val result781 = empty781()
        val video781 = CaptureCodec779.video()
        CaptureJournal(File(result781.first, "journal"), result781.second.uri.toString(),
            listOf(video781.format)).use { writer781 ->
            video781.packets.forEach { packet781 ->
                writer781.append(0, ByteBuffer.wrap(packet781.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet781.bytes.size, packet781.pts, packet781.flags)
                })
            }
            writer781.commit()
        }
        return result781
    }

    private fun digest781(file781: File): List<Byte> = MessageDigest.getInstance("SHA-256")
        .digest(file781.readBytes()).toList()

    private fun zeroJournal781(pair781: Pair<File, CaptureMediaOwner>) {
        CaptureJournal(File(pair781.first, "journal"), pair781.second.uri.toString(),
            listOf(CaptureCodec779.video().format)).close()
    }

    private fun absent781(owner781: CaptureMediaOwner) {
        val args781 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        checkNotNull(app781.contentResolver.query(owner781.uri,
            arrayOf(MediaStore.Video.Media._ID), args781, null)).use { assertFalse(it.moveToFirst()) }
    }

    private fun emptyResult781(pair781: Pair<File, CaptureMediaOwner>) {
        assertFalse("empty attempt must retire781", pair781.first.exists())
        assertFalse(File(CaptureRecoveryFiles.root(app781), "empty-retiring").exists())
        absent781(pair781.second)
        assertEquals(CaptureState.Ended(CaptureEnd.NothingRecorded, null), Capture.now.value)
        assertFalse(Capture.busy)
        CaptureRecoveryFiles.read(File(CaptureRecoveryFiles.root(app781), "notice")) {
            assertEquals(0x47434e32, it.readInt())
            assertEquals(2, it.readInt())
            assertEquals(0L, it.readLong())
        }
    }

    @Test fun beforeFormatEmptyAttemptRetiresWithoutSavedClaim() {
        val pair781 = empty781()
        CaptureRecovery.recover(app781) { }
        emptyResult781(pair781)
    }

    @Test fun zeroCheckpointEmptyAttemptRetiresWithoutSavedClaim() {
        val pair781 = empty781()
        zeroJournal781(pair781)
        CaptureRecovery.recover(app781) { }
        emptyResult781(pair781)
    }

    @Test fun realFirstPacketRevokesEmptyProofAndStillRecovers() {
        val pair781 = encoded781()
        assertFalse(File(pair781.first, "empty").exists())
        CaptureRecovery.recover(app781) { }
        assertFalse(pair781.second.inspect(app781).pending)
        assertFalse(pair781.first.exists())
        assertEquals(CaptureCodec779.video().packets.size,
            CaptureCodec779.decodeVideo(app781, pair781.second.uri))
        assertEquals(CaptureState.Ended(CaptureEnd.Recovered, pair781.second.uri), Capture.now.value)
    }

    @Test fun missingCommittedDataIsNeverEmptyEvidence() {
        val pair781 = encoded781()
        val receipt781 = digest781(File(pair781.first, "journal/committed"))
        assertTrue(File(pair781.first, "journal/samples").delete())
        CaptureRecovery.recover(app781) { }
        assertTrue(pair781.second.inspect(app781).pending)
        assertEquals(receipt781, digest781(File(pair781.first, "journal/committed")))
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
    }

    @Test fun corruptZeroReceiptIsNeverEmptyEvidence() {
        val pair781 = empty781()
        zeroJournal781(pair781)
        val receipt781 = File(pair781.first, "journal/committed")
        val bytes781 = receipt781.readBytes()
        bytes781[bytes781.lastIndex] = (bytes781.last().toInt() xor 1).toByte()
        receipt781.writeBytes(bytes781)
        CaptureRecovery.recover(app781) { }
        assertTrue(pair781.second.inspect(app781).pending)
        assertArrayEquals(bytes781, receipt781.readBytes())
        assertTrue(pair781.first.exists())
    }

    @Test fun uncommittedNonemptySuffixIsPreserved() {
        val pair781 = empty781()
        zeroJournal781(pair781)
        val data781 = File(pair781.first, "journal/samples")
        data781.writeBytes(byteArrayOf(1, 2, 3))
        CaptureRecovery.recover(app781) { }
        assertTrue(pair781.second.inspect(app781).pending)
        assertArrayEquals(byteArrayOf(1, 2, 3), data781.readBytes())
    }

    @Test fun unknownNeighborRefusesBeforeAnyEmptyDeletion() {
        val pair781 = empty781()
        val unknown781 = File(pair781.first, "unrecognised-owned781")
        unknown781.writeText("preserve781")
        try {
            CaptureRecovery.recover(app781) { }
            assertTrue(pair781.second.inspect(app781).pending)
            assertEquals("preserve781", unknown781.readText())
        } finally { assertTrue(unknown781.delete()) }
    }

    @Test fun ownerMismatchRefusesEmptyRollback() {
        val pair781 = empty781()
        pair781.second.copy(generation = pair781.second.generation + 1).save(pair781.first)
        val seal781 = digest781(File(pair781.first, "owner"))
        CaptureRecovery.recover(app781) { }
        assertTrue(pair781.second.inspect(app781).pending)
        assertEquals(seal781, digest781(File(pair781.first, "owner")))
    }

    @Test fun cancellationBeforeEmptyRollbackPreservesAttempt() {
        val pair781 = empty781()
        var cancelled781 = false
        try { CaptureRecovery.recover(app781) { throw CancellationException("owned stop781") } }
        catch (_: CancellationException) { cancelled781 = true }
        assertTrue(cancelled781)
        assertTrue(pair781.first.exists())
        assertTrue(pair781.second.inspect(app781).pending)
        assertFalse(Capture.busy)
    }

    @Test fun permittedDeletionResumesAfterTargetDisappears() {
        val pair781 = empty781()
        var cancelled781 = false
        try {
            CaptureRecovery.recover(app781) {
                if (File(CaptureRecoveryFiles.root(app781), "empty-retiring").exists()) throw CancellationException("owned cut781")
            }
        } catch (_: CancellationException) { cancelled781 = true }
        assertTrue("durable empty retirement cut must be reached781", cancelled781)
        assertTrue(pair781.second.inspect(app781).pending)
        assertEquals(1, app781.contentResolver.delete(pair781.second.uri, null, null))
        CaptureRecoveryFiles.retire(app781, pair781.first)
        assertFalse(pair781.first.exists())
        CaptureRecovery.recover(app781) { }
        emptyResult781(pair781)
    }

    @Test fun ownerChangeAfterPermitRefusesBeforeDeletion() {
        val pair781 = empty781()
        var changed781 = false
        CaptureRecovery.recover(app781) {
            if (!changed781 && File(CaptureRecoveryFiles.root(app781), "empty-retiring").exists()) {
                val values781 = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "changed-owned781.mp4")
                }
                assertEquals(1, app781.contentResolver.update(pair781.second.uri, values781, null, null))
                changed781 = true
            }
        }
        assertTrue(changed781)
        val args781 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        checkNotNull(app781.contentResolver.query(pair781.second.uri,
            arrayOf(MediaStore.Video.Media.DISPLAY_NAME), args781, null)).use {
            assertTrue(it.moveToFirst())
            assertEquals("changed-owned781.mp4", it.getString(0))
        }
        assertTrue(pair781.first.exists())
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
    }

    private fun appendOwnedVideo781(pair781: Pair<File, CaptureMediaOwner>) {
        val video781 = CaptureCodec779.video()
        CaptureJournal(File(pair781.first, "journal"), pair781.second.uri.toString(),
            listOf(video781.format)).use { writer781 ->
            video781.packets.forEach { packet781 ->
                writer781.append(0, ByteBuffer.wrap(packet781.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet781.bytes.size, packet781.pts, packet781.flags)
                })
            }
            writer781.commit()
        }
    }

    private fun changedBytes781(remux781: Boolean) {
        val pair781 = empty781()
        var changed781 = false
        CaptureRecovery.recover(app781) {
            if (!changed781 && File(CaptureRecoveryFiles.root(app781), "empty-retiring").exists()) {
                appendOwnedVideo781(pair781)
                if (remux781) CaptureRemux.prepare(app781, pair781.first) { }
                changed781 = true
            }
        }
        assertTrue(changed781)
        assertTrue(pair781.second.inspect(app781).pending)
        assertTrue(File(pair781.first, "journal/samples").length() > 0)
        if (remux781) {
            assertTrue(CaptureMediaOwner.fingerprint(app781, pair781.second.uri) { }.bytes > 0)
            assertEquals(CaptureCodec779.video().packets.size,
                CaptureCodec779.decodeVideo(app781, pair781.second.uri))
        }
        assertTrue(pair781.first.exists())
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
    }

    @Test fun bytesAddedAfterPermitAreNeverDeleted() = changedBytes781(true)

    @Test fun privateBytesAddedAfterPermitAreNeverDeleted() = changedBytes781(false)

    @Test fun trailingEmptyAttemptKeepsEarlierRecoveredClipAndNotice() {
        val pairs781 = listOf(empty781(), empty781()).sortedBy { it.first.name }
        val valid781 = pairs781.first()
        val unrecorded781 = pairs781.last()
        appendOwnedVideo781(valid781)
        CaptureRecovery.recover(app781) { }
        assertFalse(valid781.first.exists())
        assertFalse(valid781.second.inspect(app781).pending)
        assertEquals(CaptureCodec779.video().packets.size,
            CaptureCodec779.decodeVideo(app781, valid781.second.uri))
        assertFalse(unrecorded781.first.exists())
        absent781(unrecorded781.second)
        assertEquals(CaptureState.Ended(CaptureEnd.Recovered, valid781.second.uri), Capture.now.value)
        val notice781 = checkNotNull(CaptureRecovery.noticeFromDisk(app781))
        assertTrue(notice781.recovered)
        assertFalse(notice781.empty)
        assertTrue(notice781.millis > 0)
        assertFalse(File(CaptureRecoveryFiles.root(app781), "empty-retiring").exists())
    }

    @Test fun legacyOwnerWithoutPositiveProofIsPreserved() {
        val pair781 = empty781()
        assertTrue(File(pair781.first, "empty").delete())
        CaptureRecoveryFiles.syncDirectory(pair781.first)
        CaptureRecovery.recover(app781) { }
        assertTrue(pair781.first.exists())
        assertTrue(pair781.second.inspect(app781).pending)
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
    }

    @Test fun legacyNoticeDecodesAndUnknownKindRefuses() {
        val notice781 = File(CaptureRecoveryFiles.root(app781), "notice")
        CaptureRecoveryFiles.write(notice781) {
            it.writeInt(0x47434e31)
            it.writeBoolean(true)
            it.writeLong(567L)
        }
        assertEquals(CaptureRecoveryNotice(true, 567L), CaptureRecovery.noticeFromDisk(app781))
        CaptureRecoveryFiles.write(notice781) {
            it.writeInt(0x47434e32)
            it.writeInt(99)
            it.writeLong(0L)
        }
        var refused781 = false
        try { CaptureRecovery.noticeFromDisk(app781) } catch (_: Exception) { refused781 = true }
        assertTrue(refused781)
    }
}
