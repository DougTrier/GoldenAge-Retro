/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.LibraryCollections
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1046: a large backup restored twice, and a restore cancelled part-way then repeated, leave every collection
 * exactly once and report every game this library lacks as not found. Runs only in the isolated proof package with the
 * operator argument, against private databases under its own folder (the pattern of baseline 766).
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreStress1046Test {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var context: Context

    @Before fun admitBeforeAnyStore() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup1046-mode"))
        root = File(real.filesDir, "backup-stress-proof1046-" + UUID.randomUUID()).apply { check(mkdir()) }
        context = isolatedRestoreContext(real, root)
    }

    @After fun removeTheIsolatedFolder() { if (::root.isInitialized) root.deleteRecursively() }

    private fun ref(index: Int) = JSONObject().put("platform", "gb").put("title", "Stress Game $index").put("file", "Stress $index.gb")

    private fun staged(collections: Int, members: Int, favorites: Int): StagedBackup {
        val favoriteBytes = JSONArray().apply { repeat(favorites) { put(ref(it)) } }.toString().toByteArray()
        val collectionBytes = JSONArray().apply {
            repeat(collections) { c -> put(JSONObject().put("name", "Stress $c").put("position", c)
                .put("members", JSONArray().apply { repeat(members) { put(ref(c * members + it)) } })) }
        }.toString().toByteArray()
        fun spec(kind: BackupSection, bytes: ByteArray, count: Int) =
            JSONObject().put("file", kind.file).put("sha256", Backups.sha256(bytes)).put("count", count)
        val manifest = JSONObject().put("format", "goldenage-backup").put("schemaVersion", 1).put("minimumFeatureVersion", 1)
            .put("appVersion", "stress").put("created", 1L).put("sections", JSONObject()
                .put(BackupSection.FAVORITES.name, spec(BackupSection.FAVORITES, favoriteBytes, favorites))
                .put(BackupSection.COLLECTIONS.name, spec(BackupSection.COLLECTIONS, collectionBytes, collections)))
        val archive = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                listOf("manifest.json" to manifest.toString().toByteArray(), BackupSection.FAVORITES.file to favoriteBytes,
                    BackupSection.COLLECTIONS.file to collectionBytes).forEach { (name, bytes) ->
                    z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry()
                }
            }
        }.toByteArray()
        val (backup, refusal) = Backups.stage(ByteArrayInputStream(archive))
        assertEquals(null, refusal)
        return checkNotNull(backup)
    }

    private suspend fun names(): List<String> {
        val all = ArrayList<String>()
        var cursor: CollectionListCursor? = null
        do {
            val page = LibraryCollections.open(context).list(after = cursor) as? CollectionListRead.Ready
                ?: throw AssertionError("the collection list is readable")
            all += page.items.map { it.name }
            cursor = page.next
        } while (cursor != null)
        return all
    }

    private fun result(results: List<SectionResult>?, section: BackupSection) =
        checkNotNull(results) { "the restore ran (its recovery backup was written)" }.single { it.section == section }

    @Test fun aLargeBackupRestoredTwiceLeavesEveryCollectionOnceAndReportsMissingGames() = runBlocking {
        val limit = LibraryCollections.MAX_COLLECTIONS.toInt()
        val backup = staged(collections = 300, members = 10, favorites = 5_000)
        val chosen = setOf(BackupSection.FAVORITES, BackupSection.COLLECTIONS)
        repeat(2) { pass ->
            val started = System.nanoTime()
            val results = withTimeout(600_000) { Backups.restore(context, backup, chosen) }
            val seconds = (System.nanoTime() - started) / 1_000_000_000
            val favorites = result(results, BackupSection.FAVORITES)
            val collections = result(results, BackupSection.COLLECTIONS)
            assertEquals("pass $pass: no favorite failed", 0, favorites.failed)
            assertEquals("pass $pass: every favorite is reported missing", 5_000, favorites.notFound)
            assertEquals("pass $pass: no collection failed", 0, collections.failed)
            // 300 named, the device keeps 256 (INV-614): the rest are reported as over the limit, never as failures.
            assertEquals("pass $pass: the 44 past the limit are named as such", 300 - limit, collections.full)
            assertEquals("pass $pass: every member of a kept collection is reported missing", limit * 10, collections.notFound)
            val now = names()
            assertEquals("pass $pass: 256 collections, once each (took $seconds s)", limit, now.size)
            assertEquals(limit, now.toSet().size)
        }
    }

    @Test fun cancellingTheCallerDuringApplyAndRetryingLeavesEveryCollectionOnce() = runBlocking {
        val backup = staged(collections = 200, members = 2, favorites = 0)
        val chosen = setOf(BackupSection.COLLECTIONS)
        val first = async(Dispatchers.Default) { Backups.restore(context, backup, chosen) }
        // A paged read during the restore's own writes may report the list changed; that sample is simply retried.
        withTimeout(300_000) {
            while (true) {
                val count = runCatching { names().size }.getOrNull()
                if (count != null && count >= 40) {
                    assertTrue("must observe an in-progress restore", count < 200)
                    break
                }
                delay(50)
            }
        }
        first.cancel()
        val interrupted = runCatching { first.await() }
        assertTrue("caller cancellation must propagate", interrupted.exceptionOrNull() is CancellationException)
        // Once recovery is durable, apply is NonCancellable. Verify completion before a retry can mask a partial write.
        val expected = List(200) { "Stress $it" }.sorted()
        assertEquals(expected, names().sorted())
        val second = withTimeout(600_000) { Backups.restore(context, backup, chosen) }
        assertNotNull(second)
        assertEquals(0, result(second, BackupSection.COLLECTIONS).failed)
        assertEquals("every collection exactly once after the repeat", expected, names().sorted())
    }
}

internal fun isolatedRestoreContext(real: Context, root: File): Context {
    val noBackup = File(root, "no_backup").apply { check(mkdir()) }
    return object : ContextWrapper(real) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = root
        override fun getNoBackupFilesDir(): File = noBackup
        override fun getDatabasePath(name: String): File {
            if (name == "goldenage-retro.db") return File(root, name)
            val candidate = File(name).canonicalFile
            require(File(name).isAbsolute && candidate.toPath().startsWith(root.canonicalFile.toPath()))
            require(candidate.name == "database.db")
            return candidate
        }
    }
}
