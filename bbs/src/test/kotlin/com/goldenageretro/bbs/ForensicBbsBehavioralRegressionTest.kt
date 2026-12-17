/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM behavioral regression suite for direct BBS transfer invariants
 * (`INV-FA-18`, `INV-FA-19`).
 */
class ForensicBbsBehavioralRegressionTest {

    private class MutableSizeSource(var currentSize: Long) : FileAreas.Source {
        override val size: Long get() = currentSize
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            for (i in 0 until length) into[i] = ((offset + i) and 0xFF).toByte()
            return length
        }
    }

    /**
     * INV-FA-18: Direct BBS download buffers bounded bulk chunks that arrive before the
     * `DOWNLOAD_START` control message and completes cleanly with SHA-256 verification once
     * `DOWNLOAD_START` arrives; oversized early bursts fail deterministically without hanging.
     */
    @Test fun fa18_directBbsDownloadBuffersEarlyChunksBeforeStartAndBoundsOverflow() {
        val root = Files.createTempDirectory("bbs-fa18").toFile()
        try {
            val id = "0000000000000001"
            val data = byteArrayOf(42, 43, 44, 45)
            val sha = MessageDigest.getInstance("SHA-256").digest(data)
            val startMsg = SessionProtocol.encode(
                SessionProtocol.DOWNLOAD_START,
                mapOf(
                    "transfer" to id,
                    "file" to "fixture",
                    "size" to data.size.toLong(),
                    "name" to "sample.bin",
                    "sha256" to SessionProtocol.hex(sha),
                ),
            )
            val chunk = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD, id, 0L, data, data.size)

            // Reversed delivery: bulk chunk arrives BEFORE DOWNLOAD_START.
            val earlyGuest = BbsGuest(FileInbox(root, 4096L), elapsed = { 1L })
            try {
                earlyGuest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
                earlyGuest.receiveBulk(chunk)
                earlyGuest.receive(startMsg)
                assertEquals(BbsGuest.State.IN, earlyGuest.state)
                assertEquals("early chunk must complete download once start arrives", 1, earlyGuest.downloaded.size)
                assertNull("no pending download left behind", earlyGuest.downloading)
                assertEquals(0, earlyGuest.downloadsFailed.size)
            } finally {
                earlyGuest.end()
                root.resolve("sample.bin").delete()
            }

            // Overflow beyond early-chunk cap fails deterministically instead of hanging forever.
            val overflowGuest = BbsGuest(FileInbox(root, 1024 * 1024L), elapsed = { 1L })
            try {
                overflowGuest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
                val burstId = "0000000000000002"
                repeat(10) { idx ->
                    overflowGuest.receiveBulk(
                        SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD, burstId, idx.toLong(), byteArrayOf(1), 1),
                    )
                }
                overflowGuest.receive(
                    SessionProtocol.encode(
                        SessionProtocol.DOWNLOAD_START,
                        mapOf(
                            "transfer" to burstId,
                            "file" to "big",
                            "size" to 10L,
                            "name" to "big.bin",
                            "sha256" to SessionProtocol.hex(sha),
                        ),
                    ),
                )
                assertNull("overflowed early download must not hang pending", overflowGuest.downloading)
                assertEquals(listOf(burstId), overflowGuest.downloadsFailed)
            } finally {
                overflowGuest.end()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * INV-FA-19: Direct BBS upload freezes the admitted size at `upload()` and deterministically
     * aborts with an out-of-range abort frame (retained across backpressure) if the live source
     * shrinks or becomes unreadable (`-1`).
     */
    @Test fun fa19_directBbsUploadFreezesSizeAndAbortsWhenSourceDisappears() {
        val id = "0000000000000001"
        val source = MutableSizeSource(400_000L)
        val guest = BbsGuest()
        guest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
        guest.upload("area", "test.bin", source, ByteArray(32))
        guest.receive(SessionProtocol.encode(SessionProtocol.UPLOAD_READY, mapOf("upload" to id)))

        val sentFrames = ArrayList<ByteArray>()
        var allowCount = 1
        guest.pump { frame ->
            if (allowCount-- > 0) {
                sentFrames += frame
                true
            } else {
                false
            }
        }
        assertEquals(61_440L, guest.sending?.sent)
        assertEquals(400_000L, guest.sending?.size)

        // Source disappears (size becomes -1) while bulk channel momentarily pushes back, then opens.
        source.currentSize = -1L
        guest.pump { false }
        assertNull("upload must terminate locally once source disappears", guest.sending)
        assertEquals("failure must be counted immediately", 1, guest.uploadFailed)

        // Next pump delivers the retained abort frame to the host once backpressure clears.
        val deliveredAfter = ArrayList<ByteArray>()
        guest.pump { frame -> deliveredAfter += frame; true }
        assertEquals("retained abort frame must be delivered after backpressure", 1, deliveredAfter.size)
        val decodedAbort = SessionProtocol.Bulk.decode(deliveredAfter.single())
        assertNotNull(decodedAbort)
        assertEquals(SessionProtocol.Bulk.UPLOAD, decodedAbort?.kind)
        assertEquals(id, decodedAbort?.id)
        assertTrue("abort frame uses out-of-range offset", (decodedAbort?.offset ?: 0L) > 400_000L)
        guest.end()
    }

    /**
     * INV-5D-09: Repeating a direct BBS download for the identical file must never let the second request's
     * `"busy"` refusal cancel the accepted active download, whereas a transfer-matched `"gone"` refusal still
     * cancels the active download cleanly, and duplicate upload calls never clobber an already-accepted upload.
     */
    @Test fun fd09_duplicateIdenticalDownloadBusyRefusalPreservesActiveTransfer() {
        val root = Files.createTempDirectory("bbs-fd09").toFile()
        try {
            val id = "0000000000000001"
            val data = byteArrayOf(42)
            val sha = MessageDigest.getInstance("SHA-256").digest(data)
            val startMsg = SessionProtocol.encode(
                SessionProtocol.DOWNLOAD_START,
                mapOf(
                    "transfer" to id,
                    "file" to "fixture",
                    "size" to data.size.toLong(),
                    "name" to "sample.bin",
                    "sha256" to SessionProtocol.hex(sha),
                ),
            )
            val chunk = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD, id, 0L, data, data.size)

            // Identical file requested twice: busy refusal for the second request arrives after DOWNLOAD_START.
            val guest = BbsGuest(FileInbox(root, 4096L), elapsed = { 1L })
            try {
                guest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
                guest.download("fixture", 0L)
                guest.download("fixture", 0L)
                guest.receive(startMsg)
                guest.receive(SessionProtocol.encode(SessionProtocol.REFUSED, mapOf("file" to "fixture", "reason" to "busy")))
                guest.receiveBulk(chunk)
                assertEquals("active download MUST complete despite duplicate busy refusal", 1, guest.downloaded.size)
                assertNull("no pending download remains", guest.downloading)
                assertEquals(0, guest.downloadsFailed.size)
            } finally {
                guest.end()
                root.resolve("sample.bin").delete()
            }

            // Genuine transfer-matched "gone" refusal still cancels the active download.
            val goneGuest = BbsGuest(FileInbox(root, 4096L), elapsed = { 1L })
            try {
                goneGuest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
                goneGuest.receive(startMsg)
                goneGuest.receive(
                    SessionProtocol.encode(
                        SessionProtocol.REFUSED,
                        mapOf("file" to "fixture", "transfer" to id, "reason" to "gone"),
                    ),
                )
                assertNull("transfer-matched gone refusal must cancel active download", goneGuest.downloading)
            } finally {
                goneGuest.end()
            }

            // Duplicate upload() while an accepted upload (id != null) is active must not clobber active upload.
            val upGuest = BbsGuest()
            upGuest.receive(SessionProtocol.encode(SessionProtocol.WELCOME, emptyMap()))
            upGuest.upload("area-1", "first.bin", MutableSizeSource(1000L), ByteArray(32))
            upGuest.receive(SessionProtocol.encode(SessionProtocol.UPLOAD_READY, mapOf("upload" to id)))
            upGuest.upload("area-2", "second.bin", MutableSizeSource(500L), ByteArray(32))
            assertEquals("active accepted upload area must stay intact", "area-1", upGuest.sending?.area)
            assertEquals("active accepted upload size must stay intact", 1000L, upGuest.sending?.size)
            upGuest.end()
        } finally {
            root.deleteRecursively()
        }
    }
}
