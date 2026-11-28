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
import android.os.Process
import android.provider.DocumentsContract
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual public metadata calls; the wrapped provider never delegates outside this process. */
@RunWith(AndroidJUnit4::class)
class GameCopyCommit966Test {
    private val app966 = InstrumentationRegistry.getInstrumentation().targetContext
    private val token966 = "copy966-" + UUID.randomUUID()
    private lateinit var root966: File
    private lateinit var record966: File
    private var created966 = false
    private val canary966 = byteArrayOf(9, 6, 6, 19, 26)
    private val source966 = "content://goldenage.copy966/tree/source"
    private val copyTree966 = "content://goldenage.copy966/tree/copies"
    private val entered966 = CountDownLatch(1)
    private val release966 = CountDownLatch(1)
    private val queried966 = AtomicBoolean()
    private val error966 = AtomicReference<Throwable?>()
    private val answer966 = AtomicReference<Pair<String, String>?>()
    private var worker966: Thread? = null
    private val initialUsed966 = 11L

    @Before fun ownPrivateCopyRecord966() {
        // Kept copies are not offered in 1.33.0.0 (Doug, November 26, 2026: "Turn it off"): this operator-only class
        // proves their launch proof, and does not run while they are off. Its provider fixture serves no file, which
        // the proof has read since Codex's eighth release re-audit; it must serve one before kept copies return.
        assumeTrue("kept copies are not offered in this version",
            keptCopiesOffered)
        assertEquals("com.goldenageretro.launcher.proof", app966.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("copy966-mode"))
        root966 = File(app966.cacheDir, token966)
        check(root966.mkdir())
        created966 = true
        assertEquals(app966.cacheDir.canonicalFile, root966.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root966.path).st_uid)
        File(root966, "canary").writeBytes(canary966)
        record966 = File(root966, "game-copies.json")
    }

    @After fun retireOnlyPrivateCopyRecord966() {
        release966.countDown()
        worker966?.let { worker ->
            worker.join(5_000)
            assertFalse("copy966 worker must end before cleanup", worker.isAlive)
        }
        if (created966) {
            assertEquals(app966.cacheDir.canonicalFile, root966.canonicalFile.parentFile)
            assertEquals(Process.myUid(), Os.lstat(root966.path).st_uid)
            assertArrayEquals(canary966, File(root966, "canary").readBytes())
            check(root966.deleteRecursively())
        }
    }

    @Test fun acknowledgedPinSurvivesOlderProviderRead966() = overlap966(false, true)

    @Test fun acknowledgedUnpinSurvivesOlderProviderRead966() = overlap966(true, false)

    @Test fun removedSyntheticRecordIsNotResurrected966() {
        val context = context966()
        seed966(false)
        begin966(context)
        val changed = JSONObject(record966.readText())
        changed.put("copies", JSONArray().put(changed.getJSONArray("copies").getJSONObject(1)))
        record966.writeText(changed.toString())
        val durable = record966.readBytes()
        finish966()
        assertNull(answer966.get())
        assertArrayEquals(durable, record966.readBytes())
        assertNull(GameCopies.of(context, "game966"))
    }

    @Test fun replacedSyntheticGenerationNeverLaunchesOldTarget966() {
        val context = context966()
        seed966(false)
        begin966(context)
        val changed = JSONObject(record966.readText())
        changed.getJSONArray("copies").getJSONObject(0)
            .put("copyDoc", "copies/game966/new966.bin").put("sha256", "new966")
        record966.writeText(changed.toString())
        val durable = record966.readBytes()
        finish966()
        assertNull(answer966.get())
        assertArrayEquals(durable, record966.readBytes())
        assertEquals("copies/game966/new966.bin", GameCopies.of(context, "game966")?.copyDoc)
    }

    @Test fun unchangedLaunchKeepsTargetAndUnrelatedDurableFields966() {
        val context = context966()
        seed966(false)
        val other = checkNotNull(GameCopies.of(context, "other966"))
        begin966(context)
        finish966()
        assertEquals(copyTree966 to "copies/game966/game966.bin", answer966.get())
        assertEquals(other, GameCopies.of(context, "other966"))
        assertTrue(checkNotNull(GameCopies.of(context, "game966")).lastUsed > initialUsed966)
        assertEquals("unrelated-folder966", GameCopies.folder(context))
        assertEquals(966L, GameCopies.limit(context))
        assertFalse(GameCopies.pin(context, "missing966", true))
    }

    private fun overlap966(before: Boolean, after: Boolean) {
        val context = context966()
        seed966(before)
        val other = checkNotNull(GameCopies.of(context, "other966"))
        begin966(context)
        // The person's Keep, asked from the main thread through the copies' owner as the Storage page asks it (INV-884,
        // baseline 1175), is acknowledged while the older provider read is still held.
        val pinned = runBlocking {
            withTimeout(5_000) {
                withContext(Dispatchers.Main) { GameCopies.edit { GameCopies.pin(context, "game966", after) } }
            }
        }
        assertTrue(pinned)
        assertEquals(after, GameCopies.of(context, "game966")?.pinned)
        assertEquals("provider remains held after the acknowledged Keep", 1L, release966.count)
        finish966()
        assertNotNull(answer966.get())
        assertEquals(copyTree966 to "copies/game966/game966.bin", answer966.get())
        assertEquals("older launch bookkeeping must preserve acknowledged pin state", after,
            GameCopies.of(context, "game966")?.pinned)
        assertEquals(other, GameCopies.of(context, "other966"))
        assertEquals("unrelated-folder966", GameCopies.folder(context))
        assertEquals(966L, GameCopies.limit(context))
    }

    private fun begin966(context: Context) {
        worker966 = Thread {
            try { answer966.set(GameCopies.forLaunch(context, "game966", source966, "source966", null)) }
            catch (caught: Throwable) { error966.set(caught) }
        }.also { it.start() }
        assertTrue("copy966 query must reach the owned gate", entered966.await(5, TimeUnit.SECONDS))
    }

    private fun finish966() {
        release966.countDown()
        val worker = checkNotNull(worker966)
        worker.join(5_000)
        assertFalse("copy966 worker exceeded its deadline", worker.isAlive)
        error966.get()?.let { throw AssertionError("copy966 worker failed", it) }
    }

    private fun seed966(pinned: Boolean) {
        fun row966(id: String, selectedPin: Boolean): JSONObject = JSONObject()
            .put("gameId", id).put("title", id).put("sourceTree", source966).put("sourceDoc", "source966")
            .put("size", 4L).put("modified", 7L).put("sha256", "old966").put("copyTree", copyTree966)
            .put("copyDoc", "copies/" + id + "/" + id + ".bin")
            .put("lastUsed", initialUsed966).put("pinned", selectedPin).put("members", JSONArray())
        record966.writeText(JSONObject().put("folder", "unrelated-folder966").put("limit", 966L)
            .put("copies", JSONArray().put(row966("game966", pinned)).put(row966("other966", true))).toString())
    }

    private fun context966(): Context {
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                assertEquals("goldenage.copy966", uri.authority)
                assertEquals("copies/game966/game966.bin", DocumentsContract.getDocumentId(uri))
                if (queried966.compareAndSet(false, true)) {
                    entered966.countDown()
                    check(release966.await(5, TimeUnit.SECONDS)) { "copy966 provider release deadline" }
                }
                return MatrixCursor(checkNotNull(projection)).apply { addRow(arrayOf<Any>("game966.bin", 4L, 7L)) }
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("copy966 read only")
            override fun update(uri: Uri, values: ContentValues?, selection: String?,
                selectionArgs: Array<out String>?): Int = error("copy966 read only")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                error("copy966 read only")
        }
        val resolver = ContentResolver.wrap(provider)
        return object : ContextWrapper(app966) {
            override fun getFilesDir(): File = root966
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = resolver
        }
    }
}
