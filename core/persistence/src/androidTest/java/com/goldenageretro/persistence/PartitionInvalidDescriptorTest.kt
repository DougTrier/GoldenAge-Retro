/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PartitionInvalidDescriptorTest {
    @Test fun brokenCueInKnownFolderStaysReadableThroughManualChoiceAndUndo() = runBlocking {
        withOwnedFolderScanFixture { f ->
            // A text note with an orphan TRACK, no FILE and no disc image.
            f.write("psx/Note.cue", "REM Incomplete cue sheet\nTRACK 01 MODE2/2352\n".toByteArray())
            f.register()
            val grants = object : PersistedSafGrants {
                override fun hasPersistedRead(uri: Uri) = f.calls.hasPersistedRead(uri)
                override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = error("No picker")
            }
            val controller = LibraryScanController.forWarpTesting(
                f.store, grants, f.reader(), AndroidPartitionBytesReader(f.calls),
            )
            val scanned = controller.scanGames()
            val original = f.readCue()
            assertEquals("NeedsPlatform", original.classification)
            assertNull(original.platformId)
            assertEquals(LibraryScanStatus.Published(true, 1L, 0L, 1L), scanned)

            // An older scanner cached an automatic platform despite the parse error. Unchanged
            // file timestamps and fingerprints must not perpetuate that classification.
            f.store.assetTransaction {
                usePrepared("UPDATE scan_platform_partition SET rulesVersion=? WHERE descriptorCount>0") {
                    it.bindLong(1, PartitionedFolderWalker.rulesVersion(0L))
                    it.step()
                }
                usePrepared("UPDATE scan_partition_game SET classification='FolderAndExtension', " +
                    "platformId='psx' WHERE reason IS NOT NULL") { it.step() }
            }
            assertEquals(scanned, controller.scanGames())
            val repaired = f.readCue()
            assertEquals(original.gameId, repaired.gameId)
            assertEquals("NeedsPlatform", repaired.classification)
            assertEquals(LibraryScanStatus.UpToDate(1L, 0L, 1L), controller.scanGames())

            val review = NeedsReviewService.forStore(f.store)
            val loaded = review.load()
            assertTrue("Needs review returned $loaded", loaded is NeedsReviewService.Load.Ready)
            val file = (loaded as NeedsReviewService.Load.Ready).snapshot.unresolved.single().files.single()
            assertEquals(original.gameId, file.gameId)
            val result = review.chooseFile(file, "saturn")
            assertTrue("Could not record a manual system: $result", result is NeedsReviewService.Result.Recorded)
            val choice = (result as NeedsReviewService.Result.Recorded).choice
            val mapping = choice.mappings.single().first

            assertTrue(controller.scanGames() is LibraryScanStatus.Published)
            val mapped = f.readCue()
            assertEquals(original.gameId, mapped.gameId)
            assertEquals("ManualMapping", mapped.classification)
            assertEquals("saturn", mapped.platformId)
            assertEquals(mapping.mappingId.toString(), mapped.mappingId)
            assertEquals(mapping.revision, mapped.mappingRevision)

            assertTrue(review.undo(choice) is NeedsReviewService.Result.Recorded)
            assertEquals(scanned, controller.scanGames())
            val restored = f.readCue()
            assertEquals(original.gameId, restored.gameId)
            assertEquals("NeedsPlatform", restored.classification)
            assertNull(restored.platformId)
            assertNull(restored.mappingId)
        }
    }

    private suspend fun OwnedFolderScanFixture.readCue(): LibraryProjectionEntryRow {
        val reader = LibraryPublishedReader.forStore(store)
        val result = try { reader.begin() } finally { reader.close() }
        assertTrue("Cannot read published cue: $result", result is LibraryPublishedResult.Page)
        val card = (result as LibraryPublishedResult.Page).cards.single()
        assertEquals("Note.cue", card.sourceDisplayName)
        assertEquals("review", card.entry.disposition)
        assertEquals(DescriptorUnresolvedReason.InvalidStructure.name, card.entry.base.reason)
        return card.entry.base
    }
}
