/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ScrapedMedia
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T26 (INV-26).
/**
 * Baseline 622: a copy shown once gives its scraped art to the kept game only when that game has none; the copy keeps
 * its own, and a kept game's own art is never replaced. Uses fresh game IDs in the app's own scraped folder, removed
 * afterwards.
 */
@RunWith(AndroidJUnit4::class)
class ScrapedMediaAdoptTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "scraped")
    private val copy = UUID.randomUUID().toString()
    private val kept = UUID.randomUUID().toString()
    private val box = byteArrayOf(1, 2, 3)

    private fun art(game: String, bytes: ByteArray) = File(root, game).apply { mkdirs() }.resolve("box").writeBytes(bytes)

    @After fun clean() { listOf(copy, kept).forEach { File(root, it).deleteRecursively() } }

    @Test fun aKeptGameWithoutArtTakesTheCopysAndTheCopyKeepsItsOwn() {
        art(copy, box)
        assertTrue(ScrapedMedia(context).adopt(copy, kept))
        assertArrayEquals(box, File(root, "$kept/box").readBytes())
        assertArrayEquals(box, File(root, "$copy/box").readBytes())
    }

    @Test fun aKeptGamesOwnArtIsNeverReplaced() {
        art(copy, box)
        art(kept, byteArrayOf(9))
        assertFalse(ScrapedMedia(context).adopt(copy, kept))
        assertArrayEquals(byteArrayOf(9), File(root, "$kept/box").readBytes())
    }
}
