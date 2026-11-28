/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A manual's page is drawn from a real PDF, offline: Android's own PdfDocument writes a two-page file, and the game view's
 * reader draws a page at the width asked, with the page count (lint cleanup 2026-09-29 changed how its bitmap is made).
 */
@RunWith(AndroidJUnit4::class)
class ManualPageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun pdf(pages: Int): File {
        val file = File(context.cacheDir, "manual-page-test.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { n ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(300, 400, n + 1).create())
                page.canvas.drawColor(android.graphics.Color.BLACK)
                document.finishPage(page)
            }
            file.outputStream().use { document.writeTo(it) }
        } finally {
            document.close()
        }
        return file
    }

    @Test fun aPageIsDrawnAtTheWidthAskedWithThePageCount() = runBlocking {
        val file = pdf(2)
        try {
            val read = GameArt(context).manualPage(Uri.fromFile(file), 1, 150)
            assertNotNull("a real PDF's page is drawn", read)
            val page = read!!
            assertEquals(150, page.image.width)
            assertEquals("the page's shape is kept", 200, page.image.height)
            assertEquals(1, page.index)
            assertEquals(2, page.count)
            // The drawn page is the PDF's, not the white it starts from.
            val pixels = IntArray(1)
            page.image.readPixels(pixels, 75, 100, 1, 1)
            assertEquals(android.graphics.Color.BLACK, pixels[0] or 0xFF000000.toInt())
        } finally {
            file.delete()
        }
    }

    @Test fun anUnreadableManualIsNullNeverACrash() = runBlocking {
        val file = File(context.cacheDir, "manual-page-broken.pdf").apply { writeBytes(ByteArray(64)) }
        try {
            assertNull(GameArt(context).manualPage(Uri.fromFile(file), 0, 150))
        } finally {
            file.delete()
        }
    }
}
