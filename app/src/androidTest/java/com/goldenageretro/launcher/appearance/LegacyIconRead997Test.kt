/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic legacy files only; a migration read must not materialize AtomicFile recovery. */
@RunWith(AndroidJUnit4::class)
class LegacyIconRead997Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context

    @Before fun ownFiles997() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, "legacy-icon997-" + UUID.randomUUID())
        check(root.mkdir())
        owned997()
        File(root, "keep997").writeBytes(CANARY)
        wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
    }

    @After fun retireFiles997() {
        if (::root.isInitialized) {
            owned997()
            assertArrayEquals(CANARY, File(root, "keep997").readBytes())
            check(root.deleteRecursively())
        }
    }

    @Test fun backupWinsWithoutReplacingBaseOrDeletingPending997() {
        put997("icon-pack", OTHER)
        put997("icon-pack.bak", PACK)
        put997("icon-pack.new", PENDING)
        val before = snapshot997()
        known997(PACK)
        assertEquals("base/backup/pending must be untouched", before, snapshot997())
    }

    @Test fun backupOnlyDoesNotCreateBaseOrConsumeBackup997() {
        put997("icon-pack.bak", PACK)
        put997("icon-pack.new", PENDING)
        val before = snapshot997()
        known997(PACK)
        assertEquals("read must not materialize recovery", before, snapshot997())
    }

    @Test fun baseReadDoesNotDeletePending997() {
        put997("icon-pack", PACK)
        put997("icon-pack.new", PENDING)
        val before = snapshot997()
        known997(PACK)
        assertEquals("read must not delete pending bytes", before, snapshot997())
    }

    @Test fun absentAndPendingOnlyStayUnselected997() {
        known997(null)
        put997("icon-pack.new", PENDING)
        val before = snapshot997()
        known997(null)
        assertEquals(before, snapshot997())
    }

    @Test fun boundedMalformedAndLinkedSourcesStayUnavailable997() {
        val base = File(root, "icon-pack")
        base.writeText(PACK.padEnd(1024, ' '))
        known997(PACK)
        for (bytes in listOf(PACK.padEnd(1025, ' ').toByteArray(), byteArrayOf(0xC3.toByte(), 0x28),
            "../outside997".toByteArray())) {
            base.writeBytes(bytes)
            val before = snapshot997()
            assertEquals(IconDependencyRead984.Unavailable, IconPacks.legacyDependency984(wrapped))
            assertEquals(before, snapshot997())
        }
        linked997()
    }

    private fun linked997() {
        put997("icon-pack", OTHER)
        val target = File(root, "target997").apply { writeText(PACK) }
        val backup = File(root, "icon-pack.bak")
        Os.symlink(target.path, backup.path)
        assertEquals(IconDependencyRead984.Unavailable, IconPacks.legacyDependency984(wrapped))
        assertEquals(target.path, Os.readlink(backup.path))
        assertEquals(PACK, target.readText())
        check(backup.delete())
    }

    @Test fun hardlinkRefusalRequiresAFileSystemThatAllowsFixtureCreation997() {
        put997("icon-pack", OTHER)
        val target = File(root, "target997").apply { writeText(PACK) }
        val backup = File(root, "icon-pack.bak")
        Os.link(target.path, backup.path)
        assertEquals(IconDependencyRead984.Unavailable, IconPacks.legacyDependency984(wrapped))
        assertEquals(2L, Os.lstat(target.path).st_nlink)
        assertEquals(PACK, target.readText())
        assertEquals(OTHER, File(root, "icon-pack").readText())
    }

    private fun put997(name: String, text: String) { File(root, name).writeText(text) }

    private fun known997(pack: String?) {
        assertEquals(IconDependencyRead984.Known(IconDependency984(pack)), IconPacks.legacyDependency984(wrapped))
    }

    private fun snapshot997(): Map<String, List<Byte>?> =
        listOf("icon-pack", "icon-pack.bak", "icon-pack.new").associateWith { name ->
            File(root, name).takeIf { it.exists() }?.readBytes()?.toList()
        }

    private fun owned997() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        assertTrue(root.name.startsWith("legacy-icon997-"))
    }

    private companion object {
        const val PACK = "org.goldenage.legacy997"
        const val OTHER = "org.goldenage.other997"
        const val PENDING = "org.goldenage.pending997"
        val CANARY = byteArrayOf(9, 9, 7)
    }
}
