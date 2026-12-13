/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher


import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Verifies ThorDeckSlot suppresses companion-display snapshot churn while keeping callbacks fresh. */
class ThorDeckBusTest {
    @Test fun onlyTheActiveSurfaceAcceptsDeckActions() {
        val bus = ThorDeckBus()
        bus.activePage = Page.SETTINGS
        var calls = 0
        bus.settings = ThorSettingsDeckState("LIBRARY", "", {}, { calls++ }, null)
        assertEquals(ThorDeckModal.NONE, bus.activeModal)
        bus.settingsSlot.act { it.onBackToSettings() }
        assertEquals(1, calls)
        bus.broadcast = ThorBroadcastDeckState(false, {}, {}, {}, {}, { calls++ })
        assertEquals(ThorDeckModal.BROADCAST, bus.activeModal)
        bus.settingsSlot.act { it.onBackToSettings() }
        assertEquals(1, calls)
        bus.broadcastSlot.act { it.onClose() }
        assertEquals(2, calls)
    }

    @Test fun upperDialogsBlockAlreadyDrawnPageActionsUntilDismissed() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        val bus = ThorDeckBus(router::deckModal)
        bus.activePage = Page.SETTINGS
        var calls = 0
        bus.settings = ThorSettingsDeckState("LIBRARY", "", {}, { calls++ }, null)
        fun tap() = bus.settingsSlot.act { it.onBackToSettings() }
        tap()
        for (open in listOf<() -> Unit>(
            { router.androidOpen = true }, { router.quickOpen = true },
            { router.nativePortsOpen = true }, { router.shortcutsOpen = true },
        )) {
            open()
            assertEquals(ThorDeckModal.UPPER_ONLY, bus.activeModal)
            tap()
            router.dismissOverlays()
        }
        assertEquals(1, calls)
        tap()
        assertEquals(2, calls)
    }

    @Test fun onlyTheCurrentModalCanDispatchItsDedicatedActions() {
        val router = ShellRouterState()
        val bus = ThorDeckBus(router::deckModal)
        val calls = mutableListOf<String>()
        bus.collections = ThorCollectionsDeckState(0, null, {}, { calls += "collections" })
        router.collectionsOpen = true
        assertEquals(ThorDeckModal.COLLECTIONS, bus.activeModal)
        bus.broadcast = ThorBroadcastDeckState(false, {}, {}, {}, {}, { calls += "broadcast" })
        assertEquals(ThorDeckModal.BROADCAST, bus.activeModal)
        bus.collectionsSlot.act { it.onClose() }
        bus.broadcastSlot.act { it.onClose() }
        bus.broadcast = null
        bus.collectionsSlot.act { it.onClose() }
        router.collectionsOpen = false
        bus.collectionsSlot.act { it.onClose() }
        router.randomOpen = true
        assertEquals(ThorDeckModal.RANDOM, bus.activeModal)
        router.randomOpen = false
        router.discoverOpen = true
        assertEquals(ThorDeckModal.DISCOVER, bus.activeModal)
        assertEquals(listOf("broadcast", "collections"), calls)
    }

    @Test fun identicalDataWithNewLambdasDoesNotRewriteSnapshotButUsesFreshCallback() {
        val bus = ThorDeckBus()
        bus.activePage = Page.SETTINGS
        val calls = mutableListOf<String>()

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "LIBRARY",
            activeSection = "",
            onSelectCategory = { calls += "first:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals(1, bus.settingsSlot.writeCount)

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "LIBRARY",
            activeSection = "",
            onSelectCategory = { calls += "second:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals("unchanged data must not trigger companion invalidation", 1, bus.settingsSlot.writeCount)

        bus.settingsSlot.act { it.onSelectCategory("DEVICE") }
        assertEquals(listOf("second:DEVICE"), calls)

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "DEVICE",
            activeSection = "emulators",
            onSelectCategory = { calls += "third:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals("changed data must publish a new snapshot", 2, bus.settingsSlot.writeCount)

        bus.settings = null
        assertNull(bus.settings)
        assertEquals(3, bus.settingsSlot.writeCount)
    }

    @Test fun settingsRequestsAndNestedDialogsReleaseOnlyTheirOwnInputGuard() {
        val bus = ThorDeckBus()
        bus.activePage = Page.SETTINGS
        val calls = mutableListOf<String>()
        bus.settings = ThorSettingsDeckState("DEVICE", "emulators", { calls += it }, { calls += "back" }, null)
        fun tap() = bus.settingsSlot.act { it.onSelectCategory("LIBRARY") }
        var requested = false
        val releaseRequest = bus.registerSettingsDialog { requested }
        tap()
        requested = true
        tap()
        val closeParent = bus.registerSettingsDialog { true }
        val closeChild = bus.registerSettingsDialog { true }
        requested = false
        releaseRequest()
        closeParent()
        closeParent()
        bus.settingsSlot.act { it.onBackToSettings() }
        assertEquals(listOf("LIBRARY"), calls)
        closeChild()
        tap()
        bus.activePage = Page.LIBRARY
        tap()
        assertEquals(listOf("LIBRARY", "LIBRARY"), calls)
    }
}
