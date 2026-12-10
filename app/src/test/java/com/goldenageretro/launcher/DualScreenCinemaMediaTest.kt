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

/**
 * Pure JVM regression tests for dual-screen full-screen media promotion, video consistency on the upper display,
 * lower-screen cinema control dialog input admission, and [ThorDeckSlot] callback dispatch.
 */
class DualScreenCinemaMediaTest {

    @Test
    fun upperCinemaPromotesImagesAndVideoAlikeOnCompanionDisplay() {
        val promotedKinds = listOf(
            MediaKind.PICTURE,
            MediaKind.BOX,
            MediaKind.BOX3D,
            MediaKind.PHYSICAL,
            MediaKind.SCREENSHOT,
            MediaKind.FANART,
            MediaKind.LOGO,
            MediaKind.VIDEO,
        )
        promotedKinds.forEach { kind ->
            assertTrue(
                "Expected $kind to promote to upper cinema on companion display",
                shouldPromoteToUpperCinema(
                    onCompanion = true,
                    hasDeckBus = true,
                    expanded = kind,
                    hasUri = true,
                ),
            )
        }
        assertFalse(
            shouldPromoteToUpperCinema(
                onCompanion = false,
                hasDeckBus = true,
                expanded = MediaKind.VIDEO,
                hasUri = true,
            ),
        )
        assertFalse(
            shouldPromoteToUpperCinema(
                onCompanion = true,
                hasDeckBus = false,
                expanded = MediaKind.BOX,
                hasUri = true,
            ),
        )
        assertFalse(
            shouldPromoteToUpperCinema(
                onCompanion = true,
                hasDeckBus = true,
                expanded = null,
                hasUri = true,
            ),
        )
        assertFalse(
            shouldPromoteToUpperCinema(
                onCompanion = true,
                hasDeckBus = true,
                expanded = MediaKind.VIDEO,
                hasUri = false,
            ),
        )
    }

    @Test
    fun cinemaDialogAdmitsFocusedModalPressEvenWhileParentExpandedIsActive() {
        val dialogOccurrence = Any()
        val staleOccurrence = Any()
        assertTrue(
            cinemaDialogAdmitted(
                pressed = dialogOccurrence,
                dialogOccurrence = dialogOccurrence,
                dialogWindowFocused = true,
                lifecycleStarted = true,
            ),
        )
        assertFalse(
            cinemaDialogAdmitted(
                pressed = staleOccurrence,
                dialogOccurrence = dialogOccurrence,
                dialogWindowFocused = true,
                lifecycleStarted = true,
            ),
        )
        assertFalse(
            cinemaDialogAdmitted(
                pressed = dialogOccurrence,
                dialogOccurrence = dialogOccurrence,
                dialogWindowFocused = false,
                lifecycleStarted = true,
            ),
        )
        assertFalse(
            cinemaDialogAdmitted(
                pressed = dialogOccurrence,
                dialogOccurrence = dialogOccurrence,
                dialogWindowFocused = true,
                lifecycleStarted = false,
            ),
        )
    }

    @Test
    fun selectingVideoInFullScreenKeepsExpandedActiveForUpperCinemaPromotion() {
        val vm = GameDetailsViewModel()
        val tabs = listOf(MediaKind.BOX, MediaKind.SCREENSHOT, MediaKind.VIDEO, MediaKind.MANUAL)

        val videoSelection = vm.selectFullScreenKind(tabs, MediaKind.VIDEO)
        assertEquals(2, videoSelection.tabIndex)
        assertEquals(MediaKind.VIDEO, videoSelection.expandedKind)
        assertNull(videoSelection.readingPage)

        val steppedToVideo = vm.stepFullScreenKind(tabs, MediaKind.SCREENSHOT, +1)
        assertEquals(MediaKind.VIDEO, steppedToVideo?.expandedKind)

        val manualSelection = vm.selectFullScreenKind(tabs, MediaKind.MANUAL)
        assertEquals(3, manualSelection.tabIndex)
        assertEquals(0, manualSelection.readingPage)
        assertNull(manualSelection.expandedKind)
    }

    @Test
    fun deckSlotDeduplicatesSameDataWhileDispatchingLatestCallbacks() {
        data class CinemaSnapshot(
            val kind: MediaKind,
            val revision: Int,
            val soundOn: Boolean,
            val onSelect: (MediaKind) -> Unit,
            val onClose: () -> Unit,
        )

        val slot = ThorDeckSlot<CinemaSnapshot> { a, b ->
            a.kind == b.kind && a.revision == b.revision && a.soundOn == b.soundOn
        }
        var firstCallbackCalls = 0
        var secondCallbackCalls = 0
        var selected: MediaKind? = null
        var closed = false

        slot.value = CinemaSnapshot(
            MediaKind.BOX, 1, soundOn = true,
            onSelect = { firstCallbackCalls++; selected = it },
            onClose = { closed = true },
        )
        assertEquals(1, slot.writeCount)

        // Writing identical display data with fresh callbacks must NOT bump writeCount, yet act() uses latest.
        slot.value = CinemaSnapshot(
            MediaKind.BOX, 1, soundOn = true,
            onSelect = { secondCallbackCalls++; selected = it },
            onClose = { closed = true },
        )
        assertEquals(1, slot.writeCount)

        slot.act { it.onSelect(MediaKind.VIDEO) }
        assertEquals(0, firstCallbackCalls)
        assertEquals(1, secondCallbackCalls)
        assertEquals(MediaKind.VIDEO, selected)

        slot.value = CinemaSnapshot(
            MediaKind.VIDEO, 1, soundOn = false,
            onSelect = { selected = it },
            onClose = { closed = true },
        )
        assertEquals(2, slot.writeCount)
        assertEquals(MediaKind.VIDEO, slot.value?.kind)
        assertFalse(slot.value?.soundOn ?: true)

        slot.act { it.onClose() }
        assertTrue(closed)
    }
}
