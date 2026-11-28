/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Process
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith

/** Two private data/codec regressions; no real shared provider or external activity is used. */
@RunWith(AndroidJUnit4::class)
class LookDefaultAttribution963Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = "look963-" + UUID.randomUUID()
    private lateinit var root: File
    private lateinit var saved: File
    private var created = false
    private val canary = byteArrayOf(9, 6, 3, 19, 26)

    @Before fun ownedAttributionFixture963() {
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
    }

    @After fun retireOnlyAttributionFixture963() {
        var owned = false
        try {
            if (created) {
                assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                assertArrayEquals(canary, File(root, "canary").readBytes())
                owned = true
            }
        } finally {
            AppearancePictures.testRoot = null
            Appearance.load(context)
            if (owned) check(root.deleteRecursively())
        }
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
        val decoded = LookPackages.read(context, Uri.fromFile(provider.output))
        val roundTrip = when (decoded) {
            is PackageRead.Ready -> decoded
            else -> error("export must decode ready")
        }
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
        assertEquals(LookCredits897("Attribution artist", "Attribution credits"),
            fallback.look.elementCredits["metric.cornerDp"])
        assertEquals(fallback.look.elementCredits["metric.cornerDp"],
            fallback.look.elementCredits["backdrop.MAIN"])
        val outside = JSONObject(json.toString()).put("elementCredits",
            JSONObject().put("font.body", property.toJson()))
        val file = File(root, "outside-default961.json").apply { writeText(outside.toString()) }
        assertTrue("known credits outside the declared scope still refuse",
            LookPackages.read(context, Uri.fromFile(file)) is PackageRead.NotAPackage)
    }

    private fun scopedFixture955(properties: JSONObject): JSONObject = JSONObject()
        .put("schemaVersion", 2).put("minimumFeatureVersion", 2)
        .put("name", "Selected corner955").put("author", "Attribution artist").put("credits", "Attribution credits")
        .put("scope", org.json.JSONArray().put("metric.cornerDp"))
        .put("overrides", properties).put("backdrops", JSONObject()).put("pictures", JSONObject())


    private fun readScoped955(json: JSONObject): PackageRead.Ready {
        val file = File(root, "selected-merge955.json").apply { writeText(json.toString()) }
        val read = LookPackages.read(context, Uri.fromFile(file))
        assertTrue("scoped package must be ready before merge", read is PackageRead.Ready)
        return when (read) {
            is PackageRead.Ready -> read
            else -> error("scoped package must decode ready")
        }
    }
}
