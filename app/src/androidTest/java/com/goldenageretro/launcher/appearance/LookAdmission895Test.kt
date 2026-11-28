/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.net.Uri
import android.os.Process
import android.system.Os
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Version metadata must not coerce/narrow, and bounded input must be admitted before managed art is imported. */
@RunWith(AndroidJUnit4::class)
class LookAdmission895Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var saved: File
    private lateinit var acknowledged: ByteArray
    private lateinit var names: List<NamedLook>
    private lateinit var pixels: ByteArray
    private lateinit var hash: String
    private var created = false
    private val canary = byteArrayOf(8, 9, 5, 19, 26)

    @Before fun ownedFixture() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look895-mode"))
        root = File(context.cacheDir, "look895-${UUID.randomUUID()}")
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
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        assertTrue(Appearance.name("Independent"))
        acknowledged = saved.readBytes()
        names = Appearance.names()
        AppearancePictures.testRoot = File(root, "pictures")
        val bitmap = Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888)
        pixels = try {
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        hash = AppearancePictures.sha256(pixels)
    }

    @After fun removeOwnedFixture() {
        try {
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

    private fun read(schema: String?, feature: String? = null, extra: String = ""): PackageRead {
        val fields = arrayListOf("\"name\":\"Imported895\"", "\"author\":\"Synthetic creator\"",
            "\"credits\":\"Self-created pixels\"", "\"overrides\":{\"metric.cornerDp\":\"12\"}")
        if (schema != null) fields += "\"schemaVersion\":$schema"
        if (feature != null) fields += "\"minimumFeatureVersion\":$feature"
        fields += "\"backdrops\":{\"MAIN\":\"$hash\"}"
        fields += "\"pictures\":" + JSONObject().put(hash, Base64.encodeToString(pixels, Base64.NO_WRAP))
        if (extra.isNotEmpty()) fields += extra
        val file = File(root, "package-${UUID.randomUUID()}.json").apply {
            writeText("{" + fields.joinToString(",") + "}")
        }
        return LookPackages.read(context, Uri.fromFile(file))
    }

    private fun stillAcknowledged() {
        assertArrayEquals(acknowledged, saved.readBytes())
        assertEquals("5", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals(names, Appearance.names())
        assertEquals(null, Appearance.trying.value)
    }

    private fun refused(result: PackageRead, expected: PackageRead) {
        assertEquals("version/depth admission must refuse before body import", expected, result)
        assertTrue("refusal cannot import managed artwork",
            File(root, "pictures/originals").listFiles().isNullOrEmpty())
        stillAcknowledged()
    }

    @Test fun requiredSchemaNeedsActualNonnegativeIntegerMetadata() {
        for (value in listOf("\"1\"", "null", "true", "{}", "[]", "1.5", "1.0", "-1"))
            refused(read(value, "0"), PackageRead.NotAPackage)
        refused(read(null, "0"), PackageRead.NotAPackage)
    }

    @Test fun explicitMinimumNeedsActualNonnegativeIntegerMetadata() {
        for (value in listOf("null", "\"1\"", "false", "{}", "[]", "1.5", "1.0", "-1"))
            refused(read("1", value), PackageRead.NotAPackage)
    }

    @Test fun fullWidthFutureSchemasCannotWrapIntoCompatibility() {
        for (value in listOf("4294967297", "2147483648", "9223372036854775807"))
            refused(read(value, "0"), PackageRead.Newer)
    }

    @Test fun fullWidthFutureMinimumCannotWrapIntoCompatibility() {
        for (value in listOf("4294967297", "2147483648", "9223372036854775807"))
            refused(read("1", value), PackageRead.Newer)
    }

    @Test fun sixtyFiveContainersAreRefusedBeforeImportingPictures() {
        val nested = "\"future\":" + "[".repeat(64) + "0" + "]".repeat(64)
        refused(read("1", "1", nested), PackageRead.NotAPackage)
    }

    @Test fun supportedOlderAndAbsentOptionalMinimumStillImportWithoutApplying() {
        for ((schema, feature) in listOf("0" to "0", "0" to null, "1" to "0", "1" to "1", "1" to null)) {
            val ready = read(schema, feature) as PackageRead.Ready
            assertEquals("Imported895", ready.name)
            assertEquals("Self-created pixels", ready.credits)
            assertEquals("12", ready.look.overrides["metric.cornerDp"])
            assertEquals(mapOf(ScreenScope.MAIN to hash), ready.look.backdrops)
            assertTrue(ready.refused.isEmpty())
            assertEquals(0, ready.missingPictures)
            assertArrayEquals(pixels, AppearancePictures.original(context, hash))
            stillAcknowledged()
        }
    }

    @Test fun sixtyFourContainersAndQuotedBracketsRemainCompatible() {
        val nested = "\"future\":" + "[".repeat(63) + "0" + "]".repeat(63)
        val quoted = ",\"caption\":" + JSONObject.quote("[{}]".repeat(80))
        val ready = read("1", "1", nested + quoted) as PackageRead.Ready
        assertEquals(setOf("future", "caption"), ready.unknownFields)
        assertEquals(mapOf(ScreenScope.MAIN to hash), ready.look.backdrops)
        assertArrayEquals(pixels, AppearancePictures.original(context, hash))
        stillAcknowledged()
    }
}
