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
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Pixel assertions exercise the production Canvas, not a parallel label policy or fake screenshot renderer. */
@RunWith(AndroidJUnit4::class)
class ReelLabels881Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var decorative by mutableStateOf("")
    private var center by mutableStateOf("SNES")
    private var artwork by mutableStateOf(true)
    private var captions by mutableStateOf(true)
    private lateinit var drum: Drum

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("reel881-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    private fun render(kind: String, width: Int = 160, height: Int = 116, font: Float = 1f,
        painted: Boolean = false) {
        drum = Drum().apply { strip = ReelStrip.resting("bottom", center, "top") }
        val badge = ImageBitmap.imageResource(ui.activity.resources, R.drawable.slot_badge_red)
        val symbol = ImageBitmap.imageResource(ui.activity.resources,
            if (kind == "genre") R.drawable.sym_genre_unknown else R.drawable.era_90s_01)
        drum.look = { text ->
            val label = if (text == "top" || text == "bottom") decorative else if (captions) text else ""
            if (!artwork || kind == "text" || kind == "game") null
            else if (kind == "badge") RowArt(badge = badge, caption = label)
            else RowArt(symbol = symbol, caption = label)
        }
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                ReelDrum(theme, drum, "Reel", width < 120, Modifier.requiredSize(width.dp, height.dp),
                    painted = painted, game = kind == "game")
            }
        } }
        ui.waitForIdle()
        val node = ui.onNodeWithContentDescription("Reel: $center").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(width.toFloat(), node.boundsInRoot.width, .5f)
        assertEquals(height.toFloat(), node.boundsInRoot.height, .5f)
    }

    private fun pixels(): List<Int> {
        val description = if (drum.rolling || center.isEmpty()) "Reel" else "Reel: $center"
        val image = ui.onNodeWithContentDescription(description).captureToImage().toPixelMap()
        return buildList { for (y in 0 until image.height) for (x in 0 until image.width) add(image[x, y].hashCode()) }
    }

    private fun capture(name: String) {
        val bitmap = ui.onNodeWithContentDescription("Reel: $center").captureToImage().asAndroidBitmap()
        File(ui.activity.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun decorativeBadgeLabelsNeverPaintUnknownPlaceholders() {
        render("badge")
        val blank = pixels()
        for (label in listOf("Unknown", "Unknown genre", "Unknown system", "SNES")) {
            ui.runOnIdle { decorative = label }
            assertTrue("decorative badge caption $label must not paint", blank == pixels())
        }
        ui.runOnIdle { artwork = false }
        assertFalse("decorative artwork must remain visible", blank == pixels())
    }

    @Test fun decorativeSymbolsRetainArtworkAcrossCompactAndPaintedSizes() {
        for ((width, height, font) in listOf(Triple(64, 104, 1.5f), Triple(90, 104, 1f),
            Triple(160, 116, 1.3f), Triple(240, 250, 2f))) {
            ui.runOnIdle { decorative = ""; artwork = true }
            render("symbol", width, height, font, painted = height == 250)
            val blank = pixels()
            ui.runOnIdle { decorative = "Unknown genre" }
            assertTrue("decorative symbol captions stay absent", blank == pixels())
            capture("reel881-size-$width.png")
            ui.runOnIdle { artwork = false }
            assertFalse("art remains at $width x $height", blank == pixels())
        }
    }

    @Test fun decorativeMissingArtDoesNotFallBackToMetadataText() {
        render("text")
        val blank = pixels()
        ui.runOnIdle { drum.strip = ReelStrip.resting("Unknown system", center, "Unknown genre") }
        assertTrue("only center text is meaningful, even when decoration art cannot load", blank == pixels())
    }

    @Test fun centerRetainsTitlesAndClassifications() {
        for ((kind, title) in listOf("game" to ReelLabels.title("Mario Kart 8 (USA).wud"),
            "badge" to ReelLabels.shortPlatform("super-nintendo"), "symbol" to "Racing")) {
            ui.runOnIdle { center = title; captions = true }
            render(kind)
            val correct = pixels()
            if (kind != "game") {
                ui.runOnIdle { captions = false }
                assertFalse("real $kind caption stays visible", correct == pixels())
            }
            ui.runOnIdle { drum.strip = ReelStrip.resting("bottom", "", "top"); center = "" }
            ui.onNodeWithContentDescription("Reel").assertIsDisplayed()
            assertTrue("center paints its own label or title", correct !=
                ui.onNodeWithContentDescription("Reel").captureToImage().toPixelMap().let { image ->
                    buildList {
                        for (y in 0 until image.height) for (x in 0 until image.width) add(image[x, y].hashCode())
                    }
                })
        }
        assertEquals("Mario Kart 8", ReelLabels.title("Mario Kart 8 (USA).wud"))
        assertEquals("Nintendo 3DS", ReelLabels.platform("nintendo-3ds"))
    }

    @Test fun centerMissingGenreStillReportsUnknownGenre() = runBlocking {
        val game = ReelGame("881-owned", "Mario Kart 8", "wii-u", 7)
        val machine = SlotMachine(listOf(game), genreOf = { null }, random = Random(881))
        val landed = machine.pull() as SpinResult.Landed
        assertEquals(null, landed.genre)
        val label = landed.genre ?: ui.activity.getString(R.string.reel_unknown_genre)
        assertEquals("Unknown genre", label)
        ui.runOnIdle { center = label }
        render("genre")
        ui.onNodeWithContentDescription("Reel: Unknown genre").assertIsDisplayed()
        val withLabel = pixels()
        capture("reel881-center-unknown.png")
        ui.runOnIdle { captions = false }
        assertFalse("unknown center caption remains painted", withLabel == pixels())

        val width = 160
        val height = 116
        ui.runOnIdle { captions = true }
        render("genre", width, height, font = 2f, painted = true)
        val largeCaption = pixels()
        ui.runOnIdle { captions = false }
        val noCaption = pixels()
        val halfRow = height * DrumGeometry.offset(0.5f) / 2
        val upperEnd = (height / 2f - halfRow).toInt() * width
        val lowerStart = ((height / 2f + halfRow).toInt() + 1) * width
        assertFalse("the large label remains visible", largeCaption == noCaption)
        assertTrue("the label leaves the upper row unchanged", largeCaption.take(upperEnd) == noCaption.take(upperEnd))
        assertTrue("the label leaves the lower row unchanged", largeCaption.drop(lowerStart) == noCaption.drop(lowerStart))

        // A real unknown remains the selected game, with no inferred classification or target rewrite.
        machine.settle(landed)
        assertEquals(game, machine.playable())
        assertTrue(withLabel.isNotEmpty())
    }

    @Test fun deterministicOutcomesAndStripsPreserveIdentityAndLaunchKeys() = runBlocking {
        val pool = listOf(ReelGame("881-a", "Alpha", "nes", 5),
            ReelGame("881-b", "Beta", "super-nintendo", 6), ReelGame("881-c", "Gamma", "nes", 7))
        val machine = SlotMachine(pool, genreOf = { if (it.id == "881-b") "Racing" else null }, random = Random(881))
        val outcomes = (1..24).map {
            val result = machine.pull() as SpinResult.Landed
            assertEquals(null, machine.playable())
            val strip = ReelFiller.strip("", "start", result.game.title,
                Decade.of(result.game.platformId), 5, Random(it))
            assertEquals(result.game.title, strip.rows[strip.landing])
            val original = strip.rows.toList()
            ui.runOnIdle { center = result.game.title }
            render("game")
            pixels()
            assertEquals(original, strip.rows)
            machine.settle(result)
            assertEquals(pool.single { it.id == result.game.id }, machine.playable())
            result.game.let { game -> "${game.id}/${game.platformId}/${game.identityLinkRevision}" }
        }
        println("REEL881_OUTCOMES=" + outcomes.joinToString(","))
        assertEquals(12, outcomes.count { it.contains("super-nintendo") })
        assertEquals(12, outcomes.count { it.contains("/nes/") })
    }
}
