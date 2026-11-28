/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageArchiveReader1016Test {
    private lateinit var scene: ImageScene1008
    private val root get() = File(scene.context.noBackupFilesDir, "image-exports")

    @Before fun ownReader1016() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-archive1016-mode"))
        scene = ImageScene1008()
        check(root.mkdir())
    }
    @After fun releaseReader1016() { if (::scene.isInitialized) scene.close() }

    private fun group1016() = File(root, "active.json.preserved-" + UUID.randomUUID()).apply { check(mkdir()) }
    private fun details1016(names: List<String>) = imageArchiveDetails1016(scene.context,
        ImageRecoveryArchives1009(names, false))

    @Test fun malformedLinkedAndEscapingReceiptsRemainOpaqueAndUnchanged1016() {
        val group = group1016()
        val record = File(group, "active.json").apply { writeText("MALFORMED1016") }
        assertNull(details1016(listOf(group.name)).entries.single().record)
        assertEquals("MALFORMED1016", record.readText())
        val ready = scene.ready()
        val valid = imageRecord1008(ready)
        assertTrue(ImageJournal1007(scene.context).create(valid))
        val outside = File(scene.context.noBackupFilesDir, "outside1016")
            .apply { writeBytes(ImageJournalCodec1007.encode(valid)) }
        val bytes = outside.readBytes()
        check(record.delete())
        Os.symlink(outside.path, record.path)
        try {
            assertNull(details1016(listOf(group.name)).entries.single().record)
            assertArrayEquals(bytes, outside.readBytes())
        } finally { Files.delete(record.toPath()) }
        assertNull(details1016(listOf("../outside1016")).entries.single().record)
        assertEquals(ImageJournalLoaded1007(valid), ImageJournal1007(scene.context).read())
    }

    @Test fun linkedGroupAndPreservedNamespaceAreNeverTraversed1016() {
        val ready = scene.ready()
        val valid = imageRecord1008(ready)
        assertTrue(ImageJournal1007(scene.context).create(valid))
        val outside = File(scene.root, "group1016").apply { check(mkdir()) }
        val receipt = File(outside, "active.json").apply { writeBytes(ImageJournalCodec1007.encode(valid)) }
        val link = File(root, "active.json.preserved-" + UUID.randomUUID())
        Os.symlink(outside.path, link.path)
        try { assertNull(details1016(listOf(link.name)).entries.single().record) }
        finally { Files.delete(link.toPath()) }
        val namespace = File(scene.context.noBackupFilesDir, "image-exports.preserved-" + UUID.randomUUID())
            .apply { check(mkdir()) }
        File(namespace, "active.json").writeBytes(receipt.readBytes())
        val groups = ImageRecoveryArchives1009(emptyList(), false, listOf(namespace.name))
        assertNull(imageArchiveDetails1016(scene.context, groups).entries.single().record)
        assertEquals(valid, ImageJournalCodec1007.decode(receipt.readBytes()))
    }

    @Test fun directHistoricalRecordsAreBoundedAndNeverAuthorizeMutation1016() {
        val ready = scene.ready()
        val valid = imageRecord1008(ready)
        assertTrue(ImageJournal1007(scene.context).create(valid))
        val groups = List(9) { group1016().also { group ->
            File(group, "active.json").writeBytes(ImageJournalCodec1007.encode(valid))
        } }
        val details = details1016(groups.map { it.name })
        assertEquals(8, details.entries.size)
        assertTrue(details.truncated)
        assertTrue(details.entries.all { it.record == valid })
        assertTrue(groups.all { File(it, "active.json").isFile })
        assertEquals(ImageJournalLoaded1007(valid), ImageJournal1007(scene.context).read())
        assertTrue(root.listFiles()!!.none { it.name.endsWith(".recovery") || it.name.endsWith(".discard") })
    }
}
