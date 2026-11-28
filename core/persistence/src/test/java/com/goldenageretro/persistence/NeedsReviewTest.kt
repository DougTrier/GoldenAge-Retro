/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedsReviewTest {

    private var next = 0

    private fun card(name: String?, folder: String?, classification: String, platform: String?, root: String = "root-a",
        disposition: String = "visible"): LibraryPublishedCard {
        val id = "game-${next++}"
        val entry = LibraryProjectionEntryRow("build", id, root, "doc-$id", "generation", null, disposition, classification,
            platform, null, null, 0, null)
        return LibraryPublishedCard(LibraryProjectionSelections.Effective(entry, null, disposition, 0), name, folder)
    }

    @Test
    fun `unresolved files group by root, folder and extension with the table's systems as suggestions`() {
        val model = NeedsReview.from(listOf(
            card("b.ISO", "downloads", "NeedsPlatform", null), card("a.iso", "downloads", "NeedsPlatform", null),
            card("c.iso", "other", "NeedsPlatform", null), card("d.iso", "downloads", "NeedsPlatform", null, root = "root-b"),
            card("README", "downloads", "NeedsPlatform", null),
        ))
        assertEquals(4, model.unresolved.size)
        val downloads = model.unresolved.first { it.rootId == "root-a" && it.folderDocumentId == "downloads" && it.key == ".iso" }
        assertEquals(listOf("a.iso", "b.ISO"), downloads.files.map { it.displayName })
        assertTrue(downloads.likelySystems.containsAll(listOf("gamecube", "playstation-2", "psp")))
        assertEquals(downloads.likelySystems.sorted(), downloads.likelySystems)
        assertEquals(emptyList<String>(), model.unresolved.single { it.key == "" }.likelySystems)
        assertEquals(5, model.unresolvedCount); assertFalse(model.empty)
    }

    @Test
    fun `disputes and folder mismatches are listed apart and counted exactly`() {
        val model = NeedsReview.from(listOf(
            card("Zelda.gba", "gb", "FolderMismatch", "gameboy-advance"), card("Metroid.gba", "gb", "FolderMismatch", "gameboy-advance"),
            card("Alpha.gbc", "gb", "MappingDisputed", "gameboy", disposition = "review"),
            card("Ok.gb", "gb", "SingleSystemExtension", "gameboy"),
        ))
        assertEquals(2, model.mismatchCount); assertEquals(1, model.disputedCount); assertEquals(0, model.unresolvedCount)
        assertEquals("gameboy-advance", model.mismatched.single().key)
        assertEquals(listOf("Metroid.gba", "Zelda.gba"), model.mismatched.single().files.map { it.displayName })
    }

    @Test
    fun `ignored and suppressed entries are never review items and an all-resolved snapshot is empty`() {
        val model = NeedsReview.from(listOf(
            card("cover.png", "snes", "NonGameFile", null, disposition = "ignored"),
            card("track.bin", "psx", "NeedsPlatform", null, disposition = "suppressed"),
            card("Kart.sfc", "snes", "ValidatedReader", "super-nintendo"),
        ))
        assertTrue(model.empty)
        assertTrue(NeedsReview.from(emptyList()).empty)
    }

    @Test
    fun `the same cards in any order give the same model`() {
        val cards = listOf(card("b.iso", "x", "NeedsPlatform", null), card("a.iso", "x", "NeedsPlatform", null),
            card("z.cue", "y", "NeedsPlatform", null), card("m.gba", "gb", "FolderMismatch", "gameboy-advance"))
        val expected = NeedsReview.from(cards)
        repeat(5) { assertEquals(expected, NeedsReview.from(cards.shuffled(kotlin.random.Random(it)))) }
    }

    @Test
    fun `a single-system extension in another system's folder is recognised as a mismatch`() {
        val result = PlatformRecognition.decide("zelda.gba", listOf("gb")) as PlatformRecognitionResult.Recognised
        assertEquals("gameboy", result.mismatchFolderPlatform)
    }
}
