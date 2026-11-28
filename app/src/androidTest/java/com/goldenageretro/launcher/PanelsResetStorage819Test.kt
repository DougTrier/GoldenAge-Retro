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
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Public owner, owned on-disk interruptions and preservation canaries, never original app files. */
@RunWith(AndroidJUnit4::class)
class PanelsResetStorage819Test {
    private val realReset819 = InstrumentationRegistry.getInstrumentation().targetContext

    private class ResetFiles819(real: Context) {
        val root = File(real.filesDir, "panels-reset819-" + UUID.randomUUID()).apply { check(mkdir()) }
        val context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        val store = PanelChoice(context)
        fun badSaved() { File(root, PanelChoice.SAVED).writeText("Unknown") }
        fun marker() = File(root, "panels-choice.recovery").apply { check(mkdir()) }
        fun archive() = root.listFiles()!!.single { it.name.startsWith("panels-preserved-") }
    }

    @Before fun requireReset819() {
        assertEquals("com.goldenageretro.launcher.proof", realReset819.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("panels819-mode"))
    }

    private fun unavailableReset819(store: PanelChoice) {
        assertTrue(store.snapshot().unreadable)
        assertEquals(null, store.snapshot().saved)
        val error = try { store.backupValue(); null } catch (failure: IOException) { failure }
        assertNotNull(error)
        assertFalse(store.save(setOf(LibraryPanel.RecentlyAdded)))
    }

    @Test fun aResetPreservesEveryFixedEntryAndUnrelatedContent() {
        val f = ResetFiles819(realReset819)
        val names = listOf(PanelChoice.SAVED, PanelChoice.PENDING).flatMap { n ->
            listOf("", ".new", ".bak", ".next").map { n + it }
        }
        for (name in names) File(f.root, name).writeText("old:" + name)
        assertTrue(File(f.root, "panels-choice.new").delete())
        val directory = File(f.root, "panels-choice.new").apply { check(mkdir()) }
        File(directory, "child").writeText("directory child")
        val target = File(f.root, "canary").apply { writeText("canary unchanged") }
        assertTrue(File(f.root, "panels-choice.pending.next").delete())
        Os.symlink(target.absolutePath, File(f.root, "panels-choice.pending.next").absolutePath)
        assertTrue(f.store.reset(f.store.snapshot().epoch).second)
        val archive = f.archive()
        assertEquals(names.toSet(), archive.list()!!.toSet())
        for (name in names - "panels-choice.new" - "panels-choice.pending.next") {
            assertEquals("old:" + name, File(archive, name).readText())
        }
        assertEquals("directory child", File(archive, "panels-choice.new/child").readText())
        assertTrue(Files.isSymbolicLink(File(archive, "panels-choice.pending.next").toPath()))
        assertEquals(target.absolutePath, Os.readlink(File(archive, "panels-choice.pending.next").absolutePath))
        assertEquals("canary unchanged", target.readText())
        assertTrue(f.store.read().isEmpty()); assertFalse(f.store.snapshot().unreadable)
        assertTrue(f.store.save(setOf(LibraryPanel.ClockAndBattery)))
        assertEquals(setOf(LibraryPanel.ClockAndBattery), PanelChoice(f.context).read())
    }

    @Test fun bEveryOnDiskMoveBoundaryStaysUnavailableUntilExplicitContinuation() {
        val names = listOf(PanelChoice.SAVED, PanelChoice.PENDING).flatMap { n ->
            listOf("", ".new", ".bak", ".next").map { n + it }
        }
        for (cut in 0..names.size) {
            val f = ResetFiles819(realReset819)
            for (name in names) File(f.root, name).writeText("boundary:" + name)
            val marker = f.marker()
            for (name in names.take(cut)) Files.move(File(f.root, name).toPath(), File(marker, name).toPath())
            val reopened = PanelChoice(f.context)
            unavailableReset819(reopened)
            assertEquals(names.take(cut).toSet(), marker.list()!!.toSet())
            assertTrue(reopened.reset(reopened.snapshot().epoch).second)
            val archive = f.archive()
            for (name in names) assertEquals("boundary:" + name, File(archive, name).readText())
            assertTrue(reopened.read().isEmpty())
        }
    }

    @Test fun cCollisionPreservesBothEntriesAndCanContinueAfterOwnerRepair() {
        val f = ResetFiles819(realReset819); f.badSaved(); val marker = f.marker()
        val prior = File(marker, PanelChoice.SAVED).apply { writeText("prior") }
        assertFalse(f.store.reset(f.store.snapshot().epoch).second)
        unavailableReset819(f.store)
        assertEquals("Unknown", File(f.root, PanelChoice.SAVED).readText()); assertEquals("prior", prior.readText())
        Files.move(prior.toPath(), File(f.root, "owned-prior").toPath())
        assertTrue(f.store.reset(f.store.snapshot().epoch).second)
        assertEquals("Unknown", File(f.archive(), PanelChoice.SAVED).readText())
        assertEquals("prior", File(f.root, "owned-prior").readText())
    }

    @Test fun dInvalidMarkerAndMarkerLinkNeverMutateTheTarget() {
        for (link in listOf(false, true)) {
            val f = ResetFiles819(realReset819); f.badSaved()
            val marker = File(f.root, "panels-choice.recovery")
            val target = File(f.root, "owned-target").apply { check(mkdir()); File(this, "child").writeText("kept") }
            if (link) Os.symlink(target.absolutePath, marker.absolutePath) else marker.writeText("invalid")
            unavailableReset819(f.store)
            assertFalse(f.store.reset(f.store.snapshot().epoch).second)
            assertEquals("kept", File(target, "child").readText())
            assertEquals("Unknown", File(f.root, PanelChoice.SAVED).readText())
        }
    }

    @Test fun eOldConfirmationCannotResetNewerSavedChoices() {
        val f = ResetFiles819(realReset819); f.badSaved(); val old = f.store.snapshot().epoch
        File(f.root, PanelChoice.SAVED).writeText("")
        assertTrue(f.store.save(setOf(LibraryPanel.RecentlyAdded)))
        assertFalse(f.store.reset(old).second)
        assertEquals(setOf(LibraryPanel.RecentlyAdded), f.store.read())
        assertFalse(File(f.root, "panels-choice.recovery").exists())
    }

    @Test fun fUnexpectedMarkerMemberRefusesWithoutMovingAnyOriginal() {
        val f = ResetFiles819(realReset819); f.badSaved(); val marker = f.marker()
        File(marker, "unrelated").writeText("kept")
        assertFalse(f.store.reset(f.store.snapshot().epoch).second)
        assertEquals("Unknown", File(f.root, PanelChoice.SAVED).readText())
        assertEquals("kept", File(marker, "unrelated").readText())
    }

    @Test fun gHealthyChoicesCannotBeResetAndOldRetryCannotResurrectArchivedIntent() {
        val f = ResetFiles819(realReset819)
        assertTrue(f.store.save(emptySet()))
        assertFalse(f.store.reset(f.store.snapshot().epoch).second)
        val obstruction = File(f.root, "panels-choice.new").apply { check(mkdir()) }
        val before = f.store.snapshot().epoch
        val attempt = f.store.attempt(setOf(LibraryPanel.ClockAndBattery)) { true }
        assertTrue(attempt.retained); assertTrue(obstruction.delete())
        f.badSaved(); assertTrue(f.store.reset(before).second)
        val retry = f.store.retry(attempt.operation!!) { f.store.current(before) }
        assertTrue(retry.conflict); assertTrue(f.store.read().isEmpty())
    }

    @Test fun hRootLinkCannotResetAnotherOwnedDirectory() {
        val f = ResetFiles819(realReset819); f.badSaved()
        val link = File(f.root.parentFile, "reset-link819-" + UUID.randomUUID())
        Os.symlink(f.root.absolutePath, link.absolutePath)
        val context = object : ContextWrapper(realReset819) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = link
        }
        val store = PanelChoice(context)
        assertFalse(store.reset(store.snapshot().epoch).second)
        assertEquals("Unknown", File(f.root, PanelChoice.SAVED).readText())
        assertFalse(Files.exists(File(f.root, "panels-choice.recovery").toPath(), NOFOLLOW_LINKS))
    }
}
