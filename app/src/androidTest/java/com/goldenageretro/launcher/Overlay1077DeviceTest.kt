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
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookParts955
import com.goldenageretro.launcher.appearance.LookScope955
import com.goldenageretro.launcher.appearance.pictureHashes
import com.goldenageretro.launcher.art.CoverRefusal
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.GameEditsBackup
import com.goldenageretro.launcher.backup.GameRef
import com.goldenageretro.launcher.backup.SectionResult
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * IMP-32.09 (baseline 1077), on real files in the app's own storage (managed pictures under this test's own folder): an
 * overlay is kept only as a PNG with its transparency and refused when nothing is see-through (INV-694); a game's own
 * overlay comes before its platform's, which a look names by its picture's hash and carries with it (INV-695); a game's
 * overlay travels in a backup like its cover.
 */
@RunWith(AndroidJUnit4::class)
class Overlay1077DeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = ThemeResolver.bundled()
    private val ids = mutableListOf<String>()
    private val pictures = File(app.cacheDir, "overlay1077-" + UUID.randomUUID())

    @Before fun ownPictures() { pictures.mkdirs(); AppearancePictures.testRoot = pictures }

    @After fun clean() {
        AppearancePictures.testRoot = null
        pictures.deleteRecursively()
        ids.forEach { GameEdits.folder(app, it).deleteRecursively() }
    }

    private fun game(): LibraryGamePreview = LibraryGamePreview(UUID.randomUUID().also { ids += it.toString() }, "gamecube",
        "Overlay Check (USA).iso", LibraryTitleSource.UNKNOWN, unavailable = false, favorite = null, hidden = null,
        favoriteRevision = 0, hiddenRevision = 0, identityLinkRevision = 0, editable = false)

    /** A [width] × [height] frame: opaque border, see-through window over [window] of its area (0 for solid). */
    private fun frame(width: Int, height: Int, window: Float, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 90, 100)) }
        val inset = ((1f - kotlin.math.sqrt(window)) / 2f)
        for (y in (height * inset).toInt() until (height * (1 - inset)).toInt())
            for (x in (width * inset).toInt() until (width * (1 - inset)).toInt()) bitmap.setPixel(x, y, Color.TRANSPARENT)
        return ByteArrayOutputStream().also { bitmap.compress(format, 95, it); bitmap.recycle() }.toByteArray()
    }

    @Test fun anOverlayKeepsItsTransparencyAndOneWithNothingSeeThroughIsRefused() {
        assertEquals(CoverRefusal.NoSeeThrough, refusal(GameEdits.coverBytes(frame(200, 280, 0f), overlay = true)))
        assertEquals("a JPEG has no transparency", CoverRefusal.NoSeeThrough,
            refusal(GameEdits.coverBytes(frame(200, 280, 0.5f, Bitmap.CompressFormat.JPEG), overlay = true)))
        val kept = (GameEdits.coverBytes(frame(2400, 3200, 0.5f), overlay = true) as GameEdits.CoverMade.Ready).bytes
        assertEquals("kept as PNG", 0x89.toByte(), kept[0])
        assertEquals('P'.code.toByte(), kept[1])
        val back = BitmapFactory.decodeByteArray(kept, 0, kept.size)
        assertEquals(GameEdits.COVER_SIDE, back.height)
        assertTrue("its window still see-through", Color.alpha(back.getPixel(back.width / 2, back.height / 2)) < 128)
        assertTrue("its border still solid", Color.alpha(back.getPixel(2, 2)) > 200)
    }

    private fun refusal(made: GameEdits.CoverMade): CoverRefusal? = (made as? GameEdits.CoverMade.Refused)?.refusal

    @Test fun aGamesOwnOverlayComesBeforeItsPlatformsAndNeitherMeansNone() = runBlocking {
        val game = game()
        val hash = AppearancePictures.store(app, (GameEdits.coverBytes(frame(300, 420, 0.5f), overlay = true)
            as GameEdits.CoverMade.Ready).bytes).first
        assertNotNull(hash)
        val plain = resolver.resolve(emptyMap()).theme
        val withPlatform = resolver.resolve(mapOf(ThemeResolver.overlayKey("gamecube") to hash!!)).theme
        assertNull(CoverOverlays.source(app, game, plain))
        assertNull(CoverOverlays.picture(app, game, plain, 200, 0))
        assertEquals("platform", CoverOverlays.source(app, game, withPlatform))
        assertNotNull(CoverOverlays.picture(app, game, withPlatform, 200, 0))
        assertNull(GameEdits(app).storeOverlay(game.gameId.toString(), frame(300, 420, 0.3f)))
        assertEquals("the game's own comes first", "game", CoverOverlays.source(app, game, withPlatform))
        assertNotNull(CoverOverlays.picture(app, game, withPlatform, 200, 1))
        assertTrue(GameEdits(app).removeOverlay(game.gameId.toString()))
        assertEquals("platform", CoverOverlays.source(app, game, withPlatform))
    }

    @Test fun aPlatformOverlayTravelsWithItsLookAndAGamesWithItsBackup() = runBlocking {
        val hash = "b".repeat(64)
        val key = ThemeResolver.overlayKey("gamecube")
        val look = Look(mapOf(key to hash), emptyMap())
        assertTrue("the look names its overlay picture", hash in look.pictureHashes())
        assertTrue(key in LookParts955.supported)
        assertEquals(mapOf(key to hash), LookParts955.select(look, LookScope955(setOf(key))).overrides)

        val edits = GameEdits(app)
        val here = game().gameId.toString()
        assertNull(edits.storeOverlay(here, frame(200, 280, 0.5f)))
        val carried = LinkedHashMap<String, ByteArray>()
        val ref = GameRef("gc", "Overlay Check", "Overlay Check (USA).iso")
        val list = GameEditsBackup.capture(edits, { id -> if (id == here) ref else null }, carried)
        val entry = (0 until list.length()).map { list.getJSONObject(it) }.single { it.getJSONObject("game").getString("title") == ref.title }
        assertTrue("an overlay alone is carried", entry.has("overlay"))
        val there = game().gameId.toString()
        assertEquals(SectionResult(BackupSection.GAME_EDITS, 1, 0, 0),
            GameEditsBackup.restore(edits, JSONArray().put(entry), carried, { there }) { })
        assertNotNull(edits.overlayFile(there))
        assertNull("a malformed overlay hash is refused at staging",
            GameEditsBackup.count(JSONArray().put(JSONObject().put("game", ref.toJson()).put("overlay", "nope"))))
    }
}
