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
import com.goldenageretro.launcher.art.FrontEndMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reading a scraper's lists read-only and safely (IMPLEMENTATION-BASELINE-53). The shapes follow Skraper's real PSP output. */
@RunWith(AndroidJUnit4::class)
class FrontEndMediaTest {
    private fun dat(xml: String) = HashMap<String, FrontEndMedia.Details>().also { FrontEndMedia.readDat(xml.byteInputStream(), it) }
    private fun gamelist(xml: String) = HashMap<String, FrontEndMedia.Details>().also { FrontEndMedia.readGamelist(xml.byteInputStream(), it) }
    private val prose = "A fighting game with a large roster of returning favourites and new fighters, and a new single player mode."

    @Test fun skrapersListGivesEachGameFileItsDetails() {
        val read = dat("""<?xml version="1.0" encoding="utf-8" standalone="no"?>
            <!DOCTYPE datafile PUBLIC "-//Logiqx//DTD ROM Management Datafile//EN" "http://www.logiqx.com/Dats/datafile.dtd">
            <datafile><header><name>Sony Playstation Portable</name><author>Skraper</author></header>
              <game name="Soulcalibur : Broken Destiny"><description>$prose</description><year>2009</year>
                <manufacturer>Ubisoft</manufacturer><rom name="Soulcalibur - Broken Destiny.iso" size="900923392" /></game>
              <game name="Harry Potter and the Order of the Phoenix"><year>2007</year>
                <rom name="Harry Potter &amp; The Order of the Phoenix.cso" size="1" /></game>
            </datafile>""")
        val soul = read.getValue("Soulcalibur - Broken Destiny.iso")
        assertEquals("Soulcalibur : Broken Destiny", soul.title)
        assertEquals(prose, soul.description)
        assertEquals("2009", soul.year)
        assertEquals("Ubisoft", soul.publisher)
        assertEquals("an escaped name is matched as the file's real name", "Harry Potter and the Order of the Phoenix",
            read.getValue("Harry Potter & The Order of the Phoenix.cso").title)
    }

    @Test fun aShortDescriptionIsANameNotADescription() {
        val read = dat("""<datafile><game name="Tetris (World)"><description>Tetris (World)</description>
            <rom name="Tetris (World).gb" size="1"/></game></datafile>""")
        assertNull("a No-Intro list's description is the name again", read.getValue("Tetris (World).gb").description)
    }

    @Test fun anEmulationStationListKeepsImagesInsideTheFolder() {
        val read = gamelist("""<gameList>
            <game><path>./Metal Slug XX.cso</path><name>Metal Slug XX</name><desc>$prose</desc>
              <releasedate>20100218T000000</releasedate><developer>SNK</developer><image>./media/images/Metal Slug XX.png</image></game>
            <game><path>./x.iso</path><name>Escape</name><image>../../secret.png</image></game>
            <game><path>./sub/y.iso</path><name>Deeper</name></game>
            </gameList>""")
        val slug = read.getValue("Metal Slug XX.cso")
        assertEquals("2010", slug.year)
        assertEquals("SNK", slug.publisher)
        assertEquals("media/images/Metal Slug XX.png", slug.image)
        assertNull("a path that climbs out of the folder is refused", read.getValue("x.iso").image)
        assertTrue("a game in a sub-folder is that folder's game", "sub/y.iso" !in read && "y.iso" !in read)
    }

    /** Found on the Odin 2026-09-27: Skraper's gamelist kept pictures in `downloaded_images`, not `media`; none showed. */
    @Test fun aGamelistPictureIsFoundInAnySubFolder() {
        val tree = mapOf(
            "root" to listOf(FrontEndMedia.Child("root/downloaded_images", "downloaded_images", true, 0),
                FrontEndMedia.Child("root/Bomberman USA.cso", "Bomberman USA.cso", false, 1)),
            "root/downloaded_images" to listOf(FrontEndMedia.Child("root/downloaded_images/Bomberman USA.png", "Bomberman USA.png", false, 1)),
        )
        val path = requireNotNull(gamelist("<gameList><game><path>./Bomberman USA.cso</path>" +
            "<image>./downloaded_images/Bomberman USA.png</image></game></gameList>").getValue("Bomberman USA.cso").image)
        assertEquals("root/downloaded_images/Bomberman USA.png", FrontEndMedia.follow("root", path) { tree[it] })
        assertNull("a missing picture is none", FrontEndMedia.follow("root", "downloaded_images/Other.png") { tree[it] })
        assertNull("a folder is never taken for the picture", FrontEndMedia.follow("root", "downloaded_images") { tree[it] })
        assertNull("an unreadable folder is none", FrontEndMedia.follow("root", path) { null })
    }

    /** Found on the Odin 2026-09-27: the PC's scrape named "Burnout Dominator.iso"; the Odin's copy is "(USA).cso". */
    @Test fun theSameGameUnderAnotherFileNameMatchesByTitleButNeverAmbiguously() {
        assertEquals("burnout dominator", FrontEndMedia.titleKey("Burnout Dominator (USA).cso"))
        assertEquals("burnout dominator", FrontEndMedia.titleKey("Burnout Dominator.iso"))
        assertEquals("mega man maverick hunter x", FrontEndMedia.titleKey("Mega Man - Maverick Hunter X (USA).cso"))
        assertEquals("mega man maverick hunter x", FrontEndMedia.titleKey("Mega Man Maverick Hunter X USA.cso"))
        assertEquals("patapon 2", FrontEndMedia.titleKey("Patapon 2.iso"))
        val one = FrontEndMedia.byTitle(mapOf("Burnout Dominator.iso" to "a", "Patapon 1.iso" to "b", "Patapon 2.iso" to "c"))
        assertEquals("a", one[FrontEndMedia.titleKey("Burnout Dominator (USA).cso")])
        assertNull("another number is another game", one[FrontEndMedia.titleKey("Patapon USA.cso")])
        val shared = FrontEndMedia.byTitle(mapOf("Tetris (USA).gb" to "us", "Tetris (Japan).gb" to "jp"))
        assertTrue("two entries with one title: neither is borrowed", shared.isEmpty())
    }

    /** Users keep media in many layouts (Doug, 2026-09-27): each folder name means one tab, and an unknown folder none. */
    @Test fun mediaFolderNamesMeanTheirTabs() {
        assertEquals(com.goldenageretro.launcher.art.MediaKind.PICTURE, FrontEndMedia.kindOf("downloaded_images"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.PICTURE, FrontEndMedia.kindOf("images"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.BOX, FrontEndMedia.kindOf("box2dfront"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.BOX3D, FrontEndMedia.kindOf("3dboxes"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.BOX3D, FrontEndMedia.kindOf("box-3D"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.PHYSICAL, FrontEndMedia.kindOf("support"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.PHYSICAL, FrontEndMedia.kindOf("physicalmedia"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.SCREENSHOT, FrontEndMedia.kindOf("Screenshots"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.MANUAL, FrontEndMedia.kindOf("manual"))
        assertNull("a games sub-folder is not media", FrontEndMedia.kindOf("# PSP MINIS #"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.LOGO, FrontEndMedia.kindOf("wheel"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.LOGO, FrontEndMedia.kindOf("marquees"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.FANART, FrontEndMedia.kindOf("fanart"))
        assertEquals(com.goldenageretro.launcher.art.MediaKind.VIDEO, FrontEndMedia.kindOf("videos"))
        assertTrue(GameFormat.isDisc("Tekken 6 (USA).cso") && GameFormat.isDisc("Game.CHD"))
        assertTrue(!GameFormat.isDisc("Tetris (World).gb") && !GameFormat.isDisc(null))
    }

    /** IMP-09.12: a gamelist's marquee, video and fan art paths are read, and stay inside the folder. */
    @Test fun aGamelistsLogoVideoAndFanArtAreRead() {
        val game = gamelist("""<gameList><game><path>./Tekken 6.iso</path><marquee>./media/wheel/Tekken 6.png</marquee>
            <video>./media/videos/Tekken 6.mp4</video><fanart>./media/fanart/Tekken 6.jpg</fanart></game>
            <game><path>./x.iso</path><video>../../outside.mp4</video></game></gameList>""").getValue("Tekken 6.iso")
        assertEquals("media/wheel/Tekken 6.png", game.marquee)
        assertEquals("media/videos/Tekken 6.mp4", game.video)
        assertEquals("media/fanart/Tekken 6.jpg", game.fanart)
    }

    @Test fun anEntityCannotReachOutsideTheList() {
        // A hostile list declaring an external entity: document declarations are not processed, so nothing is resolved.
        val read = dat("""<?xml version="1.0"?><!DOCTYPE datafile [<!ENTITY x SYSTEM "file:///proc/self/environ">]>
            <datafile><game name="&x;"><rom name="a.iso" size="1"/></game></datafile>""")
        assertTrue(read["a.iso"]?.title.orEmpty().isEmpty())
    }

    @Test fun aMalformedListKeepsWhatWasReadAndNothingElseBreaks() {
        val read = dat("""<datafile><game name="Good"><rom name="good.iso" size="1"/></game><game name="Bad"><rom name=""")
        assertEquals("Good", read.getValue("good.iso").title)
        assertTrue(gamelist("not xml at all").isEmpty())
        assertTrue("another list kind is not read as this one", dat("<gameList><game><path>./a.iso</path></game></gameList>").isEmpty())
    }

    @Test fun onlyPathsInsideTheFolderAreAccepted() {
        assertEquals("media/images/a.png", FrontEndMedia.inside("./media/images/a.png"))
        assertEquals("media/images/a.png", FrontEndMedia.inside(".\\media\\images\\a.png"))
        listOf("/sdcard/a.png", "../a.png", "media/../../a.png", "content://x/a.png", "C:/a.png", "", "media//a.png")
            .forEach { assertNull(it, FrontEndMedia.inside(it)) }
    }
}
