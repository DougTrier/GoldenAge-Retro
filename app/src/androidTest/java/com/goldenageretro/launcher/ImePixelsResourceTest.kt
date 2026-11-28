/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/**
 * The diagnosis's captured pixels are always given back (baseline 182C1, review item 1): a test-owned bitmap written
 * through [ImeTimeline.writePixels] is recycled when its file cannot be opened (a real directory, refused by Android),
 * when its writer fails (a test-owned stream refusing every write, met by Android's real PNG compressor), when its
 * writer cannot close, and after a whole write. Only this test's own cache entries are created and removed.
 */
@RunWith(AndroidJUnit4::class)
class ImePixelsResourceTest {
    @get:Rule val name = TestName()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val timeline = ImeTimeline()
    private val place = File(context.cacheDir, "ime182c1-pixels-" + UUID.randomUUID())

    @After fun clean() {
        place.deleteRecursively()
    }

    private fun owned(): Bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)

    // 01
    @Test fun pixelsAreRecycledWhenTheirFileCannotBeOpened() {
        assertTrue("prerequisite: the test-owned directory exists", place.mkdirs())
        val pixels = owned()
        val failure = runCatching { timeline.writePixels(pixels) { place.outputStream() } }.exceptionOrNull()
        assertTrue("prerequisite: Android refused to open a directory as a file (${failure?.javaClass?.name})",
            failure is FileNotFoundException)
        assertTrue("the pixels are recycled when their file cannot be opened", pixels.isRecycled)
    }

    // 02
    @Test fun pixelsAreRecycledWhenTheirWriterFails() {
        val pixels = owned()
        val written = runCatching { timeline.writePixels(pixels) { RefusingStream(refuseWrites = true) } }
        assertTrue("prerequisite: the refused write is not reported as written (${written.exceptionOrNull()})",
            written.getOrNull() != true)
        assertTrue("the pixels are recycled when their writer fails", pixels.isRecycled)
    }

    // 03
    @Test fun pixelsAreRecycledWhenTheirWriterCannotClose() {
        val pixels = owned()
        val failure = runCatching { timeline.writePixels(pixels) { RefusingStream(refuseWrites = false) } }
            .exceptionOrNull()
        assertTrue("prerequisite: closing the writer failed (${failure?.javaClass?.name})", failure is IOException)
        assertTrue("the pixels are recycled when their writer cannot close", pixels.isRecycled)
    }

    // 04
    @Test fun pixelsAreWrittenWholeAndRecycled() {
        assertTrue("prerequisite: the test-owned directory exists", place.mkdirs())
        val file = File(place, name.methodName + ".png")
        val pixels = owned()
        assertTrue("the pixels are written", timeline.writePixels(pixels) { file.outputStream() })
        assertTrue("a PNG was written", file.length() > 0)
        assertTrue("the pixels are recycled after a whole write", pixels.isRecycled)
    }

    /** A test-owned writer refusing every write, or else refusing to close; it holds nothing to release. */
    private class RefusingStream(private val refuseWrites: Boolean) : OutputStream() {
        override fun write(b: Int) = refuse(refuseWrites)
        override fun write(b: ByteArray, off: Int, len: Int) = refuse(refuseWrites)
        override fun close() = refuse(!refuseWrites)

        private fun refuse(now: Boolean) {
            if (now) throw IOException("the test-owned writer refuses")
        }
    }

    private companion object {
        const val SIDE = 16
    }
}
