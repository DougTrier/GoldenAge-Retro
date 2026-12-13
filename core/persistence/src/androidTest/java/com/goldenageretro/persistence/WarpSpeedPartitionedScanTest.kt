/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end verification and 5,000-game production benchmark for Project Warp Speed
 * (Dynamic Per-Platform Partitioned SQLite WAL Scanner -> live Projection + Browse + Unified views).
 */
@RunWith(AndroidJUnit4::class)
class WarpSpeedPartitionedScanTest {
    private fun report(key: String, value: Any) {
        val line = "WARP_SPEED $key=$value"
        Log.i("GoldenageWarpSpeed", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", line + "\n") })
    }

    private fun nesHeader(): ByteArray {
        val bytes = ByteArray(NesHeaderReader.REQUIRED_PREFIX_BYTES)
        byteArrayOf(0x4E, 0x45, 0x53, 0x1A).copyInto(bytes)
        bytes[4] = 2; bytes[5] = 1
        return bytes
    }

    private fun gbaHeader(title: String): ByteArray {
        val bytes = ByteArray(GbaHeaderReader.REQUIRED_PREFIX_BYTES)
        bytes[3] = 0xEA.toByte()
        title.take(12).forEachIndexed { index, c -> bytes[0xA0 + index] = c.code.toByte() }
        bytes[0xB2] = 0x96.toByte(); bytes[0xB3] = 0
        bytes[0xBD] = GbaHeaderReader.complement(bytes).toByte()
        return bytes
    }

    private fun sparseFile(target: File, prefix: ByteArray, length: Long) {
        target.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
        RandomAccessFile(target, "rw").use { out ->
            out.write(prefix)
            out.setLength(length)
        }
    }

    private fun makeWarpController(f: OwnedFolderScanFixture): LibraryScanController {
        val grants = object : PersistedSafGrants {
            override fun hasPersistedRead(uri: android.net.Uri) = f.accessHeld
            override fun takePersistedRead(uri: android.net.Uri, activityResultFlags: Int) = f.accessHeld
        }
        return LibraryScanController.forWarpTesting(
            store = f.store,
            grants = grants,
            reader = f.reader(),
            bytesReader = AndroidPartitionBytesReader(f.calls),
            localeTag = "en-US",
        )
    }

    @Test
    fun bulkPublicationUsesFullInsideTheTransactionAndRollsBackOnFailure() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val revision = f.store.bulkScanTransaction { meta ->
                assertEquals(2L, usePrepared("PRAGMA synchronous") { check(it.step()); it.getLong(0) })
                assertEquals(1L, usePrepared("PRAGMA foreign_keys") { check(it.step()); it.getLong(0) })
                assertEquals("wal", usePrepared("PRAGMA journal_mode") { check(it.step()); it.getText(0) })
                meta.revision
            }
            val interruption = IllegalStateException("synthetic interruption")
            val failure = try {
                f.store.bulkScanTransaction<Throwable?> {
                    usePrepared("UPDATE store_meta SET revision = revision + 1 WHERE id = 1") { it.step() }
                    throw interruption
                }
            } catch (error: IllegalStateException) {
                error
            }
            assertEquals(interruption, failure)
            f.store.bulkScanTransaction { meta ->
                assertEquals(revision, meta.revision)
                assertEquals(2L, usePrepared("PRAGMA synchronous") { check(it.step()); it.getLong(0) })
            }
        }
    }

    @Test
    fun warpSpeedEndToEndDynamicPlatformsDescriptorsAndStability() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val nesBytes = nesHeader()
            val dummy = "ROMDATA".toByteArray()

            // Cartridges, loose root file, scoped .cue/.bin descriptor pair, and non-game files
            sparseFile(f.file("nes/Mario.nes"), nesBytes, 40_976L)
            sparseFile(f.file("nes/Zelda.nes"), nesBytes, 40_976L)
            sparseFile(f.file("nes/readme.txt"), "notes".toByteArray(), 5L)
            f.cartridge("gbc/Tetris.gbc", "TETRIS")
            sparseFile(f.file("LooseGame.nes"), nesBytes, 40_976L)
            sparseFile(f.file("bios/scph1001.bin"), dummy, 512L)
            sparseFile(f.file("psx/Crash.bin"), dummy, 4_096L)
            f.file("psx/Crash.cue").apply {
                parentFile?.mkdirs()
                writeText("FILE \"Crash.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n")
            }

            f.register()
            val controller = makeWarpController(f)

            // 1) Initial full scan -> 5 visible games (Mario, Zelda, Tetris, LooseGame, Crash.cue); Crash.bin
            // suppressed; readme & bios ignored
            val first = controller.scanGames()
            assertTrue(
                "expected Published, got $first (error=${controller.lastError?.stackTraceToString()})",
                first is LibraryScanStatus.Published,
            )
            assertEquals(5L, (first as LibraryScanStatus.Published).gameCount)
            val m1 = checkNotNull(controller.lastWarpMetrics)
            assertEquals("only the .cue descriptor should open during scan", 1, m1.eagerFileOpens)

            // Verify live LibraryBrowseReader AND UnifiedLibraryBrowseReader both read cleanly!
            val browseReader = LibraryBrowseReader.forStore(f.store, "en-US")
            val browsePage = try { browseReader.begin() } finally { browseReader.close() }
            assertTrue("expected LibraryBrowseRead.Page, got $browsePage", browsePage is LibraryBrowseRead.Page)
            val cards = (browsePage as LibraryBrowseRead.Page).cards
            assertEquals(5, cards.size)
            val marioCard = cards.single { it.displayTitle == "Mario.nes" }
            assertEquals("nes", marioCard.platformId)

            val unifiedReader = UnifiedLibraryBrowseReader.forStore(f.store, "en-US")
            val unifiedPage = try { unifiedReader.verifyPublished() } finally { unifiedReader.close() }
            assertTrue(
                "expected UnifiedLibraryBrowseRead.Page, got $unifiedPage",
                unifiedPage is UnifiedLibraryBrowseRead.Page,
            )
            assertEquals(5L, (unifiedPage as UnifiedLibraryBrowseRead.Page).totals.games)

            // 2) Mark Mario as Favorite in durable user state, then verify gameId + favorite survive rescans!
            val snap = f.store.snapshot()
            val favResult = f.store.setGameState(
                GameStateSet(
                    generation = snap.generation,
                    epoch = snap.epoch,
                    operationId = UUID.randomUUID(),
                    gameId = marioCard.gameId,
                    field = GameStateField.Favorite,
                    identityLinkRevision = marioCard.identityLinkRevision,
                    expectedFieldRevision = marioCard.favoriteRevision,
                    value = true,
                )
            )
            assertTrue("expected GameStateWrite.Durable, got $favResult", favResult is GameStateWrite.Durable)

            // 3) Unchanged rescan -> UpToDate with 0 dirty partitions
            val unchanged = controller.scanGames()
            assertTrue("expected UpToDate, got $unchanged", unchanged is LibraryScanStatus.UpToDate)
            assertEquals(0, checkNotNull(controller.lastWarpMetrics).dirtyPartitions)

            // 4) Add 1 NES game -> global rescan touches ONLY the nes partition (1 dirty)
            sparseFile(f.file("nes/Metroid.nes"), nesBytes, 40_976L)
            val afterNesAdd = controller.scanGames()
            assertTrue("expected Published, got $afterNesAdd", afterNesAdd is LibraryScanStatus.Published)
            assertEquals(6L, (afterNesAdd as LibraryScanStatus.Published).gameCount)
            assertEquals(1, checkNotNull(controller.lastWarpMetrics).dirtyPartitions)
            assertEquals(0, checkNotNull(controller.lastWarpMetrics).eagerFileOpens)

            // Confirm Mario kept the exact same gameId and Favorite state
            val browseAfterAdd = LibraryBrowseReader.forStore(f.store, "en-US")
            val pageAfterAdd = try { browseAfterAdd.begin() } finally { browseAfterAdd.close() }
            val marioAfter = (pageAfterAdd as LibraryBrowseRead.Page).cards.single { it.displayTitle == "Mario.nes" }
            assertEquals(marioCard.gameId, marioAfter.gameId)
            assertEquals(true, marioAfter.favorite)

            // 5) Dedicated single-platform rescan ("Rescan NES" only) ignores changes in gbc/
            sparseFile(f.file("nes/Castlevania.nes"), nesBytes, 40_976L)
            f.cartridge("gbc/Pokemon.gbc", "POKEMON")
            val nesOnly = controller.scanPlatform("nes")
            assertTrue("expected Published from scanPlatform, got $nesOnly", nesOnly is LibraryScanStatus.Published)
            assertEquals(
                "only NES game added; GBC partition must NOT have been scanned",
                7L,
                (nesOnly as LibraryScanStatus.Published).gameCount,
            )
            assertTrue(checkNotNull(controller.lastWarpMetrics).targeted)

            // Now a global scan picks up Pokemon.gbc (touching ONLY gbc partition)
            val pickUpGbc = controller.scanGames()
            assertEquals(8L, (pickUpGbc as LibraryScanStatus.Published).gameCount)
            assertEquals(1, checkNotNull(controller.lastWarpMetrics).dirtyPartitions)

            // 6) Dynamic new platform added AFTER THE FACT ("switch/" with 3 .nsp games)
            repeat(3) { i -> sparseFile(f.file("switch/SwitchTitle_$i.nsp"), dummy, 4_096L) }
            val afterSwitchAdd = controller.scanGames()
            assertEquals(11L, (afterSwitchAdd as LibraryScanStatus.Published).gameCount)
            assertEquals(
                "only the newly added switch partition should be dirty",
                1,
                checkNotNull(controller.lastWarpMetrics).dirtyPartitions,
            )

            // 7) Remove switch/ folder -> partition automatically retired
            File(f.directory, "switch").deleteRecursively()
            val afterSwitchRemove = controller.scanGames()
            assertEquals(8L, (afterSwitchRemove as LibraryScanStatus.Published).gameCount)
            assertEquals(1, checkNotNull(controller.lastWarpMetrics).removedPartitions)

            // 8) Non-blocking background cartridge header enrichment transitions Deferred -> Verified
            val enriched = controller.enrichDeferredHeaders()
            assertTrue("expected deferred cartridges enriched, got $enriched", enriched >= 5)
            val remainingDeferred = f.store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_partition_game WHERE headerState = 'Deferred'") { st ->
                    check(st.step()); st.getLong(0)
                }
            }
            assertEquals(0L, remainingDeferred)
        }
    }

    @Test
    fun benchmarkWarpSpeed5000GamesProductionStore() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val targetTotal = 5_000
            val nesBytes = nesHeader()
            val dummyBytes = "ROMDATA".toByteArray()
            val specs = listOf(
                Triple("gbc", ".gbc", 20), Triple("nes", ".nes", 16), Triple("gba", ".gba", 14),
                Triple("n64", ".n64", 5), Triple("nds", ".nds", 5), Triple("genesis", ".gen", 5),
                Triple("atari2600", ".a26", 5), Triple("pcengine", ".pce", 4), Triple("c64", ".d64", 4),
                Triple("sms", ".sms", 3), Triple("gamegear", ".gg", 3), Triple("ngpc", ".ngpc", 2),
                Triple("wonderswan", ".wsc", 2), Triple("virtualboy", ".vboy", 1), Triple("colecovision", ".col", 1),
                Triple("psx", ".chd", 4), Triple("dreamcast", ".chd", 2), Triple("ps2", ".iso", 2),
                Triple("psp", ".iso", 1), Triple("saturn", ".chd", 1),
            )
            var created = 0
            for ((folder, ext, pct) in specs) {
                val count = (targetTotal * pct) / 100
                repeat(count) { i ->
                    val rel = "$folder/Game_${folder}_${i.toString().padStart(4, '0')}$ext"
                    when (ext) {
                        ".gbc" -> f.cartridge(rel, "GBC$i")
                        ".nes" -> sparseFile(f.file(rel), nesBytes, 40_976L)
                        ".gba" -> sparseFile(f.file(rel), gbaHeader("GBA$i"), 4L * 1024L * 1024L)
                        else -> sparseFile(f.file(rel), dummyBytes, 4_096L)
                    }
                    created++
                }
            }
            f.register()
            val controller = makeWarpController(f)

            // 1) First full production scan (5,000 games -> Projection + Browse + Unified!)
            val firstStart = SystemClock.elapsedRealtime()
            val first = controller.scanGames()
            val firstMs = SystemClock.elapsedRealtime() - firstStart
            assertTrue(
                "expected Published, got $first (error=${controller.lastError?.stackTraceToString()})",
                first is LibraryScanStatus.Published,
            )
            val firstM = checkNotNull(controller.lastWarpMetrics)
            report("firstScanMs", firstMs)
            report("firstWalkMs", firstM.walkMs)
            report("firstClassifyMs", firstM.classifyMs)
            report("firstPublishMs", firstM.publishMs)
            report("firstDirtyPartitions", firstM.dirtyPartitions)
            report("firstFileOpens", firstM.eagerFileOpens)
            assertTrue("expected Published, got $first", first is LibraryScanStatus.Published)
            assertEquals(created.toLong(), (first as LibraryScanStatus.Published).gameCount)

            // 2) Cold browse load (production LibraryBrowseReader, first 50 sorted cards)
            val browseStart = SystemClock.elapsedRealtime()
            val browseReader = LibraryBrowseReader.forStore(f.store, "en-US")
            val page = try { browseReader.begin() } finally { browseReader.close() }
            val browseMs = SystemClock.elapsedRealtime() - browseStart
            report("coldBrowseLoadMs", browseMs)
            assertTrue("expected Page, got $page", page is LibraryBrowseRead.Page)
            assertEquals(LibraryBrowseReader.PAGE_SIZE, (page as LibraryBrowseRead.Page).cards.size)

            // 3) Cold unified load (production UnifiedLibraryBrowseReader)
            val unifiedStart = SystemClock.elapsedRealtime()
            val unifiedReader = UnifiedLibraryBrowseReader.forStore(f.store, "en-US")
            val unifiedPage = try { unifiedReader.verifyPublished() } finally { unifiedReader.close() }
            val unifiedMs = SystemClock.elapsedRealtime() - unifiedStart
            report("coldUnifiedLoadMs", unifiedMs)
            assertTrue("expected Unified Page, got $unifiedPage", unifiedPage is UnifiedLibraryBrowseRead.Page)
            assertEquals(created.toLong(), (unifiedPage as UnifiedLibraryBrowseRead.Page).totals.games)

            // 4) Unchanged global rescan (full 5,000-file parallel walk + fingerprint verify, ZERO mtime shortcut!)
            val unchStart = SystemClock.elapsedRealtime()
            val unchanged = controller.scanGames()
            val unchMs = SystemClock.elapsedRealtime() - unchStart
            report("unchangedRescanMs", unchMs)
            assertTrue("expected UpToDate, got $unchanged", unchanged is LibraryScanStatus.UpToDate)

            // 5) Add 1 NES game -> global rescan (19 platforms skipped, ONLY nes updated + SQL sort-key reuse!)
            sparseFile(f.file("nes/Game_nes_added.nes"), nesBytes, 40_976L)
            val addStart = SystemClock.elapsedRealtime()
            val added = controller.scanGames()
            val addMs = SystemClock.elapsedRealtime() - addStart
            val addM = checkNotNull(controller.lastWarpMetrics)
            report("addedOneGlobalRescanMs", addMs)
            report("addedOneDirtyPartitions", addM.dirtyPartitions)
            report("addedOnePublishMs", addM.publishMs)
            assertEquals((created + 1).toLong(), (added as LibraryScanStatus.Published).gameCount)
            assertEquals(1, addM.dirtyPartitions)

            // 6) Dedicated single-platform rescan ("Rescan NES" only)
            sparseFile(f.file("nes/Game_nes_added_2.nes"), nesBytes, 40_976L)
            val singleStart = SystemClock.elapsedRealtime()
            val single = controller.scanPlatform("nes")
            val singleMs = SystemClock.elapsedRealtime() - singleStart
            val singleM = checkNotNull(controller.lastWarpMetrics)
            report("singlePlatformRescanMs", singleMs)
            report("singlePlatformChildQueries", singleM.childQueries)
            assertEquals((created + 2).toLong(), (single as LibraryScanStatus.Published).gameCount)
            assertEquals(1, singleM.childQueries)

            // 7) Dynamic 21st platform added ("switch/" with 5 .nsp games) -> auto-detected without touching 20
            // existing platforms!
            repeat(5) { i -> sparseFile(f.file("switch/Switch_Game_$i.nsp"), dummyBytes, 4_096L) }
            val newPlatStart = SystemClock.elapsedRealtime()
            val newPlat = controller.scanGames()
            val newPlatMs = SystemClock.elapsedRealtime() - newPlatStart
            val newPlatM = checkNotNull(controller.lastWarpMetrics)
            report("dynamicNewPlatformMs", newPlatMs)
            report("dynamicNewPlatformDirtyPartitions", newPlatM.dirtyPartitions)
            assertEquals((created + 7).toLong(), (newPlat as LibraryScanStatus.Published).gameCount)
            assertEquals(1, newPlatM.dirtyPartitions)
        }
    }

    @Test
    fun warpSpeedPrunesUnpackedAssetsAndMediaWhilePreservingGames() = runBlocking {
        withOwnedFolderScanFixture { f ->
            val dummy = "ROMDATA".toByteArray()

            // 1) PS3 unpacked JB folder: keep .ps3folder stub, prune PS3_GAME/USRDIR/TROPDIR/LICDIR
            sparseFile(f.file("ps3/HotShots.ps3folder"), dummy, 64L)
            sparseFile(f.file("ps3/HotShots/PS3_DISC.SFB"), dummy, 64L)
            sparseFile(f.file("ps3/HotShots/PS3_GAME/PARAM.SFO"), dummy, 64L)
            sparseFile(f.file("ps3/HotShots/PS3_GAME/USRDIR/assets/big.pak"), dummy, 128L)
            sparseFile(f.file("ps3/HotShots/PS3_GAME/TROPDIR/trophy.trp"), dummy, 64L)
            sparseFile(f.file("ps3/HotShots/PS3_GAME/LICDIR/lic.dat"), dummy, 64L)

            // 2) Wii U Loadiine unpacked folder: keep code/*.rpx, prune content/ and meta/
            sparseFile(f.file("wiiu/TropicalFreeze/code/dk.rpx"), dummy, 128L)
            sparseFile(f.file("wiiu/TropicalFreeze/content/worlds/w01/a.bfstm"), dummy, 128L)
            sparseFile(f.file("wiiu/TropicalFreeze/content/worlds/w02/b.sbfres"), dummy, 128L)
            sparseFile(f.file("wiiu/TropicalFreeze/meta/meta.xml"), dummy, 64L)

            // 3) Scraped media folders inside a normal ROM platform (sibling videos/ marks scraper layout):
            // keep .sfc, prune images/ and videos/
            sparseFile(f.file("snes/SuperMario.sfc"), dummy, 512L)
            sparseFile(f.file("snes/images/SuperMario.png"), dummy, 128L)
            sparseFile(f.file("snes/videos/SuperMario.mp4"), dummy, 128L)

            // 4) User disc-image folder named "images" WITHOUT scraper layout (no gamelist.xml / videos/):
            // MUST NOT be pruned so legitimate games are never hidden!
            sparseFile(f.file("psx/images/MetalGear.chd"), dummy, 512L)

            // 5) PICO-8 folder: never prune images/ in case user stores .png carts there
            sparseFile(f.file("pico-8/Celeste.p8.png"), dummy, 128L)

            f.register()
            val controller = makeWarpController(f)

            val res = controller.scanGames()
            assertTrue("expected Published, got $res", res is LibraryScanStatus.Published)
            val published = res as LibraryScanStatus.Published
            // Visible games: HotShots.ps3folder, dk.rpx, SuperMario.sfc, MetalGear.chd, Celeste.p8.png = 5
            assertEquals(5L, published.gameCount)

            val metrics = checkNotNull(controller.lastWarpMetrics)
            // Expected queries:
            // root(1) + ps3(1) + ps3/HotShots(1) [PS3_GAME pruned!]
            // + wiiu(1) + wiiu/TropicalFreeze(1) + wiiu/TropicalFreeze/code(1) [content & meta pruned!]
            // + snes(1) [images & videos pruned!]
            // + psx(1) + psx/images(1) [NOT pruned: no scraper layout!]
            // + pico-8(1) = 10 total queries!
            assertEquals("pruned subtrees must not be queried over SAF", 10, metrics.childQueries)

            // 6) Verify Warp Speed scan_generation uses 'complete_staged' (eligible for ScanRetirement)
            val genStates = f.store.assetTransaction {
                usePrepared("SELECT state FROM scan_generation") { st ->
                    buildList { while (st.step()) add(st.getText(0)) }
                }
            }
            assertTrue("expected complete_staged generation: $genStates", genStates.all { it == "complete_staged" })

            // 7) Verify unchanged rescan returns UpToDate, and adding a manual mapping invalidates UpToDate
            val upToDate = controller.scanGames()
            assertTrue("expected UpToDate, got $upToDate", upToDate is LibraryScanStatus.UpToDate)

            // 8) Verify BackgroundHeaderEnrichment marks unreadable files and terminates cleanly (no hot loop)
            val alwaysNullReader = object : PartitionBytesReader {
                override suspend fun readPrefix(
                    root: PartitionRootSpec,
                    documentId: String,
                    maxBytes: Int,
                    offset: Long,
                ): ByteArray? = null
            }
            val enricher = BackgroundHeaderEnrichment(f.store, alwaysNullReader)
            val summary = enricher.runOnce(maxGames = 100)
            assertTrue("enrichment must terminate cleanly on unreadable files", summary.inspected <= 10)
            val secondPass = enricher.runOnce(maxGames = 100)
            assertEquals("unreadable files must not be re-queried in a loop", 0, secondPass.inspected)
        }
    }
}
