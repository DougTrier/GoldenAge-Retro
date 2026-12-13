/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real private atomic file in a test-owned directory. No shared storage is scanned. */
@RunWith(AndroidJUnit4::class)
class BiosScanStoreDeviceTest {
    private val original = BiosScan.Result(1L, 3, emptyList(), true)
    private val found = BiosScan.Found("bios/test.bin", "test.bin", setOf("nes"))
    private val changed = BiosScan.Result(2L, 4, listOf(found), true)

    private fun withInventory(test: (Context, File) -> Unit) {
        val real = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(real.cacheDir.toPath(), "bios-scan-test-").toFile()
        val context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        try {
            assertTrue(BiosScanStore.write(context, original) {})
            test(context, File(root, "bios-scan.json.new"))
        } finally {
            check(root.deleteRecursively())
        }
    }

    @Test fun writeFailureKeepsThePreviousInventoryUntilRetrySucceeds() = withInventory { context, pending ->
        check(pending.mkdir())
        assertFalse(BiosScanStore.write(context, changed) {})
        assertEquals(original, BiosScanStore.read(context))
        check(pending.delete())
        assertTrue(BiosScanStore.write(context, changed) {})
        assertEquals(changed, BiosScanStore.read(context))
    }

    @Test fun cancellationBeforePublishDiscardsOnlyThePendingInventory() = withInventory { context, pending ->
        val stop = CancellationException("Stopped before rename")
        val failure = assertThrows(CancellationException::class.java) {
            BiosScanStore.write(context, changed) { if (pending.length() > 0L) throw stop }
        }
        assertSame(stop, failure)
        assertFalse(pending.exists())
        assertEquals(original, BiosScanStore.read(context))
    }
}
