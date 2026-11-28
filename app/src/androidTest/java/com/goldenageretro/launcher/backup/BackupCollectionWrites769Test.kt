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
import android.content.Intent
import android.provider.DocumentsContract
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.persistence.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual namespaced private SQLite refusals; never daily app data, shared storage or a scale scan. */
@RunWith(AndroidJUnit4::class)
class BackupCollectionWrites769Test {
    private val real769 = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun operator769Only() {
        assertEquals("com.goldenageretro.launcher.proof", real769.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup769-mode"))
    }
    private class Fixture769(private val real769: Context) {
        val root769 = File(real769.filesDir, "backup-collection-writes-proof769-" + UUID.randomUUID())
            .apply { check(mkdir()) }
        private val noBackup769 = File(root769, "no_backup").apply { check(mkdir()) }
        val context769 = object : ContextWrapper(real769) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root769
            override fun getNoBackupFilesDir(): File = noBackup769
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root769, name)
                val candidate769 = File(name).canonicalFile
                require(File(name).isAbsolute && candidate769.toPath().startsWith(root769.canonicalFile.toPath()))
                require(candidate769.name == "database.db")
                return candidate769
            }
        }
        suspend fun warm769() { LibraryCollections.open(context769).list() }
        private fun active769(): File {
            val files769 = root769.walkTopDown().filter { it.isFile && it.name == "database.db" }.toList()
            check(files769.size == 1) { "one own current generation only" }
            return files769.single().canonicalFile.also { check(it.toPath().startsWith(root769.canonicalFile.toPath())) }
        }
        fun sql769(statement769: String) {
            BundledSQLiteDriver().open(active769().path,
                SQLITE_OPEN_READWRITE or SQLITE_OPEN_FULLMUTEX or SQLITE_OPEN_NOFOLLOW).use { db769 ->
                db769.prepare(statement769).use { check(!it.step()) }
            }
        }
        fun gateCreate769() = sql769("CREATE TRIGGER refuse_create769 BEFORE INSERT ON library_collection " +
            "WHEN NEW.name='Blocked769' BEGIN SELECT RAISE(ABORT,'owned create refusal769'); END")
        fun gateMember769(game769: UUID? = null) {
            val when769 = game769?.let { "WHEN NEW.gameId='$it' " }.orEmpty()
            sql769("CREATE TRIGGER refuse_member769 BEFORE INSERT ON library_collection_member " +
                when769 + "BEGIN SELECT RAISE(ABORT,'owned member refusal769'); END")
        }
        suspend fun barrier769() {
            val admitted769 = LibraryCollectionCreate.submit(context769, "Barrier769-" + UUID.randomUUID(), 0)
            check(admitted769 is CollectionCreateAdmission.Accepted)
            val done769 = withTimeout(20000) { admitted769.handle.await() }
            assertTrue(done769 is CollectionCreateOutcome.Written)
            assertNotNull(admitted769.handle.receipt())
        }
        suspend fun collections769(): List<LibraryCollectionView> {
            val read769 = LibraryCollections.open(context769).list()
            check(read769 is CollectionListRead.Ready)
            return read769.items
        }
        suspend fun members769(name769: String): Set<UUID> {
            val store769 = LibraryCollections.open(context769)
            return collections769().filter { it.name == name769 }.flatMap { collection769 ->
                val read769 = store769.members(collection769)
                check(read769 is CollectionMembersRead.Ready)
                read769.items.map { it.gameId }
            }.toSet()
        }
        suspend fun games769(): List<LibraryGamePreview> {
            val folder769 = File(File(real769.filesDir, "games"), "backup769-generated-" + UUID.randomUUID())
            check(folder769.mkdirs())
            for (name769 in listOf("Cedar769.gbc", "Maple769.gbc")) {
                val bytes769 = ByteArray(32768)
                "SYNTH769".toByteArray(Charsets.US_ASCII).copyInto(bytes769, 0x134)
                bytes769[0x143] = 0xC0.toByte()
                var checksum769 = 0
                for (at769 in 0x134..0x14C) checksum769 = checksum769 - (bytes769[at769].toInt() and 255) - 1
                bytes769[0x14D] = checksum769.toByte()
                File(folder769, name769).outputStream().use { it.write(bytes769); it.fd.sync() }
            }
            val uri769 = DocumentsContract.buildTreeDocumentUri(real769.packageName + ".ownedfolders",
                "internal:" + folder769.name)
            val accepted769 = LibraryFolderSelection.open(context769).accept(Intent().setData(uri769).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            assertTrue(accepted769 is LibraryFolderSelectionResult.Ready)
            assertTrue(LibraryScanController.open(context769).scanGames(fresh = true) is LibraryScanStatus.Published)
            val games769 = LibraryShelf.every(context769, LibraryBrowseScope.SOURCE_ALL, null).sortedBy { it.title }
            assertEquals(2, games769.size)
            assertTrue(games769.all { it.platformId == "gameboy-color" })
            return games769
        }
        suspend fun item769(name769: String, games769: List<LibraryGamePreview> = emptyList()): JSONObject {
            val members769 = JSONArray()
            for (game769 in games769) {
                val source769 = GameLaunches.open(context769).source(game769.gameId.toString())
                check(source769 is LaunchSource.Ready)
                members769.put(GameRef(SearchLibrary.canonicalSystem(game769.platformId!!), game769.title!!,
                    source769.documentId.substringAfterLast('/')).toJson())
            }
            return JSONObject().put("name", name769).put("position", 0).put("members", members769)
        }
        suspend fun staged769(vararg items769: JSONObject): StagedBackup {
            val bytes769 = ByteArrayOutputStream().also { Backups.write(context769, it) }.toByteArray()
            val entries769 = LinkedHashMap<String, ByteArray>()
            ZipInputStream(bytes769.inputStream()).use { zip769 ->
                while (true) { val entry769 = zip769.nextEntry ?: break; entries769[entry769.name] = zip769.readBytes() }
            }
            val body769 = JSONArray(items769.toList()).toString().toByteArray(Charsets.UTF_8)
            entries769[BackupSection.COLLECTIONS.file] = body769
            val manifest769 = JSONObject(String(entries769.getValue("manifest.json"), Charsets.UTF_8))
            manifest769.getJSONObject("sections").getJSONObject("COLLECTIONS")
                .put("count", items769.size).put("sha256", Backups.sha256(body769))
            entries769["manifest.json"] = manifest769.toString().toByteArray(Charsets.UTF_8)
            val output769 = ByteArrayOutputStream()
            ZipOutputStream(output769).use { zip769 ->
                entries769.forEach { (name769, value769) ->
                    zip769.putNextEntry(ZipEntry(name769)); zip769.write(value769); zip769.closeEntry()
                }
            }
            val staged769 = Backups.stage(output769.toByteArray().inputStream())
            assertNull(staged769.second)
            return staged769.first!!
        }
        suspend fun restore769(staged769: StagedBackup): SectionResult {
            val result769 = withTimeout(20000) { Backups.restore(context769, staged769, setOf(BackupSection.COLLECTIONS)) }
            assertNotNull(result769)
            return result769!!.single()
        }
    }
    @Test fun actualCreateRefusalReportsFailedInsteadOfSuccess() = runBlocking<Unit> {
        val f769 = Fixture769(real769); f769.warm769()
        val input769 = f769.staged769(f769.item769("Blocked769"))
        f769.gateCreate769()
        val result769 = f769.restore769(input769)
        f769.barrier769()
        assertFalse(f769.collections769().any { it.name == "Blocked769" })
        assertEquals("failed collection create must be reported769", 1, result769.failed)
        assertEquals(0, result769.applied)
    }
    @Test fun actualMemberRefusalNeverCountsAsApplied() = runBlocking<Unit> {
        val f769 = Fixture769(real769); val games769 = f769.games769()
        val input769 = f769.staged769(f769.item769("Members769", games769.take(1)))
        f769.gateMember769()
        val result769 = f769.restore769(input769)
        f769.barrier769()
        assertEquals(emptySet<UUID>(), f769.members769("Members769"))
        assertEquals("failed membership must be reported769", 1, result769.failed)
        assertEquals("queued is not applied769", 0, result769.applied)
    }
    @Test fun blockedCreateDoesNotHideAnAllowedSibling() = runBlocking<Unit> {
        val f769 = Fixture769(real769); f769.warm769()
        val input769 = f769.staged769(f769.item769("Blocked769"), f769.item769("Allowed769"))
        f769.gateCreate769()
        val result769 = f769.restore769(input769)
        f769.barrier769()
        assertEquals(1, result769.failed)
        assertFalse(f769.collections769().any { it.name == "Blocked769" })
        assertEquals(1, f769.collections769().count { it.name == "Allowed769" })
    }
    @Test fun oneRefusedMemberRetainsOnlyTheDurableSibling() = runBlocking<Unit> {
        val f769 = Fixture769(real769); val games769 = f769.games769()
        val input769 = f769.staged769(f769.item769("Partial769", games769))
        f769.gateMember769(games769.first().gameId)
        val result769 = f769.restore769(input769)
        f769.barrier769()
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 1, 0, 1), result769)
        assertEquals(setOf(games769.last().gameId), f769.members769("Partial769"))
    }
    @Test fun successfulMembersAreDurableWhenRestoreReturns() = runBlocking<Unit> {
        val f769 = Fixture769(real769); val games769 = f769.games769()
        val input769 = f769.staged769(f769.item769("Durable769", games769))
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 2, 0, 0), f769.restore769(input769))
        assertEquals(games769.map { it.gameId }.toSet(), f769.members769("Durable769"))
    }
    @Test fun laterCreateRetryAfterDroppingOwnedGateSucceeds() = runBlocking<Unit> {
        val f769 = Fixture769(real769); f769.warm769()
        val input769 = f769.staged769(f769.item769("Blocked769"))
        f769.gateCreate769()
        assertEquals(1, f769.restore769(input769).failed)
        f769.sql769("DROP TRIGGER refuse_create769")
        assertEquals(0, f769.restore769(input769).failed)
        assertEquals(1, f769.collections769().count { it.name == "Blocked769" })
    }
    @Test fun laterMemberRetryDoesNotPretendTheRefusedWriteCommitted() = runBlocking<Unit> {
        val f769 = Fixture769(real769); val games769 = f769.games769()
        val input769 = f769.staged769(f769.item769("Retry769", games769.take(1)))
        f769.gateMember769()
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 0, 0, 1), f769.restore769(input769))
        f769.sql769("DROP TRIGGER refuse_member769")
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 1, 0, 0), f769.restore769(input769))
        assertEquals(setOf(games769.first().gameId), f769.members769("Retry769"))
    }
    @Test fun failedMemberRestorePreservesUnselectedFavoriteAndSettings() = runBlocking<Unit> {
        val f769 = Fixture769(real769); val games769 = f769.games769()
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(f769.context769).favorite(games769.last(), true))
        assertTrue(PanelChoice(f769.context769).save(setOf(LibraryPanel.ClockAndBattery)))
        val input769 = f769.staged769(f769.item769("Preserve769", games769.take(1)))
        f769.gateMember769()
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 0, 0, 1), f769.restore769(input769))
        val current769 = LibraryShelf.every(f769.context769, LibraryBrowseScope.SOURCE_ALL, null)
        assertTrue(current769.single { it.gameId == games769.last().gameId }.favorite == true)
        assertEquals(setOf(LibraryPanel.ClockAndBattery), PanelChoice(f769.context769).read())
    }
}
