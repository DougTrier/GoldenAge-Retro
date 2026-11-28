/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.net.Uri
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal data class ImagePublicExpected1030(val id: String, val image: ImageJournalArtifact1007,
    val credits: ImageJournalArtifact1007, val pixels: ByteArray, val metadata: ByteArray)

/** Only generated art/private state; unsuccessful public cleanup deliberately retains this scene. */
internal class ImagePublicScene1030(normalMain: Boolean = false) {
    private val mainContext = if (normalMain) InstrumentationRegistry.getInstrumentation().targetContext.also {
        check(InstrumentationRegistry.getArguments().getString("image-main1037-mode") == "operator")
    } else null
    val privateScene = ImageScene1008()
    val context = mainContext ?: privateScene.context
    val token = "GAR1030-" + UUID.randomUUID().toString().replace("-", "").take(TOKEN1030)
    val journal = ImageJournal1007(context)
    val store = ImagePublicStore1030(context)
    private val folders1031 = ImagePublicFolders1031(context)
    var expected: ImagePublicExpected1030? = null
        private set

    fun staged(mode: ImageMode1006): Boolean {
        val roots = context.cacheDir.listFiles()?.filter { it.name.startsWith("image-export-") } ?: return false
        return roots.size == 1 && File(roots.single(), "credits.json").isFile &&
            runCatching { JSONObject(File(roots.single(), "credits.json").readText()).getString("mode") }
                .getOrNull() == mode.name
    }

    fun capture(mode: ImageMode1006): ImagePublicExpected1030 {
        check(staged(mode))
        val root = checkNotNull(context.cacheDir.listFiles()).single { it.name.startsWith("image-export-") }
        require(root.canonicalFile.parentFile == context.cacheDir.canonicalFile)
        require(Os.lstat(root.path).st_uid == Process.myUid())
        val id = root.name.removePrefix("image-export-")
        require(id.matches(Regex("[0-9a-f]{32}")))
        val image = privateBytes(File(root, "payload"))
        val credits = privateBytes(File(root, "credits.json"))
        val details = JSONObject(credits.toString(Charsets.UTF_8))
        assertEquals(mode.name, details.getString("mode"))
        assertEquals(token, details.getString("name"))
        assertEquals(publicHash1030(image), details.getString("imageSha256"))
        assertEquals(publicHash1030(privateScene.source), details.getString("sourceSha256"))
        assertEquals(8, details.getInt("width")); assertEquals(4, details.getInt("height"))
        assertEquals("Exporter1030", details.getJSONObject("attribution").getString("author"))
        assertTrue(details.getJSONObject("attribution").getString("credits").contains("Protected1008"))
        assertTrue(details.getJSONObject("attribution").getString("credits").contains("Notes1030"))
        val base = "$token-$id"
        return ImagePublicExpected1030(id, artifact("$base.png", "image/png", image),
            artifact("$base.credits.json", "application/json", credits), image, credits).also {
            assertTrue(store.absent(it.image.name)); assertTrue(store.absent(it.credits.name))
            assertTrue(store.operationUris(token).isEmpty())
            assertEquals(ImageJournalMissing1007, journal.read()); expected = it
        }
    }

    fun completed(mode: ImageMode1006): ImageJournalRecord1007 {
        val record = (journal.read() as ImageJournalLoaded1007).record
        val frozen = checkNotNull(expected)
        assertEquals(ImageJournalPhase1007.Completed, record.phase)
        assertEquals(frozen.id, record.plan.id)
        assertEquals(mode, record.plan.mode)
        assertEquals("backdrop.BOTH", record.plan.element)
        assertEquals(publicHash1030(privateScene.source), record.plan.sourceHash)
        assertEquals(frozen.image, record.plan.image); assertEquals(frozen.credits, record.plan.credits)
        assertArrayEquals(frozen.metadata, Base64.decode(record.plan.creditBase64, Base64.NO_WRAP))
        val image = Uri.parse(checkNotNull(record.imageUri)); val credits = Uri.parse(checkNotNull(record.creditsUri))
        assertTrue(image != credits)
        assertEquals(setOf(image, credits), store.operationUris(token))
        assertArrayEquals(frozen.pixels, store.bytes(image, frozen.image))
        assertArrayEquals(frozen.metadata, store.bytes(credits, frozen.credits))
        folders1031.observePublished1031()
        return record
    }

    fun release() {
        when (val current = journal.read()) {
            is ImageJournalLoaded1007 -> {
                val record = completed(current.record.plan.mode)
                store.remove(Uri.parse(record.imageUri), record.plan.image)
                store.remove(Uri.parse(record.creditsUri), record.plan.credits)
                assertTrue(store.operationUris(token).isEmpty())
            }
            ImageJournalMissing1007 -> expected?.let {
                assertTrue(store.absent(it.image.name)); assertTrue(store.absent(it.credits.name))
            }
            else -> error("Retain proof owner: uncertain public export cleanup")
        }
        folders1031.cleanupCreated1031()
        folders1031.assertRestored()
        privateScene.close()
    }

    private fun privateBytes(file: File): ByteArray {
        val stat = Os.lstat(file.path)
        require(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
        require(stat.st_size in 1..IMAGE_PUBLIC_BOUND1030)
        return file.readBytes().also { require(it.size.toLong() == stat.st_size) }
    }

    private fun artifact(name: String, mime: String, bytes: ByteArray) =
        ImageJournalArtifact1007(name, mime, bytes.size.toLong(), publicHash1030(bytes))
}

private const val TOKEN1030 = 24
