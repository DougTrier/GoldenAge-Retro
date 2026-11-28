/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.os.Process
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A returning platform finishWrite must not acknowledge bytes that failed final publication. */
@RunWith(AndroidJUnit4::class)
class AppearancePublication893Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var saved: File
    private var created = false
    private val canary = byteArrayOf(8, 9, 3, 19, 26)

    @Before fun ownedFixture() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("appearance893-mode"))
        root = File(context.cacheDir, "appearance893-${UUID.randomUUID()}")
        check(root.mkdir())
        created = true
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        File(root, "canary").writeBytes(canary)
        AppearancePictures.testRoot = File(root, "pictures")
        saved = File(root, "appearance.json")
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertTrue(Appearance.names().isEmpty())
        assertFalse(Appearance.canUndo())
    }

    @After fun restoreOwnedFixture() {
        try {
            AppearancePictures.testRoot = null
            Appearance.load(context)
            if (created) {
                assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                assertArrayEquals(canary, File(root, "canary").readBytes())
            }
        } finally {
            if (created) check(root.deleteRecursively())
        }
    }

    private fun collision(target: File): File {
        assertTrue(target.canonicalPath.startsWith(root.canonicalPath + File.separator))
        check(target.mkdir())
        return File(target, "keep").apply { writeBytes(canary) }
    }

    private fun intact(target: File, kept: File) {
        assertTrue("nonempty collision must survive publication refusal", target.isDirectory)
        assertArrayEquals(canary, kept.readBytes())
    }

    private fun restoreSaved(previous: File, kept: File) {
        intact(saved, kept)
        check(kept.delete())
        check(saved.delete())
        check(previous.renameTo(saved))
    }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun unpublishedEditKeepsTheAcknowledgedLookAndCanRetry() {
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        val before = Appearance.shown.value
        val bytes = saved.readBytes()
        val previous = File(root, "previous.json")
        check(saved.renameTo(previous))
        val kept = collision(saved)
        val accepted = Appearance.set("metric.cornerDp", "7")
        intact(saved, kept)
        assertArrayEquals(bytes, previous.readBytes())
        assertFalse("failed final publication must not acknowledge the edit", accepted)
        assertEquals(before, Appearance.shown.value)
        restoreSaved(previous, kept)
        assertTrue(Appearance.set("metric.cornerDp", "7"))
        Appearance.load(saved)
        assertEquals("7", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun unpublishedReplacementKeepsTheNamedRevisionAndCanRetry() {
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        assertTrue(Appearance.name("Kept"))
        val names = Appearance.names()
        assertTrue(Appearance.set("metric.cornerDp", "7"))
        val bytes = saved.readBytes()
        val previous = File(root, "previous.json")
        check(saved.renameTo(previous))
        val kept = collision(saved)
        val accepted = Appearance.name("Kept")
        intact(saved, kept)
        assertArrayEquals(bytes, previous.readBytes())
        assertFalse("failed final publication must not acknowledge the name", accepted)
        assertEquals(names, Appearance.names())
        restoreSaved(previous, kept)
        assertTrue(Appearance.name("Kept"))
        Appearance.load(saved)
        assertEquals("7", Appearance.names().single().look.overrides["metric.cornerDp"])
    }

    @Test fun unpublishedOriginalCannotReturnAUsableHashAndCanRetry() {
        val bytes = png()
        val hash = AppearancePictures.sha256(bytes)
        val directory = File(checkNotNull(AppearancePictures.testRoot), "originals")
        check(directory.mkdirs())
        val target = File(directory, hash)
        val kept = collision(target)
        val result = AppearancePictures.store(context, bytes)
        intact(target, kept)
        assertNull("failed original publication must not expose its hash", result.first)
        assertEquals(PictureRefusal.NoRoom, result.second)
        assertNull(AppearancePictures.original(context, hash))
        check(kept.delete())
        check(target.delete())
        assertEquals(hash to null, AppearancePictures.store(context, bytes))
        assertArrayEquals(bytes, AppearancePictures.original(context, hash))
    }

    @Test fun derivativeCollisionStillShowsMemoryWithoutReplacingTheDirectory() {
        val bytes = png()
        val hash = checkNotNull(AppearancePictures.store(context, bytes).first)
        val directory = File(checkNotNull(AppearancePictures.testRoot), "derived")
        check(directory.mkdirs())
        val target = File(directory, "$hash-256.png")
        val kept = collision(target)
        val bitmap = AppearancePictures.derived(context, hash, 256)
        assertNotNull(bitmap)
        assertEquals(3, checkNotNull(bitmap).width)
        assertEquals(2, bitmap.height)
        bitmap.recycle()
        intact(target, kept)
        assertArrayEquals(bytes, AppearancePictures.original(context, hash))
    }
}
