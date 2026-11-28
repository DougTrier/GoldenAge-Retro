/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.NeedsReviewService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Operator SETUP only: three synthetic non-executable files, public folder/scan/assignment APIs, no SQL. */
@RunWith(AndroidJUnit4::class)
class SystemsPopulation815Test {
    @Test fun prepareThreeSyntheticFilesForTwoSystems() = runBlocking {
        val context815 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", context815.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("systems815-mode"))
        assertTrue(LibraryFolderSelection.open(context815).folders().isEmpty())
        assertTrue(LibraryShelf.every(context815, LibraryBrowseScope.SOURCE_ALL, null).isEmpty())
        val folder815 = File(File(context815.filesDir, "games"), "systems815-generated")
        assertFalse(folder815.exists()); assertTrue(folder815.mkdirs())
        val systems815 = listOf("nes", "nes", "mega-drive")
        for (index815 in systems815.indices) {
            val child815 = File(folder815, "p" + index815).apply { check(mkdir()) }
            File(child815, "Synthetic815.bin").outputStream().use {
                it.write(("SYNTHETIC815-" + index815 + "-NOT-A-GAME").toByteArray(Charsets.US_ASCII)); it.fd.sync()
            }
        }
        val tree815 = DocumentsContract.buildTreeDocumentUri(context815.packageName + ".ownedfolders",
            "internal:" + folder815.name)
        assertTrue(LibraryFolderSelection.open(context815).accept(Intent().setData(tree815).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            is LibraryFolderSelectionResult.Ready)
        assertTrue(LibraryScanController.open(context815).scanGames(fresh = true) is LibraryScanStatus.Published)
        val review815 = NeedsReviewService.open(context815)
        val read815 = review815.load()
        check(read815 is NeedsReviewService.Load.Ready)
        val files815 = read815.snapshot.unresolved.flatMap { it.files }
        assertEquals(3, files815.size)
        val assigned815 = HashSet<Int>()
        for (file815 in files815) {
            val index815 = file815.documentId.substringBeforeLast('/').substringAfterLast('/').removePrefix("p").toInt()
            assertTrue(index815 in systems815.indices && assigned815.add(index815))
            assertTrue(review815.chooseFile(file815, systems815[index815]) is NeedsReviewService.Result.Recorded)
        }
        assertTrue(LibraryScanController.open(context815).scanGames(fresh = true) is LibraryScanStatus.Published)
        val games815 = LibraryShelf.every(context815, LibraryBrowseScope.SOURCE_ALL, null)
        assertEquals(3, games815.size)
        assertEquals(mapOf("nes" to 2, "mega-drive" to 1), games815.groupingBy { it.platformId }.eachCount())
        assertEquals(3, games815.map { it.gameId }.toSet().size)
        println("SYSTEMS815_SETUP_ONLY pid=" + android.os.Process.myPid())
    }
}
