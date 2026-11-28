/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Operator-only742: positive small-library preservation; no personal files, SQL, UI picker reset or scale run. */
@RunWith(AndroidJUnit4::class)
class FaultLibrary742Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val marker get() = File(context.filesDir, "fault742-library.json")
    private val folder get() = File(File(context.filesDir, "games"), "fault742-generated")
    private val names = listOf("Orchid.gbc", "Maple.gbc", "Cedar.gbc")

    @Before fun requireExplicitProofOwner() {
        assertEquals("isolated proof app only", "com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator-only fixture", "operator",
            InstrumentationRegistry.getArguments().getString("fault742-mode"))
    }

    @Test fun prepareThreePublishedGamesAndPositiveUserEdits() = runBlocking {
        assertFalse("never replace a fixture marker", marker.exists())
        val before = SearchLibrary.read(context)
        assertTrue("seed only a genuinely empty proof library", before == SearchLibraryRead.NoLibrary ||
            (before is SearchLibraryRead.Ready && before.games.isEmpty()))
        assertTrue("no existing root is replaced", LibraryFolderSelection.open(context).folders().isEmpty())
        assertTrue(folder.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator))
        assertFalse("exclusive synthetic directory", folder.exists())
        assertTrue(folder.mkdirs())
        names.forEachIndexed { index, name ->
            val bytes = ByteArray(32 * 1024)
            "SYNTH742$index".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0x134)
            bytes[0x143] = 0xC0.toByte()
            var checksum = 0
            for (at in 0x134..0x14C) checksum = checksum - (bytes[at].toInt() and 255) - 1
            bytes[0x14D] = checksum.toByte()
            FileOutputStream(File(folder, name)).use { it.write(bytes); it.fd.sync() }
        }
        val tree = DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders",
            "internal:${folder.name}")
        val result = LibraryFolderSelection.open(context).accept(Intent().setData(tree).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertTrue("own-UID folder retained: $result", result is LibraryFolderSelectionResult.Ready)
        val scan = LibraryScanController.open(context).scanGames(fresh = true)
        assertTrue("three-file publication succeeds: $scan", scan is LibraryScanStatus.Published)
        val games = LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null).sortedBy { it.gameId }
        assertEquals("positive published library", 3, games.size)
        val shelf = LibraryShelf.open(context)
        assertEquals(ShelfWrite.Saved, shelf.favorite(games[0], true))
        assertEquals(ShelfWrite.Saved, shelf.hide(games[1], true))
        val sealed = snapshot()
        FileOutputStream(marker).use { it.write(sealed.toByteArray(Charsets.UTF_8)); it.fd.sync() }
    }

    @Test fun verifyExactPopulatedLibraryWithoutReseeding() = runBlocking {
        assertTrue("prepared populated marker must exist; never reseed", marker.isFile)
        assertTrue("bounded private marker", marker.length() in 1..65_536L)
        val expected = marker.readText(Charsets.UTF_8)
        assertEquals("all published identities, edits, revisions, roots and original bytes survive", expected, snapshot())
    }

    private suspend fun snapshot(): String {
        val games = LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null).sortedBy { it.gameId }
        assertEquals("a nonempty witness is required", 3, games.size)
        assertEquals("one positive Favorite survives", 1, games.count { it.favorite == true })
        assertEquals("one positive Hide survives", 1, games.count { it.hidden == true })
        val read = SearchLibrary.read(context)
        assertTrue("actual published search view", read is SearchLibraryRead.Ready)
        val search = (read as SearchLibraryRead.Ready).games.sortedBy { it.gameId }
        assertEquals(3, search.size)
        val roots = LibraryFolderSelection.open(context).folders().sortedBy { it.id }
        assertEquals("the same owned selected root", 1, roots.size)
        return JSONObject().put("games", JSONArray(games.map { it.toString() }))
            .put("search", JSONArray(search.map { it.toString() }))
            .put("roots", JSONArray(roots.map { it.toString() }))
            .put("files", JSONArray(names.map { name ->
                val file = File(folder, name)
                assertEquals("generated source size", 32 * 1024L, file.length())
                name + ":" + MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
            })).toString()
    }
}
