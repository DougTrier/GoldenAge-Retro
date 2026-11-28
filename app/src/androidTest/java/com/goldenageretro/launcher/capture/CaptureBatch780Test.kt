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
class CaptureBatch780Test {
    private lateinit var app780: Context
    private val owners780 = mutableListOf<Pair<File, CaptureMediaOwner>>()

    @Before fun admitRecovery780() {
        assumeTrue("explicit independent recovery operator780",
            InstrumentationRegistry.getArguments().getString("capture780-mode") == "operator")
        app780 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app780.packageName)
        val root780 = CaptureRecoveryFiles.root(app780)
        if (!root780.exists()) assertTrue(root780.mkdir())
        assertTrue(CaptureRecoveryFiles.sessions(app780).isEmpty())
        Capture.set(CaptureState.Idle)
    }

    @After fun removeOwnedRecovery780() {
        if (!::app780.isInitialized) return
        for ((session780, owner780) in owners780) {
            val columns780 = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME,
                MediaStore.Video.Media.GENERATION_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
            val args780 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            app780.contentResolver.query(owner780.uri, columns780, args780, null)?.use {
                if (it.moveToFirst()) {
                    assertEquals(app780.packageName, it.getString(0))
                    assertEquals(owner780.generation, it.getLong(1))
                    assertEquals("Movies/Goldenage/", it.getString(2))
                    assertFalse(it.moveToNext())
                    assertEquals(1, app780.contentResolver.delete(owner780.uri, null, null))
                }
            }
            if (session780.exists()) CaptureRecoveryFiles.retire(app780, session780)
        }
        CaptureRecovery.dismiss(app780)
        Capture.set(CaptureState.Idle)
        assertTrue(CaptureRecoveryFiles.sessions(app780).isEmpty())
        File(app780.noBackupFilesDir, "capture-native780").writeText(CaptureCodec779.summary())
    }

    private fun empty780(): Pair<File, CaptureMediaOwner> {
        val session780 = CaptureRecoveryFiles.createSession(app780)
        val owner780 = CaptureMediaOwner.create(app780, session780)
        return (session780 to owner780).also { owners780.add(it) }
    }

    private fun encoded780(): Pair<File, CaptureMediaOwner> {
        val result780 = empty780()
        val video780 = CaptureCodec779.video()
        CaptureJournal(File(result780.first, "journal"), result780.second.uri.toString(),
            listOf(video780.format)).use { writer780 ->
            video780.packets.forEach { packet780 ->
                writer780.append(0, ByteBuffer.wrap(packet780.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet780.bytes.size, packet780.pts, packet780.flags)
                })
            }
            writer780.commit()
        }
        return result780
    }

    private fun digest780(file780: File): List<Byte> = MessageDigest.getInstance("SHA-256")
        .digest(file780.readBytes()).toList()

    private fun pair780(): List<Pair<File, CaptureMediaOwner>> = listOf(encoded780(), encoded780())
        .sortedBy { it.first.name }

    private fun corrupt780(session780: File) {
        val file780 = File(session780, "journal/committed")
        val bytes780 = file780.readBytes()
        bytes780[bytes780.lastIndex] = (bytes780.last().toInt() xor 1).toByte()
        file780.writeBytes(bytes780)
    }

    private fun mixed780(first780: Boolean, retry780: Boolean = false) {
        val pairs780 = pair780()
        val bad780 = pairs780[if (first780) 0 else 1]
        val good780 = pairs780[if (first780) 1 else 0]
        corrupt780(bad780.first)
        val data780 = digest780(File(bad780.first, "journal/samples"))
        val receipt780 = digest780(File(bad780.first, "journal/committed"))
        val target780 = CaptureMediaOwner.fingerprint(app780, bad780.second.uri) { }
        var masked780 = false
        CaptureRecovery.recover(app780) {
            if (first780 && CaptureRecovery.noticeFromDisk(app780)?.recovered == true) masked780 = true
        }
        assertFalse("later publication must not mask an earlier failure780", masked780)
        assertFalse("recoverable neighbor must publish780", good780.second.inspect(app780).pending)
        assertFalse(good780.first.exists())
        assertEquals(CaptureCodec779.video().packets.size, CaptureCodec779.decodeVideo(app780, good780.second.uri))
        val published780 = CaptureMediaOwner.fingerprint(app780, good780.second.uri) { }
        if (retry780) CaptureRecovery.recover(app780) { }
        assertEquals(published780, CaptureMediaOwner.fingerprint(app780, good780.second.uri) { })
        assertEquals(data780, digest780(File(bad780.first, "journal/samples")))
        assertEquals(receipt780, digest780(File(bad780.first, "journal/committed")))
        assertEquals(target780, CaptureMediaOwner.fingerprint(app780, bad780.second.uri) { })
        assertTrue(bad780.second.inspect(app780).pending)
        assertEquals(listOf(bad780.first), CaptureRecoveryFiles.sessions(app780))
        assertEquals(CaptureState.Ended(CaptureEnd.StorageFailed, null), Capture.now.value)
        assertFalse(checkNotNull(CaptureRecovery.noticeFromDisk(app780)).recovered)
        assertFalse(Capture.busy)
    }

    @Test fun corruptFirstDoesNotBlockLater() = mixed780(true)

    @Test fun corruptLastKeepsFailureNotice() = mixed780(false)

    @Test fun retryPreservesPublishedNeighbor() = mixed780(true, true)

    @Test fun allValidSessionsRecover() {
        val pairs780 = pair780()
        CaptureRecovery.recover(app780) { }
        for ((session780, owner780) in pairs780) {
            assertFalse(session780.exists())
            assertFalse(owner780.inspect(app780).pending)
            assertEquals(CaptureCodec779.video().packets.size, CaptureCodec779.decodeVideo(app780, owner780.uri))
        }
        assertEquals(CaptureState.Ended(CaptureEnd.Recovered, pairs780.last().second.uri), Capture.now.value)
        assertTrue(checkNotNull(CaptureRecovery.noticeFromDisk(app780)).recovered)
        assertFalse(Capture.busy)
    }

    @Test fun cancellationAfterFailureStopsBeforeLaterSession() {
        val pairs780 = pair780()
        corrupt780(pairs780.first().first)
        val before780 = pairs780.map { digest780(File(it.first, "journal/samples")) }
        var checked780 = 0
        var cancelled780 = false
        try {
            CaptureRecovery.recover(app780) {
                checked780++
                if (checked780 == 2) throw CancellationException("owned foreground cancellation780")
            }
        } catch (_: CancellationException) { cancelled780 = true }
        assertTrue("cancellation must reach later independent session780", cancelled780)
        assertEquals(before780, pairs780.map { digest780(File(it.first, "journal/samples")) })
        assertTrue(pairs780.all { it.second.inspect(app780).pending })
        assertEquals(2, CaptureRecoveryFiles.sessions(app780).size)
        assertFalse(Capture.busy)
        assertFalse(checkNotNull(CaptureRecovery.noticeFromDisk(app780)).recovered)
    }
}
