/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * docs/critical/PLATFORM-EVIDENCE.md acceptance through the real scan controller, evidence phase, preparation and
 * projection. Headers are constructed, not copied; the fixture provider serves their bytes.
 */
@RunWith(AndroidJUnit4::class)
class PlatformEvidenceScanTest {
    private fun cartridge(colourFlag: Int, romSizeCode: Int = 0): ByteArray {
        val bytes = ByteArray(32 * 1024 shl romSizeCode)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = colourFlag.toByte(); bytes[0x148] = romSizeCode.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private fun library(): Map<String, ByteArray> {
        val broken = cartridge(0xC0).also { it[0x134] = 'X'.code.toByte() }
        return linkedMapOf(
            "Alpha.gbc" to cartridge(0xC0),
            "Beta.gb" to cartridge(0x80),
            "Short.gb" to cartridge(0xC0).copyOf(0x100),
            "Bad.gb" to broken,
            "Wrong.gb" to cartridge(0xC0).copyOf(48 * 1024),
            "Plain.gba" to ByteArray(32 * 1024),
            "Quest.nes" to nes(),
            "Kart.sfc" to snes(),
        )
    }

    /** 256 KiB LoROM image: header at 7FC0h, map mode 20h, size code 8, checksum pair summing to FFFFh. */
    private fun snes(): ByteArray = ByteArray(256 * 1024).also {
        it[0x7FD5] = 0x20; it[0x7FD7] = 8
        it[0x7FDC] = 0xCB.toByte(); it[0x7FDD] = 0xED.toByte(); it[0x7FDE] = 0x34; it[0x7FDF] = 0x12
    }

    /** iNES: 16-byte header, 2 x 16 KiB PRG, 1 x 8 KiB CHR = 40976 bytes. */
    private fun nes(): ByteArray = ByteArray(40976).also {
        byteArrayOf(0x4E, 0x45, 0x53, 0x1A).copyInto(it); it[4] = 2; it[5] = 1
    }

    @Test fun validatedHeaderProjectsItsPlatformWhileEverythingUncertainStaysNeedsPlatform() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.roots(1)
            val entries = entries(f, finish(f, prepare(f)))
            val alpha = entry(entries, "Alpha.gbc")
            assertEquals("ValidatedReader", alpha.classification); assertEquals("gameboy-color", alpha.platformId)
            assertEquals("visible", alpha.disposition); assertNull(alpha.mappingId); assertNull(alpha.mappingRevision)
            val quest = entry(entries, "Quest.nes")
            assertEquals("ValidatedReader", quest.classification); assertEquals("nes", quest.platformId)
            assertEquals("super-nintendo", entry(entries, "Kart.sfc").platformId)
            // Colour-enhanced runs on both machines, so the header does not narrow it; it does not contradict the
            // `.gb` extension either, so the single-system extension decides (INV-132 as amended, baseline 18).
            val beta = entry(entries, "Beta.gb")
            assertEquals("SingleSystemExtension", beta.classification); assertEquals("gameboy", beta.platformId)
            assertEquals("visible", beta.disposition); assertNull(beta.mappingId)
            // A reader that refused the file contradicts its name, so the name never decides.
            for (name in listOf("Short.gb", "Bad.gb", "Wrong.gb", "Plain.gba")) {
                val other = entry(entries, name)
                assertEquals(name, "NeedsPlatform", other.classification); assertNull(name, other.platformId)
            }
            assertEquals(mapOf("Alpha.gbc" to "Validated|gameboy-color", "Beta.gb" to "Validated|gameboy|gameboy-color",
                "Short.gb" to "InvalidStructure|", "Bad.gb" to "InvalidStructure|", "Wrong.gb" to "InvalidStructure|",
                "Quest.nes" to "Validated|nes", "Plain.gba" to "InvalidStructure|", "Kart.sfc" to "Validated|super-nintendo"), evidence(f))
            // Every file here has a pinned reader; the all-zero .gba fails its fixed byte and complement.
            assertEquals(8, f.flatOpens.get())
        }
    }

    @Test fun unchangedFilesAreNotReadAgainAndKeepTheirResult() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.roots(1)
            val first = finish(f, prepare(f))
            val revisions = revisions(f)
            val second = finish(f, prepare(f), first)
            assertEquals(8, f.flatOpens.get())
            assertEquals(revisions, revisions(f))
            assertEquals("gameboy-color", entry(entries(f, second), "Alpha.gbc").platformId)
        }
    }

    @Test fun aChangedObservationReplacesItsEvidence() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.roots(1)
            val first = finish(f, prepare(f))
            // Same name, new bytes and size: now colour-enhanced, so no longer narrowed.
            f.flatFiles = library() + ("Alpha.gbc" to cartridge(0x80, romSizeCode = 1))
            val second = finish(f, prepare(f), first)
            assertEquals("Validated|gameboy|gameboy-color", evidence(f).getValue("Alpha.gbc"))
            assertEquals(2L, revisions(f).getValue("Alpha.gbc"))
            // No longer narrowed by the header, but not contradicted: the `.gbc` extension decides.
            val changed = entry(entries(f, second), "Alpha.gbc")
            assertEquals("SingleSystemExtension", changed.classification); assertEquals("gameboy-color", changed.platformId)
        }
    }

    @Test fun aContradictedMappingStaysInEffectAndIsFlaggedForTheUserToDecide() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.roots(1)
            val first = finish(f, prepare(f))
            // Doug's example: a folder mapped to Game Boy that holds a colour-only cartridge.
            val record = mapping(f, "root-0", ManualMappingScope.Root, "gameboy")
            val entries = entries(f, finish(f, prepare(f), first))
            val alpha = entry(entries, "Alpha.gbc")
            assertEquals("MappingDisputed", alpha.classification); assertEquals("gameboy", alpha.platformId)
            assertEquals("review", alpha.disposition); assertEquals(record.mappingId.toString(), alpha.mappingId)
            // The proven answer the prompt will offer stays in the evidence, not in the entry.
            assertEquals("Validated|gameboy-color", evidence(f).getValue("Alpha.gbc"))
            // Colour-enhanced runs on the mapped machine: agreement, no flag.
            val beta = entry(entries, "Beta.gb")
            assertEquals("ManualMapping", beta.classification); assertEquals("visible", beta.disposition)
            // A proven NES cartridge in a folder mapped to Game Boy is disputed, never moved.
            val quest = entry(entries, "Quest.nes")
            assertEquals("MappingDisputed", quest.classification); assertEquals("gameboy", quest.platformId)
            // Refused or absent evidence never disputes a user's choice.
            for (name in listOf("Short.gb", "Bad.gb", "Wrong.gb", "Plain.gba")) {
                assertEquals(name, "ManualMapping", entry(entries, name).classification)
            }
        }
    }

    @Test fun providerFailuresAndChangedFilesRecordNothingAndDoNotStopTheScan() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.flatOpenFails = setOf("Alpha.gbc"); f.flatMetadataChanges = setOf("Beta.gb"); f.roots(1)
            val first = finish(f, prepare(f)); val entries = entries(f, first)
            assertFalse(evidence(f).containsKey("Alpha.gbc")); assertFalse(evidence(f).containsKey("Beta.gb"))
            // With no evidence recorded, nothing contradicts the `.gbc` extension, which decides meanwhile.
            val unread = entry(entries, "Alpha.gbc")
            assertEquals("SingleSystemExtension", unread.classification); assertEquals("gameboy-color", unread.platformId)
            assertEquals(6, evidence(f).size)
            // The next scan retries only what is missing, and then succeeds.
            f.flatOpenFails = emptySet(); f.flatMetadataChanges = emptySet()
            val opened = f.flatOpens.get()
            val again = entries(f, finish(f, prepare(f), first))
            assertEquals(opened + 2, f.flatOpens.get())
            assertEquals("gameboy-color", entry(again, "Alpha.gbc").platformId)
        }
    }

    @Test fun malformedStoredEvidenceRefusesProjectionInsteadOfReadingAsAbsent() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library(); f.roots(1)
            val action = prepare(f)
            f.store.assetTransaction {
                usePrepared("UPDATE source_format_evidence SET platformIds='gameboy-color|gameboy' WHERE documentId LIKE '%Alpha.gbc'") { it.step() }
            }
            val p = LibraryProjectionProgress.forStore(f.store)
            try {
                // Evidence changed after preparation, so the epoch fence refuses first; either way nothing is published.
                val result = p.begin(action)
                assertFalse("Expected refusal, got $result", result is LibraryProjectionResult.Found && result.state.phase == "coverage")
            } finally { p.close() }
            assertEquals(0L, f.count("library_projection_head"))
        }
    }

    /** Device storage and an SD card: two roots on separate volumes with nested system folders (baseline 18). */
    private fun volumes(f: LibraryScanFixture) {
        val rlo = String(Character.toChars(0x202E))
        f.separateAuthorities = true
        f.treeFiles = mapOf(
            "root-0" to linkedMapOf(
                "psx/Game A.chd" to "FILE A".toByteArray(),
                "psx/USA/Disc 1/Game B.chd" to "FILE B".toByteArray(),
                "Downloads/Game C.iso" to ByteArray(64),
                "Roms/Game D.z64" to ByteArray(64),
                "gb/Game E.z64" to ByteArray(64),
                "p${rlo}sx/Game F.chd" to "FILE F".toByteArray(),
                "gb/Short.gb" to cartridge(0xC0).copyOf(0x100),
                "Sony PS1/Game H.chd" to "FILE H".toByteArray(),
                "Downloads/README.md" to "# notes".toByteArray(),
            ),
            "root-1" to linkedMapOf(
                "psx/Game G.chd" to "FILE G".toByteArray(),
                "snes/Kart.sfc" to snes(),
                "Nintendo Game Cube/Game I.7z" to ByteArray(64),
                "Sony Genesis/Game J.zip" to ByteArray(64),
                "Commodore 64/Game K.d64" to ByteArray(64),
                "Doom/Game L.wad" to ByteArray(64),
            ),
        )
    }

    /** Tree document IDs carry their root, so one ID names one file on one volume. */
    private fun file(entries: List<LibraryProjectionEntryRow>, root: String, path: String) =
        entries.single { it.documentId == "$root-file-$path" }

    @Test fun systemFoldersAndSingleSystemExtensionsDecideOnDeviceStorageAndSdCard() = runBlocking {
        withLibraryScanFixture { f ->
            volumes(f); f.roots(2)
            val entries = entries(f, finish(f, prepare(f)))
            fun check(root: String, path: String, classification: String, platform: String?) {
                val e = file(entries, root, path)
                assertEquals(path, classification, e.classification); assertEquals(path, platform, e.platformId)
                assertNull(path, e.mappingId)
            }
            // A recognised system folder decides a shared extension, on either volume and through deeper folders.
            check("root-0", "psx/Game A.chd", "FolderAndExtension", "playstation")
            check("root-0", "psx/USA/Disc 1/Game B.chd", "FolderAndExtension", "playstation")
            check("root-1", "psx/Game G.chd", "FolderAndExtension", "playstation")
            // A shared extension outside any system folder is never assigned.
            check("root-0", "Downloads/Game C.iso", "NeedsPlatform", null)
            // A single-system extension decides wherever it is, including inside another system's folder.
            check("root-0", "Roms/Game D.z64", "SingleSystemExtension", "nintendo-64")
            // ...and there it is playable but flagged for confirmation (baseline 22).
            check("root-0", "gb/Game E.z64", "FolderMismatch", "nintendo-64")
            // A folder name carrying a right-to-left override is never recognised.
            check("root-0", "p${String(Character.toChars(0x202E))}sx/Game F.chd", "NeedsPlatform", null)
            // The header reader refused this file, which contradicts its name and folder, so neither decides.
            check("root-0", "gb/Short.gb", "NeedsPlatform", null)
            // Full names and maker prefixes (table revision 2); an archive in a system folder belongs to it; a maker
            // word in front of another maker's system is not recognised.
            check("root-0", "Sony PS1/Game H.chd", "FolderAndExtension", "playstation")
            check("root-1", "Nintendo Game Cube/Game I.7z", "FolderAndExtension", "gamecube")
            check("root-1", "Sony Genesis/Game J.zip", "NeedsPlatform", null)
            // Table revision 3: systems beyond any one library, and extensions ordinary files share.
            check("root-1", "Commodore 64/Game K.d64", "FolderAndExtension", "c64")
            check("root-1", "Doom/Game L.wad", "FolderAndExtension", "doom")
            // A document is not a game: listed as ignored, never reviewed (baseline 19).
            check("root-0", "Downloads/README.md", "NonGameFile", null)
            // A header proof still outranks the folder.
            check("root-1", "snes/Kart.sfc", "ValidatedReader", "super-nintendo")
            assertTrue(entries.filter { it.classification !in setOf("NeedsPlatform", "NonGameFile") }.all { it.disposition == "visible" })
            assertTrue(entries.filter { it.classification == "NonGameFile" }.all { it.disposition == "ignored" })
        }
    }

    /** Non-game files beside games on one volume (IMPLEMENTATION-BASELINE-19). */
    private val sdSave = "n3ds/sdmc/Nintendo 3DS/${"0".repeat(32)}/${"0".repeat(32)}" +
        "/title/00040000/00030700/data"
    private val nandSave = "n3ds/nand/data/${"0".repeat(32)}/extdata/00048000/F000000B"

    private fun nonGames(f: LibraryScanFixture) {
        f.treeFiles = mapOf("root-0" to linkedMapOf(
            "Downloads/README.md" to "# notes".toByteArray(),
            "snes/.nomedia" to ByteArray(0),
            "snes/Game.srm" to ByteArray(8192),
            "snes/._Game.sfc" to ByteArray(4096),
            "Photos/cover.png" to ByteArray(64),
            "pico8/cart.png" to ByteArray(64),
            "snes/Kart.sfc" to snes(),
            "Downloads/Game C.iso" to ByteArray(64),
            "$sdSave/00000001.metadata" to ByteArray(32),
            "$sdSave/00000001/system2.dat" to ByteArray(32),
            "$nandSave/metadata" to ByteArray(32),
            "n3ds/shaders/opengl/transferable/0004000000030700.bin" to ByteArray(32),
            "n3ds/sysdata/play_time.bin" to ByteArray(32),
            "n3ds/0004000000030700.bin" to ByteArray(32),
            "${sdSave.substringBeforeLast('/')}/content/00000000.app" to ByteArray(32),
        ))
    }

    @Test fun nonGameFilesArePublishedAsIgnoredAndListedButNeverLibraryCards() = runBlocking {
        for (version in listOf(1L, 2L)) withLibraryScanFixture { f ->
            nonGames(f); f.roots(1)
            val action = prepare(f)
            val built = publish(f, action, version)
            val entries = entries(f, built)
            val ignored = setOf("Downloads/README.md", "snes/.nomedia", "snes/Game.srm", "snes/._Game.sfc",
                "Photos/cover.png", "$sdSave/00000001.metadata", "$sdSave/00000001/system2.dat", "$nandSave/metadata",
                "n3ds/shaders/opengl/transferable/0004000000030700.bin", "n3ds/sysdata/play_time.bin")
            for (path in ignored) {
                val e = file(entries, "root-0", path)
                assertEquals("$version $path", "NonGameFile", e.classification); assertEquals("$version $path", "ignored", e.disposition)
                assertNull(path, e.platformId); assertNull(path, e.mappingId)
            }
            // A system folder whose system uses the extension keeps the file a game; review is unaffected.
            assertEquals("pico-8", file(entries, "root-0", "pico8/cart.png").platformId)
            assertEquals("NeedsPlatform", file(entries, "root-0", "Downloads/Game C.iso").classification)
            assertEquals("super-nintendo", file(entries, "root-0", "snes/Kart.sfc").platformId)
            // The published reader lists every ignored file and never shows one as a Library card or counts it.
            val reader = LibraryPublishedReader.forStore(f.store)
            var page = reader.begin() as LibraryPublishedResult.Page
            val cards = page.cards.toMutableList(); val listed = page.ignoredEntries.toMutableList()
            while (true) {
                val token = page.nextToken ?: break
                page = reader.next(token) as LibraryPublishedResult.Page
                cards += page.cards; listed += page.ignoredEntries
            }
            val prefix = "root-0-file-"
            assertEquals(ignored, listed.map { it.base.documentId.removePrefix(prefix) }.toSet())
            assertTrue(cards.none { it.entry.base.documentId.removePrefix(prefix) in ignored })
            assertEquals(5L, page.snapshot.all.entryCount)
            assertTrue(cards.any { it.entry.base.documentId.endsWith("n3ds/0004000000030700.bin") })
            assertTrue(cards.any { it.entry.base.documentId.endsWith("content/00000000.app") })
        }
    }

    private fun cue() = "FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n".toByteArray()

    @Test fun anAssembledDiscGameInASystemFolderTakesTheFolderRuleAndItsTrackStaysSuppressed() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("psx"); f.roots(1)
            val built = publish(f, prepare(f), 2L)
            val entries = entries(f, built)
            val game = entries.single { it.documentId == "root-0-entry" }
            assertEquals("FolderAndExtension", game.classification); assertEquals("playstation", game.platformId)
            assertEquals("visible", game.disposition); assertNotNull(game.candidateGameId); assertNull(game.reason)
            assertEquals("suppressed", entries.single { it.documentId == "root-0-bin" }.disposition)
            assertEquals(1L, (LibraryPublishedReader.forStore(f.store).begin() as LibraryPublishedResult.Page).snapshot.all.entryCount)
        }
    }

    @Test fun anAssembledDiscGameOutsideASystemFolderStillNeedsAPlatform() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("Downloads"); f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("NeedsPlatform", game.classification); assertNull(game.platformId); assertNotNull(game.candidateGameId)
        }
    }

    /** A raw MODE1/2352 track whose first sector carries [mark]: sync, header, then the user data. */
    private fun track(mark: String): ByteArray = ByteArray(4096).also {
        for (i in 1..10) it[i] = 0xFF.toByte()
        mark.toByteArray(Charsets.ISO_8859_1).copyInto(it, 16)
    }

    /**
     * IMP-32.19, INV-791: an assembled cue sheet takes the system its first data track proves, outside any system
     * folder too; a track with no mark changes nothing (it still needs a system), and the sheet's own bytes never decide.
     */
    @Test fun aCueSheetsOwnTrackNamesItsSystem1121() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("Downloads"); f.entryDisplayName = "game.cue"; f.data = cue()
            f.prefixDocuments = mapOf("root-0-entry" to cue(), "root-0-bin" to track("SEGA SEGASATURN "))
            f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("ValidatedReader", game.classification); assertEquals("saturn", game.platformId)
            assertEquals("visible", game.disposition)
        }
    }

    /** INV-804: a PC Engine CD in one file: its data track follows audio, and is read where its INDEX 01 says. */
    @Test fun aSingleFilePcEngineCdIsReadAtItsDataTrack1126() = runBlocking {
        withLibraryScanFixture { f ->
            val sheet = listOf("FILE \"game.bin\" BINARY", " TRACK 01 AUDIO", " INDEX 01 00:00:00", " TRACK 02 MODE1/2352",
                " INDEX 01 00:02:00", "").joinToString("\n").toByteArray()
            val bin = ByteArray(152 * 2352).also { "PC Engine CD-ROM SYSTEM".toByteArray().copyInto(it, 151 * 2352 + 16 + 32) }
            f.folderDepth = 1; f.folderNames = listOf("Downloads"); f.entryDisplayName = "game.cue"; f.data = sheet
            f.prefixDocuments = mapOf("root-0-entry" to sheet, "root-0-bin" to bin); f.binSize = bin.size.toLong()
            f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("ValidatedReader", game.classification); assertEquals("pc-engine-cd", game.platformId)
        }
    }

    /** INV-804: a PC Engine CD in a CHD is read through its hunk map, only at its data track. */
    @Test fun aPcEngineCdChdIsReadThroughItsMap1126() = runBlocking {
        withLibraryScanFixture { f ->
            // AV-01: a map with a flipped bit, and one cut short, are not trusted; the scan carries on.
            val damaged = ChdTestImage.pcEngineCd("PC Engine CD-ROM SYSTEM").also { it[it.size - 120] = (it[it.size - 120].toInt() xor 0x40).toByte() }
            val cut = ChdTestImage.pcEngineCd("PC Engine CD-ROM SYSTEM").let { it.copyOf(it.size - 100) }
            f.treeFiles = mapOf("root-0" to linkedMapOf("Downloads/Gate.chd" to ChdTestImage.pcEngineCd("PC Engine CD-ROM SYSTEM"),
                "Downloads/Plain.chd" to ChdTestImage.pcEngineCd("NO MARK IN THIS SECTOR!"),
                "Downloads/Damaged.chd" to damaged, "Downloads/Cut.chd" to cut))
            f.roots(1)
            val entries = entries(f, finish(f, prepare(f)))
            val gate = file(entries, "root-0", "Downloads/Gate.chd")
            assertEquals("ValidatedReader", gate.classification); assertEquals("pc-engine-cd", gate.platformId)
            for (name in listOf("Plain", "Damaged", "Cut")) {
                val other = file(entries, "root-0", "Downloads/$name.chd")
                assertEquals(name, "NeedsPlatform", other.classification); assertNull(name, other.platformId)
            }
        }
    }

    /** INV-806: a sheet that writes "TRACK 1" and "INDEX 1" (a PC Engine CD set of Doug's) reads as one with "01". */
    @Test fun aSheetWithSingleDigitNumbersIsReadAsOneDisc1127() = runBlocking {
        withLibraryScanFixture { f ->
            val sheet = listOf("FILE \"game.bin\" BINARY", "   TRACK 1 MODE1/2352", "   INDEX 1 00:00:00", "").joinToString("\r\n").toByteArray()
            f.folderDepth = 1; f.folderNames = listOf("Downloads"); f.entryDisplayName = "game.cue"; f.data = sheet
            f.prefixDocuments = mapOf("root-0-entry" to sheet, "root-0-bin" to track("SEGA SEGASATURN "))
            f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("ValidatedReader", game.classification); assertEquals("saturn", game.platformId)
        }
    }

    /** INV-807: a CloneCD set with its own cue sheet is one game; its .ccd and .sub are companions, not games. */
    @Test fun aCloneCdSetBesideItsCueSheetIsOneGame1127() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("pcenginecd"); f.entryDisplayName = "game.cue"; f.data = cue()
            f.flatFiles = mapOf("game.ccd" to "[CloneCD]\r\nVersion=3\r\n".toByteArray(), "game.sub" to ByteArray(96),
                "other.ccd" to "[CloneCD]\r\nVersion=3\r\n".toByteArray())
            f.roots(1)
            val entries = entries(f, finish(f, prepare(f)))
            assertEquals("the sheet is the game", "visible", entries.single { it.documentId == "root-0-entry" }.disposition)
            val ccd = entry(entries, "game.ccd")
            assertEquals("NonGameFile", ccd.classification); assertEquals("ignored", ccd.disposition)
            assertEquals("ignored", entry(entries, "game.sub").disposition)
            // A .ccd with no sheet of its own name is still a game.
            assertEquals("visible", entry(entries, "other.ccd").disposition)
        }
    }

    /** INV-807: a CloneCD set with no cue sheet is its .ccd; the .img beside it is a companion. */
    @Test fun aCloneCdSetWithoutASheetIsItsCcd1127() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf("pcenginecd/Solo.ccd" to "[CloneCD]\r\n".toByteArray(),
                "pcenginecd/Solo.img" to ByteArray(4096), "pcenginecd/Solo.sub" to ByteArray(96), "pcenginecd/Alone.img" to ByteArray(4096)))
            f.roots(1)
            val entries = entries(f, finish(f, prepare(f)))
            assertEquals("visible", file(entries, "root-0", "pcenginecd/Solo.ccd").disposition)
            val img = file(entries, "root-0", "pcenginecd/Solo.img")
            assertEquals("NonGameFile", img.classification); assertEquals("ignored", img.disposition)
            assertEquals("an .img alone is still a game", "visible", file(entries, "root-0", "pcenginecd/Alone.img").disposition)
        }
    }

    @Test fun aCueSheetWhoseTrackHasNoMarkStillNeedsASystem1121() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("Downloads"); f.entryDisplayName = "game.cue"; f.data = cue()
            f.prefixDocuments = mapOf("root-0-entry" to cue(), "root-0-bin" to track("NOTHING HERE"))
            f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("NeedsPlatform", game.classification); assertNull(game.platformId)
        }
    }

    /** INV-794: a published game's own file, so its system can be changed from its page; an unknown game has none. */
    @Test fun aPublishedGamesFileIsFoundForItsPage1121() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = mapOf("Quest.nes" to nes()); f.roots(1)
            publish(f, prepare(f), 2L)
            val entry = f.store.assetTransaction {
                usePrepared("SELECT gameId, documentId FROM library_projection_entry WHERE documentId LIKE '%Quest.nes'") {
                    check(it.step()); it.getText(0) to it.getText(1)
                }
            }
            val file = NeedsReviewService.forStore(f.store).fileOf(entry.first)
            assertEquals(entry.second, file?.documentId); assertEquals("Quest.nes", file?.name)
            assertNull(NeedsReviewService.forStore(f.store).fileOf(UUID.randomUUID().toString()))
        }
    }

    @Test fun aCueSheetInASaturnFolderIsSaturn() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 2; f.folderNames = listOf("Sega Saturn", "USA"); f.entryDisplayName = "game.cue"; f.data = cue(); f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("FolderAndExtension", game.classification); assertEquals("saturn", game.platformId)
        }
    }

    @Test fun anUnresolvedDescriptorInASystemFolderStaysInReviewWithItsReason() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("psx"); f.entryDisplayName = "game.cue"; f.data = "not a cue".toByteArray(); f.roots(1)
            val game = entries(f, finish(f, prepare(f))).single { it.documentId == "root-0-entry" }
            assertEquals("NeedsPlatform", game.classification); assertEquals("review", game.disposition); assertNotNull(game.reason)
        }
    }

    @Test fun aUserMappingOnAnAssembledDiscGameOutranksItsFolder() = runBlocking {
        withLibraryScanFixture { f ->
            f.folderDepth = 1; f.folderNames = listOf("psx"); f.roots(1)
            val first = finish(f, prepare(f))
            val record = f.mapping(f.currentCandidates().single(), ManualMappingScope.ContentSet, "saturn")
            val game = entries(f, finish(f, prepare(f), first)).single { it.documentId == "root-0-entry" }
            assertEquals("ManualMapping", game.classification); assertEquals("saturn", game.platformId)
            assertEquals(record.mappingId.toString(), game.mappingId)
        }
    }

    /** A games folder picked directly, holding shared-extension files at its top and one level down (baseline 21). */
    private suspend fun pickedFolder(f: LibraryScanFixture, name: String?): List<LibraryProjectionEntryRow> {
        f.treeFiles = mapOf("root-0" to linkedMapOf("Game.zip" to ByteArray(64), "Game.bin" to ByteArray(64),
            "USA/Other.zip" to ByteArray(64)))
        if (name != null) f.rootNames = mapOf("root-0" to name)
        f.roots(1)
        return entries(f, finish(f, prepare(f)))
    }

    @Test fun thePickedFolderNamedAsASystemDecidesItsFiles() = runBlocking {
        for (name in listOf("snes", "Nintendo Super Nintendo", "Super Famicom")) withLibraryScanFixture { f ->
            val entries = pickedFolder(f, name)
            for (path in listOf("Game.zip", "Game.bin", "USA/Other.zip")) {
                val e = file(entries, "root-0", path)
                assertEquals("$name $path", "FolderAndExtension", e.classification); assertEquals("$name $path", "super-nintendo", e.platformId)
            }
            assertTrue(f.rootNameQueries.get() >= 1)
            val label = f.store.assetTransaction { usePrepared("SELECT displayName FROM scan_root_label") { check(it.step()); it.getText(0) } }
            assertEquals(name, label)
        }
    }

    @Test fun anUnnamedHostileOrUnreadablePickedFolderDecidesNothingAndTheScanStillCompletes() = runBlocking {
        for (case in listOf("absent", "hostile", "fails", "Games")) withLibraryScanFixture { f ->
            if (case == "fails") f.rootNameFails = true
            val entries = pickedFolder(f, when (case) {
                "hostile" -> "sn${String(Character.toChars(0x202E))}es"
                "absent", "fails" -> null
                else -> case
            })
            for (path in listOf("Game.zip", "Game.bin", "USA/Other.zip")) {
                assertEquals("$case $path", "NeedsPlatform", file(entries, "root-0", path).classification)
            }
            val labels = f.count("scan_root_label")
            assertEquals(case, if (case == "absent" || case == "fails") 0L else 1L, labels)
        }
    }

    @Test fun needsReviewGroupsUnresolvedFilesAndListsFolderMismatchesFromThePublishedLibrary() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf(
                "Downloads/B.iso" to ByteArray(64), "Downloads/A.iso" to ByteArray(64), "Downloads/C.cso" to ByteArray(64),
                "gb/Mario.z64" to ByteArray(64), "n64/Kart.z64" to ByteArray(64), "Downloads/notes.txt" to "x".toByteArray(),
            ))
            f.roots(1)
            publish(f, prepare(f), 2L)
            val reader = LibraryPublishedReader.forStore(f.store)
            var page = reader.begin() as LibraryPublishedResult.Page
            val cards = page.cards.toMutableList()
            while (true) { val token = page.nextToken ?: break; page = reader.next(token) as LibraryPublishedResult.Page; cards += page.cards }
            val model = NeedsReview.from(cards)
            // Two .iso files share one decision; the .cso is its own group; the text file is ignored, not reviewed.
            assertEquals(listOf(".cso", ".iso"), model.unresolved.map { it.key })
            assertEquals(listOf("A.iso", "B.iso"), model.unresolved.single { it.key == ".iso" }.files.map { it.displayName })
            assertTrue(model.unresolved.single { it.key == ".iso" }.likelySystems.containsAll(listOf("gamecube", "playstation-2", "psp")))
            assertEquals(3, model.unresolvedCount); assertEquals(0, model.disputedCount)
            // A Nintendo 64 game in the Game Boy folder is playable and listed for confirmation; one in its own folder is not.
            // (A 64-byte .gba would be refused by its pinned header reader and stay unresolved, never decided by name.)
            assertEquals(1, model.mismatchCount)
            assertEquals(listOf("Mario.z64"), model.mismatched.single().files.map { it.displayName })
            assertEquals("nintendo-64", model.mismatched.single().key)
            assertTrue(cards.any { it.sourceDisplayName == "Mario.z64" && it.entry.base.platformId == "nintendo-64" })
            assertEquals(5L, page.snapshot.all.entryCount)
            // The published snapshot counts exactly what Needs review lists (baseline 46).
            assertEquals((model.unresolvedCount + model.disputedCount + model.mismatchCount).toLong(), page.snapshot.needsReview)
        }
    }

    /** A choice for one exact file (baseline 23); [expected] is the revision being replaced, null for a new choice. */
    private suspend fun fileMapping(f: LibraryScanFixture, documentId: String, platform: String?, mappingId: UUID = UUID.randomUUID(),
        expected: Long? = null): ManualMappingRecord {
        val root = f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, "root-0"); check(it.step()); it.getText(0) }
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(documentId.toByteArray()).joinToString("") { "%02x".format(it) }
        val change = ManualMappingChange(UUID.randomUUID(), mappingId, UUID.fromString(root), ManualMappingScope.Source, digest, null,
            documentId, platform, expected)
        return (f.store.manualMappings().record(change) as ManualMappingResult.Recorded).value
    }

    @Test fun aChoiceForOneFileDecidesOnlyThatFileAndOutranksTheRootRule() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf("Downloads/A.iso" to ByteArray(64), "Downloads/B.iso" to ByteArray(64),
                "Photos/cover.png" to ByteArray(64)))
            f.roots(1)
            val first = finish(f, prepare(f))
            val one = fileMapping(f, "root-0-file-Downloads/A.iso", "playstation-2")
            val second = finish(f, prepare(f), first)
            var entries = entries(f, second)
            assertEquals("ManualMapping", file(entries, "root-0", "Downloads/A.iso").classification)
            assertEquals("playstation-2", file(entries, "root-0", "Downloads/A.iso").platformId)
            assertEquals(one.mappingId.toString(), file(entries, "root-0", "Downloads/A.iso").mappingId)
            assertEquals("NeedsPlatform", file(entries, "root-0", "Downloads/B.iso").classification)
            // A root rule covers the rest, but never the file the user set one by one.
            mapping(f, "root-0", ManualMappingScope.Root, "psp")
            // "This is a game": a file choice turns an ignored file into a game.
            fileMapping(f, "root-0-file-Photos/cover.png", "pico-8")
            val third = finish(f, prepare(f), second)
            entries = entries(f, third)
            assertEquals("playstation-2", file(entries, "root-0", "Downloads/A.iso").platformId)
            assertEquals("psp", file(entries, "root-0", "Downloads/B.iso").platformId)
            val cover = file(entries, "root-0", "Photos/cover.png")
            assertEquals("ManualMapping", cover.classification); assertEquals("pico-8", cover.platformId); assertEquals("visible", cover.disposition)
            // Clearing the file choice hands the file back to the root rule; nothing else changes.
            fileMapping(f, "root-0-file-Downloads/A.iso", null, one.mappingId, one.revision)
            entries = entries(f, finish(f, prepare(f), third))
            assertEquals("psp", file(entries, "root-0", "Downloads/A.iso").platformId)
            assertEquals("ManualMapping", file(entries, "root-0", "Downloads/A.iso").classification)
        }
    }

    /** "Apply to all": one folder plus one extension (baseline 23 part 2, Doug's option (a)). */
    private suspend fun folderTypeMapping(f: LibraryScanFixture, folderDocumentId: String, extension: String, platform: String): ManualMappingRecord {
        val root = f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, "root-0"); check(it.step()); it.getText(0) }
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("$folderDocumentId|$extension".toByteArray()).joinToString("") { "%02x".format(it) }
        val change = ManualMappingChange(UUID.randomUUID(), UUID.randomUUID(), UUID.fromString(root), ManualMappingScope.AncestorExtension,
            digest, null, folderDocumentId, platform, null, extension)
        return (f.store.manualMappings().record(change) as ManualMappingResult.Recorded).value
    }

    @Test fun applyToAllCoversThatFolderAndTypeIncludingFilesAddedLaterButNeverOverridesAOneFileChoice() = runBlocking {
        withLibraryScanFixture { f ->
            val tree = linkedMapOf("Downloads/A.iso" to ByteArray(64), "Downloads/B.iso" to ByteArray(64), "Downloads/C.cso" to ByteArray(64),
                "Other/E.iso" to ByteArray(64))
            f.treeFiles = mapOf("root-0" to tree); f.roots(1)
            val first = finish(f, prepare(f))
            folderTypeMapping(f, "root-0-dir-Downloads", ".iso", "playstation-2")
            fileMapping(f, "root-0-file-Downloads/B.iso", "gamecube")
            // A whole-folder choice is less specific than the folder-and-type one.
            val rootId = f.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, "root-0"); check(it.step()); it.getText(0) }
            }
            (f.store.manualMappings().record(ManualMappingChange(UUID.randomUUID(), UUID.randomUUID(), UUID.fromString(rootId),
                ManualMappingScope.Ancestor, "c".repeat(64), null, "root-0-dir-Downloads", "psp", null)) as ManualMappingResult.Recorded)
            // A new .iso arrives in Downloads before the next scan.
            f.treeFiles = mapOf("root-0" to LinkedHashMap(tree).also { it["Downloads/D.iso"] = ByteArray(64) })
            val entries = entries(f, finish(f, prepare(f), first))
            assertEquals("playstation-2", file(entries, "root-0", "Downloads/A.iso").platformId)
            assertEquals("playstation-2", file(entries, "root-0", "Downloads/D.iso").platformId)
            assertEquals("gamecube", file(entries, "root-0", "Downloads/B.iso").platformId)
            assertEquals("psp", file(entries, "root-0", "Downloads/C.cso").platformId)
            assertEquals("NeedsPlatform", file(entries, "root-0", "Other/E.iso").classification)
            assertEquals("ManualMapping", file(entries, "root-0", "Downloads/D.iso").classification)
        }
    }

    /**
     * INV-788: Ignored files lists a file under the reason the scan ignored it for, folders included. Found 2026-11-04 on
     * the Thor: 23,781 files inside PS3 game folders (INV-611) read "Other files", beside a second "Other files" group.
     */
    @Test fun ignoredFilesNameTheFolderRuleThatIgnoredThem1119() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf(
                "PS3/Racer [BLUS00001]/PS3_GAME/USRDIR/data.pak" to ByteArray(64),
                "PS3/Racer [BLUS00001]/PS3_GAME/USRDIR/movies/intro.bik" to ByteArray(64),
                "PS3/Racer [BLUS00001]/PS3_GAME/PARAM.SFO" to ByteArray(64),
                "Downloads/notes.txt" to "x".toByteArray()))
            f.roots(1)
            publish(f, prepare(f), 2L)
            val snapshot = (NeedsReviewService.forStore(f.store).load() as NeedsReviewService.Load.Ready).snapshot
            assertEquals(4, snapshot.ignoredCount)
            assertEquals(setOf("data.pak", "intro.bik", "PARAM.SFO"),
                snapshot.ignored.single { it.reason == "GameData" }.files.map { it.name }.toSet())
            assertEquals(listOf("notes.txt"), snapshot.ignored.single { it.reason == "Document" }.files.map { it.name })
            assertTrue("nothing the scan ignored for a reason reads as Other", snapshot.ignored.none { it.reason == "Other" })
        }
    }

    /**
     * INV-793: the Settings counts and Needs review share one read of a published library, and opening it again is
     * immediate; the Ignored list's own read is separate. A choice and its rescan publish anew, so the next read is fresh
     * (the test below).
     */
    @Test fun oneReadServesTheCountsAndTheListUntilTheLibraryChanges1121() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf("Downloads/A.iso" to ByteArray(64), "Photos/cover.png" to ByteArray(64)))
            f.roots(1)
            publish(f, prepare(f), 2L)
            val service = NeedsReviewService.forStore(f.store)
            val counts = service.load(groupIgnored = false)
            assertTrue(counts is NeedsReviewService.Load.Ready)
            assertSame("the list reuses the counts' read", counts, NeedsReviewService.forStore(f.store).load(groupIgnored = false))
            val ignored = service.load(groupIgnored = true)
            assertNotSame(counts, ignored)
            assertEquals((counts as NeedsReviewService.Load.Ready).snapshot.ignoredCount,
                (ignored as NeedsReviewService.Load.Ready).snapshot.ignoredCount)
        }
    }

    @Test fun needsReviewServiceLoadsChoosesAndUndoesThroughTheOrdinaryScanAndPublication() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf("Downloads/A.iso" to ByteArray(64), "Downloads/B.iso" to ByteArray(64),
                "Downloads/C.cso" to ByteArray(64), "Photos/cover.png" to ByteArray(64)))
            f.roots(1)
            val service = NeedsReviewService.forStore(f.store)
            assertEquals(NeedsReviewService.Load.NoLibrary, service.load())
            publish(f, prepare(f), 2L)
            fun ready(load: NeedsReviewService.Load) = (load as NeedsReviewService.Load.Ready).snapshot
            var snapshot = ready(service.load())
            assertEquals(3, snapshot.unresolvedCount); assertEquals(1, snapshot.ignoredCount)
            assertEquals("Image", snapshot.ignored.single().reason)
            val isoGroup = snapshot.unresolved.single { it.key == ".iso" }
            assertTrue(isoGroup.likelySystems.any { it.platformId == "playstation-2" && it.displayName == "PlayStation 2" })
            // Apply to all: both .iso files move into the Library after the ordinary scan and publication.
            val first = (service.chooseGroup(isoGroup, "playstation-2") as NeedsReviewService.Result.Recorded).choice
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(listOf(".cso"), snapshot.unresolved.map { it.key }); assertEquals(1, snapshot.unresolvedCount)
            // Choosing again for the same group revises the same rule; the first choice is now stale.
            val second = (service.chooseGroup(isoGroup, "gamecube") as NeedsReviewService.Result.Recorded).choice
            assertEquals(NeedsReviewService.Result.Conflict, service.undo(first))
            // "This is a game" for an ignored file.
            val cover = snapshot.ignored.single().files.single()
            assertTrue(service.chooseFile(cover, "pico-8") is NeedsReviewService.Result.Recorded)
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(0, snapshot.ignoredCount)
            // Undo reverts only the latest choice: the .iso files go back to the first choice, not to Needs review.
            assertTrue(service.undo(second) is NeedsReviewService.Result.Recorded)
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(listOf(".cso"), snapshot.unresolved.map { it.key })
            // Undoing a first choice returns its files to Needs review.
            val cso = (service.chooseGroup(snapshot.unresolved.single(), "psp") as NeedsReviewService.Result.Recorded).choice
            publish(f, prepare(f), 2L)
            assertTrue(ready(service.load()).empty)
            assertTrue(service.undo(cso) is NeedsReviewService.Result.Recorded)
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(listOf(".cso"), snapshot.unresolved.map { it.key }); assertFalse(snapshot.empty)
        }
    }

    @Test fun headerDisagreementsCanBeKeptOrResolvedAndNewEvidenceAsksAgain() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = library() + ("Gamma.gbc" to cartridge(0xC0).also { it[0x135] = 'Z'.code.toByte(); it[0x14D] = GameBoyHeaderReader.headerChecksum(it).toByte() })
            f.roots(1)
            val service = NeedsReviewService.forStore(f.store)
            publish(f, prepare(f), 2L)
            mapping(f, "root-0", ManualMappingScope.Root, "gameboy")
            publish(f, prepare(f), 2L)
            fun ready(load: NeedsReviewService.Load) = (load as NeedsReviewService.Load.Ready).snapshot
            var snapshot = ready(service.load())
            // Two colour-only cartridges share one header answer; the NES and SNES cartridges are their own groups.
            val colour = snapshot.disputed.single { g -> g.headerSystems.map { it.platformId } == listOf("gameboy-color") }
            assertEquals(listOf("Alpha.gbc", "Gamma.gbc"), colour.files.map { it.name }); assertEquals("gameboy", colour.key)
            assertTrue(snapshot.disputed.any { g -> g.headerSystems.map { it.platformId } == listOf("nes") })
            assertEquals(4, snapshot.disputedCount)
            // "Keep Game Boy": the choice stays and the flag clears for exactly these files.
            assertTrue(service.keepChoice(colour) is NeedsReviewService.Result.Recorded)
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(2, snapshot.disputedCount)
            var built = publish(f, prepare(f), 2L)
            assertEquals("ManualMapping", entry(entries(f, built), "Alpha.gbc").classification)
            assertEquals("gameboy", entry(entries(f, built), "Alpha.gbc").platformId)
            // New header evidence for Alpha (changed bytes) asks again; Gamma's answer still holds.
            f.flatFiles = f.flatFiles + ("Alpha.gbc" to cartridge(0xC0, romSizeCode = 1))
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            assertEquals(listOf("Alpha.gbc"), snapshot.disputed.single { g -> g.headerSystems.any { it.platformId == "gameboy-color" } }.files.map { it.name })
            // Make both colour games disputed again by a new root choice revision, then "Use Game Boy Color" for both.
            f.store.assetTransaction { usePrepared("DELETE FROM mapping_dispute_ack") { it.step() } }
            publish(f, prepare(f), 2L)
            snapshot = ready(service.load())
            val both = snapshot.disputed.single { g -> g.headerSystems.map { it.platformId } == listOf("gameboy-color") }
            assertEquals(2, both.files.size)
            val use = (service.useHeaderSystem(both, "gameboy-color") as NeedsReviewService.Result.Recorded).choice
            built = publish(f, prepare(f), 2L)
            assertEquals("gameboy-color", entry(entries(f, built), "Gamma.gbc").platformId)
            assertEquals(2, ready(service.load()).disputedCount)
            // Gamma is changed again afterwards: undo reverts Alpha only and reports it honestly.
            assertTrue(service.chooseFile(both.files.single { it.name == "Gamma.gbc" }, "gameboy") is NeedsReviewService.Result.Recorded)
            assertEquals(NeedsReviewService.Result.Partial(1, 2), service.undo(use))
            built = publish(f, prepare(f), 2L)
            assertEquals("MappingDisputed", entry(entries(f, built), "Alpha.gbc").classification)
            assertEquals("gameboy", entry(entries(f, built), "Gamma.gbc").platformId)
        }
    }

    @Test fun aUserMappingKeepsANonGameNamedFileAGame() = runBlocking {
        withLibraryScanFixture { f ->
            nonGames(f); f.roots(1)
            val first = finish(f, prepare(f))
            mapping(f, "root-0", ManualMappingScope.Root, "super-nintendo")
            val entries = entries(f, finish(f, prepare(f), first))
            val save = file(entries, "root-0", "snes/Game.srm")
            assertEquals("ManualMapping", save.classification); assertEquals("visible", save.disposition)
        }
    }

    @Test fun aUserMappingOutranksFolderAndExtension() = runBlocking {
        withLibraryScanFixture { f ->
            volumes(f); f.roots(2)
            val first = finish(f, prepare(f))
            val record = mapping(f, "root-0", ManualMappingScope.Root, "nes")
            val entries = entries(f, finish(f, prepare(f), first))
            for (path in listOf("psx/Game A.chd", "Roms/Game D.z64", "Downloads/Game C.iso")) {
                val e = file(entries, "root-0", path)
                assertEquals(path, "ManualMapping", e.classification); assertEquals(path, "nes", e.platformId)
                assertEquals(path, record.mappingId.toString(), e.mappingId)
            }
            // The other volume is not mapped and keeps its folder decision.
            assertEquals("playstation", file(entries, "root-1", "psx/Game G.chd").platformId)
        }
    }

    private suspend fun prepare(f: LibraryScanFixture): UUID {
        val result = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("Unexpected root proof") }) },
            formatEvidence = true).scanGames()
        assertEquals("evidence phase: ${f.evidenceOutcome}", LibraryScanStatus.PreparationFinished, result)
        return (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action.actionId
    }

    private suspend fun finish(f: LibraryScanFixture, action: UUID, previous: LibraryProjectionBuildRow? = null): LibraryProjectionBuildRow {
        val p = LibraryProjectionProgress.forStore(f.store)
        try {
            var state = found(if (previous == null) p.begin(action) else p.restart(action, UUID.fromString(previous.buildId), previous.buildRevision))
            repeat(400) {
                if (state.phase == "coverage") return state
                state = found(p.advance(UUID.fromString(state.buildId), state.buildRevision))
            }
            error("Entry traversal did not finish")
        } finally { p.close() }
    }

    private suspend fun publish(f: LibraryScanFixture, action: UUID, version: Long): LibraryProjectionBuildRow {
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = version)
        try {
            var state = found(writer.begin(action))
            repeat(1000) {
                if (state.phase == "published") return state
                state = found(writer.advance(UUID.fromString(state.buildId), state.buildRevision))
            }
            error("Publication did not finish")
        } finally { writer.close() }
    }

    private fun found(result: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected progress, got $result", result is LibraryProjectionResult.Found)
        return (result as LibraryProjectionResult.Found).state
    }

    private suspend fun entries(f: LibraryScanFixture, s: LibraryProjectionBuildRow) = f.store.assetTransaction {
        val ids = usePrepared("SELECT gameId FROM library_projection_entry WHERE buildId=? ORDER BY gameId") {
            it.bindText(1, s.buildId); buildList { while (it.step()) add(it.getText(0)) }
        }
        ids.map { requireNotNull(LibraryProjectionQueries.entry(this, s.buildId, it)) }
    }

    private fun entry(entries: List<LibraryProjectionEntryRow>, name: String) = entries.single { it.documentId.endsWith("-flat-$name") }

    private suspend fun evidence(f: LibraryScanFixture): Map<String, String> = f.store.assetTransaction {
        usePrepared("SELECT documentId,status,platformIds FROM source_format_evidence ORDER BY documentId") {
            buildMap { while (it.step()) put(it.getText(0).substringAfter("-flat-"), it.getText(1) + "|" + it.getText(2)) }
        }
    }

    private suspend fun revisions(f: LibraryScanFixture): Map<String, Long> = f.store.assetTransaction {
        usePrepared("SELECT documentId,evidenceRevision FROM source_format_evidence") {
            buildMap { while (it.step()) put(it.getText(0).substringAfter("-flat-"), it.getLong(1)) }
        }
    }

    private suspend fun mapping(f: LibraryScanFixture, tree: String, scope: ManualMappingScope, platform: String): ManualMappingRecord {
        val root = f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
        }
        val change = ManualMappingChange(UUID.randomUUID(), UUID.randomUUID(), UUID.fromString(root), scope, "a".repeat(64), null, null, platform, null)
        return (f.store.manualMappings().record(change) as ManualMappingResult.Recorded).value
    }
}
