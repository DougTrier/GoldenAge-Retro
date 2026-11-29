/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedArtUseTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun separatesBoxArtAndProviderAlternativesFromOtherMedia() {
        val root = temp.newFolder("scraped")
        val files = mapOf("game/box" to 10, "game/box3d" to 20, "game/box.libretro" to 30,
            "game/box.screenscraper" to 40, "game/screenshot" to 50, "game/logo.igdb" to 60,
            "game/details.json" to 7, "game/video" to 80, "game/manual.screenscraper" to 90,
            "game/box.new" to 3)
        for ((name, bytes) in files) File(root, name).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(bytes))
        }
        assertEquals(DownloadedArtUse(box = 100, images = 110, details = 10, extras = 170),
            StorageCare.downloadedArt(root))
        assertEquals(files.values.sum().toLong(), StorageCare.downloadedArt(root).let { it.art + it.extras })
    }

    @Test fun linkedNeighborsAreExcludedAndAnEmptyFolderIsZero() {
        val root = temp.newFolder("scraped")
        assertEquals(DownloadedArtUse(), StorageCare.downloadedArt(root))
        val outside = temp.newFile("outside").apply { writeBytes(ByteArray(200)) }
        val game = File(root, "game").apply { mkdir() }
        val link = File(game, "box").toPath()
        // Windows may require an elevated shell for symlinks. Android has separate device coverage.
        try { Files.createSymbolicLink(link, outside.toPath()) }
        catch (_: java.io.IOException) { org.junit.Assume.assumeTrue(false) }
        assertEquals(DownloadedArtUse(), StorageCare.downloadedArt(root))
        assertEquals(200L, outside.length())
    }
}
