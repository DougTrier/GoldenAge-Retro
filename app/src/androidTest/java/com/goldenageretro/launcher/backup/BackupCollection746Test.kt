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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** Exact public-store collection semantics in an isolated operator app; no game/member scan is necessary. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class BackupCollection746Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun explicit746OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup746-mode"))
        Appearance.load(context)
        assertTrue(PanelChoice(context).save(setOf(LibraryPanel.RecentlyAdded)))
    }

    @Test fun aAsciiAtTheFormerEightyBoundaryRemainsExact() = runBlocking {
        round746Names(listOf("A".repeat(80)))
    }

    @Test fun cAsciiPastEightyIsRestoredWithoutShortening() = runBlocking {
        round746Names(listOf("B".repeat(81)))
    }

    @Test fun dTheCanonicalAsciiMaximumIsRestoredExactly() = runBlocking {
        round746Names(listOf("C".repeat(256)))
    }

    @Test fun eTheCanonicalSupplementaryUnicodeMaximumIsRestoredExactly() = runBlocking {
        val name = "\uD83C\uDFAE".repeat(256)
        assertEquals(256, name.codePointCount(0, name.length))
        assertEquals(1024, name.toByteArray(Charsets.UTF_8).size)
        round746Names(listOf(name))
    }

    @Test fun fSharedPrefixesAndASurrogateAcrossTheOldCutStayDistinct() = runBlocking {
        val prefix = "D".repeat(79) + "\uD83C\uDFAE"
        round746Names(listOf(prefix + " one", prefix + " two"))
    }

    @Test fun bAnOverLimitNameReportsFailureInsteadOfCreatingATruncatedCollection() = runBlocking {
        create746Name("Witness746-" + UUID.randomUUID())
        val before = list746Views()
        val input = export746Bytes()
        val entries = entries746(input).toMutableMap()
        val body = JSONArray().put(JSONObject().put("name", "E".repeat(257)).put("position", 0)
            .put("members", JSONArray())).toString().toByteArray(Charsets.UTF_8)
        val manifest = JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8))
        val descriptor = manifest.getJSONObject("sections").getJSONObject("COLLECTIONS")
        descriptor.put("sha256", Backups.sha256(body)).put("count", 1)
        entries["manifest.json"] = manifest.toString().toByteArray(Charsets.UTF_8)
        entries[BackupSection.COLLECTIONS.file] = body
        val altered = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        } }.toByteArray()
        val untouched = altered.copyOf()
        val (staged, refusal) = Backups.stage(altered.inputStream())
        assertNull(refusal)
        assertNotNull(staged)
        val settings = File(context.filesDir, "panels-choice").readBytes()
        val result = Backups.restore(context, staged!!, setOf(BackupSection.COLLECTIONS))
        assertNotNull(result)
        assertEquals(listOf(SectionResult(BackupSection.COLLECTIONS, 0, 0, 1)), result)
        assertEquals(before, list746Views())
        assertArrayEquals(settings, File(context.filesDir, "panels-choice").readBytes())
        assertArrayEquals(untouched, altered)
        recovery746Matches(before)
    }

    private suspend fun round746Names(names: List<String>) {
        val created = names.map { create746Name(it) }
        val before = list746Views()
        names.zip(created).forEach { (name, id) -> assertEquals(name, before.getValue(id).name) }
        val bytes = export746Bytes()
        val untouched = bytes.copyOf()
        val entries = entries746(bytes)
        val serialized = JSONArray(String(entries.getValue(BackupSection.COLLECTIONS.file), Charsets.UTF_8))
        assertEquals(before.values.map { it.name }.groupingBy { it }.eachCount(), names746From(serialized))
        val manifest = JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8))
        assertEquals(before.size, manifest.getJSONObject("sections").getJSONObject("COLLECTIONS").getInt("count"))
        val settings = File(context.filesDir, "panels-choice").readBytes()
        val (staged, refusal) = Backups.stage(bytes.inputStream())
        assertNull(refusal)
        assertNotNull(staged)
        val result = Backups.restore(context, staged!!, setOf(BackupSection.COLLECTIONS))
        assertEquals(listOf(SectionResult(BackupSection.COLLECTIONS, 0, 0, 0)), result)
        val after = list746Views()
        assertEquals("same-name restore must reuse the existing collections (INV-598)", before.keys, after.keys)
        before.forEach { (id, view) ->
            val actual = after.getValue(id)
            assertEquals("source collection fields/revisions must remain exact", view.copy(stamp = actual.stamp), actual)
        }
        // Exercise actual creation, including long Unicode names, independently of the merge above.
        val root = File(context.filesDir, "backup-create746-" + UUID.randomUUID()).apply { check(mkdir()) }
        try {
            val target = isolatedRestoreContext(context, root)
            assertTrue(list746Views(target).isEmpty())
            assertEquals(result, Backups.restore(target, staged, setOf(BackupSection.COLLECTIONS)))
            val restored = list746Views(target)
            assertEquals("every restored name must equal its exported value", names746From(serialized),
                restored.values.map { it.name }.groupingBy { it }.eachCount())
        } finally {
            root.deleteRecursively()
        }
        assertArrayEquals(settings, File(context.filesDir, "panels-choice").readBytes())
        assertArrayEquals(untouched, bytes)
        recovery746Matches(before)
    }

    private suspend fun create746Name(name: String): UUID {
        val id = UUID.randomUUID()
        val admission = LibraryCollectionCreate.submit(context, name, 0, collectionId = id)
        check(admission is CollectionCreateAdmission.Accepted)
        val outcome = withTimeout(20_000) { admission.handle.await() }
        assertTrue("public create must complete before backup", outcome is CollectionCreateOutcome.Written)
        return id
    }

    private suspend fun list746Views(source: Context = context): Map<UUID, LibraryCollectionView> {
        val store = LibraryCollections.open(source)
        val result = linkedMapOf<UUID, LibraryCollectionView>()
        var cursor: CollectionListCursor? = null
        do {
            val page = store.list(after = cursor)
            check(page is CollectionListRead.Ready)
            page.items.forEach { assertNull(result.put(it.collectionId, it)) }
            cursor = page.next
        } while (cursor != null)
        return result
    }

    private suspend fun export746Bytes(): ByteArray = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()

    private fun entries746(bytes: ByteArray): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertNull(entries.put(entry.name, zip.readBytes()))
            }
        }
        return entries
    }

    private fun names746From(array: JSONArray): Map<String, Int> = (0..(array.length() - 1))
        .map { array.getJSONObject(it).getString("name") }.groupingBy { it }.eachCount()

    private fun recovery746Matches(before: Map<UUID, LibraryCollectionView>) {
        val bytes = Backups.recoveryFile(context).readBytes()
        val (staged, refusal) = Backups.stage(bytes.inputStream())
        assertNull(refusal)
        assertNotNull(staged)
        val body = staged!!.sections.getValue(BackupSection.COLLECTIONS)
        assertEquals(before.size, staged.counts.getValue(BackupSection.COLLECTIONS))
        assertEquals(before.values.map { it.name }.groupingBy { it }.eachCount(),
            names746From(JSONArray(String(body, Charsets.UTF_8))))
    }
}
