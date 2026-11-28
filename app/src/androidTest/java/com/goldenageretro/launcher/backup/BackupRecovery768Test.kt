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
import android.content.ContextWrapper
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit headless proof roots only; real ZIP/AtomicFile boundaries, no original store or shared-storage writes. */
@RunWith(AndroidJUnit4::class)
class BackupRecovery768Test {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun explicit768OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup768-mode"))
    }
    private class Fixture768(real: Context) {
        val root = File(real.filesDir, "backup-recovery-proof768-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val noBackup = File(root, "no_backup").apply { check(mkdir()) }
        val context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getNoBackupFilesDir(): File = noBackup
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root, name)
                val candidate = File(name).canonicalFile
                require(File(name).isAbsolute && candidate.toPath().startsWith(root.canonicalFile.toPath()))
                require(candidate.name == "database.db")
                return candidate
            }
        }
        fun choice768(panel: LibraryPanel) { assertTrue(PanelChoice(context).save(setOf(panel))) }
        fun current768() = PanelChoice(context).read()
        suspend fun staged768(): StagedBackup {
            val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
            val (staged768, refusal) = Backups.stage(bytes.inputStream())
            assertNull(refusal)
            return staged768!!
        }
        fun blockedRecovery768(): File {
            val base = Backups.recoveryFile(context)
            assertFalse(base.exists())
            assertTrue(base.mkdir())
            File(base, "keep768").writeText("owned publication refusal witness768")
            return base
        }
        suspend fun restored768(staged768: StagedBackup) = Backups.restore(context, staged768, setOf(BackupSection.SETTINGS))
        suspend fun verifyRecovery768(panel: String) {
            val recovery = Backups.recoveryFile(context)
            assertTrue(recovery.isFile)
            val (staged768, refusal) = recovery.inputStream().use { Backups.stage(it) }
            assertNull(refusal)
            val settings = JSONObject(String(staged768!!.sections.getValue(BackupSection.SETTINGS), Charsets.UTF_8))
            assertEquals(panel, settings.getString("panels-choice"))
        }
    }
    private class Borrowed768 : ByteArrayOutputStream() {
        var closed = false
        override fun close() { closed = true; super.close() }
    }
    @Test fun completedZipLeavesBorrowedOutputOpen() = runBlocking<Unit> {
        val f = Fixture768(real)
        val output = Borrowed768()
        Backups.write(f.context, output)
        assertTrue(output.size() > 0)
        assertNull(Backups.stage(output.toByteArray().inputStream()).second)
        assertFalse("ZIP must not close caller-owned output768", output.closed)
        output.close()
        assertTrue(output.closed)
    }
    @Test fun failedZipLeavesBorrowedOutputOpen() = runBlocking<Unit> {
        val f = Fixture768(real)
        var closed = false
        val expected = IOException("owned write refusal768")
        val output = object : OutputStream() {
            override fun write(value: Int) { throw expected }
            override fun write(bytes: ByteArray, offset: Int, length: Int) { throw expected }
            override fun close() { closed = true }
        }
        val failure = try { Backups.write(f.context, output); null } catch (e: IOException) { e }
        assertSame(expected, failure)
        assertFalse("failed ZIP retains borrowed owner768", closed)
    }
    @Test fun atomicDescriptorRemainsValidUntilItsOwnerSyncsAndFinishes() = runBlocking<Unit> {
        val f = Fixture768(real)
        val target = AtomicFile(File(f.root, "own-atomic768.zip"))
        val stream = target.startWrite()
        try {
            Backups.write(f.context, stream)
            assertTrue("AtomicFile descriptor is still open768", stream.fd.valid())
            stream.fd.sync()
            target.finishWrite(stream)
            assertFalse(stream.fd.valid())
            assertNull(target.openRead().use { Backups.stage(it) }.second)
        } catch (failure: Throwable) { target.failWrite(stream); throw failure }
    }
    @Test fun finalRecoveryRenameRefusalNeverChangesSelectedSettings() = runBlocking<Unit> {
        val f = Fixture768(real)
        f.choice768(LibraryPanel.RecentlyAdded)
        val input = f.staged768()
        f.choice768(LibraryPanel.ClockAndBattery)
        val gate = f.blockedRecovery768()
        val outcome = f.restored768(input)
        assertNull("unpublished recovery must refuse restore768", outcome)
        assertEquals(setOf(LibraryPanel.ClockAndBattery), f.current768())
        assertTrue(gate.isDirectory)
        assertEquals("owned publication refusal witness768", File(gate, "keep768").readText())
        assertFalse(File(gate.path + ".new").exists())
    }
    @Test fun verifiedRecoveryPrecedesSuccessfulSelectedMutation() = runBlocking<Unit> {
        val f = Fixture768(real)
        f.choice768(LibraryPanel.RecentlyAdded)
        val input = f.staged768()
        f.choice768(LibraryPanel.ClockAndBattery)
        val results = f.restored768(input)
        assertNotNull(results)
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)), results)
        assertEquals(setOf(LibraryPanel.RecentlyAdded), f.current768())
        f.verifyRecovery768("ClockAndBattery")
    }
    @Test fun laterRetryAfterOwnedPublicationRefusalUsesCurrentRecovery() = runBlocking<Unit> {
        val f = Fixture768(real)
        f.choice768(LibraryPanel.RecentlyAdded)
        val input = f.staged768()
        f.choice768(LibraryPanel.ClockAndBattery)
        val gate = f.blockedRecovery768()
        assertNull(f.restored768(input))
        assertEquals(setOf(LibraryPanel.ClockAndBattery), f.current768())
        assertTrue(File(gate, "keep768").delete())
        assertTrue(gate.delete())
        assertNotNull(f.restored768(input))
        assertEquals(setOf(LibraryPanel.RecentlyAdded), f.current768())
        f.verifyRecovery768("ClockAndBattery")
    }
    @Test fun actualClosedDescriptorSyncRefusalPreservesPreviousRecovery() = runBlocking<Unit> {
        val f = Fixture768(real)
        val target768 = File(f.root, "sync-refusal768.zip")
        val previous768 = ByteArrayOutputStream().also { Backups.write(f.context, it) }.toByteArray()
        target768.writeBytes(previous768)
        assertFalse(BackupRecoveryFile.write(target768) { output768 ->
            output768.write(byteArrayOf(1, 2, 3))
            output768.close() // Deliberately broken capture: actual descriptor sync must refuse, not just log.
        })
        assertArrayEquals(previous768, target768.readBytes())
        assertFalse(File(target768.path + ".new").exists())
    }
    @Test fun captureIoFailurePreservesPreviousRecovery() = runBlocking<Unit> {
        val f = Fixture768(real)
        val target768 = File(f.root, "capture-failure768.zip")
        val previous768 = ByteArrayOutputStream().also { Backups.write(f.context, it) }.toByteArray()
        target768.writeBytes(previous768)
        assertFalse(BackupRecoveryFile.write(target768) { output768 ->
            output768.write(byteArrayOf(4, 5, 6))
            throw IOException("owned capture refusal768")
        })
        assertArrayEquals(previous768, target768.readBytes())
        assertFalse(File(target768.path + ".new").exists())
    }
    @Test fun captureCancellationPropagatesAndPreservesPreviousRecovery() = runBlocking<Unit> {
        val f = Fixture768(real)
        val target768 = File(f.root, "capture-cancel768.zip")
        val previous768 = ByteArrayOutputStream().also { Backups.write(f.context, it) }.toByteArray()
        target768.writeBytes(previous768)
        val expected768 = CancellationException("owned capture cancellation768")
        val failure768 = try {
            BackupRecoveryFile.write(target768) { output768 ->
                output768.write(byteArrayOf(7, 8, 9)); throw expected768
            }
            null
        } catch (cancelled768: CancellationException) { cancelled768 }
        assertSame(expected768, failure768)
        assertArrayEquals(previous768, target768.readBytes())
        assertFalse(File(target768.path + ".new").exists())
    }
    @Test fun newerRecoveryReplacesPreviouslyVerifiedArchive() = runBlocking<Unit> {
        val f = Fixture768(real)
        f.choice768(LibraryPanel.RecentlyAdded)
        val recent768 = f.staged768()
        f.choice768(LibraryPanel.ClockAndBattery)
        val clock768 = f.staged768()
        assertNotNull(f.restored768(recent768))
        f.verifyRecovery768("ClockAndBattery")
        val first768 = Backups.recoveryFile(f.context).readBytes()
        assertNotNull(f.restored768(clock768))
        f.verifyRecovery768("RecentlyAdded")
        assertEquals(setOf(LibraryPanel.ClockAndBattery), f.current768())
        assertFalse(first768.contentEquals(Backups.recoveryFile(f.context).readBytes()))
    }
}
