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
import android.content.ContextWrapper
import android.system.Os
import java.nio.file.Files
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
class CaptureAuthority783Test {
    private lateinit var app783: Context
    private lateinit var sandbox783: File
    private val tracked783 = mutableListOf<File>()
    private val links783 = mutableListOf<File>()
    private val owners783 = mutableListOf<Pair<File, CaptureMediaOwner>>()

    @Before fun admitRecovery783() {
        assumeTrue("explicit root authority operator783",
            InstrumentationRegistry.getArguments().getString("capture783-mode") == "operator")
        val actual783 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", actual783.packageName)
        CaptureRecovery.dismiss(actual783)
        sandbox783 = File(actual783.noBackupFilesDir, "authority783-" + java.util.UUID.randomUUID())
        assertTrue(sandbox783.mkdir())
        app783 = object : ContextWrapper(actual783) {
            override fun getNoBackupFilesDir(): File = sandbox783
            override fun getApplicationContext(): Context = this
        }
        Capture.set(CaptureState.Idle)
    }

    @After fun removeOwnedRecovery783() {
        if (!::app783.isInitialized) return
        val root783 = CaptureRecoveryFiles.root(app783)
        if (root783.exists() && !Files.isSymbolicLink(root783.toPath())) Os.chmod(root783.path, 448)
        links783.forEach { if (Files.isSymbolicLink(it.toPath())) assertTrue(it.delete()) }
        tracked783.asReversed().forEach { if (it.exists()) assertTrue(it.delete()) }
        for ((session783, owner783) in owners783) {
            val columns783 = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME,
                MediaStore.Video.Media.GENERATION_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
            val args783 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            app783.contentResolver.query(owner783.uri, columns783, args783, null)?.use {
                if (it.moveToFirst()) {
                    assertEquals(app783.packageName, it.getString(0))
                    assertEquals(owner783.generation, it.getLong(1))
                    assertEquals("Movies/Goldenage/", it.getString(2))
                    assertFalse(it.moveToNext())
                    assertEquals(1, app783.contentResolver.delete(owner783.uri, null, null))
                }
            }
            if (session783.exists()) CaptureRecoveryFiles.retire(app783, session783)
        }
        if (root783.isDirectory) CaptureRecovery.dismiss(app783)
        Capture.set(CaptureState.Idle)
        if (root783.exists()) assertTrue(root783.delete())
        assertTrue(sandbox783.delete())
        File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "capture-native783").writeText(CaptureCodec779.summary())
    }

    private fun empty783(): Pair<File, CaptureMediaOwner> {
        val session783 = CaptureRecoveryFiles.createSession(app783)
        val owner783 = CaptureMediaOwner.create(app783, session783)
        return (session783 to owner783).also { owners783.add(it) }
    }

    private fun encoded783(): Pair<File, CaptureMediaOwner> {
        val result783 = empty783()
        val video783 = CaptureCodec779.video()
        CaptureJournal(File(result783.first, "journal"), result783.second.uri.toString(),
            listOf(video783.format)).use { writer783 ->
            video783.packets.forEach { packet783 ->
                writer783.append(0, ByteBuffer.wrap(packet783.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet783.bytes.size, packet783.pts, packet783.flags)
                })
            }
            writer783.commit()
        }
        return result783
    }

    private fun digest783(file783: File): List<Byte> = MessageDigest.getInstance("SHA-256")
        .digest(file783.readBytes()).toList()

    private fun file783(parent783: File, name783: String, bytes783: ByteArray): File =
        File(parent783, name783).also { it.writeBytes(bytes783); tracked783.add(it) }

    private fun link783(): Pair<File, List<ByteArray>> {
        val neighbor783 = File(sandbox783, "neighbor783").also { assertTrue(it.mkdir()); tracked783.add(it) }
        CaptureRecoveryFiles.write(File(neighbor783, "notice")) {
            it.writeInt(0x47434e32); it.writeInt(0); it.writeLong(0)
        }
        tracked783.add(File(neighbor783, "notice"))
        val next783 = file783(neighbor783, "notice.new", byteArrayOf(9, 8, 7, 6))
        val bytes783 = listOf(File(neighbor783, "notice").readBytes(), next783.readBytes())
        val root783 = CaptureRecoveryFiles.root(app783)
        Os.symlink(neighbor783.path, root783.path); links783.add(root783)
        return neighbor783 to bytes783
    }

    private fun preserved783(pair783: Pair<File, List<ByteArray>>) {
        assertTrue("authority sidecar must survive783", File(pair783.first, "notice.new").isFile)
        assertArrayEquals("authority sidecar preserved783", pair783.second[1], File(pair783.first, "notice.new").readBytes())
        assertArrayEquals(pair783.second[0], File(pair783.first, "notice").readBytes())
        assertFalse(Capture.busy)
    }

    @Test fun linkedRootRecoveryNeverMutatesNeighbor() {
        val pair783 = link783()
        CaptureRecovery.recover(app783) { }
        preserved783(pair783)
        assertFalse(checkNotNull(CaptureRecovery.notice.value).recovered)
    }

    @Test fun linkedRootReadNeverMutatesNeighbor() {
        val pair783 = link783()
        assertTrue(runCatching { CaptureRecovery.noticeFromDisk(app783) }.isFailure)
        preserved783(pair783)
    }

    @Test fun linkedRootRememberNeverMutatesNeighbor() {
        val pair783 = link783()
        assertTrue(runCatching { CaptureRecovery.remember(app783, false) }.isFailure)
        preserved783(pair783)
    }

    @Test fun linkedRootDismissNeverMutatesNeighbor() {
        val pair783 = link783()
        CaptureRecovery.recover(app783) { }
        runCatching { CaptureRecovery.dismiss(app783) }.getOrThrow()
        preserved783(pair783)
        assertFalse(checkNotNull(CaptureRecovery.notice.value).recovered)
    }

    @Test fun danglingRootNeverCreatesNeighbor() {
        val absent783 = File(sandbox783, "absent783")
        val root783 = CaptureRecoveryFiles.root(app783)
        Os.symlink(absent783.path, root783.path); links783.add(root783)
        CaptureRecovery.recover(app783) { }
        assertFalse(absent783.exists())
        assertTrue(Files.isSymbolicLink(root783.toPath()))
        assertFalse(checkNotNull(CaptureRecovery.notice.value).recovered)
    }

    @Test fun plainRootPreservesOriginalBytes() {
        val root783 = file783(sandbox783, "capture-recovery", byteArrayOf(1, 3, 5))
        CaptureRecovery.recover(app783) { }
        assertArrayEquals(byteArrayOf(1, 3, 5), root783.readBytes())
        assertFalse(checkNotNull(CaptureRecovery.notice.value).recovered)
    }

    private fun protect783(obstruct783: (File) -> () -> Unit) {
        val pair783 = encoded783()
        val samples783 = File(pair783.first, "journal/samples")
        val before783 = digest783(samples783)
        val target783 = CaptureMediaOwner.fingerprint(app783, pair783.second.uri) { }
        val undo783 = obstruct783(CaptureRecoveryFiles.root(app783))
        try {
            runCatching { CaptureRecovery.recover(app783) { } }
            assertFalse(checkNotNull(CaptureRecovery.notice.value).recovered)
            assertFalse(Capture.busy)
        } finally { undo783() }
        assertEquals(before783, digest783(samples783))
        assertEquals(target783, CaptureMediaOwner.fingerprint(app783, pair783.second.uri) { })
        assertTrue(pair783.second.inspect(app783).pending)
        CaptureRecovery.recover(app783) { }
        assertFalse(pair783.first.exists())
        assertEquals(CaptureCodec779.video().packets.size, CaptureCodec779.decodeVideo(app783, pair783.second.uri))
        assertTrue(checkNotNull(CaptureRecovery.noticeFromDisk(app783)).recovered)
    }

    @Test fun invalidSessionEntryPreservesEncodedNeighborAndRetries() = protect783 { root783 ->
        val bad783 = file783(root783, "session-00000000-0000-0000-0000-000000000000", byteArrayOf(4, 3, 2))
        return@protect783 { check(bad783.delete()) }
    }

    @Test fun unreadableEnumerationPreservesEncodedNeighborAndRetries() = protect783 { root783 ->
        Os.chmod(root783.path, 0)
        return@protect783 { Os.chmod(root783.path, 448) }
    }

    @Test fun blockedNoticePreservesEncodedNeighborAndRetries() = protect783 { root783 ->
        val notice783 = File(root783, "notice").also { assertTrue(it.mkdir()); tracked783.add(it) }
        val marker783 = file783(notice783, "keep783", byteArrayOf(2, 7, 1))
        return@protect783 { check(marker783.delete()); check(notice783.delete()) }
    }
}
