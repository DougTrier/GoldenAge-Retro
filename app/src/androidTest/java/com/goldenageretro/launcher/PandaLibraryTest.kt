/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.PandaLibrary
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Native exports are data, never launch commands, guessed filenames or access to private emulator storage. */
class PandaLibraryTest {
    private val authority = "com.android.externalstorage.documents"
    private fun doc(id: String) = DocumentsContract.buildDocumentUri(authority, id)
    private fun game(id: String, path: String) = JSONObject().put("id", id).put("romPath", path)
    private fun library(vararg games: JSONObject) = JSONObject().put("folders", JSONObject())
        .put("games", JSONArray(games.toList())).toString()

    @Test fun oneImportMatchesHundredsOfGamesByExactFileIncludingSameBasenames() {
        val games = (0 until 512).map { i ->
            game(UUID(0, i.toLong()).toString(), doc("primary:Roms/$i/Game.3ds").toString())
                .put("title", "Display title $i").put("publisher", "Unused metadata")
        }
        val parsed = requireNotNull(PandaLibrary.parse(library(*games.toTypedArray())))
        assertEquals(512, parsed.entries.size)
        for (i in 0 until 512) assertEquals(UUID(0, i.toLong()).toString(),
            parsed.target(doc("primary:Roms/$i/Game.3ds")))
        assertNull(parsed.target(doc("primary:Other/Game.3ds")))
        assertNull(parsed.target(doc("ABCD-1234:Roms/0/Game.3ds")))
        assertNull(parsed.target(doc("primary:Roms/0/game.3ds")))
        assertEquals(64, parsed.digest.length)
    }

    @Test fun onlyTheGrantPrefixIsNormalized() {
        val nativeId = UUID.randomUUID().toString()
        val file = "primary:Roms/3DS/Game.3ds"
        val parsed = requireNotNull(PandaLibrary.parse(library(game(nativeId, doc(file).toString()))))
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "primary:Roms")
        assertEquals(nativeId, parsed.target(DocumentsContract.buildDocumentUriUsingTree(tree, file)))
        assertNull(parsed.target(DocumentsContract.buildDocumentUriUsingTree(tree, "primary:Outside/Game.3ds")))
        assertNull(parsed.target(doc(file).buildUpon().authority("org.example.documents").build()))
        assertNull(parsed.target(doc(file).buildUpon().appendQueryParameter("path", file).build()))
    }

    @Test fun folderExportsResolveTheirOwnGameIdsWithoutNativeDatabaseAccess() {
        val folderId = UUID.randomUUID().toString()
        val nativeId = UUID.randomUUID().toString()
        val filename = "Game name.3ds"
        val native = Uri.Builder().scheme("folder").authority(folderId).appendPath(filename).build()
        val children = JSONObject().put(filename, game(nativeId, native.toString()))
        val folder = JSONObject().put("id", folderId).put("path",
            DocumentsContract.buildTreeDocumentUri(authority, "primary:Roms/3DS").toString()).put("games", children)
        val text = JSONObject().put("games", JSONArray()).put("folders", JSONObject().put(folderId, folder)).toString()
        val parsed = requireNotNull(PandaLibrary.parse(text))
        assertEquals(nativeId, parsed.target(doc("primary:Roms/3DS/$filename")))
        val volumeRoot = text.replace("primary%3ARoms%2F3DS", "primary%3A")
        assertEquals(nativeId, requireNotNull(PandaLibrary.parse(volumeRoot)).target(doc("primary:$filename")))
        assertNull(PandaLibrary.parse(text.replace("primary%3ARoms%2F3DS", "primary%3ARoms%2F..")))
        assertNull(PandaLibrary.parse(text.replace(folderId, "not-a-uuid")))
    }

    @Test fun duplicateGameOrNativeIdsNeverPickAnArbitraryFirstMatch() {
        val id = UUID.randomUUID().toString()
        val a = game(id, doc("primary:Roms/A.3ds").toString())
        assertNull(PandaLibrary.parse(library(a, a)))
        assertNull(PandaLibrary.parse(library(a, game(UUID.randomUUID().toString(), a.getString("romPath")))))
        assertNull(PandaLibrary.parse(library(a, game(id, doc("primary:Roms/B.3ds").toString()))))
        for (path in listOf("file:///Roms/A.3ds", "folder://$id/A.3ds", "content://evil/document/primary%3ARoms%2FA.3ds",
            doc("primary:Roms/../A.3ds").toString(), doc("primary:Roms/A\\B.3ds").toString())) {
            assertNull(path, PandaLibrary.parse(library(game(id, path))))
        }
    }

    @Test fun strictAndBoundedInputCannotReplaceTheNativeMappingWithCommands() {
        val valid = library(game(UUID.randomUUID().toString(), doc("primary:Roms/Game.3ds").toString()))
        assertNotNull(PandaLibrary.parse(valid))
        for (invalid in listOf("", valid + "{}", valid + "// comment",
            valid.replace("\"games\":", "\"games\":[],\"games\":"),
            valid.replace("\"folders\":{}", "\"folders\":{},\"metadata\":{\"x\":1,\"x\":2}"),
            valid.replace("primary%3ARoms%2FGame.3ds", "primary%3ARoms%2FGame.3ds%00"),
            " ".repeat(PandaLibrary.MAX_BYTES + 1),
            "{\"games\":[],\"folders\":{},\"deep\":" + "[".repeat(12) + "0" + "]".repeat(12) + "}")) {
            assertNull(PandaLibrary.parse(invalid))
        }
    }

    @Test fun explicitImportKeepsOnlyMappingAndRefusesPartialOrChangedInstallationReplacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val prefs = context.getSharedPreferences("panda-launch-library", Context.MODE_PRIVATE)
        val previous = prefs.getString("record", null)
        val folder = File(context.filesDir, "games/panda-import-${UUID.randomUUID()}")
        assertTrue(folder.mkdirs())
        val source = File(folder, "library.json")
        val tree = DocumentsContract.buildTreeDocumentUri("${context.packageName}.ownedfolders", "internal:")
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "internal:${folder.name}/${source.name}")
        val nativeId = UUID.randomUUID().toString()
        try {
            source.writeText(library(game(nativeId, doc("primary:Roms/Game.3ds").toString())
                .put("title", "Unused private metadata")), Charsets.UTF_8)
            assertEquals(1, PandaLibrary.import(context, uri) { "fixture-installation" })
            val saved = requireNotNull(prefs.getString("record", null))
            assertTrue(!saved.contains("Unused private metadata") && !saved.contains(folder.name))
            val linked = requireNotNull(PandaLibrary.read(context, "fixture-installation"))
            assertEquals(nativeId, linked.target(doc("primary:Roms/Game.3ds")))
            assertEquals(linked.digest, PandaLibrary.currentDigest(context))
            source.writeText(library(game(UUID.randomUUID().toString(), doc("primary:Roms/Other.3ds").toString())))
            var reads = 0
            assertNull(PandaLibrary.import(context, uri) { if (++reads == 1) "fixture-installation" else "updated" })
            assertEquals(saved, prefs.getString("record", null))
            // A valid ASCII export can fit by itself while its installation-bound record exceeds the limit.
            val rows = JSONArray()
            val parent = "primary:Roms/" + ("a".repeat(100) + "/").repeat(4)
            repeat(3300) { i -> rows.put(game(UUID(0, i.toLong()).toString(),
                doc(parent + i.toString().padStart(4, '0') + ".3ds").toString())) }
            val envelope = JSONObject().put("folders", JSONObject()).put("games", rows)
            val padding = PandaLibrary.MAX_BYTES - envelope.toString().length
            // Spread padding across valid filenames, all below Android's component length limit.
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val extra = padding / rows.length() + (if (i < padding % rows.length()) 1 else 0)
                check(extra in 0..240)
                row.put("romPath", row.getString("romPath").removeSuffix(".3ds") + "b".repeat(extra) + ".3ds")
            }
            source.writeText(envelope.toString(), Charsets.UTF_8)
            assertNotNull(PandaLibrary.parse(source.readText()))
            assertNull(PandaLibrary.import(context, uri) { "fixture-installation" })
            assertEquals(saved, prefs.getString("record", null))
            assertEquals(nativeId, PandaLibrary.read(context, "fixture-installation")?.target(doc("primary:Roms/Game.3ds")))
            source.writeBytes(byteArrayOf(-61, 40))
            assertNull(PandaLibrary.import(context, uri) { "fixture-installation" })
            assertEquals(saved, prefs.getString("record", null))
            assertTrue(PandaLibrary.forget(context))
            assertNull(prefs.getString("record", null))
            assertNull(PandaLibrary.currentDigest(context))
            assertTrue(source.exists())
        } finally {
            val edit = prefs.edit()
            if (previous == null) edit.remove("record") else edit.putString("record", previous)
            assertTrue(edit.commit())
            PandaLibrary.read(context, "fixture-installation")
            assertTrue(source.delete())
            assertTrue(folder.delete())
        }
    }

    @Test fun publicIntentContainsOnlyTheSelectedNativeUuid() {
        val route = EmulatorRoutes.ALL.single { it.id == "panda3ds.library" }
        val nativeId = UUID.randomUUID().toString()
        val source = doc("primary:Roms/Game.3ds")
        fun request(id: String?) = EmulatorRoutes.intent(route,
            DocumentsContract.buildTreeDocumentUri(authority, "primary:Roms").toString(),
            "primary:Roms/Game.3ds", source, nativeTarget = id)
        val intent = requireNotNull(request(nativeId))
        assertEquals("com.panda3ds.pandroid.app.game.GameLauncher", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("pandroid-game://$nativeId", intent.dataString)
        assertNull(intent.clipData)
        assertTrue(intent.extras == null || intent.extras!!.isEmpty)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertNull(request(null))
        assertNull(request("$nativeId?game=other"))
    }
}
