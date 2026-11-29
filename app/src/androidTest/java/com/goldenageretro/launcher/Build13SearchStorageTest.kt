/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.storage.StorageCare
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Build13SearchStorageTest {
    @Test fun editedAndDownloadedTitlesMatchAlongsideTheOriginalAndRefreshAfterAnEdit() = runBlocking {
        val fixture = GenreEditorFixture(2)
        try {
            fixture.publishUnified()
            val ids = fixture.games.map { it.gameId.toString() }
            val downloaded = ScrapedMedia.folder(fixture.context, ids[0]).apply { mkdirs() }
            File(downloaded, "details.json").writeText("""{"title":"Astral Courier"}""")
            val art = GameArt(fixture.context)
            val input = checkNotNull(LibraryEffectiveGenreSearchInput.readUnified(fixture.context,
                LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false))
            val named = input.withDisplayedTitles(art.searchTitles(ids))
            assertEquals(ids[0], named.match(named.interpret("Astral Courier")).games.single().gameId.toString())
            assertEquals(2, named.match(named.interpret("Cloud Harbor Dash")).games.size)
            assertTrue(GameEdits(fixture.context).saveTitle(ids[0], "Lantern Voyage"))
            art.changed(ids[0])
            val changed = input.withDisplayedTitles(art.searchTitles(ids))
            assertEquals(ids[0], changed.match(changed.interpret("Lantern Voyage")).games.single().gameId.toString())
            assertTrue(changed.match(changed.interpret("Astral Courier")).games.isEmpty())
            assertEquals(2, changed.match(changed.interpret("Cloud Harbor Dash")).games.size)
            val evaluated = checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(fixture.context,
                changed, changed.interpret("puzzle games")))
            assertTrue(evaluated.strongTitle("Lantern Voyage"))
        } finally { fixture.close() }
    }

    @Test fun androidStorageSeparatesCoversFromOtherImagesAndDetails() {
        val fixture = GenreEditorFixture(1)
        try {
            val folder = ScrapedMedia.folder(fixture.context, fixture.games[0].gameId.toString()).apply { mkdirs() }
            File(folder, "box").writeBytes(ByteArray(10))
            File(folder, "box3d.libretro").writeBytes(ByteArray(20))
            File(folder, "screenshot").writeBytes(ByteArray(30))
            File(folder, "details.json").writeText("{}")
            val use = StorageCare.measure(fixture.context)
            assertEquals(30L, use.downloaded.box)
            assertEquals(30L, use.downloaded.images)
            assertEquals(2L, use.downloaded.details)
            assertEquals(62L, use.art)
        } finally { fixture.close() }
    }
}
