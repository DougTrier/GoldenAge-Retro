/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.capture.CaptureEmpty
import com.goldenageretro.launcher.capture.CaptureRecoveryFiles
import com.goldenageretro.launcher.scrape.ArtSources
import com.goldenageretro.launcher.scrape.ScrapedMedia
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Codex release re-audit 17, on the device: opening a game after an interrupted artwork swap shows the chosen picture
 * (17-05), for a swap with its journal and for an earlier version's picture left aside with none; and a chosen
 * background picture that cannot be read fails a backup rather than being carried as missing (17-02). Synthetic game
 * IDs and pictures in the proof app's own storage, each removed afterwards.
 */
@RunWith(AndroidJUnit4::class)
class Interruptions17Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun gameFolder(id: String) = ScrapedMedia.folder(context, id)

    /** 17-05: the first ordinary read after a swap stopped part way returns the chosen cover and keeps the other. */
    @Test fun openingAGameAfterAnInterruptedSwapShowsTheChosenCover() {
        val id = "interruptions17-" + UUID.randomUUID()
        val folder = gameFolder(id).apply { check(mkdirs()) }
        try {
            val chosen = "chosen cover".toByteArray()
            File(folder, "box.swap").writeBytes(chosen)
            File(folder, "box.libretro").writeText("incoming")
            File(folder, ArtSources.FILE).writeText("BOX=screenscraper,chosen\n")
            File(folder, "box.swapping").writeText("screenscraper,libretro,screenscraper,true,libretro,true")
            val media = ScrapedMedia(context).read(id)
            assertNotNull("a cover is shown", media?.image)
            assertArrayEquals("the chosen cover", chosen, File(folder, "box").readBytes())
            assertEquals("the other is kept beside", "incoming", File(folder, "box.libretro").readText())
            assertFalse(File(folder, "box.swapping").exists())
            assertFalse(File(folder, "box.swap").exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    /** 17-05: an earlier version's chosen cover left aside with no journal, another shown in its place. */
    @Test fun openingAGameShowsACoverAnEarlierVersionLeftAside() {
        val id = "interruptions17-" + UUID.randomUUID()
        val folder = gameFolder(id).apply { check(mkdirs()) }
        try {
            val chosen = "chosen cover".toByteArray()
            File(folder, "box.swap").writeBytes(chosen)
            File(folder, "box").writeText("shown instead")
            assertNotNull(ScrapedMedia(context).read(id)?.image)
            assertArrayEquals(chosen, File(folder, "box").readBytes())
            assertEquals("shown instead", File(folder, "box.earlier").readText())
            assertFalse(File(folder, "box.swap").exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    /**
     * The inventory sweep after 17: a recording stopped while it was being started, before its media row was recorded,
     * is retired by recovery rather than failing every later start; one with anything else in it is left to the
     * ordinary paths.
     */
    @Test fun aRecordingStoppedWhileStartingIsRetired() {
        val unstarted = CaptureRecoveryFiles.createSession(context)
        File(unstarted, "owner.new").writeText("never finished")
        assertTrue(CaptureEmpty.finish(context, unstarted, false) { })
        assertFalse("retired", unstarted.exists())
        val other = CaptureRecoveryFiles.createSession(context)
        try {
            File(other, "ready").writeText("a published clip's receipt")
            assertFalse("a published clip's leftovers are never a start", runCatching {
                CaptureEmpty.finish(context, other, false) { }
            }.getOrDefault(false))
            assertTrue("left for the ordinary path", File(other, "ready").exists())
        } finally {
            other.deleteRecursively()
        }
    }

    /**
     * 17-02: a chosen picture that is there but cannot be read now is a failure for a backup, never "missing"; read
     * again, it is carried whole; one with no file at all is missing.
     */
    @Test fun aChosenPictureThatCannotBeReadFailsTheBackup() {
        assertNull("no other test's picture folder is in use", AppearancePictures.testRoot)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bitmap.setPixel(3, 3, 0xFF336699.toInt())
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val hash = AppearancePictures.store(context, png).first
        assertNotNull(hash)
        val original = File(File(File(context.filesDir, "appearance"), "originals"), hash!!)
        try {
            assertTrue("the picture is kept", original.isFile)
            assertArrayEquals(png, AppearancePictures.originalForBackup(context, hash))
            try {
                check(original.setReadable(false, false))
                assumeTrue("the device refuses the app its own unreadable file", !original.canRead())
                try {
                    AppearancePictures.originalForBackup(context, hash)
                    fail("a chosen picture that cannot be read is never carried as missing")
                } catch (_: IOException) {
                    // The backup fails, as it should.
                }
            } finally {
                check(original.setReadable(true, true))
            }
            assertArrayEquals(png, AppearancePictures.originalForBackup(context, hash))
            assertEquals("no file at all is missing", null,
                AppearancePictures.originalForBackup(context, "0".repeat(64)))
        } finally {
            original.delete()
        }
    }
}
