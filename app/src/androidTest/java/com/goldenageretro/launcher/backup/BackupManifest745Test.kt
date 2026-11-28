/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.Look
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Small hostile format fixtures; every refusal also preserves positive private settings/look/recovery witnesses. */
@RunWith(AndroidJUnit4::class)
class BackupManifest745Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var before745: Map<File, ByteArray>
    private val input745File get() = File(context.cacheDir, "backup745-input.zip")

    @Before fun prepare745ProofWitnesses() = runBlocking {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup745-mode"))
        assertTrue(!input745File.exists())
        Appearance.load(context)
        assertTrue(Appearance.commit(Look(mapOf("color.accent" to "#FFCC00"), emptyMap())))
        assertTrue(PanelChoice(context).save(setOf(LibraryPanel.RecentlyAdded)))
        val prior = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        Backups.recoveryFile(context).writeBytes(prior)
        before745 = listOf(File(context.filesDir, "appearance.json"), File(context.filesDir, "panels-choice"),
            Backups.recoveryFile(context)).associateWith { it.readBytes() }
    }

    @After fun verify745NoStateMutation() {
        if (::before745.isInitialized) {
            before745.forEach { (file, bytes) -> assertArrayEquals("staging must not change owned state", bytes, file.readBytes()) }
            assertTrue(!input745File.exists())
        }
    }

    @Test fun aKnownSectionWithANonObjectDescriptorIsRefusedWithoutThrowing() {
        val bytes = body745(BackupSection.FAVORITES)
        val manifest = manifest745(BackupSection.FAVORITES, bytes, 1)
        manifest.getJSONObject("sections").put("FAVORITES", "not-an-object")
        refuse745(zip745(manifest, listOf(BackupSection.FAVORITES.file to bytes)))
    }

    @Test fun requiredVersionFieldsNeverDefaultOrCoerceIntoASupportedVersion() {
        for (field in listOf("schemaVersion", "minimumFeatureVersion")) {
            for (value in listOf(null, "1", false, -1, 0, 1.5)) {
                val bytes = body745(BackupSection.FAVORITES)
                val manifest = manifest745(BackupSection.FAVORITES, bytes, 1)
                if (value == null) manifest.remove(field) else manifest.put(field, value)
                refuse745(zip745(manifest, listOf(BackupSection.FAVORITES.file to bytes)))
            }
        }
    }

    @Test fun declaredCountsAreTypedNonnegativeAndMatchTheActualSection() {
        for (count in listOf(2, -1, "1", true, 2_147_483_648L, JSONObject.NULL)) {
            val bytes = body745(BackupSection.FAVORITES)
            val manifest = manifest745(BackupSection.FAVORITES, bytes, 1)
            manifest.getJSONObject("sections").getJSONObject("FAVORITES").put("count", count)
            refuse745(zip745(manifest, listOf(BackupSection.FAVORITES.file to bytes)))
        }
    }

    @Test fun aHashValidButMalformedAppearanceSectionIsRefusedBeforeRestore() =
        badBody745(BackupSection.APPEARANCE, "[]")

    @Test fun aHashValidButMalformedSettingsSectionIsRefusedBeforeRestore() =
        badBody745(BackupSection.SETTINGS, "[]")

    @Test fun malformedFavoriteAndHiddenReferencesAreRefusedBeforeRestore() {
        for (section in listOf(BackupSection.FAVORITES, BackupSection.HIDDEN)) badBody745(section, "[42]", 1)
    }

    @Test fun malformedCollectionDefinitionsAreRefusedBeforeRestore() =
        badBody745(BackupSection.COLLECTIONS, "[{\"name\":42,\"members\":[]}]", 1)

    @Test fun nonStringAndroidPackagesAreRefusedBeforeRestore() =
        badBody745(BackupSection.ANDROID_GAMES, "[42]", 1)

    @Test fun aMalformedCustomSourceIsRefusedBeforeItCanBeSaved() =
        badBody745(BackupSection.CUSTOM_SOURCE, "[]")

    @Test fun nonStringFolderNamesAreRefusedBeforeRemapping() = badBody745(BackupSection.FOLDERS, "[42]", 1)

    @Test fun excessiveManifestOrSectionNestingIsRefusedWithoutRecursiveFailure() {
        val bytes = body745(BackupSection.FAVORITES)
        val manifest = manifest745(BackupSection.FAVORITES, bytes, 1).toString()
        val deep = "[".repeat(65) + "0" + "]".repeat(65)
        val nested = manifest.dropLast(1) + ",\"optional745\":" + deep + "}"
        refuse745(zip745Text(nested, listOf(BackupSection.FAVORITES.file to bytes)), expected = null)
        badBody745(BackupSection.FAVORITES, deep, 1)
        val custom = JSONObject(String(body745(BackupSection.CUSTOM_SOURCE))).put("definition",
            "{\"optional745\":" + deep + "}")
        badBody745(BackupSection.CUSTOM_SOURCE, custom.toString(), 1)
    }

    @Test fun validPartialAllSectionAndActualExportsRemainReadable() = runBlocking {
        val all = BackupSection.entries.associateWith { body745(it) }
        val manifest = base745Manifest()
        val specs = JSONObject()
        for ((section, bytes) in all) specs.put(section.name, spec745(section, bytes, 1))
        specs.put("OPTIONAL_FUTURE745", "ignored optional descriptor")
        manifest.put("sections", specs).put("appVersion", "[".repeat(100) + "]".repeat(100))
        val (staged, refusal) = Backups.stage(zip745(manifest, all.map { it.key.file to it.value }).inputStream())
        assertNull(refusal)
        assertEquals(BackupSection.entries.toSet(), staged!!.sections.keys)
        assertTrue(staged.counts.values.all { it == 1 })
        val ref = body745(BackupSection.FAVORITES)
        assertNull(Backups.stage(zip745(manifest745(BackupSection.FAVORITES, ref, 1),
            listOf(BackupSection.FAVORITES.file to ref)).inputStream()).second)
        val actual = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        assertNull(Backups.stage(actual.inputStream()).second)
        val newer = manifest745(BackupSection.FAVORITES, ref, 1).put("schemaVersion", 2)
        assertEquals(BackupRefusal.Newer, Backups.stage(zip745(newer, listOf(BackupSection.FAVORITES.file to ref)).inputStream()).second)
    }

    @Test fun unsafeArchiveNamesStillRefuseWithoutChangingState() {
        val bytes = body745(BackupSection.FAVORITES)
        for (name in listOf("../escape", "/absolute", "a/../../b", "folder\\file", "a//b", "")) {
            refuse745(zip745(manifest745(BackupSection.FAVORITES, bytes, 1),
                listOf(BackupSection.FAVORITES.file to bytes, name to byteArrayOf(1))), BackupRefusal.Unsafe)
        }
    }

    private fun badBody745(section: BackupSection, text: String, count: Int = 0) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        refuse745(zip745(manifest745(section, bytes, count), listOf(section.file to bytes)))
    }

    private fun refuse745(bytes: ByteArray, expected: BackupRefusal? = BackupRefusal.Damaged) {
        val original = bytes.copyOf()
        try {
            val direct = Backups.stage(bytes.inputStream())
            assertNull("malformed backup must never stage", direct.first)
            assertNotNull(direct.second)
            if (expected != null) assertEquals(expected, direct.second)
            input745File.writeBytes(bytes)
            val document = Backups.stage(context, Uri.fromFile(input745File))
            assertNull(document.first)
            assertNotNull(document.second)
            if (expected != null) assertEquals(expected, document.second)
            assertArrayEquals(original, input745File.readBytes())
        } finally {
            if (input745File.exists()) assertTrue(input745File.delete())
            assertArrayEquals(original, bytes)
        }
    }

    private fun base745Manifest() = JSONObject().put("format", "goldenage-backup").put("schemaVersion", 1)
        .put("minimumFeatureVersion", 1).put("appVersion", "fixture745").put("created", 1L)

    private fun spec745(section: BackupSection, bytes: ByteArray, count: Int) =
        JSONObject().put("file", section.file).put("sha256", Backups.sha256(bytes)).put("count", count)

    private fun manifest745(section: BackupSection, bytes: ByteArray, count: Int) =
        base745Manifest().put("sections", JSONObject().put(section.name, spec745(section, bytes, count)))

    private fun zip745(manifest: JSONObject, entries: List<Pair<String, ByteArray>>) = zip745Text(manifest.toString(), entries)
    private fun zip745Text(manifest: String, entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in listOf("manifest.json" to manifest.toByteArray(Charsets.UTF_8)) + entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun body745(section: BackupSection): ByteArray {
        val refs = JSONArray().put(JSONObject().put("platform", "gbc").put("title", "Fixture745").put("file", "Fixture745.gbc"))
        val text = when (section) {
            BackupSection.APPEARANCE -> Look(mapOf("color.accent" to "#FFCC00"), emptyMap()).toJson().toString()
            BackupSection.SETTINGS -> JSONObject().put("panels-choice", "RecentlyAdded").toString()
            BackupSection.FAVORITES, BackupSection.HIDDEN -> refs.toString()
            BackupSection.COLLECTIONS -> JSONArray().put(JSONObject().put("name", "Collection745").put("position", 0)
                .put("members", refs)).toString()
            BackupSection.ANDROID_GAMES -> JSONArray().put(context.packageName).toString()
            BackupSection.GAME_EDITS -> JSONArray().put(JSONObject().put("game", refs.getJSONObject(0))
                .put("title", "Edited745")).toString()
            BackupSection.FOLDERS -> JSONArray().put("Folder745").toString()
            BackupSection.CUSTOM_SOURCE -> JSONObject().put("name", "Source745").put("keyHeader", "").put("definition",
                """{"endpoint":{"version":1,"origin":"https://backup745.invalid","mediaOrigins":[],"lookup":{"path":"/lookup","query":{"title":"{title}"}},"maxPages":1,"timeoutSeconds":5,"maxResponseBytes":1024,"maxMediaBytes":1024,"imageRoles":["box"]},"response":{"results":"games","title":"title","images":{"box":"box"}}}""").toString()
        }
        return text.toByteArray(Charsets.UTF_8)
    }
}
