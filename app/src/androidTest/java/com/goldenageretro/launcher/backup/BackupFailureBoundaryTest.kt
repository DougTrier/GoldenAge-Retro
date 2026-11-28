/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** INV-37/48/569: explicit isolated proof package only, no shared-storage filling or original application writes. */
@RunWith(AndroidJUnit4::class)
class BackupFailureBoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun operatorProof() {
        org.junit.Assume.assumeTrue("operator-controlled isolated proof only",
            InstrumentationRegistry.getArguments().getString("backup729-mode") == "operator")
        check(context.packageName == "com.goldenageretro.launcher.proof")
    }
    private val choice get() = File(context.filesDir, "panels-choice")
    private val recovery get() = Backups.recoveryFile(context)
    private fun staged() = runBlocking {
        choice.writeText("ClockAndBattery")
        val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        choice.writeText("RecentlyAdded")
        Backups.stage(ByteArrayInputStream(bytes)).first!!
    }
    private fun validRecovery() = runBlocking {
        val stream = AtomicFile(recovery).startWrite()
        Backups.write(context, stream)
        AtomicFile(recovery).finishWrite(stream)
        recovery.readBytes()
    }
    private fun marker(value: String) { File(context.filesDir, "backup729-marker").writeText(value) }
    private class Backup729StorageFault(val context: Context) : AutoCloseable {
        val thread = HandlerThread("backup729-proxy").apply { start() }
        var writes = 0
        val fd = context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_WRITE, object : ProxyFileDescriptorCallback() {
                override fun onGetSize() = 0L
                override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
                    writes++
                    throw ErrnoException("backup729-capacity", OsConstants.ENOSPC)
                }
                override fun onFsync() {}
                override fun onRelease() {}
            }, Handler(thread.looper))
        override fun close() { fd.close(); thread.quitSafely() }
    }
    private fun newPath(target: File): File {
        val probe = File(context.filesDir, "backup729-layout")
        probe.writeText("old")
        val atomic = AtomicFile(probe)
        val stream = atomic.startWrite()
        val newer = File(probe.path + ".new").exists()
        atomic.failWrite(stream)
        probe.delete(); File(probe.path + ".bak").delete()
        check(newer) { "platform uses another AtomicFile layout; do not guess injection target" }
        return File(target.path + ".new")
    }
    @Test fun proxyReallyReturnsEnospc() = runBlocking {
        operatorProof()
        Backup729StorageFault(context).use { fault ->
            val error = try {
                val duplicate = ParcelFileDescriptor.dup(fault.fd.fileDescriptor)
                ParcelFileDescriptor.AutoCloseOutputStream(duplicate).use { Backups.write(context, it) }; null
            } catch (e: IOException) { e }
            assertNotNull(error)
            assertTrue(error.toString(), error.toString().contains("ENOSPC"))
            assertTrue(fault.writes > 0)
            marker("PASS_REAL_ENOSPC_BACKUP_WRITER")
        }
    }
    @Test fun exportEnospcDeletesOnlyPendingOutputAndNeverPublishes() = runBlocking {
        operatorProof()
        Backup729StorageFault(context).use { fault ->
            val own = android.net.Uri.parse("content://media/external/downloads/729")
            val inserted = mutableListOf<android.content.ContentValues>()
            val deleted = mutableListOf<android.net.Uri>()
            var publishes = 0
            val provider = object : android.content.ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: android.net.Uri) = "application/zip"
                override fun query(uri: android.net.Uri, projection: Array<out String>?, selection: String?,
                    selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
                override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri {
                    inserted.add(android.content.ContentValues(values)); return own
                }
                override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?,
                    selectionArgs: Array<out String>?): Int {
                    check(uri == own)
                    if (values?.containsKey(android.provider.MediaStore.Downloads.IS_PENDING) == true) publishes++
                    return 1
                }
                override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                    deleted.add(uri); return 1
                }
                override fun openFile(uri: android.net.Uri, mode: String): ParcelFileDescriptor {
                    check(uri == own); return ParcelFileDescriptor.dup(fault.fd.fileDescriptor)
                }
            }
            provider.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "media" })
            val resolver = android.content.ContentResolver.wrap(provider)
            val wrapped = object : android.content.ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getContentResolver() = resolver
            }
            assertNull(Backups.export(wrapped))
            assertEquals(1, inserted.size)
            assertEquals(1, inserted.single().getAsInteger(android.provider.MediaStore.Downloads.IS_PENDING))
            assertEquals(0, publishes); assertEquals(listOf(own), deleted)
            assertTrue(fault.writes > 0)
            marker("PASS_EXPORT_ENOSPC_DELETE_OWN_PENDING_NO_PUBLICATION")
        }
    }
    @Test fun recoveryCreateFailureRefusesBeforeSettingsAndPreservesOldRecovery() = runBlocking {
        operatorProof()
        val staged = staged(); val old = validRecovery(); val target = newPath(recovery)
        check(target.mkdir()); val sentinel = File(target, "owned729").apply { writeText("729") }
        try {
            assertNull(Backups.restore(context, staged, setOf(BackupSection.SETTINGS)))
            assertEquals("RecentlyAdded", choice.readText()); assertArrayEquals(old, recovery.readBytes())
            assertEquals("729", sentinel.readText())
            marker("PASS_RECOVERY_CREATE_FAILURE_OLD_INTACT")
        } finally { sentinel.delete(); target.delete() }
    }
    @Test fun settingsCreateFailureReportsFailureAndKeepsRecoveryAndOldChoice() = runBlocking {
        operatorProof()
        val staged = staged(); val target = newPath(choice)
        check(target.mkdir()); val sentinel = File(target, "owned729").apply { writeText("729") }
        try {
            val result = Backups.restore(context, staged, setOf(BackupSection.SETTINGS))!!.single()
            assertEquals(0, result.applied); assertEquals(1, result.failed)
            assertEquals("RecentlyAdded", choice.readText())
            val recovered = Backups.stage(ByteArrayInputStream(recovery.readBytes()))
            assertNull(recovered.second)
            assertEquals("RecentlyAdded", org.json.JSONObject(String(recovered.first!!.sections[BackupSection.SETTINGS]!!)).getString("panels-choice"))
            assertEquals("729", sentinel.readText())
            marker("PASS_SETTINGS_CREATE_FAILURE_OLD_AND_RECOVERY_INTACT")
        } finally { sentinel.delete(); target.delete() }
    }
    @Test fun crashDuringRecoveryWrite() = runBlocking {
        operatorProof()
        val random = java.util.Random(729)
        // A source the backup can carry (Codex release re-audit 16, finding 16-03: one staging would refuse, a file
        // past the 1 MiB restore writes included, now fails the backup before any byte), made large by a comment of
        // random text before its definition; no '*', so the comment never ends early.
        val text = CharArray(900_000) { (32 + random.nextInt(94)).toChar().let { if (it == '*') '+' else it } }
            .concatToString()
        val definition = "/* $text */ {\"endpoint\":{\"version\":1,\"origin\":\"https://en.wikipedia.org\"," +
            "\"mediaOrigins\":[\"https://upload.wikimedia.org\"],\"lookup\":{\"path\":\"/w/rest.php/v1/search/page\"," +
            "\"query\":{\"q\":\"{title}\",\"limit\":\"1\"}},\"maxPages\":1,\"timeoutSeconds\":15," +
            "\"maxResponseBytes\":65536,\"maxMediaBytes\":1048576,\"imageRoles\":[\"box\"]}," +
            "\"response\":{\"results\":\"pages\",\"title\":\"title\",\"images\":{\"box\":\"thumbnail.url\"}}}"
        File(context.filesDir, "custom-provider.json").writeText(org.json.JSONObject().put("name", "Owned729")
            .put("keyHeader", "").put("definition", definition).toString())
        val staged = staged(); val old = validRecovery(); val pending = newPath(recovery)
        File(context.filesDir, "backup729-old-recovery.sha").writeText(Backups.sha256(old))
        Thread {
            val end = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < end) {
                val size = pending.length()
                if (size > 0) {
                    marker("RECOVERY_PARTIAL:" + size)
                    android.os.Process.sendSignal(android.os.Process.myPid(), OsConstants.SIGSTOP)
                    return@Thread
                }
            }
            marker("ERROR_NO_PARTIAL_BOUNDARY")
        }.start()
        Backups.restore(context, staged, setOf(BackupSection.SETTINGS))
        fail("host must stop the isolated proof process at partial recovery write")
    }
    @Test fun crashAfterRecoveryBeforeSettingWrite() = runBlocking {
        operatorProof()
        File(context.filesDir, "custom-provider.json").delete()
        val staged = staged(); recovery.delete(); val pending = newPath(choice)
        Os.mkfifo(pending.path, 384)
        marker("ARMED_SETTINGS_FIFO")
        Backups.restore(context, staged, setOf(BackupSection.SETTINGS))
        fail("host must stop the isolated proof process at settings open")
    }
    @Test fun crashAfterSettingsCommit() = runBlocking {
        operatorProof()
        val result = Backups.restore(context, staged(), setOf(BackupSection.SETTINGS))!!.single()
        assertEquals(1, result.applied); assertEquals(0, result.failed)
        marker("COMMITTED_SETTINGS")
        check(CountDownLatch(1).await(30, java.util.concurrent.TimeUnit.SECONDS)) { "host crash deadline expired" }
    }
}
