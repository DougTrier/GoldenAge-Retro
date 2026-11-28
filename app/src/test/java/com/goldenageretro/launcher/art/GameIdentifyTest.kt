/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.art.GameIdentify.ArtworkIdentity
import com.goldenageretro.launcher.scrape.Fingerprint
import com.goldenageretro.launcher.scrape.RomFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-651 (baseline 1057): every platform's games are recognised the same way, by header code, checksum or name, against
 * the platform's names. Each layout here is built to its published description (3dbrew, Dolphin's WIA/RVZ notes,
 * n64brew, ISO 9660), with no game data.
 */
class GameIdentifyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun image(size: Int, vararg parts: Pair<Int, ByteArray>) = ByteArray(size).also { bytes ->
        parts.forEach { (at, data) -> data.copyInto(bytes, at) }
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)
    private fun le32(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
    private fun reader(bytes: ByteArray) = GameHeader.Reader { offset, length ->
        if (offset >= bytes.size) ByteArray(0) else bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + length))
    }

    // --- Header codes -------------------------------------------------------------------------------------------------

    @Test fun a3dsCartImageGivesItsProductCode() {
        val ncch = 0x4000
        val cart = image(ncch + 0x200, 0x100 to ascii("NCSD"), 0x120 to le32(ncch / 0x200),
            ncch + 0x100 to ascii("NCCH"), ncch + 0x150 to ascii("CTR-P-ANDE"))
        assertEquals(HeaderId("ANDE"), GameHeader.of("nintendo-3ds", "Angry Birds Star Wars (USA).3ds", reader(cart)))
    }

    @Test fun a3dsCxiAndADecryptedCiaGiveTheirProductCode() {
        val cxi = image(0x200, 0x100 to ascii("NCCH"), 0x150 to ascii("CTR-P-AREE"))
        assertEquals(HeaderId("AREE"), GameHeader.of("nintendo-3ds", "Game.cxi", reader(cxi)))
        // Header 0x2020, certificates 0xA00, ticket 0x350, metadata 0xB34: the content starts at 0x3900 after 64-byte padding.
        val content = 0x2040 + 0xA00 + 0x380 + 0xB40
        val cia = image(content + 0x200, 0 to le32(0x2020), 0x08 to le32(0xA00), 0x0C to le32(0x350), 0x10 to le32(0xB34),
            content + 0x100 to ascii("NCCH"), content + 0x150 to ascii("CTR-P-AJRE"))
        assertEquals(HeaderId("AJRE"), GameHeader.of("nintendo-3ds", "Game.cia", reader(cia)))
    }

    /** 3dbrew: a retail CIA's content is encrypted, so no 'NCCH' shows; it is not recognised by header, never misread. */
    @Test fun anEncryptedCiaIsNotReadAsACode() {
        val cia = image(0x4000, 0 to le32(0x2020))
        assertNull(GameHeader.of("nintendo-3ds", "Game.cia", reader(cia)))
    }

    @Test fun aGameCubeDiscGivesItsCodeDiscAndRevision() {
        val disc = image(0x20, 0 to ascii("GW7E01"), 6 to byteArrayOf(1, 2))
        assertEquals(HeaderId("GW7E", revision = 2, disc = 2), GameHeader.of("gamecube", "Game.iso", reader(disc)))
        val rvz = image(0x100, 0 to ascii("RVZ"), 0x58 to ascii("RSBE01"))
        assertEquals(HeaderId("RSBE"), GameHeader.of("wii", "Game.rvz", reader(rvz)))
    }

    /** n64brew: big-endian, byte-swapped and little-endian dumps of one cartridge give one code and revision. */
    @Test fun anN64DumpGivesTheSameCodeInEveryByteOrder() {
        val big = image(0x40, 0 to byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40), 0x3B to ascii("NSME"), 0x3F to byteArrayOf(1))
        val swapped = ByteArray(big.size) { big[it xor 1] }
        val little = ByteArray(big.size) { big[(it and 3.inv()) + 3 - (it and 3)] }
        for (dump in listOf(big, swapped, little)) {
            assertEquals(HeaderId("NSME", revision = 1), GameHeader.of("nintendo-64", "Game.n64", reader(dump)))
        }
    }

    @Test fun aDsCartridgeGivesItsCode() {
        val nds = image(0x200, 0x0C to ascii("AMCE"))
        assertEquals(HeaderId("AMCE"), GameHeader.of("nintendo-ds", "Game.nds", reader(nds)))
    }

    @Test fun aPlayStationPbpGivesItsDiscId() {
        val sfo = 0x28
        val keys = 0x14 + 16
        val data = keys + 8
        val pbp = image(0x100, 0 to ascii("\u0000PBP"), 0x08 to le32(sfo),
            sfo to ascii("\u0000PSF"), sfo + 0x08 to le32(keys), sfo + 0x0C to le32(data), sfo + 0x10 to le32(1),
            sfo + 0x14 to byteArrayOf(0, 0), sfo + 0x18 to le32(10), sfo + 0x20 to le32(0),
            sfo + keys to ascii("DISC_ID\u0000"), sfo + data to ascii("SLUS00594\u0000"))
        assertEquals(HeaderId("SLUS00594"), GameHeader.of("playstation", "Game.PBP", reader(pbp)))
    }

    @Test fun aPspIsoGivesTheIdInItsUmdData() {
        val sector = 2048
        val root = 20
        val file = 21
        val entry = ByteArray(34 + 14).also { e ->
            e[0] = e.size.toByte(); le32(file).copyInto(e, 2); e[32] = 14; ascii("UMD_DATA.BIN;1").copyInto(e, 33)
        }
        val iso = image(sector * 22, 16 * sector to byteArrayOf(1), 16 * sector + 1 to ascii("CD001"),
            16 * sector + 0x9C + 2 to le32(root), 16 * sector + 0x9C + 10 to le32(sector),
            root * sector to entry, file * sector to ascii("ULUS-10041|0000000000000001|0001|G"))
        assertEquals(HeaderId("ULUS10041"), GameHeader.of("psp", "Game.iso", reader(iso)))
    }

    @Test fun aSaturnDiscGivesItsProductNumberPlainOrRaw() {
        val plain = image(0x40, 0 to ascii("SEGA SEGASATURN "), 0x20 to ascii("T-4305G   "))
        assertEquals(HeaderId("T4305G"), GameHeader.of("saturn", "Game.iso", reader(plain)))
        val raw = image(0x50, 16 to ascii("SEGA SEGASATURN "), 0x30 to ascii("MK-81086  "))
        assertEquals(HeaderId("MK81086"), GameHeader.of("saturn", "Game.bin", reader(raw)))
    }

    @Test fun aPlatformWithoutAHeaderReaderGivesNothing() {
        assertNull(GameHeader.of("nintendo-entertainment-system", "Game.nes", reader(ByteArray(64))))
        assertNull(GameHeader.of("gamecube", "Game.7z", reader(ByteArray(64))))
    }

    // --- Names ----------------------------------------------------------------------------------------------------------

    private val dat = """
        clrmamepro ( name "Nintendo - Nintendo 3DS" )
        game (
            name "Animal Crossing - New Leaf (Europe) (En,Fr,De,Es,It)"
            serial "CTR-P-EGDP"
            rom ( name "Animal Crossing - New Leaf (Europe) (En,Fr,De,Es,It).3ds" size 2147483648 crc 1A2B3C4D serial "CTR-P-EGDP" )
        )
        game (
            name "Angry Birds Star Wars (USA) (En,Fr,Es,Pt)"
            serial "CTR-P-ANDE"
            rom ( name "Angry Birds Star Wars (USA) (En,Fr,Es,Pt).3ds" size 268435456 crc 3F4B21CA serial "CTR-P-ANDE" )
        )
        game (
            name "Angry Birds Star Wars (USA) (En,Fr,Es,Pt) (Rev 1)"
            serial "CTR-P-ANDE"
            rom ( name "Angry Birds Star Wars (USA) (En,Fr,Es,Pt) (Rev 1).3ds" size 268435456 crc 00000001 )
        )
        game ( name "Tetris (Europe) (En,Fr)" rom ( name "Tetris (Europe) (En,Fr).3ds" size 1 crc 00000002 ) )
        game ( name "Tetris (Europe) (De,It)" rom ( name "Tetris (Europe) (De,It).3ds" size 1 crc 00000003 ) )
    """.trimIndent()

    private val table by lazy { NameTable(DatFile.parse(dat, "nintendo-3ds")) }

    @Test fun theDataFileIsReadIntoNamesCodesAndChecksums() {
        val games = DatFile.parse(dat, "nintendo-3ds")
        assertEquals(5, games.size)
        assertEquals(NamedGame("Angry Birds Star Wars (USA) (En,Fr,Es,Pt)", listOf("ANDE"), listOf("3F4B21CA" to 268435456L)), games[1])
    }

    @Test fun eachPlatformsSerialBecomesTheCodeItsHeaderGives() {
        assertEquals("GW7E", GameNames.codeOf("gamecube", "DL-DOL-GW7E-USA"))
        assertEquals("SP3E", GameNames.codeOf("wii", "RVL-SP3E-USA-B0"))
        assertEquals("ANDE", GameNames.codeOf("nintendo-3ds", "CTR-P-ANDE"))
        assertEquals("NO7P", GameNames.codeOf("nintendo-64", "NO7P"))
        assertEquals("SLPS01204", GameNames.codeOf("playstation", "SLPS-01204"))
        assertEquals("T4305G", GameNames.codeOf("saturn", "T-4305G"))
    }

    @Test fun aHeaderCodeChoosesTheReleaseAndItsRevision() {
        assertEquals("Angry Birds Star Wars (USA) (En,Fr,Es,Pt)", table.byHeader(HeaderId("ANDE")))
        assertEquals("Angry Birds Star Wars (USA) (En,Fr,Es,Pt) (Rev 1)", table.byHeader(HeaderId("ANDE", revision = 1)))
        assertNull(table.byHeader(HeaderId("ZZZZ")))
    }

    @Test fun aChecksumNeedsTheSizeToo() {
        assertEquals("Angry Birds Star Wars (USA) (En,Fr,Es,Pt)", table.byFile("3f4b21ca", 268435456L))
        assertNull(table.byFile("3F4B21CA", 1L))
    }

    /** The Thor's 3DS files carry no language list; the release is found when only one fits, never guessed when two do. */
    @Test fun aNameWithoutItsLanguageListFitsOnlyWhenOneReleaseDoes() {
        assertEquals("Animal Crossing - New Leaf (Europe) (En,Fr,De,Es,It)", table.byName("Animal Crossing - New Leaf (Europe).3ds"))
        assertNull(table.byName("Tetris (Europe).3ds"))
        assertEquals("Tetris (Europe) (De,It)", table.byName("Tetris (Europe) (De,It).3ds"))
    }

    @Test fun theHeaderComesFirstThenTheChecksumThenTheName() {
        val print = Fingerprint(268435456L, "00000001", "", "")
        assertEquals(GameIdentify.Named("Angry Birds Star Wars (USA) (En,Fr,Es,Pt)", GameIdentify.By.HEADER),
            GameIdentify.decide("nintendo-3ds", "Animal Crossing - New Leaf (Europe).3ds", 10L, table, { HeaderId("ANDE") }, { print }))
        assertEquals(GameIdentify.Named("Angry Birds Star Wars (USA) (En,Fr,Es,Pt) (Rev 1)", GameIdentify.By.CHECKSUM),
            GameIdentify.decide("nintendo-3ds", "x.3ds", 10L, table, { null }, { print }))
        assertEquals(GameIdentify.Named("Animal Crossing - New Leaf (Europe) (En,Fr,De,Es,It)", GameIdentify.By.NAME),
            GameIdentify.decide("nintendo-3ds", "Animal Crossing - New Leaf (Europe).3ds", 10L, table, { null }, { null }))
    }

    /** A file past the checksum limit is never read whole; it is recognised by header or name only. */
    @Test fun aLargeFileIsNeverReadForItsChecksum() {
        var read = false
        GameIdentify.decide("nintendo-3ds", "x.3ds", GameIdentify.CHECKSUM_LIMIT + 1, table, { null }, { read = true; null })
        assertEquals(false, read)
    }

    @Test fun verifiedOriginalZeldaContentsHoldTheSansuiSequelLabel() {
        val original = NamedGame("Legend of Zelda, The (USA)", emptyList(),
            listOf("316CFF69" to 131088L, "3FE272FB" to 131072L))
        val sequel = NamedGame("Zelda II - The Adventure of Link (USA)", emptyList(),
            listOf("861C3FE6" to 262160L, "BA322865" to 262144L))
        val nes = NameTable(listOf(original, sequel))
        val mislabeled = "Legend of Zelda II, The - The Adventure of Link (USA).nes"
        val originalPayload = Fingerprint(131072L, "3FE272FB", "", "a12d74c73a0481599a5d832361d168f4737bbcf6")
        val originalName = GameIdentify.Named(original.name, GameIdentify.By.CHECKSUM)
        assertEquals(ArtworkIdentity.Conflict,
            GameIdentify.resolveArtwork("nes", mislabeled, nes, originalName, originalPayload))
        assertEquals(ArtworkIdentity.Conflict,
            GameIdentify.resolveArtwork("nes", mislabeled, nes, null) { originalPayload })
        assertEquals(ArtworkIdentity.Candidate(null),
            GameIdentify.resolveArtwork("nes", mislabeled, nes, null) { null })
        assertEquals(ArtworkIdentity.Candidate(originalName.copy(sourceLabel = "${original.name}.unh")),
            GameIdentify.resolveArtwork("nes", "${original.name}.unh", nes, originalName, originalPayload))
    }

    @Test fun contradictoryCatalogIdentitiesAreHeldWithoutChangingOrdinaryIdentityPrecedence() {
        val alpha = NamedGame("Cloud Harbor (USA)", emptyList(), listOf("89ABCDEF" to 2048L))
        val beta = NamedGame("Rail Rally (USA)", emptyList(), listOf("12345678" to 2048L))
        val names = NameTable(listOf(alpha, beta, beta))
        val label = "${alpha.name}.a26"
        val fingerprint = Fingerprint(2048L, "12345678", "", "")
        val candidate = GameIdentify.decide("atari-2600", label, 2048L, names, { null }, { fingerprint })
        assertEquals(GameIdentify.Named(beta.name, GameIdentify.By.CHECKSUM), candidate)
        assertEquals(ArtworkIdentity.Conflict,
            GameIdentify.resolveArtwork("atari-2600", label, names, candidate, fingerprint))

        val ambiguous = NameTable(listOf(alpha, beta, alpha.copy(files = beta.files)))
        assertEquals(ArtworkIdentity.Ambiguous,
            GameIdentify.resolveArtwork("atari-2600", label, ambiguous, candidate, fingerprint))
        assertEquals(ArtworkIdentity.Ambiguous,
            GameIdentify.resolveArtwork("nes", label, ambiguous, null) { fingerprint })

        val header = GameIdentify.Named(beta.name, GameIdentify.By.HEADER)
        assertEquals(ArtworkIdentity.Candidate(header.copy(sourceLabel = label)),
            GameIdentify.resolveArtwork("atari-2600", label, names, header))
    }

    @Test fun trustedCombatAliasAndSameTitleRevisionsRemainEligible() {
        val combat = "Combat ~ Tank-Plus (Japan, USA) (En)"
        val combatLabel = "Combat (USA).a26"
        val combatPrint = Fingerprint(2048L, "9C326A97", "", "")
        val atari = NameTable(listOf(NamedGame(combat, emptyList(), listOf(combatPrint.crc32 to combatPrint.size))))
        val combatName = GameIdentify.Named(combat, GameIdentify.By.CHECKSUM)
        assertEquals(ArtworkIdentity.Candidate(combatName.copy(sourceLabel = combatLabel)),
            GameIdentify.resolveArtwork("atari-2600", combatLabel, atari, combatName, combatPrint))

        val exact = NamedGame("Phantasy Star (USA, Europe) (Rev A)", emptyList(), listOf("00BEF1D7" to 524288L))
        val earlier = NamedGame("Phantasy Star (USA, Europe)", emptyList(), listOf("CAFEBABE" to 524288L))
        val names = NameTable(listOf(exact, earlier))
        val fingerprint = Fingerprint(524288L, "00BEF1D7", "", "")
        val label = "${earlier.name}.sms"
        val candidate = GameIdentify.Named(exact.name, GameIdentify.By.CHECKSUM)
        assertEquals(ArtworkIdentity.Candidate(candidate.copy(sourceLabel = label)),
            GameIdentify.resolveArtwork("master-system", label, names, candidate, fingerprint))
    }

    @Test fun aValidatedNesHeaderGivesExactlyTheHeaderlessFingerprint() {
        val payload = ByteArray(40_960) { index -> (index xor (index shr 8)).toByte() }
        val header = image(16, 0 to byteArrayOf(0x4E, 0x45, 0x53, 0x1A), 4 to byteArrayOf(2, 1))
        val headered = header + payload
        val expected = RomFingerprint.of(payload.inputStream(), "cartridge.unh", payload.size.toLong(), {}, { false })
        assertEquals(payload.size.toLong(), checkNotNull(expected).size)
        assertEquals(expected, RomFingerprint.nesPayload(headered.inputStream(), headered.size.toLong()))
        assertNull(RomFingerprint.nesPayload(headered.inputStream(), headered.size.toLong()) { true })

        val nes2 = headered.copyOf().also { it[7] = 8 }
        assertEquals(expected, RomFingerprint.nesPayload(nes2.inputStream(), nes2.size.toLong()))
        val trained = headered.copyOf().also { it[6] = 4 }
        assertNull(RomFingerprint.nesPayload(trained.inputStream(), trained.size.toLong()))
        val extraRom = nes2.copyOf().also { it[14] = 1 }
        assertNull(RomFingerprint.nesPayload(extraRom.inputStream(), extraRom.size.toLong()))
        val inconsistent = headered.copyOf().also { it[4] = 3 }
        assertNull(RomFingerprint.nesPayload(inconsistent.inputStream(), inconsistent.size.toLong()))
        assertNull(RomFingerprint.nesPayload(headered.copyOf(headered.size + 1).inputStream(), headered.size.toLong()))
        assertNull(RomFingerprint.nesPayload(headered.copyOf(headered.size - 1).inputStream(), headered.size.toLong()))
        assertNull(RomFingerprint.nesPayload(payload.inputStream(), payload.size.toLong()))
    }

    @Test fun theKeptTableReadsBackTheSame() {
        val games = DatFile.parse(dat, "nintendo-3ds")
        val file = temp.root.resolve("names/Nintendo - Nintendo 3DS.tsv")
        assertEquals(true, GameNames.write(file, games))
        assertEquals(games, GameNames.read(file))
    }
}
