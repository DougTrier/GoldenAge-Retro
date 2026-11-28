/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.media.MediaCodec
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Real private files/AtomicFile/format parsing only. Packet payloads are synthetic bytes, not playable video proof. */
@RunWith(AndroidJUnit4::class)
class CaptureJournal779Test {
    private lateinit var root779: File
    private val target779 = "content://media/external_primary/video/media/779"

    @Before fun admitJournal779() {
        assumeTrue("explicit journal operator779",
            InstrumentationRegistry.getArguments().getString("capture779-mode") == "operator")
        val app779 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app779.packageName)
        root779 = File(app779.noBackupFilesDir, "journal779-" + UUID.randomUUID().toString())
        assertTrue(root779.mkdir())
    }

    @After fun removeOwnJournal779() {
        if (::root779.isInitialized) {
            assertEquals(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir.canonicalFile,
                root779.canonicalFile.parentFile)
            assertTrue(root779.name.startsWith("journal779-"))
            assertTrue(root779.deleteRecursively())
        }
    }

    private fun video779() = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 640, 360)
    private fun directory779() = File(root779, "session")
    private fun sample779(pts779: Long, key779: Boolean = false) = MediaCodec.BufferInfo().apply {
        set(1, 2, pts779, if (key779) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
    }
    private fun append779(writer779: CaptureJournal, pts779: Long, key779: Boolean = false, track779: Int = 0) {
        writer779.append(track779, ByteBuffer.wrap(byteArrayOf(99, 21, 42, 88)), sample779(pts779, key779))
    }
    private fun digest779(file779: File) = MessageDigest.getInstance("SHA-256").digest(file779.readBytes()).toList()
    private fun refusal779(action779: () -> Unit) {
        var refused779 = false
        try { action779() } catch (_: Exception) { refused779 = true }
        assertTrue("damaged capture journal must refuse779", refused779)
    }
    private fun committed779(): File {
        val directory779 = directory779()
        CaptureJournal(directory779, target779, listOf(video779())).use { append779(it, 100, true) }
        return directory779
    }

    @Test fun committedPrefixKeepsBytesTimestampAndBufferOwnership() {
        val directory779 = directory779()
        val bytes779 = ByteBuffer.wrap(byteArrayOf(99, 21, 42, 88))
        CaptureJournal(directory779, target779, listOf(video779())).use {
            it.append(0, bytes779, sample779(999_123, true))
        }
        assertEquals(0, bytes779.position())
        assertEquals(4, bytes779.limit())
        var called779 = 0
        val checkpoint779 = CaptureJournal.replay(directory779) { track779, packet779, info779 ->
            called779++
            assertEquals(0, track779)
            assertEquals(999_123L, info779.presentationTimeUs)
            assertEquals(MediaCodec.BUFFER_FLAG_KEY_FRAME, info779.flags)
            val payload779 = ByteArray(info779.size)
            packet779.get(payload779)
            assertArrayEquals(byteArrayOf(21, 42), payload779)
        }
        assertEquals(1, called779)
        assertEquals(target779, checkpoint779.target)
        assertEquals(999_123L, checkpoint779.lastVideoUs)
    }

    @Test fun uncommittedAndMalformedTailIsPreservedButNotReplayed() {
        val directory779 = directory779()
        CaptureJournal(directory779, target779, listOf(video779()), now = { 0L }).use {
            append779(it, 100, true)
            append779(it, 200)
        }
        val data779 = File(directory779, "samples")
        data779.appendBytes(byteArrayOf(1, 2, 3))
        val before779 = digest779(data779)
        val times779 = mutableListOf<Long>()
        CaptureJournal.replay(directory779) { _, _, info779 -> times779.add(info779.presentationTimeUs) }
        assertEquals(listOf(100L), times779)
        assertEquals(before779, digest779(data779))
    }

    @Test fun corruptCommittedPayloadRefusesWithoutDeletingEitherFile() {
        val directory779 = committed779()
        val data779 = File(directory779, "samples")
        RandomAccessFile(data779, "rw").use { it.seek(24); it.writeByte(13) }
        val before779 = digest779(data779)
        val receipt779 = digest779(File(directory779, "committed"))
        refusal779 { CaptureJournal.replay(directory779) { _, _, _ -> fail("corrupt packet emitted779") } }
        assertEquals(before779, digest779(data779))
        assertEquals(receipt779, digest779(File(directory779, "committed")))
    }

    @Test fun corruptReceiptRefusesWithoutChangingMedia() {
        val directory779 = committed779()
        val data779 = digest779(File(directory779, "samples"))
        val receipt779 = File(directory779, "committed")
        RandomAccessFile(receipt779, "rw").use {
            it.seek(it.length() - 1)
            val byte779 = it.readUnsignedByte()
            it.seek(it.length() - 1)
            it.writeByte(byte779 xor 1)
        }
        refusal779 { CaptureJournal.inspect(directory779) }
        assertEquals(data779, digest779(File(directory779, "samples")))
        assertTrue(receipt779.exists())
    }

    @Test fun truncatedCommittedFileCannotBecomeAClip() {
        val directory779 = committed779()
        val data779 = File(directory779, "samples")
        RandomAccessFile(data779, "rw").use { it.setLength(it.length() - 1) }
        val before779 = digest779(data779)
        refusal779 { CaptureJournal.replay(directory779) { _, _, _ -> fail("truncated packet emitted779") } }
        assertEquals(before779, digest779(data779))
    }

    @Test fun duplicateWriterCannotOverwriteExistingRecording() {
        val directory779 = committed779()
        val data779 = digest779(File(directory779, "samples"))
        val receipt779 = digest779(File(directory779, "committed"))
        refusal779 { CaptureJournal(directory779, target779, listOf(video779())).close() }
        assertEquals(data779, digest779(File(directory779, "samples")))
        assertEquals(receipt779, digest779(File(directory779, "committed")))
    }

    @Test fun regressingTimestampRefusesBeforeWritingBytes() {
        val directory779 = directory779()
        CaptureJournal(directory779, target779, listOf(video779())).use {
            append779(it, 100, true)
            val before779 = digest779(File(directory779, "samples"))
            refusal779 { append779(it, 99) }
            assertEquals(before779, digest779(File(directory779, "samples")))
        }
    }

    @Test fun oversizedPacketRefusesBeforeAllocationOrWrite() {
        val directory779 = directory779()
        CaptureJournal(directory779, target779, listOf(video779())).use {
            val before779 = digest779(File(directory779, "samples"))
            val info779 = MediaCodec.BufferInfo().apply {
                set(0, CaptureJournal.MAX_SAMPLE + 1, 100, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            }
            refusal779 { it.append(0, ByteBuffer.allocate(1), info779) }
            assertEquals(before779, digest779(File(directory779, "samples")))
        }
    }

    @Test fun missingDataRefusesAndPreservesReceipt() {
        val directory779 = committed779()
        val receipt779 = digest779(File(directory779, "committed"))
        assertTrue(File(directory779, "samples").delete())
        refusal779 { CaptureJournal.inspect(directory779) }
        assertEquals(receipt779, digest779(File(directory779, "committed")))
    }

    @Test fun codecConfigurationIsFrozenAcrossCallerMutation() {
        val directory779 = directory779()
        val config779 = ByteBuffer.wrap(byteArrayOf(1, 2, 3))
        val format779 = video779().apply { setByteBuffer("csd-0", config779) }
        CaptureJournal(directory779, target779, listOf(format779)).use {
            format779.setInteger(MediaFormat.KEY_WIDTH, 1)
            config779.put(0, 99)
            append779(it, 100, true)
        }
        val restored779 = CaptureJournal.inspect(directory779).formats.single()
        assertEquals(640, restored779.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(1.toByte(), restored779.getByteBuffer("csd-0")!!.get(0))
    }

    @Test fun typedCodecFieldsRoundTripWithoutTextParsing() {
        val directory779 = directory779()
        val format779 = video779().apply {
            setLong("durationUs", 12_345_678_901L)
            setFloat("capture-rate", 24.5f)
            setString("language", "eng")
        }
        CaptureJournal(directory779, target779, listOf(format779)).use { append779(it, 100, true) }
        val restored779 = CaptureJournal.inspect(directory779).formats.single()
        assertEquals(12_345_678_901L, restored779.getLong("durationUs"))
        assertEquals(24.5f, restored779.getFloat("capture-rate"), 0f)
        assertEquals("eng", restored779.getString("language"))
    }

    @Test fun variableVideoGapDoesNotBlockIndependentAudioOrder() {
        val directory779 = directory779()
        val audio779 = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44_100, 2)
        CaptureJournal(directory779, target779, listOf(video779(), audio779)).use {
            append779(it, 100_000, true)
            append779(it, 0, track779 = 1)
            append779(it, 120_100_000)
            append779(it, 20_000, track779 = 1)
            it.commit()
        }
        val order779 = mutableListOf<Pair<Int, Long>>()
        CaptureJournal.replay(directory779) { track779, _, info779 -> order779.add(track779 to info779.presentationTimeUs) }
        assertEquals(listOf(0 to 100_000L, 1 to 0L, 0 to 120_100_000L, 1 to 20_000L), order779)
    }

    @Test fun oversizedReceiptRefusesAndPreservesMedia() {
        val directory779 = committed779()
        val data779 = digest779(File(directory779, "samples"))
        File(directory779, "committed").writeBytes(ByteArray(129 * 1024))
        refusal779 { CaptureJournal.inspect(directory779) }
        assertEquals(data779, digest779(File(directory779, "samples")))
    }
}
