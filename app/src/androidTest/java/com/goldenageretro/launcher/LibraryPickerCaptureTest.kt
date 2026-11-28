/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/**
 * The picker diagnostics' own resources and promises (baseline 184; INV-288/331), with test-owned bitmaps, streams
 * and cache entries only: a screenshot is recycled when its file cannot be opened (a real directory, refused by
 * Android), when its writer refuses (met by Android's real PNG compressor) and when its writer cannot close; a capture
 * lands in the owned package's private cache with one manifest line naming the package, this method, the relative
 * file and the outcome, a real PNG kept for the runner's pull (no screenshot at all is a BLOCKED prerequisite); a
 * shot is recycled when its folder cannot be prepared (184 R1); and a failure is thrown again as the same instance
 * with the exact prior UiAutomation flags put back. No DocumentsUI, store or product state is involved.
 */
@RunWith(AndroidJUnit4::class)
class LibraryPickerCaptureTest {
    @get:Rule val name = TestName()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val place = File(context.cacheDir, "pick184-test-" + UUID.randomUUID())

    @After fun clean() {
        place.deleteRecursively()
    }

    private fun owned(): Bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)

    // 01
    @Test fun aShotIsRecycledWhenItsFileCannotBeOpened() {
        assertTrue("prerequisite: the test-owned directory exists", place.mkdirs())
        val shot = owned()
        val failure = runCatching { LibraryPickerDiagnostics.write(shot) { FileOutputStream(place) } }.exceptionOrNull()
        assertTrue("prerequisite: Android refused to open a directory as a file (${failure?.javaClass?.name})",
            failure is FileNotFoundException)
        assertTrue("the shot is recycled when its file cannot be opened", shot.isRecycled)
    }

    // 02
    @Test fun aShotIsRecycledWhenItsWriterRefuses() {
        val shot = owned()
        val written = runCatching { LibraryPickerDiagnostics.write(shot) { RefusingStream(refuseWrites = true) } }
        assertTrue("prerequisite: the refused write is not reported as captured ($written)", written.isFailure)
        assertTrue("the shot is recycled when its writer refuses", shot.isRecycled)
    }

    // 03
    @Test fun aShotIsRecycledWhenItsWriterCannotClose() {
        val shot = owned()
        val failure = runCatching { LibraryPickerDiagnostics.write(shot) { RefusingStream(refuseWrites = false) } }
            .exceptionOrNull()
        assertTrue("prerequisite: closing the writer failed (${failure?.javaClass?.name})", failure is IOException)
        assertTrue("the shot is recycled when its writer cannot close", shot.isRecycled)
    }

    // 04
    @Test fun aCaptureIsWrittenToTheOwnedCacheWithItsManifestLine() {
        val method = name.methodName
        LibraryPickerDiagnostics.pixels("self-check", method)
        val manifest = File(File(context.cacheDir, LibraryPickerDiagnostics.FOLDER), LibraryPickerDiagnostics.MANIFEST)
        val line = manifest.takeIf { it.exists() }?.readLines().orEmpty().lastOrNull { "\t$method\t" in it }
        assertTrue("the capture's manifest line names the owned package and this method ($line)",
            line?.startsWith("${context.packageName}\t$method\t") == true)
        val fields = checkNotNull(line).split('\t')
        val relative = fields[RELATIVE]
        val outcome = fields[OUTCOME]
        assertTrue("the capture is a relative file under the owned package's private cache ($relative)",
            relative.startsWith(LibraryPickerDiagnostics.FOLDER + "/"))
        assertTrue("prerequisite BLOCKED: the device gave no screenshot ($outcome)", !outcome.startsWith("UNAVAILABLE"))
        assertTrue("the real capture is recorded as captured ($outcome)", outcome.startsWith("CAPTURED "))
        // Kept for the runner's manifest-bound pull; the owned clone's cleanup is the runner's.
        val file = File(context.cacheDir, relative)
        assertTrue("the captured file is in the owned cache ($file)", file.isFile)
        assertArrayEquals("the captured file is a PNG", PNG, file.readBytes().copyOf(PNG.size))
    }

    // 05
    @Test fun theSameFailureIsThrownAgainAndTheExactPriorFlagsArePutBack() {
        val automation = instrumentation.uiAutomation
        val original = automation.serviceInfo.flags
        val known = original and CAPTURE_FLAGS.inv()
        try {
            automation.serviceInfo = automation.serviceInfo.apply { flags = known }
            val failure = AssertionError("184 self-check")
            val caught = runCatching { LibraryPickerDiagnostics.around("self-check") { throw failure } }
                .exceptionOrNull()
            assertSame("the same failure is thrown again", failure, caught)
            assertEquals("the prior UiAutomation flags are put back exactly", known, automation.serviceInfo.flags)
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = original }
        }
    }

    // 06 (184 R1)
    @Test fun aShotIsRecycledWhenItsFolderCannotBePrepared() {
        assertTrue("prerequisite: a test-owned regular file stands where the folder should be",
            place.parentFile?.isDirectory == true && place.createNewFile())
        val shot = owned()
        val failure = runCatching { LibraryPickerDiagnostics.save(shot, place, "shot.png") }.exceptionOrNull()
        assertTrue("prerequisite: Android refused to make that file a folder (${failure?.javaClass?.name})",
            failure is IllegalStateException)
        assertTrue("the shot is recycled when its folder cannot be prepared", shot.isRecycled)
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
        const val RELATIVE = 2
        const val OUTCOME = 3
        const val CAPTURE_FLAGS = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
    }
}
