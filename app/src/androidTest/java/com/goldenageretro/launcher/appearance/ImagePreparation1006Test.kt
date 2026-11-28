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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Process
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic proof-owned art only; private preparation never publishes or changes the current look. */
@RunWith(AndroidJUnit4::class)
class ImagePreparation1006Test {
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var cache: File
    private lateinit var context: Context
    private val prepared = mutableListOf<ImagePrepared1006>()
    private val canary = byteArrayOf(10, 6, 20, 26)

    @Before fun ownArtifacts1006() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-artifacts1006-mode"))
        assertNull(AppearancePictures.testRoot)
        root = File(real.cacheDir, "image-preparation1006-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned1006()
        File(root, "canary").writeBytes(canary)
        cache = File(root, "cache").apply { check(mkdir()) }
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = cache
        }
        AppearancePictures.testRoot = File(root, "art")
    }

    @After fun releaseArtifacts1006() {
        try {
            prepared.forEach { it.discard() }
            if (::root.isInitialized) {
                assertOwned1006()
                assertArrayEquals(canary, File(root, "canary").readBytes())
                check(root.deleteRecursively())
            }
        } finally { AppearancePictures.testRoot = null }
    }

    @Test fun originalPreservesBytesAndProtectedAttribution1006() {
        val (look, bytes) = source1006()
        val ready = ready1006(request1006(look))
        assertArrayEquals(bytes, copy1006(ready.output.blob))
        assertEquals("image/png", ready.output.description.mime)
        assertTrue(ready.output.blob.name.endsWith(".png"))
        assertTrue(ready.credits.name.endsWith(".credits.json"))
        val json = JSONObject(String(copy1006(ready.credits), Charsets.UTF_8))
        assertEquals("goldenage-image-credits", json.getString("artifactType"))
        assertEquals(1, json.getInt("imageCreditsVersion"))
        assertFalse("Credits have no look-package version", json.has("schemaVersion"))
        assertEquals(ready.output.blob.name.substringBeforeLast("."),
            ready.credits.name.removeSuffix(".credits.json"))
        assertEquals(ready.output.blob.sha256, json.getString("imageSha256"))
        assertEquals(ready.source.hash, json.getString("sourceSha256"))
        assertEquals("Original", json.getString("mode"))
        assertTrue(json.getJSONObject("attribution").getString("credits").contains("Original credit1006"))
        assertTrue(json.getJSONObject("attribution").getString("credits").contains("Source author: Earlier1006"))
        assertTrue(json.getJSONObject("attribution").getString("credits").contains("Notes1006"))
        assertArrayEquals(bytes, AppearancePictures.original(context, ready.source.hash))
        assertEquals("4", look.overrides["metric.cornerDp"])
    }

    @Test fun equivalentPreparationsProduceStableImageAndCreditBytes1006() {
        val (look, _) = source1006()
        for (mode in ImageMode1006.entries) {
            val input = request1006(look).copy(mode = mode)
            val first = ready1006(input)
            val second = ready1006(input)
            assertFalse(first.identity == second.identity)
            assertFalse(first.output.blob.name == second.output.blob.name)
            assertArrayEquals(copy1006(first.output.blob), copy1006(second.output.blob))
            assertArrayEquals("Equivalent image state needs stable credit content",
                copy1006(first.credits), copy1006(second.credits))
        }
    }

    @Test fun pngCopyIsBoundedTransparentAndLeavesOriginal1006() {
        val (look, bytes) = source1006(3_000, 1_500)
        val ready = ready1006(request1006(look).copy(mode = ImageMode1006.PngCopy))
        assertEquals(ImageMode1006.PngCopy, ready.output.mode)
        assertEquals(2_048, ready.output.description.width)
        assertEquals(1_024, ready.output.description.height)
        val output = copy1006(ready.output.blob)
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
        try {
            assertTrue(decoded.hasAlpha())
            assertEquals(64, Color.alpha(decoded.getPixel(10, 10)))
            assertEquals(2f, decoded.width.toFloat() / decoded.height, 0.001f)
        } finally { decoded.recycle() }
        assertArrayEquals(bytes, AppearancePictures.original(context, ready.source.hash))
    }

    @Test fun jpegOriginalPreservesExifAndPngUsesUprightPixels1006() {
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            bitmap.eraseColor(Color.RED)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val exif = byteArrayOf(69,120,105,102,0,0,73,73,42,0,8,0,0,0,1,0,
            18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0)
        val bytes = jpeg.copyOfRange(0, 2) + byteArrayOf(-1,-31,0,34) + exif + jpeg.copyOfRange(2, jpeg.size)
        val hash = checkNotNull(AppearancePictures.store(context, bytes).first)
        val look = look1006(hash)
        val original = ready1006(request1006(look))
        assertEquals("image/jpeg", original.output.description.mime)
        assertTrue(original.output.blob.name.endsWith(".jpg"))
        assertArrayEquals(bytes, copy1006(original.output.blob))
        val png = ready1006(request1006(look).copy(mode = ImageMode1006.PngCopy))
        val output = copy1006(png.output.blob)
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(output, 0, output.size))
        try { assertEquals(4, decoded.width); assertEquals(8, decoded.height) }
        finally { decoded.recycle() }
        assertArrayEquals(bytes, AppearancePictures.original(context, hash))
    }

    @Test fun truncatedManagedImageNeverBecomesReady1006() {
        val (_, complete) = source1006()
        val bytes = complete.copyOf(complete.size / 2)
        val hash = imageHex1006(MessageDigest.getInstance("SHA-256").digest(bytes))
        val directory = File(checkNotNull(AppearancePictures.testRoot), "originals")
        File(directory, hash).writeBytes(bytes)
        assertEquals(ImageRefused1006(ImageProblem1006.InvalidImage),
            prepareImage1006(context, request1006(look1006(hash))))
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertArrayEquals(bytes, File(directory, hash).readBytes())
    }

    @Test fun selectionNeverWidensIntoAnotherElement1006() {
        val (look, _) = source1006()
        val request = request1006(look)
        val choices = listOf(null, LookScope955(setOf("metric.cornerDp")),
            LookScope955(setOf("metric.cornerDp", "backdrop.BOTH")))
        for (choice in choices) assertEquals(ImageRefused1006(ImageProblem1006.Selection),
            prepareImage1006(context, request.copy(selection = choice)))
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun protectedOverflowAndPrivateReferencesRefuseBeforeStaging1006() {
        val (look, _) = source1006()
        for ((credit, problem) in listOf(
            LookCredits897("Earlier1006", "C".repeat(2_000)) to ImageProblem1006.Credits,
            LookCredits897("Earlier1006", "Photo: C:/s1006/source") to ImageProblem1006.PrivateReference)) {
            val selected = look.copy(sourceCredits = credit, elementCredits = mapOf("backdrop.BOTH" to credit))
            assertEquals(ImageRefused1006(problem), prepareImage1006(context, request1006(selected)))
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun changedManagedOriginalIsNeverCopied1006() {
        val (look, _) = source1006()
        val hash = checkNotNull(look.backdrops[ScreenScope.BOTH])
        val file = File(checkNotNull(AppearancePictures.testRoot), "originals/" + hash)
        file.writeText("changed1006")
        assertEquals(ImageRefused1006(ImageProblem1006.MissingOriginal),
            prepareImage1006(context, request1006(look)))
        assertEquals("changed1006", file.readText())
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test fun changedPreparedPayloadCannotReturnVerified1006() {
        val (look, bytes) = source1006()
        val ready = ready1006(request1006(look))
        val changed = ready.output.blob.file.readBytes().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        ready.output.blob.file.writeBytes(changed)
        assertCopyRefused1006(ready.output.blob)
        assertArrayEquals(bytes, AppearancePictures.original(context, ready.source.hash))
    }

    @Test fun finalSnapshotSymlinkCannotReadItsTarget1006() {
        val (look, _) = source1006()
        val ready = ready1006(request1006(look))
        val target = File(root, "other1006").apply { writeText("KEEP1006") }
        check(ready.output.blob.file.delete())
        Os.symlink(target.path, ready.output.blob.file.path)
        assertCopyRefused1006(ready.output.blob)
        assertEquals("KEEP1006", target.readText())
    }

    @Test fun unavailableCacheNeverAcknowledgesOrChangesSource1006() {
        val (look, bytes) = source1006()
        val blocker = File(root, "blocked").apply { writeText("KEEP1006") }
        val unavailable = object : ContextWrapper(context) {
            override fun getCacheDir(): File = blocker
        }
        assertEquals(ImageRefused1006(ImageProblem1006.Storage),
            prepareImage1006(unavailable, request1006(look)))
        assertEquals("KEEP1006", blocker.readText())
        assertArrayEquals(bytes, AppearancePictures.original(context, checkNotNull(look.backdrops[ScreenScope.BOTH])))
    }

    private fun source1006(width: Int = 8, height: Int = 4): Pair<Look, ByteArray> {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        return look1006(checkNotNull(AppearancePictures.store(context, bytes).first)) to bytes
    }
    private fun look1006(hash: String): Look {
        val credit = LookCredits897("Earlier1006", "Original credit1006")
        return Look(mapOf("metric.cornerDp" to "4"), mapOf(ScreenScope.BOTH to hash), credit,
            mapOf("backdrop.BOTH" to credit))
    }
    private fun request1006(look: Look) = ImageInput1006("Private1006", "Exporter1006", "Notes1006", look,
        LookScope955(setOf("backdrop.BOTH")))
    private fun ready1006(input: ImageInput1006): ImagePrepared1006 {
        val result = prepareImage1006(context, input)
        assertTrue(result.toString(), result is ImageReady1006)
        return (result as ImageReady1006).prepared.also { prepared += it }
    }
    private fun copy1006(blob: ImageBlob1006): ByteArray =
        ByteArrayOutputStream().also(blob::copyVerifiedTo).toByteArray()
    private fun assertCopyRefused1006(blob: ImageBlob1006) {
        try { copy1006(blob); fail("Changed snapshot must not verify") }
        catch (_: IOException) { /* Expected typed copy refusal, never a successful publication. */ }
    }
    private fun assertOwned1006() {
        assertEquals(real.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }
}
