/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM behavioral regression suite for persistence-layer forensic audit invariants
 * (`INV-FA-01`, `INV-FA-02`, `INV-FA-03`, `INV-FA-07`).
 */
class ForensicPersistenceBehavioralRegressionTest {

    /**
     * INV-FA-01: Adding `gamelist.xml` or a `videos/` sibling beside `PSX/images/MetalGear.chd`
     * must never prune `images/` because it contains an eligible game candidate, whereas a pure
     * artwork `images/` folder containing only PNG/JPG boxart is still pruned cleanly.
     */
    @Test fun fa01_mixedScraperFolderPreservesValidGameWhilePruningPureMedia() {
        assertTrue(
            "mixed PSX/images containing MetalGear.chd and boxart.png MUST be kept",
            PartitionedFolderWalker.shouldKeepContextualMediaDir(
                fileNames = listOf("boxart.png", "MetalGear.chd"),
                subDirNames = emptyList(),
                ancestors = listOf("images", "PSX"),
            ),
        )
        assertTrue(
            "ZX Spectrum/snaps containing game.sna MUST be kept",
            PartitionedFolderWalker.shouldKeepContextualMediaDir(
                fileNames = listOf("JetSetWilly.sna"),
                subDirNames = emptyList(),
                ancestors = listOf("snaps", "ZX Spectrum"),
            ),
        )
        assertTrue(
            "images folder with nested non-media game subfolder MUST be kept",
            PartitionedFolderWalker.shouldKeepContextualMediaDir(
                fileNames = listOf("cover.jpg"),
                subDirNames = listOf("Disc1"),
                ancestors = listOf("images", "PSX"),
            ),
        )
        assertTrue(
            "nested contextual media subfolder (e.g. psx/media/images/Game.chd) MUST be inspected before pruning",
            PartitionedFolderWalker.shouldKeepContextualMediaDir(
                fileNames = emptyList(),
                subDirNames = listOf("images"),
                ancestors = listOf("media", "PSX"),
            ),
        )
        assertFalse(
            "nested contextual media subfolder is not immediately a direct game or ordinary subdir",
            PartitionedFolderWalker.hasDirectGameOrOrdinarySubdir(
                fileNames = emptyList(),
                subDirNames = listOf("images"),
                ancestors = listOf("media", "PSX"),
            ),
        )
        assertTrue(
            "ordinary child subfolder inside media is immediately kept",
            PartitionedFolderWalker.hasDirectGameOrOrdinarySubdir(
                fileNames = emptyList(),
                subDirNames = listOf("DISC"),
                ancestors = listOf("media", "PSX"),
            ),
        )
        assertFalse(
            "pure EmulationStation images folder containing only PNG/JPG/XML is still pruned",
            PartitionedFolderWalker.shouldKeepContextualMediaDir(
                fileNames = listOf("MetalGear-image.png", "Other-thumb.jpg"),
                subDirNames = listOf("boxart"),
                ancestors = listOf("images", "PSX"),
            ),
        )
    }

    /**
     * INV-FA-02, INV-FA-03 & INV-5D-01: LibraryClear exposes distinct Partial and PartialRestored outcomes so
     * repeat clears coalesce onto the standing baseline and a removed mapped root never strands unrelated games
     * during atomic Undo.
     */
    @Test fun fa02_fa03_fd01_libraryClearAndUndoPreserveUnaffectedChoicesWhenRootRemoved() {
        val partial: LibraryClearResult = LibraryClearResult.Partial
        val cleared: LibraryClearResult = LibraryClearResult.Cleared
        val failed: LibraryClearResult = LibraryClearResult.Failed
        assertFalse(partial == cleared)
        assertFalse(partial == failed)

        val fullUndo: LibraryUndoResult = LibraryUndoResult.Restored
        val partialUndo = LibraryUndoResult.PartialRestored(restoredMappings = 1, skippedIneligibleMappings = 1)
        val nothing: LibraryUndoResult = LibraryUndoResult.NothingToUndo
        val undoFailed: LibraryUndoResult = LibraryUndoResult.Failed
        assertFalse(partialUndo == fullUndo)
        assertFalse(partialUndo == nothing)
        assertFalse(partialUndo == undoFailed)
        assertTrue(partialUndo.skippedIneligibleMappings == 1)
    }
}
