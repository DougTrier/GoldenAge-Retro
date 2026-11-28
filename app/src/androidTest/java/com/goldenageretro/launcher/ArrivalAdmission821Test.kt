/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryRecentGames
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.ProviderAction
import com.goldenageretro.persistence.ProviderBindingRead
import com.goldenageretro.persistence.ProviderBirthTarget
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.json.JSONObject
import com.goldenageretro.launcher.backup.Backups
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Public admission/shelf/scan APIs on the existing owned three-file proof, no SQL or real game launch. */
@RunWith(AndroidJUnit4::class)
class ArrivalAdmission821Test {
    private val context821 = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun require821() {
        assertEquals("com.goldenageretro.launcher.proof", context821.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("arrival821-mode"))
    }

    @Test fun aNewLocalArrivalRescanHiddenPrefixAndRemovalKeepOriginalGames() = runBlocking {
        val original821 = LibraryShelf.every(context821, LibraryBrowseScope.LIBRARY_VISIBLE, null)
            .filter { it.platformId != null && !it.unavailable }
        assertEquals(3, original821.size)
        InstrumentationRegistry.getArguments().getString("arrival821-initial-ids")?.let { ids821 ->
            assertEquals(ids821.split(',').map(UUID::fromString).toSet(), original821.map { it.gameId }.toSet())
        }
        val prior821 = LibraryRecentGames.read(context821)
        assertEquals(original821.map { it.gameId }.toSet(), prior821.map { it.gameId }.toSet())
        val folder821 = File(context821.filesDir, "games/systems815-generated/arrival821")
        assertFalse(folder821.exists()); assertTrue(folder821.mkdir())
        val file821 = File(folder821, "ZZZArrival821.bin")
        val bytes821 = "OWNED SYNTHETIC ARRIVAL821 NOT A GAME".toByteArray(Charsets.US_ASCII)
        file821.outputStream().use { it.write(bytes821); it.fd.sync() }
        // A new arrival with an intentionally ancient file modification time.
        assertTrue(file821.setLastModified(1000L))
        val scan821 = LibraryScanController.open(context821)
        scan821.scanGames(fresh = true).let { result821 ->
            assertTrue("scan821Publication=" + result821, result821 is LibraryScanStatus.Published)
        }
        val review821 = NeedsReviewService.open(context821)
        val load821 = review821.load()
        check(load821 is NeedsReviewService.Load.Ready)
        val newFile821 = load821.snapshot.unresolved.flatMap { it.files }.single {
            it.documentId.endsWith("arrival821/ZZZArrival821.bin")
        }
        assertTrue(review821.chooseFile(newFile821, "nes") is NeedsReviewService.Result.Recorded)
        scan821.scanGames(fresh = true).let { result821 ->
            assertTrue("scan821Publication=" + result821, result821 is LibraryScanStatus.Published)
        }
        val games821 = LibraryShelf.every(context821, LibraryBrowseScope.LIBRARY_VISIBLE, null)
            .filter { it.platformId != null && !it.unavailable }
        val originalIds821 = original821.map { it.gameId }.toSet()
        val newest821 = games821.single { it.gameId !in originalIds821 }
        val first821 = LibraryRecentGames.read(context821)
        assertEquals(newest821.gameId, first821.first().gameId); assertTrue(first821.first().orderKnown)
        assertEquals(prior821, first821.drop(1))
        scan821.scanGames(fresh = true).let { result821 ->
            assertTrue("scan821Publication=" + result821, result821 is LibraryScanStatus.Published)
        }
        assertEquals(first821, LibraryRecentGames.read(context821))
        val shelf821 = LibraryShelf.open(context821)
        assertEquals(ShelfWrite.Saved, shelf821.hide(newest821, true))
        assertEquals(prior821.take(1), LibraryRecentGames.read(context821, 1))
        val hidden821 = LibraryShelf.every(context821, LibraryBrowseScope.LOCAL_HIDDEN, null)
            .single { it.gameId == newest821.gameId }
        assertEquals(ShelfWrite.Saved, shelf821.hide(hidden821, false))
        assertEquals(first821, LibraryRecentGames.read(context821))
        assertTrue(file821.readBytes().contentEquals(bytes821))
        assertTrue(file821.delete()); assertTrue(folder821.delete())
        scan821.scanGames(fresh = true).let { result821 ->
            assertTrue("scan821Publication=" + result821, result821 is LibraryScanStatus.Published)
        }
        assertEquals(prior821, LibraryRecentGames.read(context821))
        assertEquals(original821.map { it.gameId }.toSet(), RandomGameEngine.pool(context821)
            .map { UUID.fromString(it.id) }.toSet())
        println("ARRIVAL821_LOCAL original=" + original821.size + " legacy=" + prior821.count { !it.orderKnown })
    }

    @Test fun bProviderReaffirmationKeepsOriginalBirthAndExistingPanelMembership() = runBlocking {
        val before821 = LibraryRecentGames.read(context821)
        val source821 = UUID.randomUUID(); val game821 = UUID.randomUUID(); val target821 = UUID.randomUUID()
        val api821 = GameProviders.open(context821)
        suspend fun execute821(action821: ProviderAction, at821: Long): Long {
            val status821 = ProviderStore.open(context821, "goldenage-retro.db").status()
            val command821 = GameProviderCommand(status821.generation, status821.epoch, UUID.randomUUID(),
                at821, action821)
            api821.execute(command821)
            return checkNotNull(api821.receipt(command821)).revision
        }
        val configured821 = execute821(ProviderAction.Configure(GameProviderInstance(source821,
            GameProviderKind.ANDROID, "Owned arrival821 fixture"), 0), 1000)
        val target = ProviderBirthTarget(target821, "owned821-item", "Owned non-launchable fixture",
            AndroidGameLocator("games.arrival821", "games.arrival821.Main", 0), 0)
        val admitted821 = execute821(ProviderAction.Admit(source821, configured821, game821,
            "owned821-group", 0, 0, listOf(target)), 2000)
        val firstRead821 = api821.binding(source821, "owned821-group")
        check(firstRead821 is ProviderBindingRead.Ready)
        val binding821 = firstRead821.binding
        assertEquals(2000L, binding821.firstSeenMillis); assertEquals(admitted821, binding821.birthRevision)
        val observed821 = target.copy(expectedObservationRevision = admitted821)
        assertTrue(execute821(ProviderAction.Admit(source821, configured821, game821,
            "owned821-group", binding821.bindingRevision, binding821.currentIdentityLinkRevision!!,
            listOf(observed821)), 1000) > admitted821)
        val secondRead821 = api821.binding(source821, "owned821-group")
        check(secondRead821 is ProviderBindingRead.Ready)
        val after821 = secondRead821.binding
        assertEquals(binding821, after821)
        assertTrue(game821.toString() in ProviderStore.open(context821, "goldenage-retro.db").newestGames())
        assertEquals(before821, LibraryRecentGames.read(context821))
    }
    @Test fun cPortableSetupDeclaresArrivalExclusionAndStillStages() = runBlocking {
        val out821 = ByteArrayOutputStream()
        Backups.write(context821, out821)
        val bytes821 = out821.toByteArray()
        assertTrue(bytes821.size < 2 * 1024 * 1024)
        var manifest821: JSONObject? = null
        val names821 = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes821)).use { zip821 ->
            while (true) {
                val entry821 = zip821.nextEntry ?: break
                names821 += entry821.name
                if (entry821.name == "manifest.json") {
                    manifest821 = JSONObject(String(zip821.readBytes(), Charsets.UTF_8))
                }
            }
        }
        val exclusions821 = checkNotNull(manifest821).getJSONArray("excluded")
        var found821 = false
        var index821 = 0
        while (index821 < exclusions821.length()) {
            if (exclusions821.getString(index821) == "library-arrival-order") found821 = true
            index821++
        }
        assertTrue(found821)
        assertFalse(names821.any { it.endsWith(".db") || it.contains("game_library_arrival") })
        val staged821 = Backups.stage(ByteArrayInputStream(bytes821))
        assertTrue(staged821.first != null); assertEquals(null, staged821.second)
    }

}
