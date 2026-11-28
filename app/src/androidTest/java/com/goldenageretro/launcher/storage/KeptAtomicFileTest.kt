/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.KeptAtomicFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Codex release re-audit 14, findings 14-01 and 14-02, on the device's own filesystem: Android's AtomicFile deletes a
 * write in progress when the file is read meanwhile, and only logs a rename that failed. [KeptAtomicFile], which every
 * kept file uses, keeps the write and says when the rename failed, and the shared writer then never says saved.
 * Forced red: each case is first shown on Android's own AtomicFile. A test-owned folder.
 */
@RunWith(AndroidJUnit4::class)
class KeptAtomicFileTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "kept-atomic-${UUID.randomUUID()}").apply { check(mkdirs()) }

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun aReadDuringAWriteNoLongerLosesTheWrite() {
        val base = File(folder, "list").apply { writeText("before") }
        // Android's own: the read deletes the write's ".new", and the write is lost.
        val android = android.util.AtomicFile(base)
        val lost = android.startWrite()
        lost.write("after".toByteArray())
        assertEquals("before", String(android.readFully()))
        android.finishWrite(lost)
        assertEquals("Android's AtomicFile loses the write", "before", base.readText())
        // The app's: the read sees the file as it is, and the write is kept.
        val kept = KeptAtomicFile(base)
        val stream = kept.startWrite()
        stream.write("after".toByteArray())
        assertEquals("before", String(KeptAtomicFile(base).readFully()))
        kept.finishWrite(stream)
        assertEquals("after", base.readText())
        assertFalse(File(base.path + ".new").exists())
    }

    @Test fun aRenameThatCannotHappenIsAFailedWriteAndNeverSaved() {
        // A folder holding a file at the list's own name: no rename can replace it.
        val base = File(folder, "list").apply { check(mkdir()) }
        File(base, "child").writeText("kept")
        val android = android.util.AtomicFile(base)
        val quiet = android.startWrite()
        quiet.write("x".toByteArray())
        android.finishWrite(quiet)
        assertTrue("Android's AtomicFile says nothing and leaves .new", File(base.path + ".new").exists())
        File(base.path + ".new").delete()
        val kept = KeptAtomicFile(base)
        val stream = kept.startWrite()
        stream.write("x".toByteArray())
        val failure = try {
            kept.finishWrite(stream)
            null
        } catch (error: IOException) {
            kept.failWrite(stream)
            error
        }
        assertTrue("the failed rename is an IOException", failure != null)
        assertFalse(File(base.path + ".new").exists())
        assertFalse("the shared writer never says saved", BoundedRead.replaceChecked(kept, "x".toByteArray(), 1024))
        assertEquals("kept", File(base, "child").readText())
    }

    @Test fun moreThanTheReaderTakesIsNeverWritten() {
        val base = File(folder, "list").apply { writeText("small") }
        assertFalse(BoundedRead.replaceChecked(KeptAtomicFile(base), ByteArray(2048), 1024))
        assertEquals("small", base.readText())
        assertTrue(BoundedRead.replaceChecked(KeptAtomicFile(base), "next".toByteArray(), 1024))
        assertEquals("next", base.readText())
    }
}
