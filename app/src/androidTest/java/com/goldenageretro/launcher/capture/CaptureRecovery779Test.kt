/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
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
import java.util.UUID

/** New proof-owned MediaStore rows and synthetic native codec input only; no projection, microphone or user files. */
@RunWith(AndroidJUnit4::class)
class CaptureRecovery779Test {
    private lateinit var app779: Context
    private val owners779 = mutableListOf<Pair<File, CaptureMediaOwner>>()

    @Before fun admitRecovery779() {
        assumeTrue("explicit recovery integration operator779",
            InstrumentationRegistry.getArguments().getString("capture779-integration-mode") == "operator")
        app779 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app779.packageName)
        val root779 = CaptureRecoveryFiles.root(app779)
        if (!root779.exists()) assertTrue(root779.mkdir())
        assertTrue(CaptureRecoveryFiles.sessions(app779).isEmpty())
        Capture.set(CaptureState.Idle)
    }

    @After fun removeOwnedRecovery779() {
        if (!::app779.isInitialized) return
        for ((session779, owner779) in owners779) {
            val columns779 = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME,
                MediaStore.Video.Media.GENERATION_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
            val args779 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            app779.contentResolver.query(owner779.uri, columns779, args779, null)?.use {
                if (it.moveToFirst()) {
                    assertEquals(app779.packageName, it.getString(0))
                    assertEquals(owner779.generation, it.getLong(1))
                    assertEquals("Movies/Goldenage/", it.getString(2))
                    assertFalse(it.moveToNext())
                    assertEquals(1, app779.contentResolver.delete(owner779.uri, null, null))
                }
            }
            if (session779.exists()) CaptureRecoveryFiles.retire(app779, session779)
        }
        CaptureRecovery.dismiss(app779)
        Capture.set(CaptureState.Idle)
        assertTrue(CaptureRecoveryFiles.sessions(app779).isEmpty())
        File(app779.noBackupFilesDir, "capture-native779").writeText(CaptureCodec779.summary())
    }

    private fun empty779(): Pair<File, CaptureMediaOwner> {
        val session779 = CaptureRecoveryFiles.createSession(app779)
        val owner779 = CaptureMediaOwner.create(app779, session779)
        return (session779 to owner779).also { owners779.add(it) }
    }

    private fun encoded779(audio779: Boolean = false): Pair<File, CaptureMediaOwner> {
        val result779 = empty779()
        val video779 = CaptureCodec779.video()
        val audioPackets779 = if (audio779) CaptureCodec779.audio() else null
        val formats779 = listOfNotNull(video779.format, audioPackets779?.format)
        CaptureJournal(File(result779.first, "journal"), result779.second.uri.toString(), formats779).use { writer779 ->
            video779.packets.forEachIndexed { index779, packet779 ->
                val pts779 = packet779.pts + if (audio779 && index779 == video779.packets.lastIndex) 120_000_000L else 0
                writer779.append(0, ByteBuffer.wrap(packet779.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet779.bytes.size, pts779, packet779.flags)
                })
            }
            audioPackets779?.packets?.forEach { packet779 ->
                writer779.append(1, ByteBuffer.wrap(packet779.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet779.bytes.size, packet779.pts, packet779.flags)
                })
            }
            writer779.commit()
        }
        return result779
    }

    private fun digest779(file779: File): List<Byte> = MessageDigest.getInstance("SHA-256")
        .digest(file779.readBytes()).toList()

    private fun refuses779(action779: () -> Unit) {
        var failed779 = false
        try { action779() } catch (_: Exception) { failed779 = true }
        assertTrue("unsafe recovery must refuse779", failed779)
    }

    private fun refusesWithoutWrite779(session779: File, owner779: CaptureMediaOwner) {
        val bytes779 = digest779(File(session779, "journal/samples"))
        val target779 = CaptureMediaOwner.fingerprint(app779, owner779.uri) { }
        refuses779 { CaptureRemux.prepare(app779, session779) { } }
        assertEquals(bytes779, digest779(File(session779, "journal/samples")))
        assertEquals(target779, CaptureMediaOwner.fingerprint(app779, owner779.uri) { })
    }

    @Test fun committedCodecPacketsRecoverAndFullyDecode() {
        val (session779, owner779) = encoded779()
        CaptureRecovery.recover(app779) { }
        assertFalse(owner779.inspect(app779).pending)
        assertFalse(session779.exists())
        assertEquals(CaptureCodec779.video().packets.size, CaptureCodec779.decodeVideo(app779, owner779.uri))
        assertEquals(CaptureState.Ended(CaptureEnd.Recovered, owner779.uri), Capture.now.value)
        assertTrue(checkNotNull(CaptureRecovery.noticeFromDisk(app779)).recovered)
        assertFalse(Capture.busy)
    }

    @Test fun completeTargetSurvivesMissingJournalBytesWithoutRewrite() {
        val (session779, owner779) = encoded779()
        val prepared779 = CaptureRemux.prepare(app779, session779) { }
        assertNotNull(publishCaptureClip(app779.contentResolver, owner779.uri, CaptureEnd.Saved).clip)
        val before779 = CaptureMediaOwner.fingerprint(app779, owner779.uri) { }
        assertTrue(File(session779, "journal/samples").delete())
        val restarted779 = CaptureRemux.prepare(app779, session779) { }
        assertTrue(restarted779.alreadyPublished)
        assertEquals(before779, CaptureMediaOwner.fingerprint(app779, owner779.uri) { })
        CaptureRemux.published(app779, session779, prepared779) { }
        assertFalse(session779.exists())
    }

    @Test fun missingPublicationTargetKeepsJournalAndFinishedReceipt() {
        val (session779, owner779) = encoded779()
        CaptureRemux.prepare(app779, session779) { }
        val before779 = digest779(File(session779, "journal/samples"))
        assertEquals(1, app779.contentResolver.delete(owner779.uri, null, null))
        CaptureRecovery.recover(app779) { }
        assertEquals(before779, digest779(File(session779, "journal/samples")))
        assertTrue(File(session779, "ready").exists())
        assertFalse(checkNotNull(CaptureRecovery.noticeFromDisk(app779)).recovered)
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
    }

    @Test fun renamedTargetRefusesBeforeAnyOutputWrite() {
        val (session779, owner779) = encoded779()
        val values779 = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "changed-owned779.mp4") }
        assertEquals(1, app779.contentResolver.update(owner779.uri, values779, null, null))
        refusesWithoutWrite779(session779, owner779)
    }

    @Test fun changedVolumeSealRefusesBeforeAnyOutputWrite() {
        val (session779, owner779) = encoded779()
        owner779.copy(version = owner779.version + "-different").save(session779)
        refusesWithoutWrite779(session779, owner779)
    }

    @Test fun changedGenerationSealRefusesBeforeAnyOutputWrite() {
        val (session779, owner779) = encoded779()
        owner779.copy(generation = owner779.generation + 1).save(session779)
        refusesWithoutWrite779(session779, owner779)
    }

    @Test fun cancelledRemuxKeepsCommittedMaterialAndPendingTarget() {
        val (session779, owner779) = encoded779()
        val before779 = digest779(File(session779, "journal/samples"))
        var checks779 = 0
        var cancelled779 = false
        try {
            CaptureRemux.prepare(app779, session779) {
                checks779++
                if (checks779 == 2) throw CancellationException("test-owned interruption779")
            }
        } catch (_: CancellationException) { cancelled779 = true }
        assertTrue(cancelled779)
        assertEquals(before779, digest779(File(session779, "journal/samples")))
        assertTrue(owner779.inspect(app779).pending)
        assertFalse(File(session779, "ready").exists())
    }

    @Test fun noticeIsDurableAndDismissNeverDeletesRecoveryMaterial() {
        val (session779, _) = encoded779()
        val before779 = digest779(File(session779, "journal/samples"))
        CaptureRecovery.remember(app779, false)
        assertEquals(CaptureRecoveryNotice(false, 0), CaptureRecovery.noticeFromDisk(app779))
        CaptureRecovery.dismiss(app779)
        assertNull(CaptureRecovery.noticeFromDisk(app779))
        assertEquals(before779, digest779(File(session779, "journal/samples")))
    }

    @Test fun emptyAttemptRollsBackOnlyItsNewZeroByteTarget() {
        val (session779, _) = empty779()
        val (neighbor779, owner779) = empty779()
        assertTrue(CaptureRecovery.abortEmpty(app779, session779))
        assertFalse(session779.exists())
        assertTrue(neighbor779.exists())
        assertTrue(owner779.inspect(app779).pending)
    }

    @Test fun completeTargetCannotBeRolledBackAsEmpty() {
        val (session779, owner779) = encoded779()
        CaptureRemux.prepare(app779, session779) { }
        assertNotNull(publishCaptureClip(app779.contentResolver, owner779.uri, CaptureEnd.Saved).clip)
        val before779 = CaptureMediaOwner.fingerprint(app779, owner779.uri) { }
        assertTrue(File(session779, "journal/samples").delete())
        refuses779 { CaptureRecovery.abortEmpty(app779, session779) }
        assertEquals(before779, CaptureMediaOwner.fingerprint(app779, owner779.uri) { })
    }

    @Test fun finishingCaptureRefusesConcurrentRecovery() {
        val (session779, owner779) = encoded779()
        val before779 = digest779(File(session779, "journal/samples"))
        Capture.set(CaptureState.Finishing)
        CaptureRecovery.recover(app779) { }
        assertSame(CaptureState.Finishing, Capture.now.value)
        assertTrue(owner779.inspect(app779).pending)
        assertEquals(before779, digest779(File(session779, "journal/samples")))
    }

    @Test fun actualAacAndVideoGapRemuxWithoutWaitingForMissingFrames() {
        val (session779, owner779) = encoded779(audio779 = true)
        CaptureRemux.prepare(app779, session779) { }
        assertNotNull(publishCaptureClip(app779.contentResolver, owner779.uri, CaptureEnd.Saved).clip)
        val extractor779 = MediaExtractor()
        try {
            extractor779.setDataSource(app779, owner779.uri, null)
            assertEquals(2, extractor779.trackCount)
            val types779 = (0..<extractor779.trackCount).map {
                extractor779.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
            }.toSet()
            assertEquals(setOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_AUDIO_AAC), types779)
        } finally { extractor779.release() }
        assertEquals(CaptureCodec779.video().packets.size, CaptureCodec779.decodeVideo(app779, owner779.uri))
    }

    @Test fun recoveryQuotaRefusesWithoutReclaimingAnyPendingAttempt() {
        repeat(16) { empty779() }
        refuses779 { CaptureRecoveryFiles.createSession(app779) }
        assertEquals(16, CaptureRecoveryFiles.sessions(app779).size)
        owners779.forEach { assertTrue(it.second.inspect(app779).pending) }
    }

    @Test fun directoryOutsideRecoveryRootCannotBeRetired() {
        val outside779 = File(app779.noBackupFilesDir, "session-" + UUID.randomUUID().toString())
        assertTrue(outside779.mkdir())
        val sentinel779 = File(outside779, "owner")
        sentinel779.writeText("unrelated app-owned sentinel779")
        val before779 = digest779(sentinel779)
        try {
            refuses779 { CaptureRecoveryFiles.retire(app779, outside779) }
            assertEquals(before779, digest779(sentinel779))
        } finally {
            assertTrue(sentinel779.delete())
            assertTrue(outside779.delete())
        }
    }
}
