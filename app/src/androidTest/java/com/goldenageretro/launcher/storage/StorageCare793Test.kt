/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline793: synthetic neighbors only; no original app data or real library. */
@RunWith(AndroidJUnit4::class)
class StorageCare793Test {
    private class Fixture793 : AutoCloseable {
        private val app793 = InstrumentationRegistry.getInstrumentation().targetContext
        val root793: File
        val files793: File
        val cache793: File
        private val links793 = mutableListOf<File>()
        val context793: Context

        init {
            assertEquals("com.goldenageretro.launcher.proof", app793.packageName)
            assertEquals("operator", InstrumentationRegistry.getArguments().getString("storage793-mode"))
            root793 = File(app793.filesDir, "storage793-" + UUID.randomUUID())
            assertFalse(root793.exists())
            assertTrue(root793.mkdir())
            files793 = File(root793, "files").apply { assertTrue(mkdir()) }
            cache793 = File(root793, "cache").apply { assertTrue(mkdir()) }
            context793 = object : ContextWrapper(app793) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files793
                override fun getCacheDir(): File = cache793
                override fun getNoBackupFilesDir(): File = File(root793, "no_backup").apply { mkdirs() }
                override fun getDatabasePath(name: String): File = File(root793, "databases/" + name)
            }
        }

        fun file793(path793: String, text793: String = "retained793"): File =
            File(root793, path793).apply { parentFile!!.mkdirs(); writeText(text793) }

        fun link793(path793: String, target793: File) {
            val link793 = File(root793, path793)
            link793.parentFile!!.mkdirs()
            links793.add(link793)
            Os.symlink(target793.path, link793.path)
        }

        fun sparse793(path793: String): File = File(root793, path793).apply {
            parentFile!!.mkdirs()
            RandomAccessFile(this, "rw").use { it.setLength(StorageCare.TEMPORARY_LIMIT + 1) }
        }

        override fun close() {
            // File.delete unlinks these exact entries; never recurse through a fixture link during cleanup.
            links793.asReversed().forEach { it.delete() }
            assertTrue(root793.deleteRecursively())
        }
    }

    @Test fun temporaryCleanupNeverTraversesLinkedNeighbors() = Fixture793().use { f793 ->
        val kept793 = f793.file793("neighbor/art", "original-art793")
        f793.link793("cache/linked", kept793.parentFile!!)
        f793.link793("cache/nested/linked", kept793.parentFile!!)
        StorageCare.clearTemporary(f793.context793)
        assertTrue("neighbor art still exists793", kept793.isFile)
        assertEquals("original-art793", kept793.readText())
    }

    @Test fun automaticSweepNeverDeletesLinkedNeighborFiles() = Fixture793().use { f793 ->
        val kept793 = f793.sparse793("neighbor/retained")
        f793.link793("cache/linked", kept793.parentFile!!)
        StorageCare.sweep(f793.context793)
        assertTrue("neighbor sparse canary still exists793", kept793.isFile)
        assertEquals(StorageCare.TEMPORARY_LIMIT + 1, kept793.length())
    }

    @Test fun extrasCleanupNeverTraversesALinkedGameDirectory() = Fixture793().use { f793 ->
        val kept793 = f793.file793("neighbor/video", "owned-video793")
        f793.link793("files/scraped/game", kept793.parentFile!!)
        StorageCare.clearExtras(f793.context793)
        assertTrue("neighbor video still exists793", kept793.isFile)
        assertEquals("owned-video793", kept793.readText())
    }

    @Test fun extrasCleanupNeverTraversesALinkedScrapedRoot() = Fixture793().use { f793 ->
        val kept793 = f793.file793("neighbor/game/manual", "owned-manual793")
        f793.link793("files/scraped", kept793.parentFile!!.parentFile!!)
        StorageCare.clearExtras(f793.context793)
        assertTrue("neighbor manual still exists793", kept793.isFile)
        assertEquals("owned-manual793", kept793.readText())
    }

    @Test fun measurementNeverCountsLinkedNeighbors() = Fixture793().use { f793 ->
        val kept793 = f793.file793("neighbor/retained", "outside-count793")
        f793.link793("cache/linked", kept793.parentFile!!)
        f793.link793("files/scraped/game", kept793.parentFile!!)
        val measured793 = StorageCare.measure(f793.context793)
        assertEquals("only scoped temporary bytes793", 0L, measured793.temporary)
        assertEquals("only scoped art bytes793", 0L, measured793.art)
        assertEquals("outside-count793", kept793.readText())
    }

    @Test fun regularCleanupKeepsActiveCacheAndDurableFilesAndTrimsOldest() = Fixture793().use { f793 ->
        val active793 = f793.file793("cache/genre-string-package/in-use")
        val durable793 = f793.file793("files/preferences")
        val old793 = f793.sparse793("cache/old").apply { assertTrue(setLastModified(1_000)) }
        val recent793 = f793.file793("cache/recent")
        val leftover793 = f793.file793("files/interrupted.new").apply { assertTrue(setLastModified(1_000)) }
        StorageCare.sweep(f793.context793)
        assertFalse(old793.exists())
        assertFalse(leftover793.exists())
        assertTrue(recent793.isFile)
        assertTrue(StorageCare.clearTemporary(f793.context793))
        assertFalse(recent793.exists())
        assertEquals("retained793", active793.readText())
        assertEquals("retained793", durable793.readText())
    }

    @Test fun regularExtrasCleanupKeepsArtDetailsAndNeighborFiles() = Fixture793().use { f793 ->
        val video793 = f793.file793("files/scraped/game/video")
        val manual793 = f793.file793("files/scraped/game/manual")
        val art793 = f793.file793("files/scraped/game/box")
        val details793 = f793.file793("files/scraped/game/details")
        val neighbor793 = f793.file793("neighbor/manual")
        assertTrue(StorageCare.clearExtras(f793.context793))
        assertFalse(video793.exists())
        assertFalse(manual793.exists())
        for (file793 in listOf(art793, details793, neighbor793)) assertEquals("retained793", file793.readText())
    }

    @Test fun fingerprintCleanupUnlinksOnlyItsSelectedEntry() = Fixture793().use { f793 ->
        val kept793 = f793.file793("neighbor/fingerprint-original")
        f793.link793("files/fingerprints", kept793)
        assertTrue(StorageCare.clearFingerprints(f793.context793))
        assertEquals("retained793", kept793.readText())
        assertFalse(File(f793.files793, "fingerprints").exists())
        f793.file793("files/fingerprints")
        assertTrue(StorageCare.clearFingerprints(f793.context793))
        assertFalse(File(f793.files793, "fingerprints").exists())
    }
}
