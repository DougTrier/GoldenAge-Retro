/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T09/T01/T02 on real files (baseline 513): names a Linux file system accepts but that trip scanners elsewhere
 * (Unicode normalization twins, direction overrides, control characters, newlines, format strings, statement
 * fragments, 255-byte names, reserved Windows names), a link leading out of the folder, a backslash in a name, and a
 * folder too large for one bounded listing. Every case keeps the source bytes and never reconciles the library as empty;
 * legal names become games exactly once.
 */
@RunWith(AndroidJUnit4::class)
class ScanHostileDiskNamesTest {
    private val hostile = listOf(
        "Pok\u00E9mon Gold.gbc", // NFC
        "Poke\u0301mon Gold.gbc", // NFD twin: a different file, never merged with the first
        "\u202Ecod.evil.gbc",
        "Tab\tand\u0007bell.gbc",
        "Line\nbreak.gbc",
        "'; DROP TABLE game_identity;--.gbc",
        "%s%n%x%08x.gbc",
        "..leading dots.gbc",
        " leading and trailing space .gbc",
        "\uD83C\uDFAE controller.gbc",
        "L".repeat(251) + ".gbc",
        "\u3042".repeat(83) + ".gbc",
        "zero\u200Dwidth\uFEFFjoin.gbc",
        "CON.gbc",
        "nul.gbc",
        "\u0130stanbul.gbc",
        "istanbul.gbc",
        "\u007Fdelete.gbc",
    )

    private fun document(f: OwnedFolderScanFixture, relative: String) = "${f.treeDocumentId}/$relative"

    /** INV-09, INV-155, INV-01, INV-03 (T09, T01, T03): each legal hostile name is one game, read through its own URI, never changed. */
    @Test fun hostileButLegalFileNamesAreEachPublishedOnceAndNeverChanged() = runBlocking {
        withOwnedFolderScanFixture { f ->
            hostile.forEachIndexed { index, name ->
                assertTrue("fixture name fits a Linux file name: $index", name.toByteArray(Charsets.UTF_8).size <= 255)
                f.cartridge("Hostile/$name", "H$index")
            }
            repeat(3) { f.cartridge("Plain/Plain $it.gbc", "PLAIN$it") }
            f.register()
            val before = f.snapshot()

            val status = f.scan()
            assertTrue("a hostile name never stops the scan: $status", OwnedFolderScanFixture.claimsComplete(status))
            val dispositions = f.dispositions()
            hostile.forEachIndexed { index, name ->
                val id = document(f, "Hostile/$name")
                assertEquals("hostile name $index is a game", "visible", dispositions[id])
                assertTrue("hostile name $index was read through its own URI", (f.opened[id] ?: 0) >= 1)
            }
            val ids = f.projectedGameIds()
            assertEquals("every file is one game", hostile.size + 3, ids.size)
            assertEquals("no game is multiplied", ids.size, ids.distinct().size)
            assertEquals((status as LibraryScanStatus.Published).gameCount, ids.size.toLong())
            val cards = f.browseCards()
            assertEquals(ids, cards.map { it.gameId.toString() }.sorted())
            for (card in cards) {
                assertFalse("a stored title never carries a NUL", card.displayTitle?.contains('\u0000') == true)
                val group = card.alphaGroup
                if (group != null) assertTrue("one letter bucket, got [$group]", group.codePointCount(0, group.length) == 1)
            }
            val twins = cards.filter { it.sourceDocumentId in setOf(document(f, "Hostile/${hostile[0]}"), document(f, "Hostile/${hostile[1]}")) }
            assertEquals("normalization twins stay two games", 2, twins.map { it.gameId }.distinct().size)
            assertTrue(f.countsAgree())
            assertEquals("no source file changed", before, f.snapshot())
            assertTrue("an unchanged rescan stays up to date", f.scan() is LibraryScanStatus.UpToDate)
            assertEquals(before, f.snapshot())
        }
    }

    /**
     * INV-01, INV-02, INV-09 (T01, T02, T09): a link to a file or folder outside the chosen folder is never followed or
     * read; the folder is not reported scanned, the published library stays whole, and once the link is gone the
     * next scan publishes the same games.
     */
    @Test fun aLinkLeavingTheFolderIsNeverFollowedAndTheLibraryIsKept() = runBlocking {
        withOwnedFolderScanFixture { f ->
            repeat(6) { f.cartridge("Games/Game $it.gbc", "GAME$it") }
            f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            val ids = f.projectedGameIds()
            val outside = File(f.context.filesDir, "imp0606-outside-${UUID.randomUUID()}")
            try {
                assertTrue(outside.mkdir())
                RandomAccessFileWriter.cartridge(File(outside, "secret.gbc"), "SECRET")
                val outsideBefore = OwnedFolderScanFixture.treeSnapshot(outside.toPath())
                for ((link, target) in listOf("Games/escape.gbc" to File(outside, "secret.gbc"), "Games/escape-folder" to outside)) {
                    Os.symlink(target.path, f.file(link).path)
                    val before = f.snapshot()
                    val status = f.scan()
                    assertFalse("a folder holding an escaping link is never reported scanned: $status",
                        OwnedFolderScanFixture.claimsComplete(status))
                    assertEquals("the published games stay [$link]", ids, f.projectedGameIds())
                    assertEquals(ids, f.browseCards().map { it.gameId.toString() }.sorted())
                    assertTrue(f.countsAgree())
                    assertTrue("nothing behind the link was opened: ${f.opened.keys}", f.opened.keys.none { "escape" in it || "secret" in it })
                    assertEquals("the folder and the link are unchanged", before, f.snapshot())
                    assertEquals("the outside file is unchanged", outsideBefore, OwnedFolderScanFixture.treeSnapshot(outside.toPath()))
                    assertTrue("only the link is removed", f.file(link).delete())
                    Thread.sleep(RETRY_WAIT)
                    val again = f.scan()
                    assertTrue("with the link gone the folder scans again: $again", OwnedFolderScanFixture.claimsComplete(again))
                    assertEquals("with the same games", ids, f.projectedGameIds())
                }
                assertTrue("the link target survived", File(outside, "secret.gbc").isFile)
            } finally { OwnedFolderScanFixture.deleteTree(outside.toPath()) }
        }
    }

    /**
     * INV-02, INV-01 (T02, T01): a name with a backslash (legal on Linux, refused by the owned-folder containment rule)
     * never escapes and never empties the library; once renamed away, the folder scans again with the same games.
     */
    @Test fun aBackslashNameNeverEscapesAndNeverEmptiesTheLibrary() = runBlocking {
        withOwnedFolderScanFixture { f ->
            repeat(6) { f.cartridge("Games/Game $it.gbc", "GAME$it") }
            f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            val ids = f.projectedGameIds()
            f.cartridge("Games/back\\slash.gbc", "BACK")
            val before = f.snapshot()
            val status = f.scan()
            assertFalse("not reported scanned: $status", OwnedFolderScanFixture.claimsComplete(status))
            assertEquals("the published games stay", ids, f.projectedGameIds())
            assertTrue(f.countsAgree())
            assertEquals(before, f.snapshot())
            f.remove("Games/back\\slash.gbc")
            Thread.sleep(RETRY_WAIT)
            val again = f.scan()
            assertTrue("with the name gone the folder scans again: $again", OwnedFolderScanFixture.claimsComplete(again))
            assertEquals(ids, f.projectedGameIds())
        }
    }

    /**
     * INV-09, INV-02 (T09, T02): a folder whose listing exceeds the provider's 2,000,000-character bound is refused as a
     * whole, never truncated and never taken as empty; the published games stay until the folder fits again.
     */
    @Test fun aFolderBeyondTheBoundedListingIsRefusedAndNeverEmptied() = runBlocking {
        withOwnedFolderScanFixture { f ->
            repeat(10) { f.cartridge("Big/Game $it.gbc", "GAME$it") }
            f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            val ids = f.projectedGameIds()
            assertEquals(10, ids.size)
            // The provider counts each child's document ID plus its name; size the filler past the bound from that rule.
            val nameLength = 240
            val perEntry = document(f, "Big/").length + nameLength * 2
            val fillers = LISTING_BOUND / perEntry + 25
            repeat(fillers) { index ->
                val prefix = "filler-${index.toString().padStart(6, '0')}-"
                FileOutputStream(f.file("Big/" + prefix + "x".repeat(nameLength - prefix.length - 4) + ".txt")).use { it.write(1) }
            }
            val before = f.snapshot()
            val status = f.scan()
            assertFalse("an over-bound folder is never reported scanned: $status", OwnedFolderScanFixture.claimsComplete(status))
            assertNotEquals("and never published as empty", 0, f.projectedGameIds().size)
            assertEquals("the published games stay", ids, f.projectedGameIds())
            assertNotNull(f.browseHead())
            assertTrue(f.countsAgree())
            assertEquals(before, f.snapshot())
            f.file("Big").listFiles()?.filter { it.name.startsWith("filler-") }?.forEach { assertTrue(it.delete()) }
            Thread.sleep(RETRY_WAIT)
            assertTrue("once the folder fits it scans again", OwnedFolderScanFixture.claimsComplete(f.scan()))
            assertEquals(ids, f.projectedGameIds())
        }
    }

    /** Writes a cartridge outside the fixture folder, for the link target only. */
    private object RandomAccessFileWriter {
        fun cartridge(target: File, title: String) = java.io.RandomAccessFile(target, "rw").use {
            it.write(OwnedFolderScanFixture.cartridgeHeader(title)); it.setLength(OwnedFolderScanFixture.CARTRIDGE_BYTES)
        }
    }

    private companion object {
        /** The scan's provider retry backoff starts at 1 s and doubles (MidScanFailureTest waits the same). */
        const val RETRY_WAIT = 2_500L
        /** OwnedGameDocumentsProvider's per-listing character bound. */
        const val LISTING_BOUND = 2_000_000
    }
}
