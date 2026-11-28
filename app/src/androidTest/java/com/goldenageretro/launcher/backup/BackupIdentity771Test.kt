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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

/** Small public-store identity collisions in owned proof roots; no raw DB, original files or game execution. */
@RunWith(AndroidJUnit4::class)
class BackupIdentity771Test {
    private val real771 = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun operator771Only() {
        assertEquals("com.goldenageretro.launcher.proof", real771.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup771-mode"))
    }
    private class Fixture771(private val real771: Context) {
        val root771 = File(real771.filesDir, "backup-identity-proof771-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val noBackup771 = File(root771, "no_backup").apply { check(mkdir()) }
        val context771 = object : ContextWrapper(real771) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root771
            override fun getNoBackupFilesDir(): File = noBackup771
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root771, name)
                val child771 = File(name).canonicalFile
                require(File(name).isAbsolute && child771.toPath().startsWith(root771.canonicalFile.toPath()))
                require(child771.name == "database.db")
                return child771
            }
        }
        suspend fun games771() = LibraryShelf.every(context771, LibraryBrowseScope.SOURCE_ALL, null).sortedBy { it.gameId }
        suspend fun snapshot771() = games771().associateBy { it.gameId }
        suspend fun prepare771(identical771: Boolean = false): List<LibraryGamePreview> {
            val folder771 = File(File(real771.filesDir, "games"), "backup771-generated-" + UUID.randomUUID())
            check(folder771.mkdirs())
            repeat(2) { index771 ->
                val child771 = File(folder771, "slot" + index771).apply { check(mkdir()) }
                val name771 = if (identical771 || index771 == 0) "Portable771.bin" else "Portable771!.bin"
                val bytes771 = ByteArray(64)
                ("SYNTHETIC771-" + index771).toByteArray(Charsets.US_ASCII).copyInto(bytes771)
                File(child771, name771).outputStream().use { it.write(bytes771); it.fd.sync() }
            }
            val uri771 = DocumentsContract.buildTreeDocumentUri(real771.packageName + ".ownedfolders", "internal:" + folder771.name)
            assertTrue(LibraryFolderSelection.open(context771).accept(Intent().setData(uri771).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) is LibraryFolderSelectionResult.Ready)
            assertTrue(LibraryScanController.open(context771).scanGames(fresh = true) is LibraryScanStatus.Published)
            val service771 = NeedsReviewService.open(context771)
            val review771 = service771.load()
            check(review771 is NeedsReviewService.Load.Ready)
            val files771 = review771.snapshot.unresolved.flatMap { it.files }
            assertEquals(2, files771.size)
            files771.forEach { assertTrue(service771.chooseFile(it, "mega-drive") is NeedsReviewService.Result.Recorded) }
            assertTrue(LibraryScanController.open(context771).scanGames(fresh = true) is LibraryScanStatus.Published)
            val games771 = games771()
            assertEquals(2, games771.size)
            assertEquals(2, games771.map { it.gameId }.toSet().size)
            assertTrue(games771.all { it.platformId == "mega-drive" })
            return games771
        }
        suspend fun file771(game771: LibraryGamePreview): String {
            val source771 = GameLaunches.open(context771).source(game771.gameId.toString())
            check(source771 is LaunchSource.Ready)
            return source771.documentId.substringAfterLast('/')
        }
        suspend fun named771(name771: String): LibraryGamePreview {
            for (game771 in games771()) if (file771(game771) == name771) return game771
            throw AssertionError("owned named fixture must exist771")
        }
        suspend fun input771(section771: BackupSection, reference771: GameRef): StagedBackup {
            val original771 = ByteArrayOutputStream().also { Backups.write(context771, it) }.toByteArray()
            val entries771 = LinkedHashMap<String, ByteArray>()
            ZipInputStream(original771.inputStream()).use { zip771 ->
                while (true) { val entry771 = zip771.nextEntry ?: break; entries771[entry771.name] = zip771.readBytes() }
            }
            val list771 = JSONArray().put(reference771.toJson())
            val body771 = if (section771 == BackupSection.COLLECTIONS)
                JSONArray().put(JSONObject().put("name", "Identity771").put("position", 0).put("members", list771)).toString()
            else list771.toString()
            val bytes771 = body771.toByteArray(Charsets.UTF_8)
            entries771[section771.file] = bytes771
            val manifest771 = JSONObject(String(entries771.getValue("manifest.json"), Charsets.UTF_8))
            manifest771.getJSONObject("sections").getJSONObject(section771.name).put("count", 1).put("sha256", Backups.sha256(bytes771))
            entries771["manifest.json"] = manifest771.toString().toByteArray(Charsets.UTF_8)
            val output771 = ByteArrayOutputStream()
            ZipOutputStream(output771).use { zip771 -> entries771.forEach { (name771, value771) ->
                zip771.putNextEntry(ZipEntry(name771)); zip771.write(value771); zip771.closeEntry()
            } }
            val (staged771, refusal771) = Backups.stage(output771.toByteArray().inputStream())
            assertNull(refusal771)
            return staged771!!
        }
        suspend fun restore771(section771: BackupSection, reference771: GameRef): SectionResult {
            val result771 = withTimeout(20000) { Backups.restore(context771, input771(section771, reference771), setOf(section771)) }
            assertNotNull(result771)
            return result771!!.single()
        }
        suspend fun members771(): Set<UUID> {
            val store771 = LibraryCollections.open(context771)
            val list771 = store771.list()
            check(list771 is CollectionListRead.Ready)
            val collection771 = list771.items.single { it.name == "Identity771" }
            val members771 = store771.members(collection771)
            check(members771 is CollectionMembersRead.Ready)
            assertNull(members771.next)
            assertEquals(collection771.memberCount.toInt(), members771.items.size)
            return members771.items.map { it.gameId }.toSet()
        }
    }
    private suspend fun refused771(section771: BackupSection, identical771: Boolean = false,
        filename771: String? = "Portable771.bin", title771: String? = null, alias771: Boolean = false) {
        val f771 = Fixture771(real771)
        val games771 = f771.prepare771(identical771)
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(f771.context771).favorite(games771.last(), true))
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(f771.context771).hide(games771.first(), true))
        val before771 = f771.snapshot771()
        val reference771 = GameRef(if (alias771) "genesis" else "mega-drive", title771 ?: games771.first().title!!, filename771)
        val outcome771 = f771.restore771(section771, reference771)
        assertEquals("ambiguous or unresolved reference must remain unmatched771", SectionResult(section771, 0, 1, 0), outcome771)
        assertEquals("no game value, unset state or revision changed771", before771, f771.snapshot771())
        if (section771 == BackupSection.COLLECTIONS) assertEquals(emptySet<UUID>(), f771.members771())
    }
    @Test fun identicalBasenamesAndAliasNeverChooseAnArbitraryFavorite() = runBlocking<Unit> {
        refused771(BackupSection.FAVORITES, identical771 = true, alias771 = true)
    }
    @Test fun identicalBasenamesNeverChooseAnArbitraryHiddenGame() = runBlocking<Unit> {
        refused771(BackupSection.HIDDEN, identical771 = true)
    }
    @Test fun identicalBasenamesLeaveTheRestoredCollectionUnmatched() = runBlocking<Unit> {
        refused771(BackupSection.COLLECTIONS, identical771 = true)
    }
    @Test fun missingFilenameDoesNotGuessBetweenMatchingPlainTitles() = runBlocking<Unit> {
        refused771(BackupSection.FAVORITES, filename771 = "not-present771.bin")
    }
    @Test fun nullFilenameDoesNotChooseTheFirstMatchingTitle() = runBlocking<Unit> {
        refused771(BackupSection.FAVORITES, filename771 = null)
    }
    @Test fun wrongTitleDoesNotMatchOnlyBecauseTheFilenameExists() = runBlocking<Unit> {
        refused771(BackupSection.FAVORITES, title771 = "Different771")
    }
    @Test fun exactFilenameSelectsOnlyItsFavoriteAmongMatchingPlainTitles() = runBlocking<Unit> {
        val f771 = Fixture771(real771); f771.prepare771()
        val target771 = f771.named771("Portable771!.bin")
        val sibling771 = f771.named771("Portable771.bin")
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(f771.context771).favorite(sibling771, true))
        val before771 = f771.snapshot771()
        assertEquals(SectionResult(BackupSection.FAVORITES, 1, 0, 0),
            f771.restore771(BackupSection.FAVORITES, GameRef("mega-drive", target771.title!!, "Portable771!.bin")))
        val after771 = f771.snapshot771()
        assertEquals(before771.getValue(sibling771.gameId), after771.getValue(sibling771.gameId))
        assertTrue(after771.getValue(target771.gameId).favorite == true)
        assertTrue(after771.getValue(target771.gameId).favoriteRevision > before771.getValue(target771.gameId).favoriteRevision)
        assertEquals(before771.getValue(target771.gameId).hidden, after771.getValue(target771.gameId).hidden)
    }
    @Test fun exactFilenameSelectsOnlyItsHiddenGameAmongMatchingPlainTitles() = runBlocking<Unit> {
        val f771 = Fixture771(real771); f771.prepare771()
        val target771 = f771.named771("Portable771.bin")
        val sibling771 = f771.named771("Portable771!.bin")
        assertEquals(ShelfWrite.Saved, LibraryShelf.open(f771.context771).hide(sibling771, true))
        val before771 = f771.snapshot771()
        assertEquals(SectionResult(BackupSection.HIDDEN, 1, 0, 0),
            f771.restore771(BackupSection.HIDDEN, GameRef("mega-drive", target771.title!!, "Portable771.bin")))
        val after771 = f771.snapshot771()
        assertEquals(before771.getValue(sibling771.gameId), after771.getValue(sibling771.gameId))
        assertTrue(after771.getValue(target771.gameId).hidden == true)
        assertTrue(after771.getValue(target771.gameId).hiddenRevision > before771.getValue(target771.gameId).hiddenRevision)
        assertEquals(before771.getValue(target771.gameId).favorite, after771.getValue(target771.gameId).favorite)
    }
    @Test fun exactFilenameAddsOnlyItsIdentityToTheRestoredCollection() = runBlocking<Unit> {
        val f771 = Fixture771(real771); f771.prepare771()
        val target771 = f771.named771("Portable771!.bin")
        val before771 = f771.snapshot771()
        assertEquals(SectionResult(BackupSection.COLLECTIONS, 1, 0, 0),
            f771.restore771(BackupSection.COLLECTIONS, GameRef("mega-drive", target771.title!!, "Portable771!.bin")))
        assertEquals(setOf(target771.gameId), f771.members771())
        assertEquals(before771, f771.snapshot771())
    }
}
