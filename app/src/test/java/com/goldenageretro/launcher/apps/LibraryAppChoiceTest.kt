/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAppChoiceTest {
    private val pkg = "example.game"
    private val previous = PortChoices(setOf("other"), setOf("hidden"))

    @Test fun longLabelsStaySearchableAndNeverEndHalfwayThroughAnEmoji() {
        val prefix = "A".repeat(47)
        assertEquals(prefix + "🎮標題", shelfAppLabel(prefix + "🎮標題"))
        assertEquals("A".repeat(119), shelfAppLabel("A".repeat(119) + "🎮"))
    }

    @Test fun removingAManuallyPinnedGameAlsoSuppressesAutomaticAndroidRediscovery() {
        val pinned = LibraryAppChoice.PIN.update(pkg, previous)
        val removed = LibraryAppChoice.REMOVE.update(pkg, pinned)
        assertEquals(previous.copy(hidden = previous.hidden + pkg), removed)
        assertEquals(pinned, LibraryAppChoice.PIN.update(pkg, removed))
        assertEquals(previous, LibraryAppChoice.ADD.update(pkg, removed))
    }

    @Test fun removedGameTaggedAppsCanBeAddedAgainWithoutChangingDisplayRouting() {
        val tagged = AppLibraryState.GameTagged
        assertEquals(AppLibraryState.NotInLibrary, tagged.forActions(excluded = true))
        assertEquals(tagged, tagged.forActions(excluded = false))
        val manual = AppLibraryState.AddedByHand
        assertEquals(manual, manual.forActions(excluded = true))
    }

    @Test fun refusedLibraryWriteLeavesPinsUntouchedAndDoesNotReportSuccess() {
        for (choice in LibraryAppChoice.entries) {
            assertFalse(choice.persist(true, { false }) { error("Must not modify Native Ports") })
        }
    }

    @Test fun failedPortWriteRestoresThePreviousLibraryChoice() {
        val writes = mutableListOf<Boolean>()
        assertFalse(LibraryAppChoice.REMOVE.persist(true, { writes.add(it) }) { false })
        assertEquals(listOf(false, true), writes)
        writes.clear()
        assertTrue(LibraryAppChoice.PIN.persist(false, { writes.add(it) }) { true })
        assertEquals(listOf(true), writes)
    }
}
