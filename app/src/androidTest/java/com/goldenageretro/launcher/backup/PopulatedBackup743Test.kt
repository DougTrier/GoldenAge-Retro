/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.graphics.Bitmap
import android.content.Intent
import android.provider.DocumentsContract
import android.os.Process
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.apps.AndroidGameChoices
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit source/destination operator phases; restores only an isolated proof app, never the daily app. */
@RunWith(AndroidJUnit4::class)
class PopulatedBackup743Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun owned743File(name: String) = File(context.filesDir, "backup743-$name")
    private val archive get() = owned743File("source.zip")
    private val witness get() = owned743File("source-witness.json")
    private val serial get() = context.getSystemService(UserManager::class.java)
        .getSerialNumberForUser(Process.myUserHandle())

    @Before fun explicitProofOwnerOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup743-mode"))
        Appearance.load(context)
    }

    @Test fun prepareSourceWithNonemptySectionsAndActualPicture() = runBlocking {
        assertFalse("never replace a prepared backup", archive.exists())
        prepare743Games()
        val all = read743Games()
        val shelf = LibraryShelf.open(context)
        assertEquals(ShelfWrite.Saved, shelf.favorite(all[0], true))
        assertEquals(ShelfWrite.Saved, shelf.hide(all[1], true))
        create743Collection("Source743", all[2])
        assertTrue(PanelChoice(context).save(setOf(LibraryPanel.ClockAndBattery)))
        val bitmap = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff4d8f37.toInt())
        val picture = ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            .toByteArray()
        bitmap.recycle()
        val (hash, refusal) = AppearancePictures.store(context, picture)
        assertNull(refusal)
        assertNotNull(hash)
        assertTrue(Appearance.commit(Look(mapOf("color.accent" to "#FFCC00"), mapOf(ScreenScope.MAIN to hash!!))))
        assertTrue(AndroidGameChoices(context).set(context.packageName, serial, true))
        assertTrue(AndroidGameChoices(context).set(MISSING_PACKAGE, serial, true))
        save743Custom("Source743")
        archive.outputStream().use { Backups.write(context, it) }
        val entries = read743Entries()
        val manifest = JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8))
        val listed = manifest.getJSONObject("sections")
        assertEquals(BackupSection.entries.map { it.name }.toSet(), listed.keys().asSequence().toSet())
        BackupSection.entries.forEach { section ->
            assertEquals(Backups.sha256(entries.getValue(section.file)), listed.getJSONObject(section.name).getString("sha256"))
            assertTrue("every section has a positive witness: $section", listed.getJSONObject(section.name).getInt("count") > 0)
        }
        assertEquals(Backups.EXCLUDED.toSet(), manifest.getJSONArray("excluded").strings743().toSet())
        assertArrayEquals(picture, entries.getValue("pictures/$hash"))
        assertEquals(setOf("manifest.json") + BackupSection.entries.map { it.file } + "pictures/$hash", entries.keys)
        assertEquals(setOf(context.packageName, MISSING_PACKAGE), JSONArray(String(entries.getValue(BackupSection.ANDROID_GAMES.file))).strings743().toSet())
        val text = entries.filterKeys { it.endsWith(".json") }.values.joinToString("\n") { String(it, Charsets.UTF_8) }
        all.forEach { assertFalse("game UUIDs are not portable", it.gameId.toString() in text) }
        assertFalse("no machine path", context.filesDir.absolutePath in text)
        assertFalse("no portable folder grants", ".ownedfolders/tree/" in text)
        seal743(witness, JSONObject().put("archiveSha256", Backups.sha256(archive.readBytes()))
            .put("sourceIds", JSONArray(all.map { it.gameId.toString() })).put("pictureHash", hash)
            .put("titles", JSONArray(all.map { it.title })).toString())
    }

    @Test fun prepareIndependentDestinationWithoutReseedingTheSource() = runBlocking {
        assertTrue("operator supplies the immutable source archive", archive.isFile && witness.isFile)
        assertFalse(owned743File("destination.json").exists())
        assertEquals(source743Witness().getString("archiveSha256"), Backups.sha256(archive.readBytes()))
        prepare743Games()
        val all = read743Games()
        val oldIds = source743Witness().getJSONArray("sourceIds").strings743().toSet()
        assertTrue("destination has independent game identities", all.none { it.gameId.toString() in oldIds })
        assertEquals(source743Witness().getJSONArray("titles").strings743(), all.map { it.title })
        val shelf = LibraryShelf.open(context)
        assertEquals(ShelfWrite.Saved, shelf.favorite(all[0], false))
        assertEquals(ShelfWrite.Saved, shelf.hide(all[1], false))
        assertEquals(ShelfWrite.Saved, shelf.favorite(all[2], true))
        create743Collection("Newer743", all[0])
        assertTrue(PanelChoice(context).save(setOf(LibraryPanel.RecentlyAdded)))
        assertTrue(AndroidGameChoices(context).set(context.packageName + ".test", serial, true))
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertNull(AppearancePictures.original(context, source743Witness().getString("pictureHash")))
        assertNull(CustomProviders.saved(context))
        seal743(owned743File("destination.json"), JSONObject().put("ids", JSONArray(all.map { it.gameId.toString() }))
            .put("roots", read743Roots()).toString())
    }

    @Test fun restorePortableSectionsPreservesNewerWorkAndWritesRecoveryFirst() = runBlocking {
        require743Destination()
        assertFalse("one restore attempt per owned destination", owned743File("restored.json").exists())
        val (staged, refusal) = archive.inputStream().use { Backups.stage(it) }
        assertNull(refusal)
        val chosen = BackupSection.entries.toSet() - BackupSection.SETTINGS
        val results = Backups.restore(context, staged!!, chosen)
        assertNotNull("recovery succeeds before applying any section", results)
        assertEquals(chosen, results!!.map { it.section }.toSet())
        results.forEach { assertEquals("no section reports a failed write: $it", 0, it.failed) }
        assertEquals(1, results.single { it.section == BackupSection.FAVORITES }.applied)
        assertEquals(1, results.single { it.section == BackupSection.HIDDEN }.applied)
        assertEquals(1, results.single { it.section == BackupSection.COLLECTIONS }.applied)
        assertEquals(SectionResult(BackupSection.ANDROID_GAMES, 1, 1, 0), results.single { it.section == BackupSection.ANDROID_GAMES })
        assertEquals(SectionResult(BackupSection.FOLDERS, 0, 1, 0), results.single { it.section == BackupSection.FOLDERS })
        assertEquals(SectionResult(BackupSection.CUSTOM_SOURCE, 1, 0, 0), results.single { it.section == BackupSection.CUSTOM_SOURCE })
        // A returned applied count must mean actual durable membership, not only a queued request.
        assert743Restored("Source743")
        val recovery = Backups.recoveryFile(context).readBytes()
        val (before, bad) = Backups.stage(recovery.inputStream())
        assertNull(bad)
        assertEquals(0, before!!.counts[BackupSection.HIDDEN])
        assertEquals(1, before.counts[BackupSection.FAVORITES])
        assertEquals(0, before.counts[BackupSection.APPEARANCE])
        assertEquals("RecentlyAdded", JSONObject(String(before.sections.getValue(BackupSection.SETTINGS))).getString("panels-choice"))
        assertEquals("Newer743", JSONArray(String(before.sections.getValue(BackupSection.COLLECTIONS))).getJSONObject(0).getString("name"))
        seal743(owned743File("first-recovery.zip"), recovery)
        seal743(owned743File("restored.json"), JSONObject().put("sourceSha256", Backups.sha256(archive.readBytes()))
            .put("results", JSONArray(results.map { it.toString() })).toString())
    }

    @Test fun anExistingNewerCustomSourceIsNotOverwritten() = runBlocking {
        assertTrue("complete restore precedes this distinct preserve-newer case", owned743File("restored.json").isFile)
        save743Custom("Newer743")
        val expected = CustomProviders.saved(context)
        val (staged, refusal) = archive.inputStream().use { Backups.stage(it) }
        assertNull(refusal)
        assertEquals(listOf(SectionResult(BackupSection.CUSTOM_SOURCE, 0, 1, 0)),
            Backups.restore(context, staged!!, setOf(BackupSection.CUSTOM_SOURCE)))
        assertEquals(expected, CustomProviders.saved(context))
        assert743Restored("Newer743")
        seal743(owned743File("kept-newer.json"), JSONObject().put("name", "Newer743").toString())
    }

    @Test fun verifyPopulatedStateAfterASeparateProcessStartWithoutRepair() = runBlocking {
        assertTrue("positive completed restore receipt must exist; never seed", owned743File("restored.json").isFile)
        assertTrue(owned743File("kept-newer.json").isFile)
        require743Destination()
        assert743Restored("Newer743")
        assertEquals(source743Witness().getString("archiveSha256"), Backups.sha256(archive.readBytes()))
    }

    private fun source743Witness() = JSONObject(witness.readText())
    private fun JSONArray.strings743() = (0..(length() - 1)).map { getString(it) }
    private suspend fun read743Games() = LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null).sortedBy { it.title }
    private suspend fun read743Roots() = LibraryFolderSelection.open(context).folders().map { it.toString() }.sorted().joinToString("\n")

    private suspend fun prepare743Games() {
        val before = SearchLibrary.read(context)
        assertTrue("new isolated library only", before == SearchLibraryRead.NoLibrary ||
            (before is SearchLibraryRead.Ready && before.games.isEmpty()))
        assertTrue(LibraryFolderSelection.open(context).folders().isEmpty())
        val folder = File(File(context.filesDir, "games"), "backup743-generated")
        assertTrue(folder.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator))
        assertFalse(folder.exists())
        assertTrue(folder.mkdirs())
        for ((index, name) in listOf("Orchid.gbc", "Maple.gbc", "Cedar.gbc").withIndex()) {
            val bytes = ByteArray(32 * 1024)
            ("SYNTH743" + index).toByteArray(Charsets.US_ASCII).copyInto(bytes, 0x134)
            bytes[0x143] = 0xC0.toByte()
            var checksum = 0
            for (at in 0x134..0x14C) checksum = checksum - (bytes[at].toInt() and 255) - 1
            bytes[0x14D] = checksum.toByte()
            FileOutputStream(File(folder, name)).use { it.write(bytes); it.fd.sync() }
        }
        val tree = DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders",
            "internal:" + folder.name)
        assertTrue(LibraryFolderSelection.open(context).accept(Intent().setData(tree).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) is LibraryFolderSelectionResult.Ready)
        assertTrue(LibraryScanController.open(context).scanGames(fresh = true) is LibraryScanStatus.Published)
        assertEquals(3, read743Games().size)
        assertEquals(0, read743Games().count { it.favorite == true || it.hidden == true })
    }

    private suspend fun create743Collection(name: String, game: LibraryGamePreview) {
        val id = UUID.randomUUID()
        val admission = LibraryCollectionCreate.submit(context, name, 0, id)
        check(admission is CollectionCreateAdmission.Accepted)
        val outcome = withTimeout(20_000) { admission.handle.await() }
        assertTrue(outcome is CollectionCreateOutcome.Written)
        val opened = LibraryCollectionMemberEditors.open(context, id, game.gameId, game.identityLinkRevision)
        check(opened is CollectionMemberEditorOpen.Opened)
        val editor = opened.editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
            withTimeout(20_000) { editor.state.first { it.status == CollectionEditorStatus.KEPT && it.durable && it.pairRevision > 0 } }
        } finally { editor.close() }
    }

    private fun save743Custom(name: String) {
        val definition = """{"endpoint":{"version":1,"origin":"https://backup743.invalid","mediaOrigins":[],"lookup":{"path":"/lookup","query":{"title":"{title}"}},"maxPages":1,"timeoutSeconds":5,"maxResponseBytes":1024,"maxMediaBytes":1024,"imageRoles":["box"]},"response":{"results":"games","title":"title","images":{"box":"box"}}}"""
        val checked = CustomProviders.check(name, "", definition)
        check(checked is CustomCheck.Ready) { "validated definition only, no network/key: $checked" }
        assertTrue(CustomProviders.save(context, checked.source))
    }

    private suspend fun require743Destination() {
        assertTrue("positive independent destination required", owned743File("destination.json").isFile)
        val target = JSONObject(owned743File("destination.json").readText())
        assertEquals(target.getJSONArray("ids").strings743(), read743Games().map { it.gameId.toString() })
        assertEquals(target.getString("roots"), read743Roots())
    }

    private suspend fun assert743Restored(customName: String) {
        require743Destination()
        val all = read743Games()
        assertTrue(all[0].favorite == true)
        assertTrue(all[1].hidden == true)
        assertTrue("unrelated newer Favorite survives", all[2].favorite == true)
        assertEquals(setOf(LibraryPanel.RecentlyAdded), PanelChoice(context).read())
        assertEquals(mapOf("color.accent" to "#FFCC00"), Appearance.shown.value.overrides)
        val hash = source743Witness().getString("pictureHash")
        assertEquals(mapOf(ScreenScope.MAIN to hash), Appearance.shown.value.backdrops)
        assertArrayEquals(read743Entries().getValue("pictures/$hash"), AppearancePictures.original(context, hash))
        assertEquals(setOf(context.packageName to serial, (context.packageName + ".test") to serial), AndroidGameChoices(context).added())
        assertEquals(customName, CustomProviders.saved(context)?.first)
        val store = LibraryCollections.open(context)
        val collections = store.list()
        check(collections is CollectionListRead.Ready)
        assertNull(collections.next)
        assertEquals(setOf("Source743", "Newer743"), collections.items.map { it.name }.toSet())
        for ((name, game) in listOf("Source743" to all[2], "Newer743" to all[0])) {
            val view = collections.items.single { it.name == name }
            val members = store.members(view)
            check(members is CollectionMembersRead.Ready)
            assertEquals("applied must be durably readable now: $name", listOf(game.gameId), members.items.map { it.gameId })
            assertEquals(1L, members.memberCount)
        }
        assertEquals(source743Witness().getString("archiveSha256"), Backups.sha256(archive.readBytes()))
    }

    private fun read743Entries(): Map<String, ByteArray> = ZipInputStream(archive.inputStream()).use { zip ->
        buildMap { while (true) { val entry = zip.nextEntry ?: break; put(entry.name, zip.readBytes()) } }
    }

    private fun seal743(target: File, text: String) = seal743(target, text.toByteArray(Charsets.UTF_8))
    private fun seal743(target: File, bytes: ByteArray) {
        assertFalse("never replace an evidence marker", target.exists())
        FileOutputStream(target).use { it.write(bytes); it.fd.sync() }
    }

    private companion object { const val MISSING_PACKAGE = "com.goldenageretro.backup743.absent" }
}
