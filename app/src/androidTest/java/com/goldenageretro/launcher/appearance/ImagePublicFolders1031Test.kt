/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.io.IOException
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Directory refusal controls use only a UUID/UID/canary-owned private cache volume. */
@RunWith(AndroidJUnit4::class)
class ImagePublicFolders1031Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private val goldenage get() = File(root, "Download/Goldenage")
    private val images get() = File(goldenage, "Images")
    private val canary = byteArrayOf(10, 31, 20, 26)

    @Before fun ownFolder1031() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-folder-hygiene1031-mode"))
        root = File(context.cacheDir, "image-folder1031-" + UUID.randomUUID()).apply { check(mkdir()) }
        File(root, "canary").writeBytes(canary)
        check(File(root, "Download").mkdir())
    }

    @After fun releaseFolder1031() {
        if (!::root.isInitialized) return
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        assertArrayEquals(canary, File(root, "canary").readBytes())
        if (Files.isSymbolicLink(images.toPath())) check(images.delete())
        check(root.deleteRecursively())
    }

    @Test fun preexistingEmptyAndPopulatedDirectoriesAlwaysSurvive1031() {
        check(images.mkdirs())
        val empty = ImagePublicFolders1031(context, root)
        empty.observePublished1031(); empty.cleanupCreated1031(); empty.assertRestored()
        assertTrue(images.isDirectory)
        val saved = File(images, "existing1031").apply { writeBytes(canary) }
        val populated = ImagePublicFolders1031(context, root)
        populated.observePublished1031(); populated.cleanupCreated1031(); populated.assertRestored()
        assertArrayEquals(canary, saved.readBytes())
    }

    @Test fun newEmptyDirectoriesRemoveLeafFirstButNewContentsArePreserved1031() {
        val guard = ImagePublicFolders1031(context, root)
        check(images.mkdirs())
        val saved = File(images, "new1031").apply { writeBytes(canary) }
        guard.observePublished1031()
        refused { guard.cleanupCreated1031() }
        assertArrayEquals(canary, saved.readBytes())
        check(saved.delete())
        guard.cleanupCreated1031(); guard.assertRestored()
        assertTrue(!goldenage.exists() && File(root, "Download").isDirectory)
    }

    @Test fun uncapturedReplacedAndLinkedDirectoriesNeverAuthorizeRemoval1031() {
        val guard = ImagePublicFolders1031(context, root)
        check(images.mkdirs())
        refused { guard.cleanupCreated1031() }
        assertTrue(images.isDirectory)
        guard.observePublished1031()
        val held = File(goldenage, "held1031")
        check(images.renameTo(held));check(images.mkdir())
        val saved = File(held, "held1031").apply { writeBytes(canary) }
        refused { guard.cleanupCreated1031() }
        assertTrue(images.isDirectory && held.isDirectory)
        check(images.delete());Os.symlink(held.path, images.path)
        refused { guard.cleanupCreated1031() }
        assertArrayEquals(canary, saved.readBytes())
        assertTrue(Files.isSymbolicLink(images.toPath()))
    }

    @Test fun inaccessibleMetadataIsUnknownRatherThanAnAbsentDirectory1031() {
        check(images.mkdirs())
        val mode = Os.lstat(goldenage.path).st_mode and PERMISSIONS1031
        try {
            Os.chmod(goldenage.path, 0)
            val error = runCatching { ImagePublicFolders1031(context, root) }.exceptionOrNull()
            assertTrue("Image1031 inaccessible metadata must refuse", error is ErrnoException)
            assertEquals(OsConstants.EACCES, (error as ErrnoException).errno)
        } finally { Os.chmod(goldenage.path, mode) }
        assertTrue(images.isDirectory)
    }

    @Test fun platformDirectoryDeleteRefusesRegularFilesAndSymlinks1031() {
        Files.newDirectoryStream(root.toPath()).use { stream ->
            val held = checkNotNull(stream as? SecureDirectoryStream<Path>) {
                "prerequisite: Image1031 held directory operations unavailable"
            }
            val file = File(root, "operation-file1031").apply { writeBytes(canary) }
            val target = File(root, "operation-target1031").apply { check(mkdir()) }
            val link = File(root, "operation-link1031")
            Os.symlink(target.path, link.path)
            try {
                val fileError = runCatching { held.deleteDirectory(file.toPath().fileName) }.exceptionOrNull()
                assertTrue("Image1031 directory operation must preserve regular files", fileError is IOException)
                assertArrayEquals(canary, file.readBytes())
                val linkError = runCatching { held.deleteDirectory(link.toPath().fileName) }.exceptionOrNull()
                assertTrue("Image1031 directory operation must preserve links", linkError is IOException)
                assertTrue(Files.isSymbolicLink(link.toPath()) && target.isDirectory)
            } finally { if (Files.isSymbolicLink(link.toPath())) check(link.delete()) }
        }
    }

    private fun refused(action: () -> Unit) {
        assertTrue("Image1031 uncertain directory must remain", runCatching(action).isFailure)
    }
}

private const val PERMISSIONS1031 = 0xFFF
