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
import android.os.Process
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Generated art and private proof-only no-backup namespace; no personal sources or normal app writes. */
internal class ImageScene1008 : AutoCloseable {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(real.cacheDir, "image-scene1008-" + UUID.randomUUID())
    val context: Context
    val source: ByteArray
    val look: Look
    private val prepared = mutableListOf<ImagePrepared1006>()
    private val canary = byteArrayOf(10, 8, 20, 26)

    init {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-publisher1008-mode"))
        assertNull(AppearancePictures.testRoot)
        check(root.mkdir())
        File(root, "canary").writeBytes(canary)
        val cache = File(root, "cache").apply { check(mkdir()) }
        val backup = File(root, "no-backup").apply { check(mkdir()) }
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = cache
            override fun getNoBackupFilesDir(): File = backup
        }
        AppearancePictures.testRoot = File(root, "art")
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        source = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val hash = checkNotNull(AppearancePictures.store(context, source).first)
        val credits = LookCredits897("Synthetic1008", "Protected1008")
        look = Look(emptyMap(), mapOf(ScreenScope.BOTH to hash), credits, mapOf("backdrop.BOTH" to credits))
    }

    fun ready(mode: ImageMode1006 = ImageMode1006.Original): ImagePrepared1006 {
        val request = ImageInput1006("GAR1008-" + UUID.randomUUID(), "Exporter1008", "Notes1008", look,
            LookScope955(setOf("backdrop.BOTH")), mode)
        val result = prepareImage1006(context, request)
        assertTrue(result.toString(), result is ImageReady1006)
        return (result as ImageReady1006).prepared.also { prepared += it }
    }

    override fun close() {
        try {
            assertEquals(real.cacheDir.canonicalFile, root.canonicalFile.parentFile)
            assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
            assertArrayEquals(canary, File(root, "canary").readBytes())
            assertArrayEquals(source,
                AppearancePictures.original(context, checkNotNull(look.backdrops[ScreenScope.BOTH])))
            prepared.forEach { it.discard() }
            check(root.deleteRecursively())
        } finally { AppearancePictures.testRoot = null }
    }
}
