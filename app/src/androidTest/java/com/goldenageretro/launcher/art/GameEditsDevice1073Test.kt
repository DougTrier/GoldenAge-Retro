/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.storage.StorageCare
import com.goldenageretro.persistence.CoverStyle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * IMP-32.04 (baseline 1073), on real files in the app's own storage: a hand edit is shown above what was found and
 * survives a scrape and Storage's Remove (INV-684); a cover is kept re-encoded, upright and without the photo's
 * location, and hostile pictures are refused before decoding (INV-685); hidden characters never reach a title
 * (INV-686); quick edits keep only the latest, and a write that fails says so (INV-687).
 */
@RunWith(AndroidJUnit4::class)
class GameEditsDevice1073Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val gameId = "edit1073-" + UUID.randomUUID()
    private val scratch = File(app.cacheDir, "edit1073-" + UUID.randomUUID()).apply { mkdirs() }

    @After fun clean() {
        GameEdits.folder(app, gameId).let { if (it.isFile) it.delete() else it.deleteRecursively() }
        ScrapedMedia.folder(app, gameId).deleteRecursively()
        scratch.deleteRecursively()
    }

    private fun shown(): GameMedia? = GameEdits.overlay(GameEdits(app).media(gameId), ScrapedMedia(app).read(gameId))

    @Test fun aHandEditComesFirstAndSurvivesAScrapeAndRemove() {
        val scraped = ScrapedMedia(app)
        scraped.saveAcknowledged(gameId, ScrapedGame(null, "Scraped name", "Scraped words", "1998", null, emptyMap()),
            emptyMap(), details = true)
        assertTrue(GameEdits(app).saveText(gameId, "My own name", "My own words"))
        assertEquals("My own name", shown()?.title)
        assertEquals("My own words", shown()?.description)
        assertEquals("What the person left alone shows as found", "1998", shown()?.year)

        // A later scrape fills only what the person left alone.
        scraped.saveAcknowledged(gameId, ScrapedGame(null, "Another scrape", "Other words", "1999", null, emptyMap()),
            emptyMap(), details = true)
        assertEquals("My own name", shown()?.title)
        assertEquals("1999", shown()?.year)

        // Storage's Remove takes the downloaded pictures (its details stay, INV-644) and never the person's own.
        scraped.saveAcknowledged(gameId, ScrapedGame(null, null, null, null, null, emptyMap()),
            mapOf(MediaKind.BOX to png(40, 56)), details = false)
        assertNull(GameEdits(app).storeCover(gameId, png(60, 80)))
        assertTrue(StorageCare.removeDownloadedArt(app, listOf(gameId)).files >= 1)
        assertNull("the downloaded box is gone", ScrapedMedia(app).read(gameId)?.kinds?.get(MediaKind.BOX))
        assertEquals("My own name", shown()?.title)
        assertNotNull("the person's cover stays", shown()?.ownCover)

        // Emptied, the game has no own text and the found one shows again.
        assertTrue(GameEdits(app).saveText(gameId, "  ", null))
        assertEquals("Another scrape", shown()?.title)
        assertEquals("Other words", shown()?.description)
        assertTrue(GameEdits(app).removeCover(gameId))
        assertNull(GameEdits(app).media(gameId))
    }

    @Test fun aCoverIsKeptUprightSmallAndWithoutThePhotosLocation() {
        val photo = File(scratch, "photo.jpg")
        val wide = Bitmap.createBitmap(3200, 2000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 40, 40)) }
        photo.outputStream().use { wide.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        wide.recycle()
        ExifInterface(photo.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "41/1,52/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "87/1,37/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertTrue("the source photo carries a location", located(photo))

        assertNull(GameEdits(app).importCover(gameId, Uri.fromFile(photo)))
        val cover = File(GameEdits.folder(app, gameId), "cover")
        assertTrue(cover.isFile)
        assertFalse("no location kept", located(cover))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(cover.path, bounds)
        assertEquals("upright: the turned photo is now tall", GameEdits.COVER_SIDE, bounds.outHeight)
        assertEquals(1000, bounds.outWidth)
        assertTrue("the source is only read", photo.isFile)

        // The person's cover is the card's in every style, over a found 3D box.
        val found = GameMedia(null, null, null, null, Uri.parse("file:///found/box3d"),
            mapOf(MediaKind.BOX3D to Uri.parse("file:///found/box3d")))
        val media = GameEdits.overlay(GameEdits(app).media(gameId), found)
        for (style in listOf(CoverStyle.Flat, CoverStyle.Box3d, CoverStyle.Physical)) {
            assertEquals("$style", Uri.fromFile(cover), CoverArtSelection.candidates(media, style).first().second)
        }
        assertTrue(GameEdits(app).removeCover(gameId))
        assertNull(GameEdits(app).media(gameId)?.ownCover)
    }

    @Test fun hostilePicturesAndTextAreRefusedOrCleaned() {
        val edits = GameEdits(app)
        assertEquals(CoverRefusal.NotAPicture, edits.storeCover(gameId, "not a picture".toByteArray()))
        // Wider than 8,192 pixels: refused from its size alone, before its pixels are decoded.
        assertEquals(CoverRefusal.TooManyPixels, edits.storeCover(gameId, png(9_000, 10)))
        val endless = object : InputStream() { override fun read(): Int = 0; override fun read(b: ByteArray, o: Int, l: Int) = l }
        assertNull("more than 32 MB is not read whole", GameEdits.bounded(endless))
        assertEquals(CoverRefusal.Unreadable, edits.importCover(gameId, Uri.fromFile(File(scratch, "missing.png"))))
        assertFalse("nothing was kept", File(GameEdits.folder(app, gameId), "cover").exists())

        assertTrue(edits.saveText(gameId, "Mario\u202E Kart\n64\u0000", "Line one\r\nLine two\u2066"))
        assertEquals("Mario Kart 64", edits.media(gameId)?.title)
        assertEquals("Line one\nLine two", edits.media(gameId)?.description)
    }

    @Test fun quickEditsKeepOnlyTheLatestAndAFailedWriteSaysSo() = runBlocking {
        var last = 0L
        for (n in 1..20) last = GameEditWrites.saveText(app, gameId, "Title $n", null)
        GameEditWrites.idle()
        assertEquals("Title 20", GameEdits(app).media(gameId)?.title)
        assertEquals(GameEditWrites.State.Saved(last), GameEditWrites.states.value[gameId])

        // The game's folder made unwritable (a plain file where it belongs): the write fails and is reported as failed.
        GameEdits.folder(app, gameId).deleteRecursively()
        GameEdits.folder(app, gameId).apply { parentFile?.mkdirs(); writeText("blocker") }
        val failed = GameEditWrites.saveText(app, gameId, "Never kept", null)
        GameEditWrites.idle()
        assertEquals(GameEditWrites.State.Failed(failed), GameEditWrites.states.value[gameId])
    }

    private fun located(file: File) = ExifInterface(file.path).getLatLong(FloatArray(2))

    /** A real PNG of [width] × [height] pixels. */
    private fun png(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle() }.toByteArray()
    }
}
