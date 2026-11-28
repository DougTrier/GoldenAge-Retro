/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.scrape.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-652 (baseline 1057; Doug, October 29: "we should be able to match based on different file name criteria or meta
 * data so we dont miss anything"). Each case is a Thor 3DS file the first build missed, with the release names libretro
 * lists for it.
 */
class GameMatchCriteriaTest {
    private fun game(name: String, vararg serials: String) = NamedGame(name, serials.mapNotNull { GameNames.codeOf("nintendo-3ds", it) }, emptyList())

    private val table = NameTable(listOf(
        game("Mario & Luigi - Dream Team (USA)", "CTR-P-AYME"),
        game("Pocket Monsters Moon (Japan) (En,Ja,Fr,De,Es,It,Zh-Hant,Zh-Hans,Ko)", "CTR-P-BNEA"),
        game("Pokemon Moon (USA, Europe) (En,Ja,Fr,De,Es,It,Zh-Hant,Zh-Hans,Ko)", "CTR-P-BNEA"),
        game("Wipeout - Create & Crash (USA)", "CTR-P-AY8E"),
        game("Sonic Lost World (Europe) (En,Fr,De,Es,It)", "CTR-P-ARVP"),
        game("Sonic Lost World (USA) (En,Fr,Es)", "CTR-P-ARVE"),
        game("Shovel Knight (USA)", "CTR-N-JK8E"),
        game("Xenoblade Chronicles 3D (Europe) (En,Fr,De,Es,It)", "KTR-P-CAFP"),
    ))

    @Test fun playStationPicturesUseTheRepositoryThatListedTheTitle() {
        assertEquals("https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master/" +
            "Named_Boxarts/PGA%20Tour%2098%20%28USA%29.png",
            FreeBoxArt.pictureUrl("Sony - PlayStation", "Named_Boxarts", "PGA Tour 98 (USA)"))
        assertEquals("https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master/" +
            "Named_Boxarts/Pro%2018%20-%20World%20Tour%20Golf%20%28USA%29.png",
            FreeBoxArt.pictureUrl("Sony - PlayStation", "Named_Boxarts", "Pro 18 - World Tour Golf (USA)"))
    }

    @Test fun wrongRegionLibretroCoverIsRefusedWithoutBlockingACorrectedCover() {
        val pal = "90a779f3d18d25870fa2dc61e4e2adc63e6c5009c869116fc73717ca0afee890"
        assertTrue(FreeBoxArt.isKnownWrongBoxArt("Sony - PlayStation", "Named_Boxarts", "PGA Tour 96 (USA)") { pal })
        assertFalse(FreeBoxArt.isKnownWrongBoxArt("Sony - PlayStation", "Named_Boxarts", "PGA Tour 96 (USA)") { "0".repeat(64) })
        assertFalse(FreeBoxArt.isKnownWrongBoxArt("Sony - PlayStation", "Named_Snaps", "PGA Tour 96 (USA)") {
            error("The restriction applies to the known box front only")
        })
        assertFalse(FreeBoxArt.isKnownWrongBoxArt("Sony - PlayStation", "Named_Boxarts", "PGA Tour 98 (USA)") {
            error("Other titles must not be hashed for the known wrong cover")
        })
    }

    @Test fun rejectedUsPga96BoxCannotFallThroughToAnotherRegionsBox() {
        val system = "Sony - PlayStation"
        val release = "PGA Tour 96 (USA)"
        val other = "PGA Tour 96 (Europe)"
        val candidates = listOf(release, other, "PGA Tour 96 (Japan)")
        val identified = GameIdentify.Named(release, GameIdentify.By.NAME, "$release.chd")
        assertEquals(listOf(release), FreeBoxArt.pictureNames(system, MediaKind.BOX, identified, candidates))
        assertEquals(listOf(release), FreeBoxArt.pictureNames(system, MediaKind.BOX, null, candidates, "$release.chd"))
        assertEquals(listOf(release), FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(sourceLabel = "PGA Tour 96.chd"), candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.SCREENSHOT, identified, candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX, null, candidates, "$other.chd"))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(sourceLabel = "$other.chd"), candidates))
    }

    @Test fun theExactPalWiiBoxRejectsOnlyTheObservedWrongImage() {
        val system = "Nintendo - Wii"
        val release = "New Super Mario Bros. Wii (Europe) (En,Fr,De,Es,It) (Rev 2)"
        val esrb = "a76ac7b052e47c86983cc74523be50ce2ba5111e0e2e5d304b7730f5b7a980fb"
        assertTrue(FreeBoxArt.isKnownWrongBoxArt(system, "Named_Boxarts", release) { esrb })
        assertFalse(FreeBoxArt.isKnownWrongBoxArt(system, "Named_Boxarts", release) { "0".repeat(64) })
        val unrelated = { error("Only the known path calls for a hash") }
        assertFalse(FreeBoxArt.isKnownWrongBoxArt(system, "Named_Snaps", release, unrelated))
        assertFalse(FreeBoxArt.isKnownWrongBoxArt(system, "Named_Boxarts", "New Super Mario Bros. Wii (USA)", unrelated))
        assertFalse(FreeBoxArt.isKnownWrongBoxArt("Nintendo - GameCube", "Named_Boxarts", release, unrelated))
    }

    @Test fun palWiiRevTwoCannotUseAnotherRegionOrRevisionAfterTheBadBoxIsRejected() {
        val system = "Nintendo - Wii"
        val release = "New Super Mario Bros. Wii (Europe) (En,Fr,De,Es,It) (Rev 2)"
        val usa = "New Super Mario Bros. Wii (USA)"
        val earlier = "New Super Mario Bros. Wii (Europe) (En,Fr,De,Es,It) (Rev 1)"
        val candidates = listOf(usa, earlier, release)
        val identified = GameIdentify.Named(release, GameIdentify.By.HEADER, "New Super Mario Bros. Wii (Europe).rvz")
        assertEquals(listOf(release), FreeBoxArt.pictureNames(system, MediaKind.BOX, identified, candidates))
        assertEquals(listOf(release),
            FreeBoxArt.pictureNames(system, MediaKind.BOX, null, candidates, "New Super Mario Bros. Wii (Europe) (Rev 2).rvz"))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.SCREENSHOT, identified, candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(by = GameIdentify.By.TITLE), candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(sourceLabel = "$earlier.rvz"), candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(name = usa, sourceLabel = "$usa.rvz"), candidates))
    }

    @Test fun pgaTourGolfRevOneCannotUseUnverifiedPublisherVariants() {
        val system = "Sega - Mega Drive - Genesis"
        val release = "PGA Tour Golf (USA, Europe) (Rev 1)"
        val label = "PGA Tour Golf (USA, Europe) (v1.2)"
        val candidates = listOf("PGA Tour Golf (USA, Europe) (PGA07)", "PGA Tour Golf (USA, Europe) (PGA09)", release)
        val identified = GameIdentify.Named(release, GameIdentify.By.CHECKSUM, "$label.md")
        assertEquals(listOf(release), FreeBoxArt.pictureNames(system, MediaKind.BOX, identified, candidates))
        assertEquals(listOf(label), FreeBoxArt.pictureNames(system, MediaKind.BOX, null, candidates, "$label.md"))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.SCREENSHOT, identified, candidates))
        val unrelated = GameIdentify.Named("PGA Tour Golf (USA, Europe)", GameIdentify.By.CHECKSUM)
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX, unrelated, candidates))
    }

    /** An encrypted CIA's header cannot be read; the code in its name still finds it. */
    @Test fun aCodeWrittenInTheFileNameIsRead() {
        val id = GameHeader.fromName("nintendo-3ds", "Mario & Luigi - Dream Team (CTR-P-AYME) (v0.0.0) (U).legit.cia")
        assertEquals(HeaderId("AYME"), id)
        assertEquals(GameIdentify.Named("Mario & Luigi - Dream Team (USA)", GameIdentify.By.FILE_NAME_CODE),
            GameIdentify.decide("nintendo-3ds", "Mario & Luigi - Dream Team (CTR-P-AYME) (v0.0.0) (U).legit.cia", 1L, table,
                { null }, { null }))
    }

    @Test fun codesInOtherPlatformsFileNamesAreRead() {
        assertEquals(HeaderId("GALE"), GameHeader.fromName("gamecube", "Super Smash Bros. Melee [GALE01].iso"))
        assertEquals(HeaderId("SLUS00594"), GameHeader.fromName("playstation", "Final Fantasy VII (SLUS_005.94).bin"))
        assertEquals(HeaderId("ULUS10041"), GameHeader.fromName("psp", "Lumines ULUS-10041.iso"))
        assertEquals(HeaderId("T4305G"), GameHeader.fromName("saturn", "Game (T-4305G).bin"))
        assertNull(GameHeader.fromName("nintendo-3ds", "Angry Birds Star Wars (USA).3ds"))
    }

    /** A code shared by regions picks the release whose title and region match the file, not the first by name. */
    @Test fun aSharedCodePicksTheFilesOwnRegionAndTitle() {
        assertEquals("Pokemon Moon (USA, Europe) (En,Ja,Fr,De,Es,It,Zh-Hant,Zh-Hans,Ko)",
            table.byHeader(HeaderId("BNEA"), "Pokemon Moon (USA).cxi"))
    }

    /** "and" for "&", and a dash, underscore or "the" more or less, still find the title. */
    @Test fun aTitleWrittenDifferentlyIsFound() {
        assertEquals("Wipeout - Create & Crash (USA)", table.byTitle("Wipeout - Create and Crash (USA).3ds"))
        assertEquals("Sonic Lost World (Europe) (En,Fr,De,Es,It)", table.byTitle("Sonic - Lost World (Europe).3ds"))
        assertEquals("Sonic Lost World (USA) (En,Fr,Es)", table.byTitle("Sonic - Lost World.3ds"))
        assertNull(table.byTitle("A Game Nobody Made (USA).3ds"))
    }

    /** eShop (CTR-N) and New 3DS (KTR) codes read the same way as cartridge ones. */
    @Test fun downloadAndNewModelCodesAreRead() {
        assertEquals("Shovel Knight (USA)", table.byHeader(HeaderId("JK8E")))
        assertEquals("Xenoblade Chronicles 3D (Europe) (En,Fr,De,Es,It)", table.byHeader(HeaderId("CAFP")))
    }

    /** The art library may file a game under another release; the others are offered best first for the file. */
    @Test fun otherReleasesOfTheTitleAreOfferedBestFirst() {
        assertEquals(listOf("Sonic Lost World (Europe) (En,Fr,De,Es,It)", "Sonic Lost World (USA) (En,Fr,Es)"),
            table.releases("Sonic Lost World (USA) (En,Fr,Es)", "Sonic - Lost World (Europe).3ds"))
    }

    @Test fun titlesCompareWithoutBracketsPunctuationOrThe() {
        assertEquals("legend of zelda a link between worlds", NameTable.title("The Legend of Zelda - A Link Between Worlds (USA)"))
        assertEquals("mario luigi superstar saga", NameTable.title("Mario & Luigi_ Superstar Saga [b]"))
        assertEquals(NameTable.title("Mario & Luigi - Dream Team (USA)"), NameTable.title("Mario _ Luigi - Dream Team (USA)"))
        assertEquals(setOf("USA", "Europe"), NameTable.regions("Pokemon Moon (USA, Europe) (En,Fr)"))
    }

    // --- The art library's own names (INV-653) ------------------------------------------------------------------------

    private val listing = """
        <tr><td><a href="/Nintendo%20-%20Nintendo%203DS/">Parent Directory</a></td></tr>
        <tr><td><a href="Power%20Rangers%20-%20Megaforce%20%28Europe%29%20%28En%2CFr%2CDe%2CEs%2CIt%29.png">Power..&gt;</a></td></tr>
        <tr><td><a href="Power%20Rangers%20-%20Megaforce%20%28USA%29%20%28En%2CFr%2CEs%29.png">Power..&gt;</a></td></tr>
        <tr><td><a href="SEGA%203D%20Classics%20Collection%20%28USA%29.png">SEGA..&gt;</a></td></tr>
        <tr><td><a href="Mario%20_%20Luigi%20-%20Dream%20Team%20%28USA%29.png">Mario..&gt;</a></td></tr>
        <tr><td><a href="Pokemon%20Sun%20%28Europe%29%20%28En%2CJa%29.png">Pokemon..&gt;</a></td></tr>
        <tr><td><a href="Pokemon%20Sun%20%28USA%29%20%28En%2CJa%29.png">Pokemon..&gt;</a></td></tr>
        <tr><td><a href="Pokemon%20Sun%20and%20Moon%20Special%20Demo%20Version%20%28USA%29.png">Pokemon..&gt;</a></td></tr>
        <tr><td><a href="?C=M;O=A">Last modified</a></td></tr>
    """.trimIndent()

    private val art by lazy { ArtNames(GameNames.listing(listing)) }

    @Test fun theFolderListingGivesEachPictureName() {
        assertEquals(7, GameNames.listing(listing).size)
        assertEquals("Power Rangers - Megaforce (USA) (En,Fr,Es)", GameNames.listing(listing)[1])
    }

    /** The Thor misses: the library names these differently from the name list; its own name is chosen, region first. */
    @Test fun thePictureIsChosenFromTheLibrarysOwnNames() {
        assertEquals("Power Rangers - Megaforce (USA) (En,Fr,Es)",
            art.best("Power Rangers Megaforce (USA) (En,Fr,Es)", "Power Rangers - Megaforce (USA).3ds").first())
        assertEquals("SEGA 3D Classics Collection (USA)",
            art.best("Sega 3D Classics Collection (USA)", "Sega 3D Classics Collection (USA) Decrypted.3ds").first())
        assertEquals("Mario _ Luigi - Dream Team (USA)",
            art.best("Mario & Luigi - Dream Team (USA)", "Mario & Luigi - Dream Team (CTR-P-AYME) (v0.0.0) (U).legit.cia").first())
    }

    @Test fun aChecksumIdentifiedReleaseUsesItsExactOfficialPictureFirst() {
        val release = "Putt & Putter (USA, Europe, Brazil) (En)"
        val label = "Putt & Putter (USA, Europe).gg"
        val exact = "Putt _ Putter (USA, Europe, Brazil) (En)"
        val other = "Putt _ Putter (USA, Europe, Brazil)"
        val overseas = "Putt _ Putter (Japan, Korea) (En)"
        val official = ArtNames(listOf(overseas, other, exact))
        assertEquals(other, official.best(release, label).first())
        assertEquals(listOf(exact, other, overseas), official.best(release, label, preferIdentifiedRelease = true))
        assertEquals(listOf(other, overseas), ArtNames(listOf(overseas, other))
            .best(release, label, preferIdentifiedRelease = true))
    }

    @Test fun checksumIdentifiedPuttUsesTheVerifiedBoxWhenTheIndexIsIncomplete() {
        val system = "Sega - Game Gear"
        val exact = "Putt _ Putter (USA, Europe, Brazil) (En)"
        val release = "Putt & Putter (USA, Europe, Brazil) (En)"
        val identified = GameIdentify.Named(release, GameIdentify.By.CHECKSUM, "Putt & Putter (USA, Europe).gg")
        val candidates = listOf("Putt _ Putter (USA, Europe, Brazil)", "Putt _ Putter (Japan, Korea) (En)")
        assertEquals(listOf(exact), FreeBoxArt.pictureNames(system, MediaKind.BOX, identified, candidates))
        assertEquals(listOf(exact), FreeBoxArt.pictureNames(system, MediaKind.BOX, identified, emptyList()))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.SCREENSHOT, identified, candidates))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(by = GameIdentify.By.NAME), candidates))
        assertEquals(candidates.reversed(), FreeBoxArt.pictureNames(system, MediaKind.BOX,
            identified.copy(sourceLabel = "Putt & Putter (Japan).gg"), candidates.reversed()))
        assertEquals(candidates, FreeBoxArt.pictureNames(system, MediaKind.BOX, identified.copy(sourceLabel = null),
            candidates, identified.sourceLabel))
    }

    @Test fun checksumIdentifiedUsCombatUsesTheVerifiedOfficialBoxInsteadOfAnotherRegionsCover() {
        val system = "Atari - 2600"
        val source = GameIdentify.Named("Combat ~ Tank-Plus (Japan, USA) (En)", GameIdentify.By.CHECKSUM,
            "Combat (USA).a26")
        val exact = "Combat _ Tank-Plus (USA)"
        val candidates = listOf("Combat (Europe)", "Combat (USA)", exact, "Combat (World)", "Combat (Japan)")
        assertEquals(listOf(exact),
            FreeBoxArt.pictureNames(system, MediaKind.BOX, source, candidates))
        assertEquals(listOf(exact),
            FreeBoxArt.pictureNames(system, MediaKind.BOX, source, emptyList()))
        assertEquals(candidates.take(4), FreeBoxArt.pictureNames(system, MediaKind.SCREENSHOT, source, candidates))
        assertEquals(candidates.take(4), FreeBoxArt.pictureNames(system, MediaKind.BOX,
            source.copy(sourceLabel = "Combat (Japan).a26"), candidates))
        assertEquals(candidates.take(4), FreeBoxArt.pictureNames(system, MediaKind.BOX,
            source.copy(by = GameIdentify.By.TITLE), candidates))
    }

    @Test fun noPictureNeedsAnIndexAndExactIdentificationToCountAsNotFound() {
        val index = ArtNames(listOf("F-Zero (USA)"))
        val identified = GameIdentify.Named("PGA Tour 96 (USA)", GameIdentify.By.CHECKSUM)
        assertEquals(FreeArtOutcome.NotFound, FreeBoxArt.missingPictureOutcome(index, identified, false, null))
        assertEquals(FreeArtOutcome.LookupIncomplete, FreeBoxArt.missingPictureOutcome(null, identified, false, null))
        assertEquals(FreeArtOutcome.LookupIncomplete,
            FreeBoxArt.missingPictureOutcome(ArtNames(emptyList()), identified, false, null))
        assertEquals(FreeArtOutcome.LookupIncomplete, FreeBoxArt.missingPictureOutcome(index, null, false, null))
        assertEquals(FreeArtOutcome.LookupIncomplete,
            FreeBoxArt.missingPictureOutcome(index, identified.copy(by = GameIdentify.By.TITLE), false, null))
    }

    @Test fun providerFailuresTakePrecedenceOverAnIncompleteLookup() {
        assertEquals(FreeArtOutcome.Unavailable, FreeBoxArt.missingPictureOutcome(null, null, true, null))
        assertEquals(FreeArtOutcome.Blocked(FreeArtStop.RateLimited),
            FreeBoxArt.missingPictureOutcome(null, null, true, FreeArtStop.RateLimited))
    }

    /** A file without a region takes the recognised release's region, and a demo of the same name never wins. */
    @Test fun withoutARegionTheReleasesRegionDecides() {
        assertEquals(listOf("Pokemon Sun (USA) (En,Ja)", "Pokemon Sun (Europe) (En,Ja)"),
            art.best("Pokemon Sun (USA, Europe) (En,Ja)", "Pokemon Sun.cxi"))
        assertEquals(emptyList<String>(), art.best(null, "A Game Nobody Made.3ds"))
    }

    private data class SansuiDisc(val row: Int, val release: String, val serial: String, val asset: String,
        val otherBoxes: List<String> = emptyList())

    /** Uses the retained title and region metadata. The serial is catalog data, never a CHD header claim. */
    @Test fun sansuiPlayStationCorpusRoutesThirteenCoversAndHoldsTwoCases() {
        val cases = listOf(
            SansuiDisc(30, "Fox Sports Golf '99 (USA)", "SLUS-00636",
                "Fox%20Sports%20Golf%20%2799%20%28USA%29.png"),
            SansuiDisc(44, "Hot Shots Golf (USA)", "SCUS-94188",
                "Hot%20Shots%20Golf%20%28USA%29.png"),
            SansuiDisc(45, "Hot Shots Golf 2 (USA)", "SCUS-94776",
                "Hot%20Shots%20Golf%202%20%28USA%29.png"),
            SansuiDisc(75, "Peter Jacobsen's Golden Tee Golf (USA)", "SLUS-01130",
                "Peter%20Jacobsen%27s%20Golden%20Tee%20Golf%20%28USA%29.png"),
            SansuiDisc(82, "PGA Tour 96 (USA)", "SLUS-00016",
                "PGA%20Tour%2096%20%28USA%29.png", listOf(
                    "PGA Tour 96 (Europe)",
                    "PGA Tour 96 (Japan)")),
            SansuiDisc(84, "PGA Tour 97 (USA)", "SLUS-00261",
                "PGA%20Tour%2097%20%28USA%29.png", listOf(
                    "PGA Tour 97 (Europe)",
                    "PGA Tour 97 (Japan)")),
            SansuiDisc(85, "PGA Tour 98 (USA)", "SLUS-00517",
                "PGA%20Tour%2098%20%28USA%29.png", listOf(
                    "PGA Tour 98 (Europe)")),
            SansuiDisc(97, "Pro 18 - World Tour Golf (USA)", "SLUS-00817",
                "Pro%2018%20-%20World%20Tour%20Golf%20%28USA%29.png", listOf(
                    "Pro 18 - World Tour Golf (Europe) (En,Fr,De,Es,It,Sv)")),
            SansuiDisc(101, "Putter Golf (USA)", "SLUS-01371",
                "Putter%20Golf%20%28USA%29.png"),
            SansuiDisc(137, "Tecmo World Golf - Japan (USA)", "SLUS-00299",
                "Tecmo%20World%20Golf%20-%20Japan%20%28USA%29.png"),
            SansuiDisc(141, "Tiger Woods 99 PGA Tour Golf (USA)", "SLUS-00785",
                "Tiger%20Woods%2099%20PGA%20Tour%20Golf%20%28USA%29.png", listOf(
                    "Tiger Woods 99 PGA Tour Golf (Europe) (En,Fr,De,Es,Sv)",
                    "Tiger Woods 99 PGA Tour Golf (Japan)",
                    "Tiger Woods 99 PGA Tour Golf (USA) (Rev 1)")),
            SansuiDisc(143, "Tiger Woods PGA Tour 2000 (USA)", "SLUS-01054",
                "Tiger%20Woods%20PGA%20Tour%202000%20%28USA%29.png", listOf(
                    "Tiger Woods PGA Tour 2000 (Europe) (En,Fr,De,Es,Sv)")),
            SansuiDisc(146, "Tiger Woods PGA Tour Golf (USA)", "SLUS-01273",
                "Tiger%20Woods%20PGA%20Tour%20Golf%20%28USA%29.png", listOf(
                    "Tiger Woods PGA Tour Golf (Europe)")),
            SansuiDisc(153, "VR Golf '97 (USA) (En,Fr)", "SLUS-00198",
                "VR%20Golf%20%2797%20%28USA%29%20%28En%2CFr%29.png"),
            SansuiDisc(156, "World Cup Golf - Professional Edition (USA)", "SLUS-00063",
                "World%20Cup%20Golf%20-%20Professional%20Edition%20%28USA%29.png", listOf(
                    "World Cup Golf - Professional Edition (Europe)",
                    "World Cup Golf - Professional Edition (France)",
                    "World Cup Golf - Professional Edition (Germany)"))
        )
        val names = NameTable(cases.map { game(it.release, GameNames.codeOf("playstation", it.serial)!!) })
        val index = ArtNames(cases.flatMap { disc ->
            disc.otherBoxes + listOfNotNull(disc.release.takeUnless { disc.row == 137 })
        })
        val folder = "Named_Boxarts"
        val system = checkNotNull(FreeBoxArt.system("playstation"))
        val origin = "https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master/$folder/"
        for (disc in cases) {
            val label = "${disc.release}.chd"
            val checked = sansuiIdentity("playstation", label, names)
            assertEquals(label, GameIdentify.Named(disc.release, GameIdentify.By.NAME, label), checked)
            val candidates = sansuiBoxNames(system, label, names, index, checked)
            val urls = candidates.map { FreeBoxArt.pictureUrl(system, folder, it) }
            assertEquals("Sansui row ${disc.row} first cover route", origin + disc.asset, urls.firstOrNull())
            when (disc.row) {
                82 -> {
                    // The USA-named PNG is the observed PAL cover. A different region may not replace it.
                    assertEquals(listOf(disc.release), candidates)
                    val pal = "90a779f3d18d25870fa2dc61e4e2adc63e6c5009c869116fc73717ca0afee890"
                    assertTrue(FreeBoxArt.isKnownWrongBoxArt(system, folder, candidates.single()) { pal })
                }
                137 -> {
                    // The complete observed tree has no entry. Its one exact requested URL answered 404.
                    assertTrue(index.best(checked.name, disc.release).isEmpty())
                    assertEquals(listOf(origin + disc.asset), urls)
                    assertEquals(FreeArtOutcome.NotFound, FreeBoxArt.missingPictureOutcome(index, checked, false, null))
                    assertEquals(FreeArtOutcome.LookupIncomplete, FreeBoxArt.missingPictureOutcome(null, checked, false, null))
                }
                else -> assertEquals("Sansui row ${disc.row} first cover region", setOf("USA"),
                    NameTable.regions(candidates.first()))
            }
        }
    }

    private data class SansuiCartridge(val platform: String, val label: String, val release: String, val size: Long,
        val crc: String, val repository: String, val asset: String, val indexed: List<String>)

    /** Replays the audited candidate inputs. The live receipt, independently, establishes the actual image. */
    @Test fun sansuiCartridgeCorpusRoutesThreeCoversAndRejectsTheUnverifiedGenesisVariants() {
        val cases = listOf(
            SansuiCartridge("atari-2600", "Combat (USA).a26", "Combat ~ Tank-Plus (Japan, USA) (En)", 2048,
                "9C326A97", "Atari_-_2600", "Combat%20_%20Tank-Plus%20%28USA%29.png",
                listOf("Combat _ Tank-Plus (USA)")),
            SansuiCartridge("master-system", "Phantasy Star (USA, Europe) (v1.3).sms",
                "Phantasy Star (USA, Europe) (Rev A)", 524288, "00BEF1D7", "Sega_-_Master_System_-_Mark_III",
                "Phantasy%20Star%20%28USA%2C%20Europe%29%20%28Rev%20A%29.png",
                listOf("Phantasy Star (Brazil)", "Phantasy Star (Japan) [tr en SMS Power!]", "Phantasy Star (Japan)",
                    "Phantasy Star (Korea) (Unl)", "Phantasy Star (USA, Europe) (Rev A)", "Phantasy Star (USA, Europe)",
                    "Phantasy Star (World) (En) (Sega Ages)", "Phantasy Star (World) (Ja) (Sega Ages)")),
            SansuiCartridge("game-gear", "Putt & Putter (USA, Europe).gg", "Putt & Putter (USA, Europe, Brazil) (En)",
                131072, "ECC301DD", "Sega_-_Game_Gear", "Putt%20_%20Putter%20%28USA%2C%20Europe%2C%20Brazil%29%20%28En%29.png",
                listOf("Putt _ Putter (Japan, Korea) (En)", "Putt _ Putter (Japan, Korea)",
                    "Putt _ Putter (USA, Europe, Brazil) (En)", "Putt _ Putter (USA, Europe, Brazil)")),
            SansuiCartridge("mega-drive", "PGA Tour Golf (USA, Europe) (v1.2).md", "PGA Tour Golf (USA, Europe) (Rev 1)",
                524288, "C1F0B4E1", "Sega_-_Mega_Drive_-_Genesis", "PGA%20Tour%20Golf%20%28USA%2C%20Europe%29%20%28Rev%201%29.png",
                listOf("PGA Tour Golf (USA, Europe) (PGA07)", "PGA Tour Golf (USA, Europe) (PGA09)")),
        )
        for (cart in cases) {
            val names = NameTable(listOf(NamedGame(cart.release, emptyList(), listOf(cart.crc to cart.size))))
            val fingerprint = Fingerprint(cart.size, cart.crc, "", "")
            val checked = sansuiIdentity(cart.platform, cart.label, names, fingerprint)
            assertEquals(cart.label, GameIdentify.Named(cart.release, GameIdentify.By.CHECKSUM, cart.label), checked)
            val index = ArtNames(cart.indexed)
            val system = checkNotNull(FreeBoxArt.system(cart.platform))
            val candidates = sansuiBoxNames(system, cart.label, names, index, checked)
            val origin = "https://raw.githubusercontent.com/libretro-thumbnails/${cart.repository}/master/Named_Boxarts/"
            assertEquals(cart.label, origin + cart.asset, FreeBoxArt.pictureUrl(system, "Named_Boxarts", candidates.first()))
            if (cart.platform == "mega-drive") {
                assertEquals("Only the exact Rev 1 route may be asked for", listOf(cart.release), candidates)
                assertFalse("The observed art tree has neither an exact Rev 1 asset nor another permitted variant",
                    candidates.any { it in cart.indexed })
            }
        }
        // The fifth cartridge row (55) uses the retained payload CRC in
        // GameIdentifyTest.verifiedOriginalZeldaContentsHoldTheSansuiSequelLabel.
    }

    private fun sansuiIdentity(platform: String, label: String, names: NameTable,
        fingerprint: Fingerprint? = null): GameIdentify.Named {
        val chosen = GameIdentify.decide(platform, label, fingerprint?.size, names, { null }, { fingerprint })
        return checkNotNull((GameIdentify.resolveArtwork(platform, label, names, chosen, fingerprint)
            as? GameIdentify.ArtworkIdentity.Candidate)?.named)
    }

    /** Supplies the same index and release inputs used by the app; the production helpers choose and bound the names. */
    private fun sansuiBoxNames(system: String, label: String, names: NameTable, index: ArtNames,
        checked: GameIdentify.Named): List<String> {
        val title = NameTable.base(label)
        val indexed = index.best(checked.name, title, preferIdentifiedRelease = checked.by == GameIdentify.By.CHECKSUM)
        val candidates = (indexed + checked.name + names.releases(checked.name, title))
            .map { FreeBoxArt.libraryName(it, fileLabel = false) } + FreeBoxArt.libraryName(title)
        return FreeBoxArt.pictureNames(system, MediaKind.BOX, checked, candidates, title)
    }
}
