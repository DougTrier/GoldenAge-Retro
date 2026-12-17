/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-834 (baseline 1145): Steam's pictures by the names its store service gives (measured 2026-11-05: Quake III Arena,
 * 2200, plain names; Bejeweled 2 Deluxe, 3300, a hashed library cover and no background), only from Steam's own image
 * host, never under another game's ID, and never a name that could climb out of the game's folder.
 */
class SteamStoreArt1145Test {
    private val quake = "steam/apps/2200/\${FILENAME}?t=1782164859"

    @Test fun onlyAnExplicitMissingPictureIsReportedAsNoMatch() {
        val invalid = "Not an image".encodeToByteArray()
        val truncatedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
            0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xde.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4e, 0x44,
            0xae.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        assertEquals(FreeArtOutcome.NotFound, SteamStoreArt.pictureFailure(404, invalid))
        assertEquals(FreeArtOutcome.Unavailable, SteamStoreArt.pictureFailure(200, truncatedPng))
        assertNull(SteamStoreArt.pictureFailure(200, png))
        for (status in listOf(null, 200, 403, 429, 500, 503)) {
            assertEquals(FreeArtOutcome.Unavailable, SteamStoreArt.pictureFailure(status, invalid))
        }
    }

    @Test fun plainAndHashedNamesBecomeAddressesOnSteamsOwnHost() {
        assertEquals("https://shared.steamstatic.com/store_item_assets/steam/apps/2200/library_600x900_2x.jpg?t=1782164859",
            SteamStoreArt.pictureUrl(quake, "library_600x900_2x.jpg", 2200))
        assertEquals("https://shared.steamstatic.com/store_item_assets/steam/apps/3300/" +
            "64606211d25dabe9831f1cca884b8ccc0ba896c6/library_capsule_2x.jpg",
            SteamStoreArt.pictureUrl("steam/apps/3300/\${FILENAME}", "64606211d25dabe9831f1cca884b8ccc0ba896c6/library_capsule_2x.jpg", 3300))
    }

    @Test fun hostileAnswersGiveNoAddress() {
        assertNull("another game's format", SteamStoreArt.pictureUrl("steam/apps/730/\${FILENAME}", "header.jpg", 2200))
        assertNull("a longer ID that starts the same", SteamStoreArt.pictureUrl("steam/apps/22001/\${FILENAME}", "header.jpg", 2200))
        assertNull("a format pointing elsewhere", SteamStoreArt.pictureUrl("https://evil.example/\${FILENAME}", "header.jpg", 2200))
        assertNull("anything after the stamp", SteamStoreArt.pictureUrl("$quake&x=1", "header.jpg", 2200))
        for (name in listOf("../../../x.jpg", "a/b.jpg", "header.exe", "header.jpg?x", "", "%2e%2e/header.jpg",
            "64606211d25dabe9831f1cca884b8ccc0ba896c/x.jpg", "x".repeat(65) + ".jpg")) {
            assertNull("refused: [$name]", SteamStoreArt.pictureUrl(quake, name, 2200))
        }
    }

    @Test fun onlySteamsStoreImageHostIsAllowed() {
        assertTrue(SteamStoreArt.pictureAllowed("https://shared.steamstatic.com/store_item_assets/steam/apps/2200/header.jpg"))
        for (url in listOf("http://shared.steamstatic.com/store_item_assets/steam/apps/2200/header.jpg",
            "https://shared.steamstatic.com.evil.example/store_item_assets/steam/apps/2200/header.jpg",
            "https://shared.steamstatic.com/store_item_assets/steam/apps/2200/../../x.jpg",
            "https://evil.example/store_item_assets/steam/apps/2200/header.jpg")) {
            assertFalse(url, SteamStoreArt.pictureAllowed(url))
        }
    }

    /** INV-834: with the store service refused, Steam's plain names on its own host, best first, lacking kinds only. */
    @Test fun withoutTheStoreServiceThePlainNamesAreTriedBestFirst() {
        val plain = SteamStoreArt.plainCandidates(2200, setOf(MediaKind.BOX, MediaKind.FANART))
        assertEquals(listOf("https://shared.steamstatic.com/store_item_assets/steam/apps/2200/library_600x900_2x.jpg",
            "https://shared.steamstatic.com/store_item_assets/steam/apps/2200/library_600x900.jpg"), plain[MediaKind.BOX])
        assertEquals(listOf("https://shared.steamstatic.com/store_item_assets/steam/apps/2200/library_hero.jpg"), plain[MediaKind.FANART])
        assertTrue(plain.values.flatten().all(SteamStoreArt::pictureAllowed))
        assertEquals(setOf(MediaKind.FANART), SteamStoreArt.plainCandidates(2200, setOf(MediaKind.FANART)).keys)
    }

    @Test fun onlyLackingKindsThatSteamListsAreChosenBestFirst() {
        val names = mapOf("library_capsule" to "library_600x900.jpg", "library_capsule_2x" to "library_600x900_2x.jpg",
            "library_hero" to "library_hero.jpg")
        val all = setOf(MediaKind.BOX, MediaKind.FANART)
        val chosen = SteamStoreArt.choose(quake, names, 2200, all)
        assertTrue(chosen.getValue(MediaKind.BOX).endsWith("/library_600x900_2x.jpg?t=1782164859"))
        assertTrue(chosen.getValue(MediaKind.FANART).endsWith("/library_hero.jpg?t=1782164859"))
        assertEquals("a kind the game has is never asked for", setOf(MediaKind.FANART),
            SteamStoreArt.choose(quake, names, 2200, setOf(MediaKind.FANART)).keys)
        assertEquals("Bejeweled 2 lists no background", setOf(MediaKind.BOX), SteamStoreArt.choose("steam/apps/3300/\${FILENAME}",
            mapOf("library_capsule_2x" to "64606211d25dabe9831f1cca884b8ccc0ba896c6/library_capsule_2x.jpg"), 3300, all).keys)
    }
}
