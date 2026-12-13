/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import com.goldenageretro.launcher.SourceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/**
 * Baseline 1051 (INV-632): BIOS files found anywhere on storage by checksum, whatever their name; other apps' private
 * folders never entered; names alone never recognised. Fixture bytes stand in for BIOS images, which cannot ship.
 */
class BiosScanTest {
    @get:Rule val temp = TemporaryFolder()

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private val ps1 = ByteArray(4096) { (it * 7).toByte() }
    private val ps2 = ByteArray(8192) { (it * 13).toByte() }
    private val identity = object : BiosIdentity {
        val read = ArrayList<Long>()
        override val sizes = setOf(4096L, 8192L, 131072L)
        override fun platforms(size: Long, md5: String): Set<String> {
            read += size
            return when (md5) { md5(ps1) -> setOf("playstation"); md5(ps2) -> setOf("playstation-2"); else -> emptySet() }
        }
    }

    private fun file(path: String, bytes: ByteArray) = File(temp.root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    @Test fun aBiosIsRecognisedByItsContentsWhateverItIsCalled() {
        file("Emulation/BIOS/psx/scph5501.bin", ps1)
        file("Download/something renamed.dat", ps2)
        file("Games/ps2/SCPH-39001_BIOS_V7_USA_160.BIN", ps2)
        val result = BiosScan.scan(listOf(temp.root), identity, 1L, { true })
        assertEquals(setOf("scph5501.bin", "something renamed.dat", "SCPH-39001_BIOS_V7_USA_160.BIN"),
            result.found.filter { it.platforms.isNotEmpty() }.map { it.name }.toSet())
        assertEquals(setOf("playstation-2"), result.found.single { it.name == "something renamed.dat" }.platforms)
        assertTrue(result.complete)
    }

    @Test fun aNameAloneIsNeverRecognised() {
        file("bios/saturn_bios.bin", ByteArray(4096) { 1 })
        file("Roms/[BIOS] Sega CD (USA).md", ByteArray(10))
        file("Roms/notes.txt", ByteArray(4096))
        val result = BiosScan.scan(listOf(temp.root), identity, 1L, { true })
        assertEquals(setOf("saturn_bios.bin", "[BIOS] Sega CD (USA).md"), result.found.map { it.name }.toSet())
        assertTrue("named, not recognised", result.found.all { it.platforms.isEmpty() })
    }

    @Test fun otherAppsPrivateFoldersAreNeverEntered() {
        file("Android/data/com.github.stenzek.duckstation/files/bios/scph5501.bin", ps1)
        file("Android/obb/x/scph5501.bin", ps1)
        file("Android/media/kept/scph5501.bin", ps1)
        val result = BiosScan.scan(listOf(temp.root), identity, 1L, { true })
        assertEquals(listOf("media"), result.found.map { File(it.path).parentFile!!.parentFile!!.name })
    }

    @Test fun aGameTheSizeOfABiosIsNotRead() {
        file("Games/gba/Big Game.gba", ByteArray(131072))
        file("Games/gb/[BIOS] boot.gb", ByteArray(4096) { 2 })
        identity.read.clear()
        BiosScan.scan(listOf(temp.root), identity, 1L, { true })
        assertEquals("only the small one is read", listOf(4096L), identity.read)
    }

    @Test fun aStoppedLookSaysSo() {
        file("a/scph5501.bin", ps1)
        assertTrue(!BiosScan.scan(listOf(temp.root), identity, 1L, { false }).complete)
    }

    @Test fun aFailedSaveKeepsTheNewResultVisibleAcrossLateReadsAndCanBeRetried() {
        file("bios/scph5501.bin", ps1)
        val previous = BiosScan.Result(1L, 3, emptyList(), true)
        assertSame(previous, BiosInventory().withStored(previous).result)
        val fresh = BiosScan.scanAndSave(listOf(temp.root), identity, { true }, {}) { false }
        assertFalse(fresh.saved)
        assertEquals("scph5501.bin", fresh.result?.found?.single()?.name)
        assertSame(fresh, fresh.withStored(previous))
        var saved: BiosScan.Result? = null
        val retried = BiosScan.scanAndSave(listOf(temp.root), identity, { true }, {}) { saved = it; true }
        assertTrue(retried.saved)
        assertSame(saved, retried.result)
        assertSame(retried, retried.withStored(previous))
    }

    @Test fun cancellationInsideOneDirectoryNeverPublishesAnInventory() {
        file("first.bin", ps1)
        file("second.bin", ps2)
        assertThrows(CancellationException::class.java) {
            BiosScan.scanAndSave(listOf(temp.root), identity, { identity.read.isEmpty() }, {}) {
                error("Cancelled scan reached the store")
            }
        }
        assertEquals(1, identity.read.size)
    }

    @Test fun noReadableVolumesOrMissingCatalogCannotEraseTheLastScan() {
        val empty = object : BiosIdentity {
            override val sizes = emptySet<Long>()
            override fun platforms(size: Long, md5: String) = emptySet<String>()
        }
        assertThrows(IOException::class.java) {
            BiosScan.scanAndSave(emptyList(), identity, { true }, {}) { error("Missing storage saved") }
        }
        assertThrows(IOException::class.java) {
            BiosScan.scanAndSave(listOf(temp.root), empty, { true }, {}) { error("Empty catalog saved") }
        }
    }

    @Test fun aDisconnectedVolumeLeavesPartialResultsOnScreenOnly() {
        file("bios/scph5501.bin", ps1)
        val roots = listOf(temp.root, File(temp.root, "removed"))
        val page = BiosScan.scanAndSave(roots, identity, { true }, {}) { error("Partial scan saved") }
        assertFalse(page.saved)
        val partial = requireNotNull(page.result)
        assertFalse(partial.complete)
        assertEquals("scph5501.bin", partial.found.single().name)
    }

    @Test fun eachLibrarySystemWithAKnownBiosGetsARow() {
        val found = listOf(BiosScan.Found("/s/scph5501.bin", "scph5501.bin", setOf("playstation")),
            BiosScan.Found("/s/odd_bios.bin", "odd_bios.bin", emptySet()))
        val result = BiosScan.Result(1L, 10, found, true)
        val rows = BiosStatus.rows(listOf("playstation" to 251L, "saturn" to 49L, "nes" to 820L, "playstation-2" to 0L),
            result, setOf("playstation", "saturn", "playstation-2"))
        assertEquals(listOf("playstation", "saturn"), rows.map { it.platformId })
        assertEquals(listOf("scph5501.bin"), rows[0].present.map { it.name })
        assertTrue("not found", rows[1].present.isEmpty())
        assertEquals(listOf("odd_bios.bin"), BiosStatus.unrecognised(result).map { it.name })
    }

    /** INV-632, INV-631: the real table loads, and the page's words never say where to get a BIOS. */
    @Test fun theTableLoadsAndThePageNeverSourcesABios() {
        val asset = SourceRule.structural("src/main/assets/${BiosCatalog.ASSET}",
            rule = "the BIOS table names files, never a source")
        assertTrue("libretro credited and its license named", asset.lineSequence().takeWhile { it.startsWith("#") }
            .joinToString(" ").let { it.contains("libretro-database") && it.contains("CC BY-SA 4.0") })
        BiosCatalog.load(asset)
        assertTrue(BiosCatalog.count > 400)
        assertEquals(setOf("playstation"), BiosCatalog.platforms(524288, "490f666e1afb15b7362b406ed1cea246"))
        assertEquals(setOf("saturn"), BiosCatalog.platforms(524288, "af5828fdff51384f99b3c4926be27762"))
        assertTrue(4194304L in BiosCatalog.sizes)
        val strings = SourceRule.structural("src/main/res/values/resources-bios1051.xml",
            rule = "the BIOS page never says where to get one").lowercase()
        for (word in listOf("http", "download", "get it", "website", "buy", "where to find")) {
            assertTrue("never sources a BIOS: $word", !strings.contains(word))
        }
    }
}
