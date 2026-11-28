/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentValues
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T01 source hash comparison (baseline 513): real files on disk, read through the production read-only
 * owned-folder provider, are byte-identical (same names, sizes, modified times and SHA-256) before and after a scan,
 * a stopped scan, Continue, Start fresh, Clear with Undo, and a scan cancelled at preparation, at the projection head
 * switch and at browse publication. Each cancelled stage also keeps the previously published library whole (INV-08).
 */
@RunWith(AndroidJUnit4::class)
class ScanSourceIntegrityTest {

    /** Twelve cartridges, a disc set, a save, a BIOS-named file and a document: every kind a source folder holds. */
    private fun library(f: OwnedFolderScanFixture) {
        repeat(12) { f.cartridge("Game Boy Color/Game ${it.toString().padStart(2, '0')}.gbc", "GAME$it") }
        f.write("psx/Disc/disc.cue", "FILE \"disc.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\n".toByteArray())
        f.write("psx/Disc/disc.bin", ByteArray(2352 * 4) { (it % 251).toByte() })
        f.write("Saves/Game 01.sav", ByteArray(8 * 1024) { (it * 7).toByte() })
        f.write("BIOS/generated-bios.bin", ByteArray(4096) { (it xor 0x5A).toByte() })
        f.write("Docs/readme.txt", "generated fixture text\n".toByteArray())
    }

    private fun preparationStop(f: OwnedFolderScanFixture, reached: AtomicBoolean): suspend () -> LibraryPreparationWork = {
        LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(f.store, inline = true, checkpoint = { _, label ->
            if (label == "item" && reached.compareAndSet(false, true)) throw CancellationException("Stop")
        }), { SourceObservationDiscovery.forStore(f.store) }, OwnedFolderScanFixture.SINGLE)
    }

    /** INV-01, INV-08 (T01, T08): scan, Stop, Continue and Start fresh read real source files and change none of them. */
    @Test fun scansStopsContinuesAndFreshScansLeaveEverySourceFileByteIdentical() = runBlocking {
        withOwnedFolderScanFixture { f ->
            library(f); f.register()
            val before = f.snapshot()

            val first = f.scan()
            assertTrue("first scan: $first", first is LibraryScanStatus.Published)
            assertTrue("the scan really read source bytes", f.opens.get() > 0)
            assertEquals("a scan changes no source file", before, f.snapshot())
            val ids = f.projectedGameIds()

            val reached = AtomicBoolean()
            val stopped = f.controller(preparation = preparationStop(f, reached)).scanGames(fresh = true)
            assertTrue("the stop point was reached", reached.get())
            assertEquals(LibraryScanStatus.Stopped, stopped)
            assertEquals("a stopped scan changes no source file", before, f.snapshot())

            val continued = f.scan()
            assertTrue("Continue: $continued", continued is LibraryScanStatus.Published || continued is LibraryScanStatus.UpToDate)
            assertEquals("Continue changes no source file", before, f.snapshot())

            val fresh = f.scan(fresh = true)
            assertTrue("Start fresh: $fresh", fresh is LibraryScanStatus.Published)
            assertEquals("Start fresh changes no source file", before, f.snapshot())
            assertEquals("every game keeps its identity through all of it", ids, f.projectedGameIds())
        }
    }

    /** INV-01 (T01, library removal): Clear games database, its Undo and a forgetting Clear never touch a source file. */
    @Test fun clearAndUndoNeverTouchASourceFile() = runBlocking {
        withOwnedFolderScanFixture { f ->
            library(f); f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            val ids = f.projectedGameIds()
            val before = f.snapshot()
            val clear = LibraryClear.forTesting(f.store)
            assertEquals(LibraryClearResult.Cleared, clear.clear(forgetChoices = false))
            assertEquals("Clear changes no source file", before, f.snapshot())
            assertTrue(clear.undo())
            assertEquals("Undo changes no source file", before, f.snapshot())
            assertEquals(LibraryClearResult.Cleared, clear.clear(forgetChoices = true))
            assertEquals("a forgetting Clear changes no source file", before, f.snapshot())
            assertTrue(f.scan() is LibraryScanStatus.Published)
            assertEquals("the next scan changes no source file", before, f.snapshot())
            assertEquals("identities outlive Clear", ids, f.projectedGameIds())
        }
    }

    /**
     * INV-08, INV-02, INV-01 (T08, T02, T01): a scan cancelled during preparation, at the projection head switch, or
     * before the first browse page commits leaves each published head whole (the old one, or a complete new one), the
     * counts agreeing with the rows, and every source file unchanged; the next scan publishes everything once.
     */
    @Test fun cancellingAtEachPublicationStageKeepsThePublishedLibraryWholeAndTheSourceUnchanged() = runBlocking {
        withOwnedFolderScanFixture { f ->
            library(f); f.register()
            assertTrue(f.scan() is LibraryScanStatus.Published)
            val ids = f.projectedGameIds(); val projection = f.projectionHead(); val browse = f.browseHead()
            f.cartridge("Game Boy Color/New A.gbc", "NEWA"); f.cartridge("Game Boy Color/New B.gbc", "NEWB")
            val before = f.snapshot()

            // Preparation: Stop lands on the first prepared file.
            val prepared = AtomicBoolean()
            assertEquals(LibraryScanStatus.Stopped, f.controller(preparation = preparationStop(f, prepared)).scanGames())
            assertTrue("the preparation stop was reached", prepared.get())
            assertUnchanged(f, ids, projection, browse, before)

            // Projection: cancelled inside the transaction that would switch the head.
            val head = AtomicBoolean()
            val atHead = f.controller(publication = {
                LibraryPublicationCoordinator.forTesting(LibraryProjectionProgress.forTesting(f.store, checkpoint = { _, label ->
                    if (label == "head" && head.compareAndSet(false, true)) throw CancellationException("Stop")
                }), { LibraryPublishedReader.forStore(f.store) }, { LibraryBrowseProgress.forStore(f.store, it) },
                    { LibraryBrowseReader.forStore(f.store, it) })
            }).scanGames()
            assertTrue("the head-switch cancellation was reached", head.get())
            assertFalse("a cancelled head switch publishes nothing: $atHead", atHead is LibraryScanStatus.Published)
            assertUnchanged(f, ids, projection, browse, before)

            // Browse: the projection commits, then the first browse page is cancelled before it commits.
            val page = AtomicBoolean()
            val atBrowse = f.controller(publication = {
                LibraryPublicationCoordinator.forTesting(LibraryProjectionProgress.forTesting(f.store),
                    { LibraryPublishedReader.forStore(f.store) },
                    { LibraryBrowseProgress.forTesting(f.store, it) { number ->
                        if (number == 0 && page.compareAndSet(false, true)) throw CancellationException("Stop")
                    } }, { LibraryBrowseReader.forStore(f.store, it) })
            }).scanGames()
            assertTrue("the browse cancellation was reached", page.get())
            assertFalse("a cancelled browse page publishes no new view: $atBrowse", atBrowse is LibraryScanStatus.Published)
            assertEquals("the shown library is still the old whole one", browse, f.browseHead())
            assertEquals(ids, f.browseCards().map { it.gameId.toString() }.sorted())
            assertTrue("shown counts agree with shown rows", f.countsAgree())
            val committed = f.projectedGameIds()
            assertNotEquals("the projection committed a new head", projection, f.projectionHead())
            assertEquals("and that head is complete, never half", ids.size + 2, committed.size)
            assertEquals("each game once", committed.size, committed.distinct().size)
            assertTrue(committed.containsAll(ids))
            assertEquals(before, f.snapshot())

            val finished = f.scan()
            assertTrue("the next scan shows everything: $finished", OwnedFolderScanFixture.claimsComplete(finished))
            assertEquals(committed, f.browseCards().map { it.gameId.toString() }.sorted())
            assertTrue(f.countsAgree())
            assertEquals("no stage changed a source file", before, f.snapshot())
        }
    }

    /** INV-01 (T01): the owned-folder provider refuses every write mode and mutation; the read mode really reads. */
    @Test fun theOwnedFolderProviderRefusesEveryWriteAndKeepsTheBytes() = runBlocking {
        withOwnedFolderScanFixture { f ->
            f.cartridge("Game Boy Color/Locked.gbc", "LOCKED")
            val before = f.snapshot()
            val document = DocumentsContract.buildDocumentUriUsingTree(f.treeUri, "${f.treeDocumentId}/Game Boy Color/Locked.gbc")
            for (mode in listOf("w", "wt", "wa", "rw", "rwt")) {
                try {
                    f.provider.openFile(document, mode, null).close()
                    fail("write mode $mode was opened")
                } catch (_: SecurityException) { }
            }
            for ((name, write) in listOf<Pair<String, () -> Unit>>(
                "insert" to { f.provider.insert(document, ContentValues()) },
                "update" to { f.provider.update(document, ContentValues(), null, null) },
                "delete" to { f.provider.delete(document, null, null) },
            )) {
                try { write(); fail("$name was accepted") } catch (_: SecurityException) { }
            }
            val header = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
            DataInputStream(android.os.ParcelFileDescriptor.AutoCloseInputStream(f.provider.openFile(document, "r", null)))
                .use { it.readFully(header) }
            assertArrayEquals("the read mode reads the real file", OwnedFolderScanFixture.cartridgeHeader("LOCKED"), header)
            assertEquals("no refused call changed the file or the folder", before, f.snapshot())
        }
    }

    private suspend fun assertUnchanged(f: OwnedFolderScanFixture, ids: List<String>, projection: String?, browse: String?,
        source: Map<String, String>) {
        assertEquals("the published projection head is untouched", projection, f.projectionHead())
        assertEquals("its games are untouched", ids, f.projectedGameIds())
        assertEquals("the shown library is untouched", browse, f.browseHead())
        assertEquals(ids, f.browseCards().map { it.gameId.toString() }.sorted())
        assertTrue("shown counts agree with shown rows", f.countsAgree())
        assertEquals("no source file changed", source, f.snapshot())
    }
}
