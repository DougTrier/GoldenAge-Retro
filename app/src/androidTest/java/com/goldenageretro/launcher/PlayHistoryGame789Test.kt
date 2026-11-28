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
import android.os.Process
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.PlayObserver
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.PlayQuality
import com.goldenageretro.persistence.PlayWindow
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Own-library setup and independent verifier. Normal Main/game run without live instrumentation. */
@RunWith(AndroidJUnit4::class)
class PlayHistoryGame789Test {
    private val app789 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val receipt789 get() = File(app789.filesDir, "history789-receipt.json")
    private val launches789 get() = GameLaunches.open(app789)
    private val history789 get() = launches789.history()

    @Before fun requireOwner789() {
        assertEquals("com.goldenageretro.launcher.proof", app789.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("history789-mode"))
    }

    private fun write789(value789: JSONObject) {
        FileOutputStream(receipt789).use {
            it.write(value789.toString().toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    @Test fun prepareCopiedGameForNormalPlay(): Unit = runBlocking {
        assertFalse("never replace a prepared journey789", receipt789.exists())
        assertTrue(LibraryFolderSelection.open(app789).folders().isEmpty())
        assertNull(launches789.latest())
        val directory789 = File(app789.filesDir, "games/history789")
        val game789 = File(directory789, "Game789.cso")
        assertEquals(app789.filesDir.canonicalFile, directory789.parentFile?.parentFile?.canonicalFile)
        assertEquals(listOf(game789.name), directory789.listFiles()?.map { it.name })
        val args789 = InstrumentationRegistry.getArguments()
        val expectedHash789 = requireNotNull(args789.getString("history789-sha256"))
        require(expectedHash789.matches(Regex("[a-f0-9]{64}")))
        assertEquals(requireNotNull(args789.getString("history789-bytes")).toLong(), game789.length())
        val digest789 = MessageDigest.getInstance("SHA-256")
        game789.inputStream().use { input789 ->
            val block789 = ByteArray(8192)
            while (true) {
                val count789 = input789.read(block789)
                if (count789 < 0) break
                digest789.update(block789, 0, count789)
            }
        }
        assertEquals(expectedHash789,
            digest789.digest().joinToString("") { "%02x".format(it) })
        val tree789 = DocumentsContract.buildTreeDocumentUri(app789.packageName + ".ownedfolders",
            "internal:history789")
        assertTrue(LibraryFolderSelection.open(app789).accept(Intent().setData(tree789).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            is LibraryFolderSelectionResult.Ready)
        assertTrue(LibraryScanController.open(app789).scanGames(fresh = true) is LibraryScanStatus.Published)
        var games789 = LibraryShelf.every(app789, LibraryBrowseScope.SOURCE_ALL, null)
        if (games789.singleOrNull()?.platformId != "psp") {
            val review789 = NeedsReviewService.open(app789)
            val load789 = review789.load()
            check(load789 is NeedsReviewService.Load.Ready)
            val files789 = load789.snapshot.unresolved.flatMap { it.files }
            assertEquals(1, files789.size)
            assertTrue(review789.chooseFile(files789.single(), "psp") is NeedsReviewService.Result.Recorded)
            assertTrue(LibraryScanController.open(app789).scanGames(fresh = true) is LibraryScanStatus.Published)
            games789 = LibraryShelf.every(app789, LibraryBrowseScope.SOURCE_ALL, null)
        }
        assertEquals(1, games789.size)
        val chosen789 = games789.single()
        assertEquals("psp", chosen789.platformId)
        assertTrue(history789.recording().on)
        write789(JSONObject().put("phase", "library-ready").put("game", chosen789.gameId.toString())
            .put("seedPid", Process.myPid()).put("sourceSha256", expectedHash789))
    }

    @Test fun verifyNormalMainReturnedTheInterruptedGameWithoutInventedTime(): Unit = runBlocking {
        val prior789 = JSONObject(receipt789.readText())
        assertEquals("kill-ready", prior789.getString("phase"))
        assertNotEquals("must be a different actual process789", prior789.getInt("pid"), Process.myPid())
        val latest789 = requireNotNull(launches789.latest())
        assertEquals(prior789.getString("game"), latest789.gameId)
        assertEquals("org.ppsspp.ppsspp", latest789.emulatorPackage)
        assertEquals("ppsspp.view", latest789.route)
        assertEquals("normal Main already claimed the return789", LaunchState.Returned, latest789.state)
        var closed789 = history789.session(latest789.launchId)
        repeat(100) {
            if (closed789?.credit == null) { delay(100); closed789 = history789.session(latest789.launchId) }
        }
        val credit789 = requireNotNull(closed789?.credit)
        assertEquals(0L, credit789.activeMillis)
        assertEquals(PlayQuality.Incomplete, credit789.quality)
        assertTrue(requireNotNull(credit789.uncertainMillis) > 0)
        assertEquals(0, closed789.marks)
        assertNull("claimed once, no replay789", launches789.takeReturn(System.currentTimeMillis()))
        assertEquals(0, history789.settle(PlayObserver.read(app789)))
        assertEquals(credit789, history789.session(latest789.launchId)?.credit)
        val total789 = history789.mostPlayed(PlayWindow(null, null, null))
        assertEquals(1, total789.sessions)
        assertEquals(1, total789.incompleteSessions)
        assertEquals(0L, total789.activeMillis)
        write789(prior789.put("phase", "normal-return-verified").put("verifierPid", Process.myPid())
            .put("activeMillis", credit789.activeMillis).put("uncertainMillis", credit789.uncertainMillis))
    }
}
