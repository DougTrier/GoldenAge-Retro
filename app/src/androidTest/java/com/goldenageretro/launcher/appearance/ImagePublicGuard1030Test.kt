/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.net.Uri
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Fixture forced negatives run before real-provider UI checks; no shared files are created here. */
@RunWith(AndroidJUnit4::class)
class ImagePublicGuard1030Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val owner = "com.goldenageretro.launcher.proof"
    private val name = "GAR1030-" + "a".repeat(24) + "-" + "b".repeat(32) + ".png"
    private val item = Uri.parse("content://media/external_primary/downloads/123")
    private val primary get() = File(context.cacheDir, "image-guard-primary1030")
    private val artifact = ImageJournalArtifact1007(name, "image/png", 3, publicHash1030(byteArrayOf(1, 2, 3)))
    private val row get() = ImagePublicRow1030(item, name, "image/png", owner, IMAGE_FOLDER1008,
        0, 3, File(primary.canonicalFile, IMAGE_FOLDER1008 + name).path)

    @Before fun ownedFixture1030() {
        assertEquals(owner, context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-public1030-mode"))
    }

    @Test fun collectionForeignUriAndMetadataNeverAdmitFileAccess1030() {
        val good = row
        assertEquals(File(good.path), imagePublicPath1030(good, item, artifact, primary, owner))
        val variants = listOf(good.copy(uri = Uri.parse("content://media/external_primary/downloads")),
            good.copy(uri = Uri.parse("content://foreign/external_primary/downloads/123")),
            good.copy(uri = Uri.parse("content://media/external/downloads/123")),
            good.copy(owner = "another.app"), good.copy(name = name + ".changed"),
            good.copy(mime = "application/json"), good.copy(folder = "Download/Other/"),
            good.copy(pending = 1), good.copy(bytes = 4))
        for (wrong in variants) refused { imagePublicPath1030(wrong, wrong.uri, artifact, primary, owner) }
        refused { imagePublicPath1030(good, Uri.parse(item.toString() + "4"), artifact, primary, owner) }
        refused { imagePublicPath1030(good, item, artifact, primary, "another.app") }
    }

    @Test fun escapedPathsWrongArtifactsAndBoundsNeverAdmitFileAccess1030() {
        val good = row
        for (path in listOf("/sdcard/foreign.png", good.path + "/../other.png", primary.path,
            File(primary, IMAGE_FOLDER1008 + "../" + name).path)) {
            refused { imagePublicPath1030(good.copy(path = path), item, artifact, primary, owner) }
        }
        for (wrong in listOf(artifact.copy(name = "unowned.png"), artifact.copy(bytes = 0),
            artifact.copy(bytes = IMAGE_PUBLIC_BOUND1030 + 1), artifact.copy(mime = "text/plain"))) {
            refused { imagePublicPath1030(good, item, wrong, primary, owner) }
        }
        for (size in listOf(0L, IMAGE_PUBLIC_BOUND1030 + 1)) {
            refused { imagePublicPath1030(good.copy(bytes = size), item, artifact.copy(bytes = size), primary, owner) }
            refused { imagePublicBytes1030(File(good.path), artifact.copy(bytes = size)) }
        }
        refused { imagePublicPath1030(good.copy(name = "unowned.png"), item,
            artifact.copy(name = "unowned.png"), primary, owner) }
    }

    @Test fun independentReaderRefusesChangedBytesLengthAndFinalSymlink1030() {
        assertEquals(owner, context.packageName)
        val root = File(context.cacheDir, "image-guard1030-" + UUID.randomUUID()).apply { check(mkdir()) }
        val file = File(root, "payload");val link = File(root, "link")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3))
            assertArrayEquals(byteArrayOf(1, 2, 3), imagePublicBytes1030(file, artifact))
            file.writeBytes(byteArrayOf(3, 2, 1));refused { imagePublicBytes1030(file, artifact) }
            file.writeBytes(byteArrayOf(1, 2));refused { imagePublicBytes1030(file, artifact) }
            file.writeBytes(byteArrayOf(1, 2, 3));Os.symlink(file.path, link.path)
            refused { imagePublicBytes1030(link, artifact) }
            assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        } finally {
            if (link.exists()) check(link.delete())
            if (file.exists()) check(file.delete())
            check(root.delete())
        }
    }

    private fun refused(action: () -> Unit) {
        val failure = runCatching(action).exceptionOrNull()
        assertTrue("Public1030 admission must refuse: $failure", failure is IllegalArgumentException)
    }
}
