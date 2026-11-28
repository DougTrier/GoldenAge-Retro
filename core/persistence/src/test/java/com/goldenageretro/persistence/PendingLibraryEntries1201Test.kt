/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingLibraryEntries1201Test {
    @Test fun reservedPendingGameNamesCannotBecomeOrdinaryEntries() {
        for (name in listOf(".pending-1795000000-disc.cue", ".PENDING-1-Game.nes",
            ".pending-12-音楽 🎮.bin", ".pending-123-Game.p8.png")) {
            val before = entry()
            val after = PendingLibraryEntries1201.project(before, name)
            assertTrue(name, NonGameFiles.unpublished(name))
            assertEquals(name, NonGameGroup.SystemFile, NonGameFiles.group(name))
            assertEquals(name, before.copy(disposition = "ignored", classification = "NonGameFile",
                platformId = null, mappingId = null, mappingRevision = null), after)
        }
    }

    @Test fun aPriorMappingCannotPublishThePendingSourceOrBeWrittenByThisPureProjection() {
        val before = entry().copy(classification = "ManualMapping", platformId = "psx",
            mappingId = "kept-choice", mappingRevision = 7)
        val after = PendingLibraryEntries1201.project(before, ".pending-1795000000-disc.cue")
        assertEquals("ignored", after.disposition)
        assertEquals("NonGameFile", after.classification)
        assertEquals(null, after.platformId)
        assertEquals(null, after.mappingId)
        assertEquals(null, after.mappingRevision)
        assertEquals("kept-choice", before.mappingId)
        assertEquals(7L, before.mappingRevision)
        assertEquals(before.gameId, after.gameId)
        assertEquals(before.documentId, after.documentId)
    }

    @Test fun ordinaryDottedAndSimilarNamesRetainTheirExactEntry() {
        val before = entry()
        for (name in listOf<String?>(null, "game.cue", ".game.cue", "pending-123-game.cue",
            ".pending-game.cue", ".pending-123-", ".pending-x-game.nes", ".pendİng-123-game.nes")) {
            assertFalse(name, NonGameFiles.unpublished(name.orEmpty()))
            assertSame(name, before, PendingLibraryEntries1201.project(before, name))
        }
    }

    @Test fun alreadyIgnoredOrdinaryFilesKeepTheirExactDerivedState() {
        val before = entry().copy(disposition = "ignored", classification = "NonGameFile")
        assertSame(before, PendingLibraryEntries1201.project(before, "notes.txt"))
    }

    private fun entry() = LibraryProjectionEntryRow("build", "game", "root", "document", "generation",
        null, "visible", "NeedsPlatform", null, null, null, 0, null)
}
