/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.SectionResult
import com.goldenageretro.launcher.backup.StagedBackup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real panel preference owner, isolated files and link canaries; never personal content or device settings. */
@RunWith(AndroidJUnit4::class)
class PanelsStorage818Test {
    private val real818 = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun require818() {
        assertEquals("com.goldenageretro.launcher.proof", real818.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("panels818-mode"))
    }

    private class Files818(real818: Context) {
        val root818 = File(real818.filesDir, "panels-proof818-" + UUID.randomUUID()).apply { check(mkdir()) }
        val saved818 = File(root818, "panels-choice")
        private val private818 = File(root818, "no_backup").apply { check(mkdir()) }
        val context818 = object : ContextWrapper(real818) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root818
            override fun getNoBackupFilesDir(): File = private818
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root818, name)
                val path818 = File(name).canonicalFile
                require(File(name).isAbsolute && path818.toPath().startsWith(root818.canonicalFile.toPath()))
                require(path818.name == "database.db")
                return path818
            }
        }
    }

    private fun refused818(context818: Context) {
        val refusal818 = try { PanelChoice(context818).read(); null } catch (failure818: IOException) { failure818 }
        assertNotNull("unavailable data is never a valid empty choice", refusal818)
    }

    private fun hash818(file818: File): List<Byte> =
        MessageDigest.getInstance("SHA-256").digest(file818.readBytes()).toList()

    @Test fun aAbsentAllSelectedAndExplicitEmptyChoicesRoundTrip() {
        val fixture818 = Files818(real818)
        val store818 = PanelChoice(fixture818.context818)
        assertEquals(emptySet<LibraryPanel>(), store818.read())
        val all818 = LibraryPanel.entries.toSet()
        assertTrue(store818.save(all818))
        assertEquals(all818, PanelChoice(fixture818.context818).read())
        assertTrue(store818.save(emptySet()))
        assertTrue(fixture818.saved818.isFile)
        assertEquals("", fixture818.saved818.readText())
        assertEquals(emptySet<LibraryPanel>(), PanelChoice(fixture818.context818).read())
    }

    @Test fun bUnknownDuplicateAndMalformedSavedChoicesAreUnavailable() {
        for (raw818 in listOf("Unknown", "ClockAndBattery,Unknown", "ClockAndBattery,ClockAndBattery",
            "clockandbattery", "ClockAndBattery,")) {
            val fixture818 = Files818(real818)
            fixture818.saved818.writeText(raw818)
            val before818 = hash818(fixture818.saved818)
            refused818(fixture818.context818)
            assertEquals(before818, hash818(fixture818.saved818))
        }
    }

    @Test fun cAnExistingDirectoryIsNotAnAbsentChoice() {
        val fixture818 = Files818(real818)
        assertTrue(fixture818.saved818.mkdir())
        val canary818 = File(fixture818.saved818, "preserve818").apply { writeText("owned canary") }
        val before818 = hash818(canary818)
        refused818(fixture818.context818)
        assertEquals(before818, hash818(canary818))
    }

    @Test fun dAStagingLinkCannotOverwriteAnotherOwnedFile() {
        val fixture818 = Files818(real818)
        val canary818 = File(fixture818.root818, "preserve818").apply { writeText("owned canary") }
        val before818 = hash818(canary818)
        val next818 = File(fixture818.root818, "panels-choice.next")
        Os.symlink(canary818.absolutePath, next818.absolutePath)
        val kept818 = PanelChoice(fixture818.context818).save(setOf(LibraryPanel.ClockAndBattery))
        assertEquals("staging must never truncate the link target", before818, hash818(canary818))
        assertFalse("a pre-existing staging link is not an admitted write", kept818)
    }

    @Test fun eASavedLinkIsNeverReadAsTheOwnedChoice() {
        val fixture818 = Files818(real818)
        val canary818 = File(fixture818.root818, "preserve818").apply { writeText("ClockAndBattery") }
        val before818 = hash818(canary818)
        Os.symlink(canary818.absolutePath, fixture818.saved818.absolutePath)
        refused818(fixture818.context818)
        assertEquals(before818, hash818(canary818))
    }

    @Test fun fOversizedSavedDataDoesNotBecomeAValidDefault() {
        val fixture818 = Files818(real818)
        fixture818.saved818.writeBytes(ByteArray(65536) { 'z'.code.toByte() })
        val before818 = hash818(fixture818.saved818)
        refused818(fixture818.context818)
        assertEquals(before818, hash818(fixture818.saved818))
    }

    private fun blocked818(fixture818: Files818): File =
        File(fixture818.root818, "panels-choice.new").apply { check(mkdir()) }

    private suspend fun backup818(context818: Context): StagedBackup {
        val bytes818 = ByteArrayOutputStream().also { Backups.write(context818, it) }.toByteArray()
        val result818 = Backups.stage(bytes818.inputStream())
        assertNull(result818.second)
        return requireNotNull(result818.first)
    }

    @Test fun gARefusedSavedWriteRetainsItsOperationAndRetryKeepsIt() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        val old818 = setOf(LibraryPanel.ClockAndBattery); val wanted818 = old818 + LibraryPanel.RecentlyAdded
        assertTrue(store818.save(old818)); val before818 = hash818(fixture818.saved818)
        val block818 = blocked818(fixture818)
        val result818 = store818.attempt(wanted818) { true }
        assertFalse(result818.kept); assertTrue(result818.retained); assertFalse(result818.retired)
        val operation818 = requireNotNull(result818.operation)
        assertEquals(before818, hash818(fixture818.saved818)); assertEquals(old818, store818.read())
        assertEquals(operation818, PanelChoice(fixture818.context818).snapshot().draft)
        assertTrue(block818.delete())
        val kept818 = store818.retry(operation818) { true }
        assertTrue(kept818.kept && kept818.retired)
        assertEquals(wanted818, store818.read()); assertNull(store818.snapshot().draft)
    }

    @Test fun hOpeningOnlyInspectsTheDraftAndUseSavedDisposesIt() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        val old818 = setOf(LibraryPanel.ClockAndBattery)
        assertTrue(store818.save(old818)); val block818 = blocked818(fixture818)
        val failed818 = store818.attempt(setOf(LibraryPanel.RecentlyAdded)) { true }
        assertTrue(failed818.retained); val before818 = hash818(fixture818.saved818)
        val reopened818 = PanelChoice(fixture818.context818); val stored818 = reopened818.snapshot()
        assertEquals(before818, hash818(fixture818.saved818)); assertEquals(old818, stored818.saved)
        assertEquals(failed818.operation, stored818.draft)
        val disposed818 = reopened818.useSaved(stored818.draft, stored818.epoch)
        assertTrue(disposed818.second); assertNull(disposed818.first.draft)
        assertEquals(before818, hash818(fixture818.saved818)); assertTrue(block818.delete())
    }

    @Test fun iAnOldRetryCannotOverwriteNewerChoicesEvenAfterAba() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        val old818 = setOf(LibraryPanel.ClockAndBattery)
        assertTrue(store818.save(old818)); val epoch818 = store818.snapshot().epoch
        val block818 = blocked818(fixture818)
        val operation818 = requireNotNull(store818.attempt(setOf(LibraryPanel.RecentlyAdded)) { true }.operation)
        assertTrue(block818.delete()); val newer818 = PanelChoice(fixture818.context818)
        assertTrue(newer818.save(setOf(LibraryPanel.Achievements))); assertTrue(newer818.save(old818))
        val retry818 = store818.retry(operation818) { store818.current(epoch818) }
        assertTrue(retry818.conflict); assertEquals(old818, newer818.read()); assertNull(newer818.snapshot().draft)
    }

    @Test fun jFailedPendingAdmissionCannotChangeTheSavedChoice() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery)))
        val before818 = hash818(fixture818.saved818)
        val block818 = File(fixture818.root818, "panels-choice.pending.new").apply { check(mkdir()) }
        val result818 = store818.attempt(setOf(LibraryPanel.RecentlyAdded)) { true }
        assertFalse(result818.retained); assertFalse(result818.kept)
        assertEquals(before818, hash818(fixture818.saved818)); assertNull(store818.snapshot().draft)
        assertTrue(block818.delete())
    }

    @Test fun kUnreadablePendingIntentNeedsExplicitDisposition() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery)))
        val pending818 = File(fixture818.root818, PanelChoice.PENDING).apply { writeText("broken818") }
        val before818 = hash818(pending818)
        assertFalse(store818.save(setOf(LibraryPanel.RecentlyAdded)))
        val stored818 = store818.snapshot()
        assertTrue(stored818.unreadable); assertEquals(before818, hash818(pending818))
        assertEquals(setOf(LibraryPanel.ClockAndBattery), stored818.saved)
        assertTrue(store818.useSaved(null, stored818.epoch).second)
        assertFalse(pending818.exists()); assertTrue(store818.save(setOf(LibraryPanel.RecentlyAdded)))
    }

    @Test fun lBackupUsesOnlyCommittedChoicesAndSelectedRestoreRetiresOldIntent() = runBlocking {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        val wanted818 = setOf(LibraryPanel.ClockAndBattery)
        assertTrue(store818.save(wanted818)); val incoming818 = backup818(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.RecentlyAdded)))
        val oldEpoch818 = store818.snapshot().epoch; val block818 = blocked818(fixture818)
        val operation818 = requireNotNull(store818.attempt(setOf(LibraryPanel.Achievements)) { true }.operation)
        val current818 = backup818(fixture818.context818)
        val settings818 = JSONObject(String(current818.sections.getValue(BackupSection.SETTINGS), Charsets.UTF_8))
        assertEquals("RecentlyAdded", settings818.getString(PanelChoice.SAVED))
        assertFalse(settings818.has(PanelChoice.PENDING)); assertEquals(operation818, store818.snapshot().draft)
        assertTrue(block818.delete())
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)),
            Backups.restore(fixture818.context818, incoming818, setOf(BackupSection.SETTINGS)))
        assertEquals(wanted818, store818.read()); assertNull(store818.snapshot().draft)
        assertTrue(store818.retry(operation818) { store818.current(oldEpoch818) }.conflict)
    }

    @Test fun mOldDispositionCannotDeleteAnotherPendingOperation() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery))); val block818 = blocked818(fixture818)
        val first818 = requireNotNull(store818.attempt(setOf(LibraryPanel.RecentlyAdded)) { true }.operation)
        val second818 = requireNotNull(store818.attempt(setOf(LibraryPanel.Achievements)) { true }.operation)
        assertTrue(first818.id != second818.id)
        val current818 = store818.snapshot()
        val refused818 = store818.useSaved(first818, current818.epoch)
        assertFalse(refused818.second); assertEquals(second818, refused818.first.draft)
        assertTrue(store818.useSaved(second818, current818.epoch).second); assertTrue(block818.delete())
    }

    @Test fun nAnInvalidRecoveryFileCannotReplaceTheValidSavedFile() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery)))
        val before818 = hash818(fixture818.saved818)
        val backup818 = File(fixture818.root818, "panels-choice.bak").apply { writeText("Unknown") }
        val backupBefore818 = hash818(backup818)
        refused818(fixture818.context818)
        assertEquals(before818, hash818(fixture818.saved818)); assertEquals(backupBefore818, hash818(backup818))
    }

    @Test fun oFailedDispositionPreservesThePendingOperationAndSavedChoice() {
        val fixture818 = Files818(real818); val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery))); val block818 = blocked818(fixture818)
        val operation818 = requireNotNull(store818.attempt(setOf(LibraryPanel.RecentlyAdded)) { true }.operation)
        val pending818 = File(fixture818.root818, PanelChoice.PENDING); val before818 = hash818(pending818)
        val obstruct818 = File(fixture818.root818, "panels-choice.pending.new").apply { check(mkdir()) }
        val stored818 = store818.snapshot(); val result818 = store818.useSaved(operation818, stored818.epoch)
        assertFalse(result818.second); assertEquals(operation818, result818.first.draft)
        assertEquals(before818, hash818(pending818)); assertEquals(stored818.saved, result818.first.saved)
        assertTrue(obstruct818.delete()); assertTrue(block818.delete())
        assertTrue(store818.retry(operation818) { true }.retired)
    }
}
