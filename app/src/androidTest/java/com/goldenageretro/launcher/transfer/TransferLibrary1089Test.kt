/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * INV-709 (baseline 1089), on a disposable emulator with the app's real stores: the browser's library list carries only
 * titles, systems and favorites, never a path or a file; a change names a game this session listed or is refused; a
 * title the handheld would not keep is refused; a kept title is the game's own and Use the found title takes it away.
 */
@RunWith(AndroidJUnit4::class)
class TransferLibrary1089Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val gameId = UUID.randomUUID()

    @After fun clean() { GameEdits.folder(app, gameId.toString()).deleteRecursively() }

    private fun body(response: Response): Pair<Int, String> {
        val out = java.io.ByteArrayOutputStream()
        val status = Response::class.java.getDeclaredField("status").apply { isAccessible = true }.getInt(response)
        val bytes = Response::class.java.getDeclaredField("body").apply { isAccessible = true }.get(response) as ByteArray
        out.write(bytes)
        return status to out.toString("UTF-8")
    }

    /** Lists [game] in this session the way the list does, so a change can name it. */
    private fun listed(library: TransferLibrary, game: LibraryGamePreview) {
        (TransferLibrary::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(library)
            as TransferLibrarySnapshot).publish(listOf(game), 0)
    }

    @Test fun theListCarriesOnlyTitlesSystemsAndFavorites() {
        val (status, text) = body(TransferLibrary(app).list())
        assertEquals(200, status)
        val json = JSONObject(text)
        val games = json.getJSONArray("games")
        for (i in 0 until games.length()) {
            assertEquals(setOf("id", "title", "system", "favorite", "ownTitle"), games.getJSONObject(i).keys().asSequence().toSet())
        }
        assertTrue("no path or file is ever in it", !text.contains("/storage/") && !text.contains("content://"))
    }

    /** Forced red for INV-709: a change must name a game this session listed. */
    @Test fun aChangeNamesAListedGameOrIsRefused() {
        val library = TransferLibrary(app)
        assertEquals(404, body(library.edit(JSONObject().put("id", gameId.toString()).put("title", "Anything"))).first)
        assertEquals(400, body(library.edit(null)).first)
    }

    @Test fun aKeptTitleIsTheGamesOwnAndUseTheFoundTitleTakesItAway() {
        val library = TransferLibrary(app)
        listed(library, LibraryGamePreview(gameId, "nes", "Found (USA).nes", LibraryTitleSource.SOURCE_LABEL, false, null,
            null, 0, 0, 1, true))
        assertEquals("a title the handheld would not keep", 422,
            body(library.edit(JSONObject().put("id", gameId.toString()).put("title", "\u0007"))).first)
        assertEquals(200, body(library.edit(JSONObject().put("id", gameId.toString()).put("title", "My Own Name"))).first)
        assertEquals("My Own Name", GameEdits(app).media(gameId.toString())?.title)
        assertEquals(200, body(library.edit(JSONObject().put("id", gameId.toString()).put("title", JSONObject.NULL))).first)
        assertNull(GameEdits(app).media(gameId.toString())?.title)
    }
}
