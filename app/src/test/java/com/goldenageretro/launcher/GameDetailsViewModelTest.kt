/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.art.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [GameDetailsViewModel] state transitions and full-screen media stepping. */
class GameDetailsViewModelTest {
    @Test fun bindGameResetsTransientModalsOnlyWhenGameChanges() {
        val vm = GameDetailsViewModel()
        vm.bindGame("game-1")
        vm.setReportOpen(true)
        vm.setPicturesOpen(true)
        vm.setSettingsOpen(true)
        vm.setWebsiteRefused(true)
        vm.bumpPictureRevision()

        // Rebinding the same game keeps current UI state intact.
        vm.bindGame("game-1")
        assertTrue(vm.state.value.reportOpen)
        assertTrue(vm.state.value.picturesOpen)
        assertTrue(vm.state.value.settingsOpen)
        assertTrue(vm.state.value.websiteRefused)
        assertEquals(1, vm.state.value.pictureRevision)

        // Switching to another game resets every transient modal and counter cleanly.
        vm.bindGame("game-2")
        assertEquals("game-2", vm.state.value.gameId)
        assertFalse(vm.state.value.reportOpen)
        assertFalse(vm.state.value.picturesOpen)
        assertFalse(vm.state.value.settingsOpen)
        assertFalse(vm.state.value.websiteRefused)
        assertEquals(0, vm.state.value.pictureRevision)
        assertNull(vm.state.value.pendingMore)
    }

    @Test fun selectAndStepFullScreenKindHandlesManualAndWrapAround() {
        val vm = GameDetailsViewModel()
        val tabs = listOf(MediaKind.BOX, MediaKind.SCREENSHOT, MediaKind.MANUAL)

        val manual = vm.selectFullScreenKind(tabs, MediaKind.MANUAL)
        assertEquals(2, manual.tabIndex)
        assertEquals(0, manual.readingPage)
        assertNull(manual.expandedKind)

        val box = vm.selectFullScreenKind(tabs, MediaKind.BOX)
        assertEquals(0, box.tabIndex)
        assertNull(box.readingPage)
        assertEquals(MediaKind.BOX, box.expandedKind)

        // Step backward from index 0 wraps to last tab (MANUAL).
        val prev = checkNotNull(vm.stepFullScreenKind(tabs, MediaKind.BOX, -1))
        assertEquals(2, prev.tabIndex)
        assertEquals(0, prev.readingPage)
        assertNull(prev.expandedKind)

        // Step forward from MANUAL wraps to index 0 (BOX).
        val next = checkNotNull(vm.stepFullScreenKind(tabs, MediaKind.MANUAL, 1))
        assertEquals(0, next.tabIndex)
        assertNull(next.readingPage)
        assertEquals(MediaKind.BOX, next.expandedKind)

        // Single-tab list cannot step.
        assertNull(vm.stepFullScreenKind(listOf(MediaKind.BOX), MediaKind.BOX, 1))
    }

    @Test fun websiteRefusedAndPictureRevisionMutateCleanly() {
        val vm = GameDetailsViewModel()
        vm.setWebsiteRefused(true)
        assertTrue(vm.state.value.websiteRefused)
        vm.clearWebsiteRefused()
        assertFalse(vm.state.value.websiteRefused)

        vm.bumpPictureRevision()
        vm.bumpPictureRevision()
        assertEquals(2, vm.state.value.pictureRevision)
    }
}
