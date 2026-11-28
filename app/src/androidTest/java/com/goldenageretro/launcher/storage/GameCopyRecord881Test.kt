/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The kept-copies record and the files a copy run makes (baseline 1175): an unreadable record is never written over
 * (INV-881), and only files a run journaled as its own are ever removed or put back (INV-883). The record lives in this
 * test's own folder, and every document call goes to an in-process document store; no real storage is touched.
 */
@RunWith(AndroidJUnit4::class)
class GameCopyRecord881Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var record: File
    private val folder = "content://com.android.externalstorage.documents/tree/primary%3ACopies"
    private val game = "primary:Copies/g881"

    /** The store's documents: id to display name; a document's folder is its id up to the last slash. */
    private val docs = linkedMapOf<String, String>()

    @Before fun ownRecordFolder() {
        root = File(app.cacheDir, "copies881-" + UUID.randomUUID())
        check(root.mkdir())
        record = File(root, "game-copies.json")
    }

    @After fun removeRecordFolder() { check(root.deleteRecursively()) }

    @Test fun anUnreadableRecordIsKeptByteForByteAndNothingIsWrittenOverIt() {
        val context = context()
        val damaged = "{\"folder\":\"$folder\",\"limit\":1,\"copies\":[{\"gameId\":".toByteArray()
        record.writeBytes(damaged)
        assertFalse(GameCopies.readable(context))
        assertFalse("a limit change is refused", GameCopies.setLimit(context, 64L))
        assertFalse("a pin is refused", GameCopies.pin(context, "g881", true))
        assertEquals("a copy does not start", CopyStart.UNREADABLE,
            GameCopies.start(context, "g881", "Game", "content://goldenage.copies881/tree/share", "share/Game.iso"))
        assertArrayEquals("the record is exactly as it was", damaged, record.readBytes())
    }

    /**
     * Codex release re-audit 12: what an earlier version recorded is read from one read of the record, every name it
     * can read is kept (a copy whose member cannot be read still lists its own file), and a part it cannot read makes
     * the list not whole, so the page never says nothing is kept while part of the record was unreadable. Read only.
     */
    @Test fun theEarlierListReadsWhatItCanAndSaysWhenItIsNotWhole() {
        val context = context()
        assertEquals(EarlierCopies(null, emptyList(), emptyList(), whole = true), GameCopies.earlier(context))
        val damaged = "{\"copies\":[".toByteArray()
        record.writeBytes(damaged)
        assertNull("an unreadable record lists nothing", GameCopies.earlier(context))
        assertArrayEquals(damaged, record.readBytes())
        val seeded = JSONObject().put("folder", folder)
            .put("copies", JSONArray().put(JSONObject().put("gameId", "g881").put("title", "Game").put("size", 4L)
                .put("copyDoc", "$game/Game.cue").put("members", JSONArray().put(JSONObject().put("copyDoc", 5))
                    .put(JSONObject().put("copyDoc", "$game/Game.bin")))))
            .put("staged", JSONObject().put("h881", JSONArray().put("$game/Other.part")
                .put(JSONObject().put("doc", "$game/Old.previous").put("original", "Old.bin")).put(7)
                .put(JSONObject().put("doc", 5))))
            .toString().toByteArray()
        record.writeBytes(seeded)
        val listed = checkNotNull(GameCopies.earlier(context))
        assertEquals(folder, listed.folder)
        assertEquals(listOf(EarlierCopy("Game", 4L, listOf("$game/Game.cue", "$game/Game.bin"))), listed.kept)
        assertEquals(listOf("$game/Other.part", "$game/Old.previous"), listed.unfinished)
        assertFalse("a member and two journal entries could not be read", listed.whole)
        assertArrayEquals("nothing is written", seeded, record.readBytes())
        record.writeBytes(JSONObject().put("folder", folder).toString().toByteArray())
        assertEquals(EarlierCopies(folder, emptyList(), emptyList(), whole = true), GameCopies.earlier(context))
        // A folder that is not text is not a folder, and the list is not whole; one that is text is kept as recorded.
        record.writeBytes(JSONObject().put("folder", 5).toString().toByteArray())
        assertEquals(EarlierCopies(null, emptyList(), emptyList(), whole = false), GameCopies.earlier(context))
        record.writeBytes(JSONObject().put("folder", "not a tree").toString().toByteArray())
        assertEquals(EarlierCopies("not a tree", emptyList(), emptyList(), whole = true), GameCopies.earlier(context))
    }

    /**
     * Codex release re-audit 13, finding 13-03: Android says "file not found" for a record it cannot open as well as
     * for one that is not there. A folder standing at the record's name, or a record the app may not read, is
     * unreadable: never listed as "No copies are recorded", never written over (INV-881). Read only.
     */
    @Test fun aRecordThatCannotBeOpenedIsNeverTakenForNone() {
        val context = context()
        check(record.mkdir())
        assertNull("a folder at the record's name lists nothing", GameCopies.earlier(context))
        assertFalse(GameCopies.readable(context))
        assertFalse("nothing is written over it", GameCopies.setLimit(context, 64L))
        assertTrue(record.isDirectory)
        check(record.delete())
        val kept = JSONObject().put("folder", folder).put("copies", JSONArray()).toString().toByteArray()
        record.writeBytes(kept)
        try {
            check(record.setReadable(false, false))
            assumeTrue("the device refuses the app its own unreadable file", !record.canRead())
            assertNull("a record that cannot be opened lists nothing", GameCopies.earlier(context))
            assertFalse(GameCopies.readable(context))
            assertFalse("nothing is written over it", GameCopies.setLimit(context, 64L))
        } finally {
            check(record.setReadable(true, true))
        }
        assertArrayEquals("the record is exactly as it was", kept, record.readBytes())
    }

    @Test fun noRecordYetIsReadableAndTheFirstChangeMakesOne() {
        val context = context()
        assertFalse(record.exists())
        assertTrue(GameCopies.readable(context))
        assertTrue(GameCopies.setLimit(context, 64L))
        assertEquals(64L, GameCopies.limit(context))
    }

    /** INV-884: the record is never read or written on the main thread; a change goes through the shared owner. */
    @Test fun theRecordIsNeverTouchedOnTheMainThreadAndChangesGoThroughItsOwner() {
        val context = context()
        var refused: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            refused = runCatching { GameCopies.limit(context) }.exceptionOrNull()
        }
        assertTrue("a read on the main thread is refused: $refused", refused is IllegalStateException)
        val kept = runBlocking {
            withContext(Dispatchers.Main) { GameCopies.edit { GameCopies.setLimit(context, 64L) } }
        }
        assertTrue("a change asked from the main thread is written off it", kept)
        assertEquals(64L, GameCopies.limit(context))
    }

    /**
     * INV-894 (baseline 1176): a change accepted and still waiting behind another is carried out even when the screen
     * that asked for it closes; only its answer to that screen is dropped.
     */
    @Test fun aQueuedChangeIsCarriedOutWhenItsScreenCloses() {
        val context = context()
        val holding = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        val screen = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
        screen.launch { GameCopies.edit { entered.countDown(); holding.await(); GameCopies.setLimit(context, 11L) } }
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val queued = screen.launch { GameCopies.edit { GameCopies.setLimit(context, 22L) } }
        Thread.sleep(200)
        screen.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        holding.countDown()
        val end = System.currentTimeMillis() + 5_000
        while (GameCopies.limit(context) != 22L && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue("the closing screen cancelled only its own wait", queued.isCancelled)
        assertEquals("the queued change was still carried out", 22L, GameCopies.limit(context))
    }

    @Test fun removingACopyTakesWhatItsRunJournaledAndLeavesTheSameNamesOfThePersons() {
        val context = context()
        listOf("Game.iso", "Game.iso.previous", "Game.iso.part", "Game.bin.previous", "Game.srm")
            .forEach { docs["$game/$it"] = it }
        seed(staged = listOf("$game/Game.bin.previous"))
        assertTrue(GameCopies.remove(context, "g881"))
        assertEquals("the copy and its journaled file went; the person's files and the save stayed",
            setOf("Game.iso.previous", "Game.iso.part", "Game.srm"), docs.values.toSet())
        assertNull(GameCopies.of(context, "g881"))
        assertNull("nothing of the game stays journaled",
            JSONObject(record.readText()).optJSONObject("staged")?.opt("g881"))
    }

    @Test fun settlingPutsBackOrRemovesOnlyJournaledFiles() {
        val context = context()
        listOf("Old.iso.previous", "Run.part", "Mine.iso.previous", "Mine.part").forEach { docs["$game/$it"] = it }
        seed(staged = listOf("$game/Old.iso.previous", "$game/Run.part"))
        val parent = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(folder), game)
        GameCopies.settleStaged(context, "g881", folder, parent)
        assertEquals("the journaled aside is back under its name, the journaled part is gone, the person's stay",
            setOf("Old.iso", "Mine.iso.previous", "Mine.part"), docs.values.toSet())
        assertNull(JSONObject(record.readText()).optJSONObject("staged")?.opt("g881"))
    }

    /** INV-904 (baseline 1177): a set-aside file goes back under the name journaled with it, never one guessed. */
    @Test fun settlingPutsASetAsideFileBackUnderItsJournaledName() {
        val context = context()
        listOf("Disc.iso.1a2b3c4d.previous", "track.deadbeef.previous").forEach { docs["$game/$it"] = it }
        seed(staged = emptyList())
        val record = JSONObject(record.readText())
        record.getJSONObject("staged").put("g881", JSONArray()
            .put(JSONObject().put("doc", "$game/Disc.iso.1a2b3c4d.previous").put("original", "Disc.iso"))
            .put("$game/track.deadbeef.previous"))
        this.record.writeText(record.toString())
        GameCopies.settleStaged(context, "g881", folder,
            DocumentsContract.buildDocumentUriUsingTree(Uri.parse(folder), game))
        assertEquals("the marked one under its journaled name; the unjournaled one without only its suffix",
            setOf("Disc.iso", "track.deadbeef"), docs.values.toSet())
    }

    private fun seed(staged: List<String>) {
        val copy = JSONObject().put("gameId", "g881").put("title", "Game").put("sourceTree", "share")
            .put("sourceDoc", "share/Game.iso").put("size", 4L).put("modified", 7L).put("sha256", "h881")
            .put("copyTree", folder).put("copyDoc", "$game/Game.iso").put("lastUsed", 1L).put("pinned", false)
            .put("members", JSONArray())
        record.writeText(JSONObject().put("folder", folder).put("limit", 1L shl 40).put("copies", JSONArray().put(copy))
            .put("staged", JSONObject().put("g881", JSONArray(staged))).toString())
    }

    private fun context(): Context {
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                val columns = checkNotNull(projection)
                val cursor = MatrixCursor(columns)
                fun row(id: String) = cursor.addRow(columns.map<String, Any> { column ->
                    when (column) {
                        Document.COLUMN_DOCUMENT_ID -> id
                        Document.COLUMN_DISPLAY_NAME -> docs.getValue(id)
                        Document.COLUMN_SIZE -> 4L
                        else -> 7L
                    }
                }.toTypedArray())
                val id = DocumentsContract.getDocumentId(uri)
                if (uri.lastPathSegment == "children") {
                    docs.keys.filter { it.substringBeforeLast('/') == id }.forEach(::row)
                }
                else if (id in docs) row(id)
                return cursor
            }
            override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
                val input = checkNotNull(extras)
                // getParcelable(String, Class) needs API 33; the app's minimum is API 30.
                @Suppress("DEPRECATION")
                val uri = checkNotNull(input.getParcelable<Uri>("uri"))
                val id = DocumentsContract.getDocumentId(uri)
                check(id in docs) { "no document $id" }
                return when (method) {
                    "android:deleteDocument" -> { docs.remove(id); Bundle() }
                    "android:renameDocument" -> {
                        val name = checkNotNull(input.getString(Document.COLUMN_DISPLAY_NAME))
                        val renamed = id.substringBeforeLast('/') + "/" + name
                        check(renamed !in docs) { "$name exists" }
                        docs.remove(id)
                        docs[renamed] = name
                        Bundle().apply {
                            val moved = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(folder), renamed)
                            putParcelable("uri", moved)
                        }
                    }
                    else -> error("copies881 does not $method")
                }
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("copies881 creates nothing")
            override fun update(uri: Uri, values: ContentValues?, selection: String?,
                selectionArgs: Array<out String>?): Int = error("copies881 updates nothing")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                error("copies881 deletes by call only")
        }
        val resolver = ContentResolver.wrap(provider)
        return object : ContextWrapper(app) {
            override fun getFilesDir(): File = root
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = resolver
        }
    }
}
