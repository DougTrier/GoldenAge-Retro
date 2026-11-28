/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real owned MediaStore exports and separately labelled publication controls; no existing user row is touched. */
@RunWith(AndroidJUnit4::class)
class LookSharing894Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = "GAR894-" + UUID.randomUUID().toString().replace("-", "").take(24)
    private lateinit var root: File
    private lateinit var saved: File
    private var created = false
    private var sharedAdmitted = false
    private val canary = byteArrayOf(8, 9, 4, 19, 26)
    private val folder = "Download/Goldenage/Looks/"

    private data class Row(val uri: Uri, val name: String, val pending: Int)

    @Before fun ownedFixture() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, token)
        check(root.mkdir())
        created = true
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        File(root, "canary").writeBytes(canary)
        saved = File(root, "appearance.json")
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertTrue(Appearance.names().isEmpty())
        assertFalse(Appearance.canUndo())
        AppearancePictures.testRoot = File(root, "sender")
        assertTrue(ownedRows().isEmpty())
        sharedAdmitted = true
    }

    @After fun removeOnlyOwnedFixtures() {
        try {
            if (sharedAdmitted) {
                for (row in ownedRows()) assertEquals(1, context.contentResolver.delete(row.uri, null, null))
                assertTrue("no own pending or ready export remains", ownedRows().isEmpty())
            }
            if (created) {
                assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                assertArrayEquals(canary, File(root, "canary").readBytes())
            }
        } finally {
            AppearancePictures.testRoot = null
            Appearance.load(context)
            if (created) check(root.deleteRecursively())
        }
    }

    private fun ownedRows(): List<Row> {
        val columns = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.OWNER_PACKAGE_NAME,
            MediaStore.Downloads.RELATIVE_PATH)
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${columns[1]} LIKE ? AND ${columns[3]} = ? AND ${columns[4]} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf("$token%", context.packageName, folder))
        }
        return checkNotNull(context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, columns, args, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    assertTrue(cursor.getString(1).startsWith(token))
                    assertEquals(context.packageName, cursor.getString(3))
                    assertEquals(folder, cursor.getString(4))
                    add(Row(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)),
                        cursor.getString(1), cursor.getInt(2)))
                }
            }
        }
    }

    private fun bytes(uri: Uri): ByteArray =
        checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }

    private fun png(colour: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(colour)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun scopedFixture955(properties: JSONObject): JSONObject = JSONObject()
        .put("schemaVersion", 2).put("minimumFeatureVersion", 2)
        .put("name", "Selected corner955").put("author", "Fixture artist").put("credits", "Fixture credits")
        .put("scope", org.json.JSONArray().put("metric.cornerDp"))
        .put("overrides", properties).put("backdrops", JSONObject()).put("pictures", JSONObject())

    @Test fun acceptsExplicitSelectedPropertyPackage955() {
        val before = saved.readBytes()
        val source = File(root, "selected955.json").apply {
            writeText(scopedFixture955(JSONObject().put("metric.cornerDp", "12")).toString())
        }
        val read = LookPackages.read(context, Uri.fromFile(source))
        assertTrue("schema2 selected property must reach compatibility preview, got ${read.javaClass.simpleName}",
            read is PackageRead.Ready)
        read as PackageRead.Ready
        assertEquals(mapOf("metric.cornerDp" to "12"), read.look.overrides)
        assertTrue(read.look.backdrops.isEmpty())
        assertFalse("scope is supported package structure, not an ignored unknown field", "scope" in read.unknownFields)
        assertEquals(0, read.missingPictures)
        assertArrayEquals("reading never commits a look", before, saved.readBytes())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun selectedInheritedDefaultReachesPreviewWithoutInventingAnOverride955() {
        val before = saved.readBytes()
        val source = File(root, "default955.json").apply {
            writeText(scopedFixture955(JSONObject()).toString())
        }
        val read = LookPackages.read(context, Uri.fromFile(source))
        assertTrue("an explicit selected default is a valid scoped package, got ${read.javaClass.simpleName}",
            read is PackageRead.Ready)
        read as PackageRead.Ready
        assertTrue(read.look.overrides.isEmpty())
        assertTrue(read.look.backdrops.isEmpty())
        assertTrue(read.refused.isEmpty())
        assertFalse("scope" in read.unknownFields)
        assertArrayEquals(before, saved.readBytes())
    }

    @Test fun futureScopedVersionStillRefusesBeforeArtwork955() {
        val before = saved.readBytes()
        val raw = png(0x4088AA22)
        val hash = AppearancePictures.sha256(raw)
        val source = File(root, "future955.json").apply {
            // Schema 3 is current since 984 (icon dependency); 4 is the first future format.
            writeText(scopedFixture955(JSONObject()).put("schemaVersion", 4).put("minimumFeatureVersion", 4)
                .put("backdrops", JSONObject().put("MAIN", hash))
                .put("pictures", JSONObject().put(hash, Base64.encodeToString(raw, Base64.NO_WRAP))).toString())
        }
        assertTrue(LookPackages.read(context, Uri.fromFile(source)) === PackageRead.Newer)
        assertFalse("future package must not install an original", File(root, "sender/originals/$hash").exists())
        assertArrayEquals(before, saved.readBytes())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    private fun readScoped955(json: JSONObject): PackageRead.Ready {
        val file = File(root, "selected-merge955.json").apply { writeText(json.toString()) }
        val read = LookPackages.read(context, Uri.fromFile(file))
        assertTrue("scoped package must be ready before merge", read is PackageRead.Ready)
        return read as PackageRead.Ready
    }

    @Test fun scopedTrialUsesLatestTargetAndKeepsCancelKeepRestartUndoBoundaries955() {
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        assertTrue(Appearance.set("font.body", "serif:400"))
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "d".repeat(64)))
        assertTrue(Appearance.name("Independent955"))
        val names = Appearance.names()
        val read = readScoped955(scopedFixture955(JSONObject().put("metric.cornerDp", "12")))
        assertTrue(Appearance.set("metric.gapDp", "16")) // A newer edit after the picker/read.
        val before = Appearance.shown.value
        val durable = saved.readBytes()
        val merged = Appearance.startScopedTrial955("Selected955", read, checkNotNull(read.selection))
        assertTrue(merged.refused.isEmpty())
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("16", Appearance.shown.value.overrides["metric.gapDp"])
        assertEquals("serif:400", Appearance.shown.value.overrides["font.body"])
        assertEquals(before.backdrops, Appearance.shown.value.backdrops)
        assertEquals(names, Appearance.names())
        assertArrayEquals("Try is temporary", durable, saved.readBytes())
        Appearance.cancelTrial()
        assertEquals(before, Appearance.shown.value)
        Appearance.startScopedTrial955("Selected955", read, checkNotNull(read.selection))
        assertTrue(Appearance.keepTrial())
        val kept = Appearance.shown.value
        assertEquals("Fixture artist", kept.elementCredits["metric.cornerDp"]?.author)
        Appearance.load(saved)
        assertEquals(kept, Appearance.shown.value)
        assertEquals(names, Appearance.names())
        assertTrue(Appearance.undo())
        assertEquals(before, Appearance.shown.value)
        Appearance.load(saved)
        assertEquals(before, Appearance.shown.value)
    }

    @Test fun explicitSelectedDefaultClearsOnlyItsOverrideAndRetainsOtherAttribution955() {
        val source = LookCredits897("Earlier artist", "Earlier attribution")
        val base = Look(mapOf("metric.cornerDp" to "4", "font.body" to "serif:400"),
            mapOf(ScreenScope.MAIN to "d".repeat(64)), source)
        assertTrue(Appearance.commit(base))
        val read = readScoped955(scopedFixture955(JSONObject()))
        val merged = Appearance.startScopedTrial955("Default955", read, checkNotNull(read.selection))
        assertTrue(merged.refused.isEmpty())
        assertFalse("only the selected corner inherits", "metric.cornerDp" in merged.look.overrides)
        assertEquals("serif:400", merged.look.overrides["font.body"])
        assertEquals(base.backdrops, merged.look.backdrops)
        assertEquals(source, merged.look.elementCredits["font.body"])
        assertEquals(source, merged.look.elementCredits["backdrop.MAIN"])
        assertTrue(Appearance.keepTrial())
        Appearance.load(saved)
        assertEquals(merged.look, Appearance.shown.value)
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        assertEquals(merged.look, Appearance.snapshotForBackup(wrapper))
        assertTrue(Appearance.undo())
        assertEquals(base, Appearance.shown.value)
    }

    @Test fun selectedExportContainsOnlyChosenCompositionAndItsCredits955() {
        val corner = LookCredits897("Corner artist", "Corner licence")
        val other = LookCredits897("Unselected artist", "Unselected licence")
        val look = Look(mapOf("metric.cornerDp" to "12", "font.body" to "serif:400"),
            mapOf(ScreenScope.MAIN to "d".repeat(64)), null,
            mapOf("metric.cornerDp" to corner, "font.body" to other, "backdrop.MAIN" to other))
        val provider = PublicationFixture894(context, root, 1)
        assertTrue(ScopedLookPackage955.export(provider.context, token, "", "", look,
            LookScope955(setOf("metric.cornerDp"))))
        val text = provider.output.readText()
        val json = JSONObject(text)
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals(2, json.getInt("minimumFeatureVersion"))
        assertEquals(listOf("metric.cornerDp"), (0 until json.getJSONArray("scope").length()).map {
            json.getJSONArray("scope").getString(it)
        })
        assertEquals(setOf("metric.cornerDp"), json.getJSONObject("overrides").keys().asSequence().toSet())
        assertEquals(0, json.getJSONObject("backdrops").length())
        assertEquals(0, json.getJSONObject("pictures").length())
        assertFalse("unselected source attribution is not exported", text.contains("Unselected artist"))
        assertTrue(text.contains("Corner licence"))
        val read = LookPackages.read(context, Uri.fromFile(provider.output)) as PackageRead.Ready
        assertEquals(corner, read.look.elementCredits["metric.cornerDp"])
        assertEquals(setOf("metric.cornerDp"), checkNotNull(read.selection).ids)
        assertEquals(listOf("insert", "create", "name", "open", "publish"), provider.events)
    }

    @Test fun scopedEnvelopeRefusesWidenedOrMalformedContentBeforeInstallingArt955() {
        val raw = png(0x4088AA22)
        val hash = AppearancePictures.sha256(raw)
        val base = scopedFixture955(JSONObject().put("metric.cornerDp", "12"))
        val cases = listOf(
            JSONObject(base.toString()).put("overrides", JSONObject().put("font.body", "serif:400")),
            JSONObject(base.toString()).put("scope", org.json.JSONArray()),
            JSONObject(base.toString()).put("scope", org.json.JSONArray().put("metric.cornerDp").put("metric.cornerDp")),
            JSONObject(base.toString()).put("elementCredits", JSONObject().put("metric.cornerDp", "bad")),
            JSONObject(base.toString()).put("backdrops", JSONObject().put("MAIN", hash))
                .put("pictures", JSONObject().put(hash, Base64.encodeToString(raw, Base64.NO_WRAP))),
            JSONObject(base.toString()).put("pictures", JSONObject().put(hash, Base64.encodeToString(raw, Base64.NO_WRAP)))
        )
        val before = saved.readBytes()
        for ((index, json) in cases.withIndex()) {
            val file = File(root, "malformed955-$index.json").apply { writeText(json.toString()) }
            assertTrue("case $index must refuse before art I/O", LookPackages.read(context, Uri.fromFile(file)) === PackageRead.NotAPackage)
            assertFalse(File(root, "sender/originals/$hash").exists())
            assertArrayEquals(before, saved.readBytes())
            assertEquals(Look.EMPTY, Appearance.shown.value)
        }
    }

    @Test fun rejectedSelectedColourPreservesTargetWhileOtherSelectedPropertyApplies955() {
        assertTrue(Appearance.set("font.body", "serif:400"))
        val before = Appearance.shown.value
        val json = scopedFixture955(JSONObject().put("metric.cornerDp", "12").put("color.text", "#000000"))
            .put("scope", org.json.JSONArray().put("metric.cornerDp").put("color.text"))
        val read = readScoped955(json)
        assertTrue("fixture is an unreadable colour against the bundled theme", "color.text" in read.refused)
        val result = Appearance.startScopedTrial955("Partial955", read, checkNotNull(read.selection))
        assertEquals(setOf("color.text"), result.refused)
        assertEquals("12", result.look.overrides["metric.cornerDp"])
        assertEquals(before.overrides["color.text"], result.look.overrides["color.text"])
        assertEquals("serif:400", result.look.overrides["font.body"])
        Appearance.cancelTrial()
        assertEquals(before, Appearance.shown.value)
    }

    @Test fun selectedDefaultKeepsComponentCreditsThroughDecodeDurabilityAndReexport956() {
        val selected = LookCredits897("Default choice creator", "Default choice licence")
        val json = scopedFixture955(JSONObject()).put("author", "Package publisher")
            .put("credits", "Package publisher notes")
            .put("elementCredits", JSONObject().put("metric.cornerDp", selected.toJson()))
        val read = readScoped955(json)
        assertEquals("default-component attribution must not be discarded by decoding", selected,
            read.look.elementCredits["metric.cornerDp"])
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        assertTrue(Appearance.set("font.body", "serif:400"))
        val before = Appearance.shown.value
        val result = Appearance.startScopedTrial955("Default956", read, checkNotNull(read.selection))
        assertTrue(result.refused.isEmpty())
        assertFalse("metric.cornerDp" in result.look.overrides)
        assertEquals("serif:400", result.look.overrides["font.body"])
        assertEquals(selected, result.look.elementCredits["metric.cornerDp"])
        assertTrue(Appearance.keepTrial())
        Appearance.load(saved)
        assertEquals(result.look, Appearance.shown.value)
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        assertEquals(result.look, Appearance.snapshotForBackup(wrapper))
        val provider = PublicationFixture894(context, root, 1)
        assertTrue(ScopedLookPackage955.export(provider.context, token, "", "", result.look,
            LookScope955(setOf("metric.cornerDp"))))
        val outgoing = JSONObject(provider.output.readText())
        assertEquals(0, outgoing.getJSONObject("overrides").length())
        assertEquals(selected.author, outgoing.getJSONObject("elementCredits")
            .getJSONObject("metric.cornerDp").getString("author"))
        val roundTrip = LookPackages.read(context, Uri.fromFile(provider.output)) as PackageRead.Ready
        assertEquals(selected, roundTrip.look.elementCredits["metric.cornerDp"])
        val durable = saved.readBytes()
        val ghost = JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())
            .put("elementCredits", JSONObject().put("unknown956", selected.toJson()))
        var refused = false
        try { Look.of(ghost) } catch (_: org.json.JSONException) { refused = true }
        assertTrue("an unknown unbound marker must still refuse", refused)
        assertArrayEquals(durable, saved.readBytes())
        assertEquals(result.look, Appearance.shown.value)
        assertTrue(Appearance.undo())
        assertEquals(before, Appearance.shown.value)
    }

    @Test fun distinctDefaultCreditsAndScopedFallbackStayBounded961() {
        val property = LookCredits897("Property creator", "Property licence")
        val picture = LookCredits897("Picture creator", "Picture licence")
        val json = scopedFixture955(JSONObject())
            .put("scope", org.json.JSONArray().put("metric.cornerDp").put("backdrop.MAIN"))
            .put("elementCredits", JSONObject().put("metric.cornerDp", property.toJson())
                .put("backdrop.MAIN", picture.toJson()))
        val read = readScoped955(json)
        assertEquals(property, read.look.elementCredits["metric.cornerDp"])
        assertEquals(picture, read.look.elementCredits["backdrop.MAIN"])
        assertTrue(read.look.overrides.isEmpty())
        assertTrue(read.look.backdrops.isEmpty())
        val merged = LookParts955.merge(Look.EMPTY, read.look, checkNotNull(read.selection), emptySet())
        assertTrue(merged.refused.isEmpty())
        assertEquals(merged.look, Look.of(merged.look.toJson()))
        assertEquals(picture, LookParts955.select(merged.look,
            LookScope955(setOf("backdrop.MAIN"))).sourceCredits)
        val fallback = readScoped955(JSONObject(json.toString()).apply { remove("elementCredits") })
        assertEquals(LookCredits897("Fixture artist", "Fixture credits"),
            fallback.look.elementCredits["metric.cornerDp"])
        assertEquals(fallback.look.elementCredits["metric.cornerDp"],
            fallback.look.elementCredits["backdrop.MAIN"])
        val outside = JSONObject(json.toString()).put("elementCredits",
            JSONObject().put("font.body", property.toJson()))
        val file = File(root, "outside-default961.json").apply { writeText(outside.toString()) }
        assertTrue("known credits outside the declared scope still refuse",
            LookPackages.read(context, Uri.fromFile(file)) is PackageRead.NotAPackage)
    }

    @Test fun actualSharedLookPreservesCompositionCreditsAndDurableTrialBoundaries() {
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        assertTrue(Appearance.name("Independent"))
        val originalLook = Appearance.shown.value
        val originalNames = Appearance.names()
        val durable = saved.readBytes()
        val pictures = listOf(png(0x4088AA22), png(0x7F2266AA)).associateBy { AppearancePictures.sha256(it) }
        for ((hash, raw) in pictures) assertEquals(hash to null, AppearancePictures.store(context, raw))
        val hashes = pictures.keys.toList()
        val wanted = Look(mapOf("metric.cornerDp" to "12"), mapOf(ScreenScope.BOTH to hashes[0],
            ScreenScope.MAIN to hashes[1], ScreenScope.COMPANION to hashes[0]))
        File(root, "unrelated-synthetic-state").writeText("unrelated894")
        val credits = "Self-created synthetic artwork; offline portability proof894."
        assertTrue(LookPackages.export(context, token, "Goldenage proof", credits, wanted))
        val row = ownedRows().single()
        assertEquals(0, row.pending)
        assertEquals("$token.goldenage-look.json", row.name)
        val json = JSONObject(String(bytes(row.uri), Charsets.UTF_8))
        assertEquals(setOf("schemaVersion", "minimumFeatureVersion", "name", "author",
            "credits", "overrides", "backdrops", "pictures"),
            json.keys().asSequence().toSet())
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals(1, json.getInt("minimumFeatureVersion"))
        assertEquals(credits, json.getString("credits"))
        assertFalse(json.toString().contains("unrelated894"))
        assertFalse(json.toString().contains(root.path))
        assertEquals(pictures.keys, json.getJSONObject("pictures").keys().asSequence().toSet())
        for ((hash, raw) in pictures) assertArrayEquals(raw,
            Base64.decode(json.getJSONObject("pictures").getString(hash), Base64.DEFAULT))
        AppearancePictures.testRoot = File(root, "receiver")
        val ready = LookPackages.read(context, row.uri) as PackageRead.Ready
        assertEquals(token, ready.name)
        assertEquals("Goldenage proof", ready.author)
        assertEquals(credits, ready.credits)
        val attributed = wanted.copy(sourceCredits = LookCredits897("Goldenage proof", credits))
        assertEquals(attributed, ready.look)
        assertTrue(ready.refused.isEmpty())
        assertTrue(ready.unknownFields.isEmpty())
        assertEquals(0, ready.missingPictures)
        for ((hash, raw) in pictures) assertArrayEquals(raw, AppearancePictures.original(context, hash))
        assertEquals(originalLook, Appearance.shown.value)
        assertArrayEquals(durable, saved.readBytes())
        Appearance.startTrial(ready.name, ready.look)
        assertEquals(ready.name to ready.look, Appearance.trying.value)
        assertEquals(attributed, Appearance.shown.value)
        assertArrayEquals(durable, saved.readBytes())
        Appearance.cancelTrial()
        assertEquals(originalLook, Appearance.shown.value)
        assertNull(Appearance.trying.value)
        assertArrayEquals(durable, saved.readBytes())
        Appearance.startTrial(ready.name, ready.look)
        assertTrue(Appearance.keepTrial())
        Appearance.load(saved)
        assertEquals(attributed, Appearance.shown.value)
        assertEquals(originalNames, Appearance.names())
        assertTrue(Appearance.undo())
        Appearance.load(saved)
        assertEquals(originalLook, Appearance.shown.value)
        assertEquals(originalNames, Appearance.names())
    }

    @Test fun actualSameNameExportsCreateNewRowsAndKeepTheFirstBytes() {
        val first = Look(mapOf("metric.cornerDp" to "5"), emptyMap())
        val second = Look(mapOf("metric.cornerDp" to "9"), emptyMap())
        assertTrue(LookPackages.export(context, token, "First", "First credits", first))
        val one = ownedRows().single()
        val retained = bytes(one.uri)
        assertTrue(LookPackages.export(context, token, "Second", "Second credits", second))
        val rows = ownedRows()
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.pending == 0 })
        assertArrayEquals(retained, bytes(one.uri))
        val two = rows.single { it.uri != one.uri }
        assertTrue(one.name != two.name)
        assertEquals(first.copy(sourceCredits = LookCredits897("First", "First credits")),
            (LookPackages.read(context, one.uri) as PackageRead.Ready).look)
        assertEquals(second.copy(sourceCredits = LookCredits897("Second", "Second credits")),
            (LookPackages.read(context, two.uri) as PackageRead.Ready).look)
    }

    @Test fun missingOriginalRefusesBeforeCreatingAnySharedRow() {
        val before = saved.readBytes()
        val look = Look(emptyMap(), mapOf(ScreenScope.MAIN to "0".repeat(64)))
        assertFalse(LookPackages.export(context, token, "", "", look))
        assertTrue(ownedRows().isEmpty())
        assertArrayEquals(before, saved.readBytes())
    }

    @Test fun zeroPublicationRowsNeverReportAnExport() {
        val provider = PublicationFixture894(context, root, 0)
        assertFalse("zero updated rows cannot publish a look",
            LookPackages.export(provider.context, token, "", "", Look.EMPTY))
        provider.refused()
    }

    @Test fun multiplePublicationRowsNeverReportAnExport() {
        val provider = PublicationFixture894(context, root, 2)
        assertFalse("multiple updated rows cannot acknowledge one look",
            LookPackages.export(provider.context, token, "", "", Look.EMPTY))
        provider.refused()
    }

    @Test fun publicationExceptionCleansOnlyTheInsertedItem() {
        val provider = PublicationFixture894(context, root, 1, throwUpdate = true)
        assertFalse(LookPackages.export(provider.context, token, "", "", Look.EMPTY))
        provider.refused()
    }

    @Test fun onePublicationRowKeepsBoundedNamesAuthorAndCredits() {
        val provider = PublicationFixture894(context, root, 1)
        assertTrue(LookPackages.export(provider.context, "N".repeat(60), "A".repeat(80), "C".repeat(2100), Look.EMPTY))
        assertEquals(listOf("insert", "create", "name", "open", "publish"), provider.events)
        assertEquals(0, provider.deletes)
        val json = JSONObject(provider.output.readText())
        assertEquals("N".repeat(48), json.getString("name"))
        assertEquals("A".repeat(64), json.getString("author"))
        assertEquals("C".repeat(2000), json.getString("credits"))
    }

    @Test fun protectedCreditsAndAdditionalNotesSurviveRepeatedExportsWithoutDuplication() {
        val source = LookCredits897("Original artist", "Original licence and artwork attribution")
        val look = Look(mapOf("metric.cornerDp" to "12"), emptyMap(), source)
        val provider = PublicationFixture894(context, root, 1)
        assertTrue(LookPackages.export(provider.context, token, "", "", look))
        var json = JSONObject(provider.output.readText())
        assertEquals(source.author, json.getString("author"))
        assertEquals(source.credits, json.getString("credits"))
        assertTrue(LookPackages.export(provider.context, token, source.author, source.credits, look))
        assertEquals(source.credits, JSONObject(provider.output.readText()).getString("credits"))
        assertTrue(LookPackages.export(provider.context, token, "New author", "New notes", look))
        json = JSONObject(provider.output.readText())
        val merged = source.credits + "\n\nSource author: Original artist\n\nNew notes"
        assertEquals("New author", json.getString("author"))
        assertEquals(merged, json.getString("credits"))
        val path = File(root, "reimport897.json").apply { writeText(json.toString()) }
        val imported = LookPackages.read(context, Uri.fromFile(path)) as PackageRead.Ready
        assertTrue(LookPackages.export(provider.context, token, "", "", imported.look))
        assertEquals(merged, JSONObject(provider.output.readText()).getString("credits"))
    }

    @Test fun protectedCreditOverflowRefusesBeforeAnySharedInsertion() {
        val look = Look(emptyMap(), emptyMap(), LookCredits897("Artist", "C".repeat(2000)))
        val before = saved.readBytes()
        val provider = PublicationFixture894(context, root, 1)
        assertFalse(LookPackages.export(provider.context, token, "", "extra", look))
        assertFalse(LookPackages.export(provider.context, token, "Different artist", "", look))
        assertTrue(provider.events.isEmpty())
        assertArrayEquals(before, saved.readBytes())
        assertTrue(LookPackages.export(provider.context, token, "", "", look))
        assertEquals("C".repeat(2000), JSONObject(provider.output.readText()).getString("credits"))
    }

    @Test fun oldLooksRemainCompatibleAndMalformedAttributionNeverImportsArtwork() {
        val legacy = Look(mapOf("metric.cornerDp" to "7"), emptyMap())
        assertEquals(setOf("overrides", "backdrops"), legacy.toJson().keys().asSequence().toSet())
        assertEquals(legacy, Look.of(legacy.toJson()))
        val raw = png(0x4088AA22)
        val hash = AppearancePictures.sha256(raw)
        val base = JSONObject().put("schemaVersion", 1).put("overrides", JSONObject())
            .put("backdrops", JSONObject().put("MAIN", hash))
            .put("pictures", JSONObject().put(hash, Base64.encodeToString(raw, Base64.NO_WRAP)))
        val input = File(root, "metadata897.json")
        for ((key, value) in listOf("credits" to "C".repeat(2001), "author" to "A".repeat(65),
            "credits" to 42, "author" to JSONObject.NULL)) {
            input.writeText(JSONObject(base.toString()).put(key, value).toString())
            assertEquals(PackageRead.NotAPackage, LookPackages.read(context, Uri.fromFile(input)))
            assertNull(AppearancePictures.original(context, hash))
        }
        input.writeText(base.toString())
        val ready = LookPackages.read(context, Uri.fromFile(input)) as PackageRead.Ready
        assertNull(ready.look.sourceCredits)
        assertArrayEquals(raw, AppearancePictures.original(context, hash))
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun pathShapedArtIdentifierCannotExportAnOwnedPrivateSibling() {
        val sender = File(root, "sender").apply { check(mkdirs()) }
        val privateFile = File(sender, "synthetic-private898.txt").apply { writeText("synthetic-private-bytes898") }
        val identifier = "../synthetic-private898.txt"
        val provider = PublicationFixture894(context, root, 1)
        val exported = LookPackages.export(provider.context, token, "", "",
            Look(emptyMap(), mapOf(ScreenScope.MAIN to identifier)))
        if (exported) {
            val json = JSONObject(provider.output.readText())
            assertArrayEquals(privateFile.readBytes(),
                Base64.decode(json.getJSONObject("pictures").getString(identifier), 0))
        }
        assertFalse("a path-shaped art identifier must refuse before shared insertion", exported)
        assertTrue(provider.events.isEmpty())
        assertNull(AppearancePictures.original(context, identifier))
        assertEquals("synthetic-private-bytes898", privateFile.readText())
    }

    @Test fun derivativeIdentifierCannotReadOutsideItsOwnedCache() {
        val sender = File(root, "sender").apply { check(mkdirs()) }
        check(File(sender, "derived").mkdir())
        val raw = png(0x4088AA22)
        val sibling = File(sender, "synthetic-private898-256.png").apply { writeBytes(raw) }
        val result = AppearancePictures.derived(context, "../synthetic-private898", 256)
        try {
            assertNull("a derivative identifier must not reach a private sibling", result)
        } finally {
            result?.recycle()
            assertArrayEquals(raw, sibling.readBytes())
        }
    }

    @Test fun symbolicOriginalCannotBeReadOrExported() {
        val originals = File(root, "sender/originals").apply { check(mkdirs()) }
        val raw = png(0x4088AA22)
        val hash = AppearancePictures.sha256(raw)
        val target = File(root, "synthetic-private898.png").apply { writeBytes(raw) }
        val link = File(originals, hash)
        Os.symlink(target.path, link.path)
        assertTrue(OsConstants.S_ISLNK(Os.lstat(link.path).st_mode))
        val provider = PublicationFixture894(context, root, 1)
        try {
            assertFalse("a symbolic managed original must refuse before shared insertion",
                LookPackages.export(provider.context, token, "", "", Look(emptyMap(), mapOf(ScreenScope.MAIN to hash))))
            assertTrue(provider.events.isEmpty())
            assertNull(AppearancePictures.original(context, hash))
        } finally { assertArrayEquals(raw, target.readBytes()) }
    }

    @Test fun changedOriginalBytesCannotBeReadOrExported() {
        val hash = checkNotNull(AppearancePictures.store(context, png(0x4088AA22)).first)
        val changed = png(0x7F2266AA)
        assertFalse(hash == AppearancePictures.sha256(changed))
        val original = File(root, "sender/originals/$hash").apply { writeBytes(changed) }
        val provider = PublicationFixture894(context, root, 1)
        assertFalse("a managed original must match its content identifier before shared insertion",
            LookPackages.export(provider.context, token, "", "", Look(emptyMap(), mapOf(ScreenScope.MAIN to hash))))
        assertTrue(provider.events.isEmpty())
        assertNull(AppearancePictures.original(context, hash))
        assertArrayEquals(changed, original.readBytes())
    }

    @Test fun oversizedOriginalIsRefusedWithoutChangingTheChoice() {
        val originals = File(root, "sender/originals").apply { check(mkdirs()) }
        val hash = "c".repeat(64)
        val file = File(originals, hash)
        // A newly owned sparse file, not userdata filling or a claimed ENOSPC simulation.
        RandomAccessFile(file, "rw").use { it.setLength(AppearancePictures.MAX_FILE + 1) }
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, hash))
        val before = saved.readBytes()
        try {
            assertNull("an oversized managed original must refuse within the existing byte bound",
                AppearancePictures.original(context, hash))
        } finally {
            assertEquals(AppearancePictures.MAX_FILE + 1, file.length())
            assertEquals(hash, Appearance.shown.value.backdrops[ScreenScope.MAIN])
            assertArrayEquals(before, saved.readBytes())
        }
    }

    @Test fun symbolicDerivativeCacheCannotBeReadEvenWithAValidIdentifier() {
        val derived = File(root, "sender/derived").apply { check(mkdirs()) }
        val raw = png(0x4088AA22)
        val hash = AppearancePictures.sha256(raw)
        val target = File(root, "synthetic-private-cache898.png").apply { writeBytes(raw) }
        val link = File(derived, "$hash-256.png")
        Os.symlink(target.path, link.path)
        assertTrue(OsConstants.S_ISLNK(Os.lstat(link.path).st_mode))
        val result = AppearancePictures.derived(context, hash, 256)
        try {
            assertNull("a valid identifier must not follow a symbolic derivative cache", result)
        } finally {
            result?.recycle()
            assertArrayEquals(raw, target.readBytes())
        }
        check(link.delete()) // This new fixture link only; its target remains unchanged.
        assertEquals(hash, AppearancePictures.store(context, raw).first)
        checkNotNull(AppearancePictures.derived(context, hash, 256)).recycle()
        val original = File(root, "sender/originals/$hash")
        val parked = File(root, "temporarily-held898.png")
        assertFalse(parked.exists())
        check(original.renameTo(parked))
        try {
            val cached = checkNotNull(AppearancePictures.derived(context, hash, 256))
            try {
                assertEquals(3, cached.width)
                assertEquals(2, cached.height)
                assertTrue(cached.hasAlpha())
            } finally { cached.recycle() }
        } finally {
            check(parked.renameTo(original))
            assertArrayEquals(raw, original.readBytes())
            assertArrayEquals(raw, target.readBytes())
        }
    }

    private fun refusesOverrides899(cases: List<Map<String, String>>, message: String) {
        val before = saved.readBytes()
        val look = Appearance.shown.value
        val names = Appearance.names()
        val admitted = ArrayList<Int>()
        for ((index, overrides) in cases.withIndex()) {
            val provider = PublicationFixture894(context, root, 1)
            val exported = LookPackages.export(provider.context, token, "", "", Look(overrides, emptyMap()))
            if (exported) {
                val actual = JSONObject(provider.output.readText()).getJSONObject("overrides")
                assertEquals(overrides.keys, actual.keys().asSequence().toSet())
                for ((key, value) in overrides) assertEquals(value, actual.getString(key))
                admitted += index
            } else assertTrue("a refusal precedes insertion for case $index", provider.events.isEmpty())
        }
        assertArrayEquals(before, saved.readBytes())
        assertEquals(look, Appearance.shown.value)
        assertEquals(names, Appearance.names())
        assertTrue("$message; admitted cases=$admitted", admitted.isEmpty())
    }

    @Test fun unknownPrivateStateKeysCannotLeaveThroughAppearanceOverrides() {
        val keys = listOf("credential.token", "provider.account", "path.absolute", "device.serial",
            "library.favorites", "game.rom", "save.file", "exec.script")
        refusesOverrides899(keys.mapIndexed { index, key -> mapOf(key to "synthetic-only899-$index") },
            "unknown structured-state fields must refuse before publication")
    }

    @Test fun knownRolesCannotCarryLocalReferencesOrExecutableText() {
        refusesOverrides899(listOf(
            mapOf("image.backdrop" to "content://synthetic899/art"),
            mapOf("font.body" to "C:/synthetic899/font.ttf"),
            mapOf("metric.cornerDp" to "file:///synthetic899/corner"),
            mapOf("color.accent" to "/synthetic899/color"),
            mapOf("brand.swash" to "<script>synthetic899</script>"),
            mapOf("brand.initials" to "synthetic899-device-id")),
            "role-invalid reference or executable-shaped text must refuse before publication")
    }

    @Test fun oversizedPropertySetsCannotBeExportedAsThemeData() {
        refusesOverrides899(listOf((0..64).associate { "future899.$it" to "synthetic-only899" }),
            "property sets beyond the declared bound must refuse before publication")
    }

    @Test fun overlongPropertyKeysOrValuesCannotBypassThePortableThemeBounds() {
        refusesOverrides899(listOf(mapOf("K".repeat(65) to "synthetic-only899"),
            mapOf("metric.cornerDp" to "1".repeat(129))),
            "overlong property keys or values must refuse before publication")
    }

    @Test fun unreadablePaletteCannotBePublishedWithOtherwiseValidProperties() {
        refusesOverrides899(listOf(mapOf("color.text" to "#000000", "color.background" to "#000000",
            "metric.cornerDp" to "12")), "an unreadable palette must refuse without silently filtering properties")
    }

    private fun metadataCases902(references: List<String>): List<Triple<String, String, String>> =
        references.flatMap { reference -> listOf(
            Triple(reference, "Maker902", "Attribution902"),
            Triple("Look902", "By $reference", "Attribution902"),
            Triple("Look902", "Maker902", "Photo: $reference"),
        ) }

    private fun refusesMetadata902(cases: List<Triple<String, String, String>>, message: String) {
        val before = saved.readBytes()
        val look = Appearance.shown.value
        val names = Appearance.names()
        val admitted = ArrayList<Int>()
        for ((index, fields) in cases.withIndex()) {
            val (name, author, credits) = fields
            val provider = PublicationFixture894(context, root, 1)
            if (LookPackages.export(provider.context, name, author, credits, Look.EMPTY)) {
                val actual = JSONObject(provider.output.readText())
                assertEquals(name.take(48), actual.getString("name"))
                assertEquals(author.take(64), actual.getString("author"))
                assertEquals(credits.take(2000), actual.getString("credits"))
                admitted += index
            } else assertTrue("refusal must precede insertion, case $index", provider.events.isEmpty())
        }
        assertArrayEquals(before, saved.readBytes())
        assertEquals(look, Appearance.shown.value)
        assertEquals(names, Appearance.names())
        assertTrue("$message; admitted cases=$admitted", admitted.isEmpty())
    }

    @Test fun outgoingTextCannotPublishLocalReferences902() {
        refusesMetadata902(metadataCases902(listOf("C:/s902/a", "C:\\s902\\a", "\\\\h902\\s",
            "/s902/a", "~/s902/a", "%HOME%/s902/a", "local-only/reference/s902", "file:///s902/a",
            "content://s902/a", "android.resource://s902/a")), "portable text must refuse local references902")
    }

    @Test fun outgoingTextCannotPublishCredentialOrPrivateQueryReferences902() {
        // Reserved example origins and assembled synthetic user information; no real credential or network call.
        val user = "u902"
        val password = "p902"
        val credentialUrl = "https://" + user + ":" + password + "@e.invalid/a"
        refusesMetadata902(metadataCases902(listOf(credentialUrl,
            "https://$user@e.invalid/a", "https://u%3A902@e.invalid/a",
            "https://e.invalid/?x=%2Fs902%2Fa", "https://e.invalid/#%2Fs902%2Fa",
            "https://e.invalid/%zz", credentialUrl.replace("https:", "ftp:"),
            credentialUrl.replace("https:", "wss:"), "ssh://$user@e.invalid/a")),
            "portable text must refuse credential or private URL references902")
    }

    @Test fun inheritedPrivateReferencesRefuseWithoutStrippingAttribution902() {
        val sources = listOf(LookCredits897("C:/s902/source", "Attribution902"),
            LookCredits897("Earlier902", "Photo: /s902/source"))
        val admitted = ArrayList<Int>()
        for ((index, source) in sources.withIndex()) {
            assertTrue(Appearance.commit(Look(emptyMap(), emptyMap(), source)))
            assertTrue(Appearance.name("Protected902"))
            val before = saved.readBytes()
            val names = Appearance.names()
            val provider = PublicationFixture894(context, root, 1)
            if (LookPackages.export(provider.context, token, "New creator902", "New note902", Appearance.shown.value)) {
                val actual = JSONObject(provider.output.readText())
                assertEquals("New creator902", actual.getString("author"))
                assertEquals("${source.credits}\n\nSource author: ${source.author}\n\nNew note902",
                    actual.getString("credits"))
                admitted += index
            } else assertTrue(provider.events.isEmpty())
            assertArrayEquals(before, saved.readBytes())
            assertEquals(names, Appearance.names())
            assertEquals(source, Appearance.shown.value.sourceCredits)
        }
        assertTrue("inherited private references must refuse without stripping credits902; admitted=$admitted",
            admitted.isEmpty())
    }

    @Test fun publicAttributionAndLicenseUrlsRemainExact902() {
        val cases = listOf(Triple("Café902", "José902 / Team", "Art / type / colors"),
            Triple("Look902", "Creator902", "Photo: https://e.invalid/licenses/apache-2.0"),
            Triple("Look902", "Creator902", "https://e.invalid/?name=CC%20BY%204.0#license/v2"))
        val before = saved.readBytes()
        for ((name, author, credits) in cases) {
            val provider = PublicationFixture894(context, root, 1)
            assertTrue(LookPackages.export(provider.context, name, author, credits, Look.EMPTY))
            val actual = JSONObject(provider.output.readText())
            assertEquals(name, actual.getString("name"))
            assertEquals(author, actual.getString("author"))
            assertEquals(credits, actual.getString("credits"))
        }
        assertArrayEquals(before, saved.readBytes())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun olderCompatibleLookNamesRefusedUnknownAndMissingPartsBeforeTrial() {
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val before = saved.readBytes()
        val original = Appearance.shown.value
        val json = JSONObject().put("schemaVersion", 0).put("minimumFeatureVersion", 0).put("name", "Older look")
            .put("author", "Earlier creator").put("credits", "Retained attribution")
            .put("overrides", JSONObject().put("metric.cornerDp", "12").put("color.accent", "not-a-colour"))
            .put("backdrops", JSONObject().put("MAIN", "0".repeat(64))).put("pictures", JSONObject())
            .put("futureCategory", JSONObject())
        val path = File(root, "older.goldenage-look.json").apply { writeText(json.toString()) }
        val ready = LookPackages.read(context, Uri.fromFile(path)) as PackageRead.Ready
        assertEquals("Retained attribution", ready.credits)
        assertEquals(setOf("color.accent"), ready.refused)
        assertEquals(setOf("futureCategory"), ready.unknownFields)
        assertEquals(1, ready.missingPictures)
        assertTrue(ready.look.backdrops.isEmpty())
        assertEquals("12", ready.look.overrides["metric.cornerDp"])
        assertEquals(original, Appearance.shown.value)
        assertArrayEquals(before, saved.readBytes())
        Appearance.startTrial(ready.name, ready.look)
        assertEquals("Older look", Appearance.trying.value?.first)
        assertArrayEquals(before, saved.readBytes())
        Appearance.cancelTrial()
        assertEquals(original, Appearance.shown.value)
        assertArrayEquals(before, saved.readBytes())
    }
}
