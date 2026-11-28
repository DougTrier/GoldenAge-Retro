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
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.persistence.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** All shipped storage identities, independent tiny public-store libraries; never game execution or scale. */
@RunWith(AndroidJUnit4::class)
class BackupPlatforms770Test {
    private val real770 = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var expected770: List<String>
    @Before fun explicit770OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", real770.packageName)
        val args770 = InstrumentationRegistry.getArguments()
        assertEquals("operator", args770.getString("backup770-mode"))
        expected770 = args770.getString("backup770-platforms")!!.split(',')
        assertEquals(expected770.sorted().distinct(), expected770)
        assertTrue(expected770.size in 1..256)
        assertTrue("mega-drive" in expected770)
    }
    private class Fixture770(private val real770: Context) {
        val root770 = File(real770.filesDir, "backup-platform-matrix-proof770-" + UUID.randomUUID())
            .apply { check(mkdir()) }
        private val noBackup770 = File(root770, "no_backup").apply { check(mkdir()) }
        val context770 = object : ContextWrapper(real770) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root770
            override fun getNoBackupFilesDir(): File = noBackup770
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root770, name)
                val candidate770 = File(name).canonicalFile
                require(File(name).isAbsolute && candidate770.toPath().startsWith(root770.canonicalFile.toPath()))
                require(candidate770.name == "database.db")
                return candidate770
            }
        }
        suspend fun games770() = LibraryShelf.every(context770, LibraryBrowseScope.SOURCE_ALL, null)
        suspend fun prepare770(platforms770: List<String>, seed770: String) {
            check(platforms770.size in 1..256)
            val service770 = NeedsReviewService.open(context770)
            val folder770 = File(File(real770.filesDir, "games"), "backup770-generated-" + UUID.randomUUID())
            check(folder770.mkdirs())
            platforms770.forEachIndexed { index770, platform770 ->
                val child770 = File(folder770, "p" + index770.toString().padStart(3, '0')).apply { check(mkdir()) }
                val bytes770 = ByteArray(64)
                ("SYNTHETIC770-" + seed770 + "-" + platform770).toByteArray(Charsets.US_ASCII).copyInto(bytes770)
                File(child770, "Portable770.bin").outputStream().use { it.write(bytes770); it.fd.sync() }
            }
            val uri770 = DocumentsContract.buildTreeDocumentUri(real770.packageName + ".ownedfolders",
                "internal:" + folder770.name)
            val admitted770 = LibraryFolderSelection.open(context770).accept(Intent().setData(uri770).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            assertTrue(admitted770 is LibraryFolderSelectionResult.Ready)
            assertTrue(LibraryScanController.open(context770).scanGames(fresh = true) is LibraryScanStatus.Published)
            val load770 = service770.load()
            check(load770 is NeedsReviewService.Load.Ready)
            val files770 = load770.snapshot.unresolved.flatMap { it.files }
            assertEquals(platforms770.size, files770.size)
            val assigned770 = HashSet<Int>()
            for (file770 in files770) {
                val index770 = file770.documentId.substringBeforeLast('/').substringAfterLast('/').removePrefix("p").toInt()
                assertTrue(index770 in platforms770.indices && assigned770.add(index770))
                assertTrue(service770.chooseFile(file770, platforms770[index770]) is NeedsReviewService.Result.Recorded)
            }
            assertTrue(LibraryScanController.open(context770).scanGames(fresh = true) is LibraryScanStatus.Published)
            val games770 = games770()
            assertEquals(platforms770.size, games770.size)
            assertEquals(platforms770.toSet(), games770.map { it.platformId }.toSet())
            assertEquals(1, games770.map { it.title }.toSet().size)
            games770.forEach { game770 ->
                val source770 = GameLaunches.open(context770).source(game770.gameId.toString())
                check(source770 is LaunchSource.Ready)
                assertEquals("Portable770.bin", source770.documentId.substringAfterLast('/'))
            }
        }
        suspend fun collection770(games770: List<LibraryGamePreview>) {
            val id770 = UUID.randomUUID()
            val admitted770 = LibraryCollectionCreate.submit(context770, "Matrix770", 0, id770)
            check(admitted770 is CollectionCreateAdmission.Accepted)
            admitted770.handle.await()
            assertNotNull(admitted770.handle.receipt())
            for (game770 in games770) {
                val opened770 = LibraryCollectionMemberEditors.open(context770, id770, game770.gameId, game770.identityLinkRevision)
                check(opened770 is CollectionMemberEditorOpen.Opened)
                val editor770 = opened770.editor
                try {
                    assertEquals(CollectionEditorEdit.Accepted, editor770.setPresent(true))
                    val state770 = withTimeout(20000) { editor770.state.first { it.status != CollectionEditorStatus.PENDING } }
                    assertEquals(CollectionEditorStatus.KEPT, state770.status)
                    assertTrue(state770.durable && state770.pairRevision > 0)
                } finally { editor770.close() }
            }
        }
        suspend fun members770(): Set<UUID> {
            val store770 = LibraryCollections.open(context770)
            val list770 = store770.list()
            check(list770 is CollectionListRead.Ready)
            val collection770 = list770.items.single { it.name == "Matrix770" }
            val members770 = HashSet<UUID>()
            var cursor770: CollectionMemberCursor? = null
            do {
                val read770 = store770.members(collection770, cursor770)
                check(read770 is CollectionMembersRead.Ready)
                assertTrue(members770.addAll(read770.items.map { it.gameId }))
                cursor770 = read770.next
            } while (cursor770 != null)
            assertEquals(collection770.memberCount.toInt(), members770.size)
            return members770
        }
        suspend fun roots770() = LibraryFolderSelection.open(context770).folders().map { it.toString() }.toSet()
        suspend fun archive770(): ByteArray = ByteArrayOutputStream().also { Backups.write(context770, it) }.toByteArray()
    }
    private fun entries770(bytes770: ByteArray): LinkedHashMap<String, ByteArray> {
        val entries770 = LinkedHashMap<String, ByteArray>()
        ZipInputStream(bytes770.inputStream()).use { zip770 ->
            while (true) { val entry770 = zip770.nextEntry ?: break; entries770[entry770.name] = zip770.readBytes() }
        }
        return entries770
    }
    private fun staged770(bytes770: ByteArray): StagedBackup {
        val result770 = Backups.stage(bytes770.inputStream())
        assertNull(result770.second)
        return result770.first!!
    }
    private fun favorite770(bytes770: ByteArray, reference770: JSONObject): StagedBackup {
        val entries770 = entries770(bytes770)
        val body770 = JSONArray().put(reference770).toString().toByteArray(Charsets.UTF_8)
        entries770[BackupSection.FAVORITES.file] = body770
        val manifest770 = JSONObject(String(entries770.getValue("manifest.json"), Charsets.UTF_8))
        manifest770.getJSONObject("sections").getJSONObject("FAVORITES").put("count", 1)
            .put("sha256", Backups.sha256(body770))
        entries770["manifest.json"] = manifest770.toString().toByteArray(Charsets.UTF_8)
        val output770 = ByteArrayOutputStream()
        ZipOutputStream(output770).use { zip770 -> entries770.forEach { (name770, value770) ->
            zip770.putNextEntry(ZipEntry(name770)); zip770.write(value770); zip770.closeEntry()
        } }
        return staged770(output770.toByteArray())
    }
    @Test fun portableIdentityAcrossEveryShippedPlatformAndRegisteredAlias() = runBlocking<Unit> {
        withTimeout(360000) {
            val source770 = Fixture770(real770)
            assertEquals(expected770, NeedsReviewService.open(source770.context770).allSystems().map { it.platformId }.sorted())
            source770.prepare770(expected770, "source")
            val sourceGames770 = source770.games770().sortedBy { it.platformId }
            val hidden770 = expected770.filterIndexed { index770, _ -> index770 % 2 == 0 }.toSet()
            val shelf770 = LibraryShelf.open(source770.context770)
            for (game770 in sourceGames770) {
                assertEquals(ShelfWrite.Saved, shelf770.favorite(game770, true))
                if (game770.platformId in hidden770) assertEquals(ShelfWrite.Saved, shelf770.hide(game770, true))
            }
            source770.collection770(sourceGames770)
            assertEquals(sourceGames770.map { it.gameId }.toSet(), source770.members770())
            val bytes770 = source770.archive770()
            val originalHash770 = Backups.sha256(bytes770)
            val staged770 = staged770(bytes770)
            assertEquals(expected770.size, staged770.counts[BackupSection.FAVORITES])
            assertEquals(hidden770.size, staged770.counts[BackupSection.HIDDEN])
            assertEquals(1, staged770.counts[BackupSection.COLLECTIONS])
            val json770 = entries770(bytes770).filterKeys { it.endsWith(".json") }.values.joinToString("\n") { String(it, Charsets.UTF_8) }
            sourceGames770.forEach { assertFalse(it.gameId.toString() in json770) }
            assertFalse(source770.root770.absolutePath in json770)
            val target770 = Fixture770(real770)
            target770.prepare770(expected770, "target")
            val before770 = target770.games770()
            val sourceIds770 = sourceGames770.map { it.gameId }.toSet()
            assertTrue(before770.none { it.gameId in sourceIds770 || it.favorite == true || it.hidden == true })
            assertTrue(PanelChoice(target770.context770).save(setOf(LibraryPanel.ClockAndBattery)))
            val roots770 = target770.roots770()
            val chosen770 = setOf(BackupSection.FAVORITES, BackupSection.HIDDEN, BackupSection.COLLECTIONS)
            val results770 = Backups.restore(target770.context770, staged770, chosen770)
            assertNotNull(results770)
            assertEquals(chosen770, results770!!.map { it.section }.toSet())
            results770.forEach { assertEquals(0, it.failed); assertEquals(0, it.notFound) }
            assertEquals(expected770.size, results770.single { it.section == BackupSection.FAVORITES }.applied)
            assertEquals(hidden770.size, results770.single { it.section == BackupSection.HIDDEN }.applied)
            assertEquals(expected770.size, results770.single { it.section == BackupSection.COLLECTIONS }.applied)
            val restored770 = target770.games770()
            assertEquals(expected770.toSet(), restored770.filter { it.favorite == true }.map { it.platformId }.toSet())
            assertEquals(hidden770, restored770.filter { it.hidden == true }.map { it.platformId }.toSet())
            assertEquals(restored770.map { it.gameId }.toSet(), target770.members770())
            assertEquals(roots770, target770.roots770())
            assertEquals(setOf(LibraryPanel.ClockAndBattery), PanelChoice(target770.context770).read())
            val mega770 = restored770.single { it.platformId == "mega-drive" }
            assertEquals(ShelfWrite.Saved, LibraryShelf.open(target770.context770).favorite(mega770, false))
            val alias770 = GameRef("genesis", mega770.title!!, "Portable770.bin").toJson()
            val aliasResult770 = Backups.restore(target770.context770, favorite770(bytes770, alias770), setOf(BackupSection.FAVORITES))
            assertNotNull(aliasResult770)
            assertEquals("registered platform alias must link to canonical identity770",
                listOf(SectionResult(BackupSection.FAVORITES, 1, 0, 0)), aliasResult770)
            assertEquals(expected770.toSet(), target770.games770().filter { it.favorite == true }.map { it.platformId }.toSet())
            assertEquals(hidden770, target770.games770().filter { it.hidden == true }.map { it.platformId }.toSet())
            assertEquals(restored770.map { it.gameId }.toSet(), target770.members770())
            assertEquals(originalHash770, Backups.sha256(bytes770))
            File(target770.root770, "matrix770-witness.json").writeText(JSONObject()
                .put("platforms", JSONArray(expected770)).put("favorites", expected770.size).put("hidden", hidden770.size)
                .put("members", expected770.size).put("independentIds", true).put("alias", "genesis=mega-drive").toString())
        }
    }
    @Test fun unknownPlatformNeverGuessesTheOnlySameTitleCandidate() = runBlocking<Unit> {
        val target770 = Fixture770(real770)
        target770.prepare770(listOf("mega-drive"), "unknown")
        val before770 = target770.games770().single()
        val input770 = favorite770(target770.archive770(), GameRef("unregistered-platform770", before770.title!!, "Portable770.bin").toJson())
        assertEquals(listOf(SectionResult(BackupSection.FAVORITES, 0, 1, 0)),
            Backups.restore(target770.context770, input770, setOf(BackupSection.FAVORITES)))
        assertTrue(target770.games770().single().favorite != true)
    }
}
