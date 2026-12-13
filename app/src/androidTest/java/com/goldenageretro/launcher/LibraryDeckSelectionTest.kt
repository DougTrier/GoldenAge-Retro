/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercise the real companion controls with counts independent of the ROM library. */
class LibraryDeckSelectionTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val router = ShellRouterState()
    private val bus = ThorDeckBus(router::deckModal)
    private var portsOpened = 0

    private fun state(view: DeckLibraryView, title: String, total: Long): ThorLibraryDeckState =
        ThorLibraryDeckState(
            viewName = title, selectedView = view, libraryCount = 7, searchWords = "",
            shownCount = 0, totalCount = total, favoritesCount = 0, lettersMode = false,
            platforms = emptyList(), highlight = null,
            onSelectAll = { bus.library = state(DeckLibraryView.ALL, "All platforms", 7) },
            onSelectFavorites = {}, onSelectPlatform = {}, onClearSearch = {}, onToggleLetters = {},
            onOpenRandom = {}, onOpenCollections = {}, onOpenDiscover = {}, onOpenAndroidGames = {},
            onOpenNativePorts = {
                portsOpened++
                bus.library = state(DeckLibraryView.NATIVE_PORTS, "Native Ports", 1)
            },
            onOpenShortcuts = { bus.library = state(DeckLibraryView.PC_STEAM, "PC and Steam", 4) },
        )

    private fun showDeck(portrait: Boolean = false, bind: @Composable () -> Unit = {}) {
        ui.setContent {
            bind()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                // The test models the usable lower display. Host phone bars are in physical pixels.
                val size = if (portrait) Modifier.requiredSize(420.dp, 538.dp)
                    else Modifier.requiredSize(538.dp, 420.dp)
                Box(size.consumeWindowInsets(WindowInsets.safeDrawing)) {
                    ThorDualDeckContent(theme, bus)
                }
            }
        }
    }

    @Test fun pickerAndDetailsSuspendOnlyTheRestingDeckAndRestoreItsLiveActions() {
        val vm = LibraryBrowserViewModel()
        val narrow = mutableStateOf(true)
        val details = mutableStateOf(false)
        var filters = 0
        bus.library = state(DeckLibraryView.OTHER, "Library", 0).copy(onSelectAll = { filters++ })
        showDeck {
            BindLibraryDeckDialogs(bus, vm, vm.state.collectAsState().value, narrow.value) { details.value }
        }
        val all = ui.onNodeWithText("All platforms")
        all.assertIsDisplayed()
        ui.runOnIdle {
            vm.openPicker()
            bus.librarySlot.act { it.onSelectAll() }
            assertEquals(0, filters)
        }
        all.assertDoesNotExist()
        ui.runOnIdle { vm.setPicking(false) }
        all.assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(1, filters)
            details.value = true
            bus.librarySlot.act { it.onSelectAll() }
            assertEquals(1, filters)
            assertEquals(ThorDeckModal.NONE, bus.activeModal)
        }
        all.assertDoesNotExist()
        ui.runOnIdle { details.value = false }
        all.assertIsDisplayed()
        // The wide sidebar renders inline even if a resize retained the picker flag.
        ui.runOnIdle { vm.openPicker() }
        all.assertDoesNotExist()
        ui.runOnIdle { narrow.value = false }
        all.assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(2, filters) }
    }

    @Test fun stoppedLibraryRejectsQueuedTapsAndResumesWithItsCurrentDeck() {
        val vm = LibraryBrowserViewModel()
        bus.library = state(DeckLibraryView.ALL, "Library", 7)
        showDeck {
            BindLibraryDeckDialogs(bus, vm, vm.state.collectAsState().value, narrow = true) { false }
        }
        val ports = ui.onNodeWithText("Native Ports")
        ports.assertIsDisplayed()
        ui.runOnIdle {
            vm.setStarted(false)
            bus.librarySlot.act { it.onOpenNativePorts() }
            assertEquals(0, portsOpened)
        }
        ports.assertDoesNotExist()
        ui.runOnIdle { vm.setStarted(true) }
        ports.assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, portsOpened) }
    }

    @Test fun emptyAndroidDialogProtectsFavoritesUntilDismissed() {
        var allTaps = 0
        bus.library = ThorLibraryDeckState(
            viewName = "Favorites", selectedView = DeckLibraryView.FAVORITES, libraryCount = null, searchWords = "",
            shownCount = 0, totalCount = null, favoritesCount = null, lettersMode = false,
            platforms = emptyList(), highlight = null,
            onSelectAll = { allTaps++ }, onSelectFavorites = {}, onSelectPlatform = {}, onClearSearch = {},
            onToggleLetters = {}, onOpenRandom = null, onOpenCollections = null, onOpenDiscover = null,
            onOpenAndroidGames = { router.androidOpen = true }, onOpenNativePorts = {}, onOpenShortcuts = null,
        )
        showDeck()
        ui.onNodeWithText("Android").performClick()
        ui.onNodeWithText("All platforms").assertDoesNotExist()
        ui.onNodeWithText("Native Ports").assertDoesNotExist()
        ui.runOnIdle {
            bus.librarySlot.act { it.onSelectAll() }
            assertEquals(0, allTaps)
            router.androidOpen = false
        }
        ui.onNodeWithText("All platforms").assertIsNotSelected().performClick()
        ui.runOnIdle { assertEquals(1, allTaps) }
    }

    @Test fun selectingAnInlineShelfKeepsItsOwnCountAndHidesUnavailableJumpControls() {
        bus.library = state(DeckLibraryView.ALL, "All platforms", 7)
        showDeck()
        ui.onNodeWithText("Native Ports").assertIsDisplayed().performClick()
        ui.onNodeWithText("1 game").assertIsDisplayed()
        ui.onNodeWithText("7 games").assertIsNotSelected()
        ui.onNodeWithText("Jump A–Z").assertDoesNotExist()
        ui.onNodeWithText("PC and Steam").assertIsNotSelected().performClick()
        ui.onNodeWithText("4 games").assertIsDisplayed()
        ui.onNodeWithText("Native Ports").assertIsNotSelected()
        ui.onNodeWithText("All platforms").performClick()
        ui.onNodeWithText("Jump A–Z").assertIsDisplayed()
        ui.onNodeWithText("Native Ports").performClick()
        ui.runOnIdle {
            assertEquals(DeckLibraryView.NATIVE_PORTS, bus.library?.selectedView)
            assertEquals(2, portsOpened)
        }
    }

    @Test fun chooserAndScreenTransitionsRejectQueuedActionsBeforeTheDeckRedraws() {
        val blocked = mutableStateOf(false)
        bus.libraryDialog = { blocked.value }
        bus.library = state(DeckLibraryView.ALL, "All platforms", 7)
        showDeck()
        ui.onNodeWithText("Native Ports").assertIsDisplayed()
        ui.runOnIdle {
            blocked.value = true
            bus.librarySlot.act { it.onOpenNativePorts() }
            assertEquals(0, portsOpened)
        }
        ui.onNodeWithText("Native Ports").assertDoesNotExist()
        ui.runOnIdle {
            blocked.value = false
            bus.activePage = Page.SETTINGS
            bus.librarySlot.act { it.onOpenNativePorts() }
            assertEquals(0, portsOpened)
            bus.activePage = Page.LIBRARY
        }
        ui.onNodeWithText("Native Ports").performClick()
        ui.runOnIdle { assertEquals(1, portsOpened) }
    }

    @Test fun selectingRetainsGameContextButRemovesBothLaunchActions() {
        var launches = 0
        val card = ThorDeckHighlight("one", "Game", "System", null, false, {}, { launches++ })
        val page = state(DeckLibraryView.ALL, "All platforms", 7).copy(highlight = card)
        val selecting = card.copy(selecting = true)
        bus.library = page
        showDeck()
        val details = ui.onNodeWithText("Details")
        val play = ui.onNodeWithText("▶ Play")
        details.assertIsDisplayed()
        play.assertIsDisplayed()
        ui.runOnIdle {
            bus.library = page.copy(highlight = selecting)
            bus.actOnHighlight(card) { it.onPlay() }
            bus.actOnHighlight(selecting) { it.onPlay() }
            assertEquals(0, launches)
        }
        ui.onNodeWithText("Game").assertIsDisplayed()
        details.assertDoesNotExist()
        play.assertDoesNotExist()
        ui.runOnIdle { bus.library = page }
        details.assertIsDisplayed()
        play.assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, launches) }
    }

    @Test fun movingHighlightKeepsCommandsIdleAndUsesTheLatestActions() {
        val commands = mutableListOf<LibraryDeckControls?>()
        val taps = mutableListOf<String>()
        val first = ThorDeckHighlight("first", "First", "System", null, false, {}, { taps += "first" })
        val second = first.copy(gameKey = "second", title = "Second", onPlay = { taps += "second" })
        val page = state(DeckLibraryView.OTHER, "Library", 7).copy(searchWords = "a", highlight = first)
        bus.library = page
        showDeck {
            val controls = rememberLibraryDeckControls(bus)
            SideEffect { commands.add(controls) }
        }
        ui.onNodeWithText("First").assertIsDisplayed()
        ui.runOnIdle {
            bus.library = page.copy(highlight = second, onSelectAll = { taps += "fresh" })
            bus.actOnHighlight(first) { it.onPlay() }
        }
        ui.onNodeWithText("First").assertDoesNotExist()
        ui.onNodeWithText("Second").assertIsDisplayed()
        ui.onNodeWithText("▶ Play").performClick()
        ui.onNodeWithText("All platforms").performClick()
        ui.runOnIdle {
            assertEquals(listOf("second", "fresh"), taps)
            assertEquals(1, commands.size)
            bus.library = page.copy(highlight = null, shownCount = 2)
        }
        ui.onNodeWithText("Second").assertDoesNotExist()
        ui.onNodeWithText("▶ Play").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1, commands.size)
            bus.library = page.copy(totalCount = null, shownCount = 2)
        }
        ui.runOnIdle {
            assertEquals(2, commands.size)
            assertEquals(2, commands.last()?.shownCount)
            bus.library = page.copy(totalCount = null, shownCount = 3)
        }
        ui.runOnIdle {
            assertEquals(3, commands.size)
            assertEquals(3, commands.last()?.shownCount)
            bus.library = null
        }
        ui.onNodeWithText("All platforms").assertDoesNotExist()
        ui.runOnIdle { assertNull(commands.last()) }
    }

    @Test fun searchStatusReplacesTheCountUntilAnActualZeroMatchResultArrives() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val loading = resources.getString(R.string.browser_searching)
        val empty = resources.getString(R.string.library_head_empty)
        val unavailable = resources.getString(R.string.play_with_unavailable)
        val zero = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(0L)
        val matches = resources.getQuantityString(R.plurals.deck_matches, 0, zero)
        fun assertOnly(expected: String) {
            for (label in listOf(loading, empty, unavailable, matches)) {
                val node = ui.onNodeWithText(label)
                if (label == expected) node.assertIsDisplayed() else node.assertDoesNotExist()
            }
        }

        // Keep the query, counts and callbacks identical so only the status can invalidate the controls.
        val page = state(DeckLibraryView.OTHER, "Library", 0).copy(searchWords = "Mario")
        val request = QueryOccurrence(LibraryQueryContext("Mario", "nds", reload = 1))
        fun show(query: LibraryQuery) {
            bus.library = page.copy(searchStatus = deckSearchStatus(query))
        }
        show(LibraryQuery.Loading(request))
        showDeck()
        assertOnly(loading)
        ui.runOnIdle { show(LibraryQuery.NoLibrary(request)) }
        assertOnly(empty)
        ui.runOnIdle { show(LibraryQuery.Unavailable(request)) }
        assertOnly(unavailable)
        ui.runOnIdle { show(LibraryQuery.Ready(request, emptyList())) }
        assertOnly(matches)
    }

    @Test fun identicalDisplayTitlesCannotRetargetADelayedPlayPress() {
        val clicks = mutableListOf<String>()
        fun card(id: String, marker: String) =
            ThorDeckHighlight(id, "Game", "System", null, false, {}, { clicks += marker })
        val initial = card("first", "old")
        val page = state(DeckLibraryView.ALL, "All platforms", 7)
        bus.library = page.copy(highlight = initial)
        bus.library = page.copy(highlight = card("first", "fresh"))
        bus.actOnHighlight(initial) { it.onPlay() }
        val second = card("second", "other")
        bus.library = page.copy(highlight = second)
        bus.actOnHighlight(initial) { it.onPlay() }
        bus.actOnHighlight(second) { it.onPlay() }
        assertEquals(listOf("fresh", "other"), clicks)
        assertEquals(2, bus.librarySlot.writeCount)
    }

    @Test fun heldDeckActionsCancelOnRenameOrChangedIdentityButFollowFreshCallbacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val taps = mutableListOf<String>()
        fun page(id: String, title: String, owner: String) = state(DeckLibraryView.ALL, "Library", 7).copy(
            highlight = ThorDeckHighlight(id, title, "System", null, false,
                onOpen = { taps += "details $owner" }, onPlay = { taps += "play $owner" }),
        )
        bus.library = page("one", "First", "old")
        showDeck()
        val details = ui.onNodeWithText(context.getString(R.string.deck_details))
        val play = ui.onNodeWithText(context.getString(R.string.deck_play_short))
        details.assertIsDisplayed().performTouchInput { down(center) }
        ui.runOnIdle { bus.library = page("one", "Renamed", "one") }
        ui.onNodeWithText("Renamed").assertIsDisplayed()
        details.performTouchInput { up() }
        ui.runOnIdle { assertTrue(taps.isEmpty()) }

        play.assertIsDisplayed().performTouchInput { down(center) }
        ui.runOnIdle { bus.library = page("two", "Renamed", "two") }
        ui.waitForIdle()
        play.performTouchInput { up() }
        ui.runOnIdle { assertTrue(taps.isEmpty()) }

        // Moving away and back still retires the original press, even when the release sees the same game.
        details.performTouchInput { down(center) }
        ui.runOnIdle { bus.library = page("one", "First", "one") }
        ui.onNodeWithText("First").assertIsDisplayed()
        ui.runOnIdle { bus.library = page("two", "Renamed", "two") }
        ui.onNodeWithText("Renamed").assertIsDisplayed()
        details.performTouchInput { up() }
        ui.runOnIdle { assertTrue(taps.isEmpty()) }

        play.performTouchInput { down(center) }
        ui.runOnIdle { bus.library = page("two", "Renamed", "fresh") }
        play.performTouchInput { up() }
        details.performTouchInput { down(center); up() }
        ui.runOnIdle { assertEquals(listOf("play fresh", "details fresh"), taps) }
    }

    @Test fun platformReleaseChecksTheCurrentSlotBeforeTheLowerRedraw() {
        val taps = mutableListOf<String?>()
        val ds = ThorDeckPlatform("nds", "DS", 1, false)
        val unknown = ThorDeckPlatform(null, "Unknown", 2, false)
        val page = state(DeckLibraryView.ALL, "Library", 3).copy(
            platforms = listOf(unknown, ds), onSelectPlatform = { taps += it },
        )
        bus.library = page
        bus.selectDisplayedPlatform(0, "nds")
        bus.selectDisplayedPlatform(1, null)
        bus.selectDisplayedPlatform(2, null)
        assertTrue(taps.isEmpty())
        bus.selectDisplayedPlatform(0, null)
        bus.libraryDialog = { true }
        bus.selectDisplayedPlatform(1, "nds")
        bus.libraryDialog = null
        bus.library = page.copy(onSelectPlatform = { taps += "fresh $it" })
        bus.selectDisplayedPlatform(1, "nds")
        assertEquals(listOf(null, "fresh nds"), taps)
    }

    @Test fun heldPlatformChipsInLandscapeRequireTheDisplayedPlatform() = heldPlatformChips(portrait = false)

    @Test fun heldPlatformChipsInPortraitRequireTheDisplayedPlatform() = heldPlatformChips(portrait = true)

    private fun heldPlatformChips(portrait: Boolean) {
        val taps = mutableListOf<String>()
        fun page(words: String, id: String, owner: String, count: Long? = null) =
            state(DeckLibraryView.OTHER, "Library", 3).copy(
                searchWords = words,
                platforms = listOf(ThorDeckPlatform(id, "Test platform", count, false)),
                onSelectPlatform = { taps += "$owner $it" },
            )
        bus.library = page("", "nds", "old")
        showDeck(portrait)
        for (words in listOf("", "Mario")) {
            ui.runOnIdle { bus.library = page(words, "nds", "old") }
            val chip = ui.onNodeWithText("Test platform", substring = true)
            // Even an identical label at the same position must not transfer the gesture to a different ID.
            chip.assertIsDisplayed().performTouchInput { down(center) }
            ui.runOnIdle { bus.library = page(words, "gba", "replacement") }
            ui.waitForIdle()
            chip.performTouchInput { up() }
            ui.runOnIdle { assertTrue(taps.isEmpty()) }
            // The count and callback may change while the player is pressing the same platform.
            chip.performTouchInput { down(center) }
            ui.runOnIdle { bus.library = page(words, "gba", "fresh", 3L) }
            ui.waitForIdle()
            chip.performTouchInput { up() }
            ui.runOnIdle {
                assertEquals(listOf("fresh gba"), taps)
                taps.clear()
            }
        }
    }

    @Test fun replacingCallbacksDoesNotRedrawButChangingTheSelectedShelfDoes() {
        val initial = state(DeckLibraryView.ALL, "Library", 1)
        bus.library = initial
        bus.library = initial.copy(onOpenNativePorts = { portsOpened += 2 })
        bus.librarySlot.act { it.onOpenNativePorts() }
        assertEquals(2, portsOpened)
        assertEquals(1, bus.librarySlot.writeCount)
        bus.library = initial.copy(selectedView = DeckLibraryView.NATIVE_PORTS)
        assertEquals(2, bus.librarySlot.writeCount)
        assertEquals(DeckLibraryView.NATIVE_PORTS, bus.library?.selectedView)
    }

    @Test fun typingReusesPlatformRowsAndPreservesLiveLabelsCountsSelectionAndActions() {
        val anchor = LibraryGridAnchor()
        val platforms = mutableStateListOf(ShelfPlatform("nds", 160))
        val words = mutableStateOf("Mar")
        val label = mutableStateOf("Nintendo DS")
        val known = mutableStateOf(true)
        val view = mutableStateOf(ALL_VIEW)
        var picked = ""
        ui.setContent {
            val query = words.value
            PublishLibraryDeckState(
                deckBus = bus, resources = LocalResources.current, platformsList = platforms,
                platformsKnown = known.value, choiceView = view.value, activeCards = emptyList(),
                focusAnchor = anchor, deckViewName = "", selectedView = DeckLibraryView.OTHER,
                libraryCount = null, deckTotal = null, words = query, favoritesCount = null, lettersMode = false,
                platformViewName = { label.value }, onOpenGame = {}, onPlayGame = {}, onSelectAll = {},
                onSelectFavorites = {}, onSelectPlatform = { picked = "$query $it" }, onClearSearch = {},
                onToggleLetters = {}, onOpenRandom = null, onOpenCollections = null, onOpenDiscover = null,
                onOpenAndroidGames = null, onOpenNativePorts = {}, onOpenShortcuts = null,
            )
        }
        val first = ui.runOnIdle { checkNotNull(bus.library).platforms }
        assertFalse(first.single().selected)
        ui.runOnIdle { anchor.cardFocus("retired", focused = true) }
        ui.runOnIdle {
            assertEquals(1, bus.librarySlot.writeCount)
            assertNull(bus.library?.highlight)
            words.value = "Mario"
        }
        ui.runOnIdle {
            assertSame(first, checkNotNull(bus.library).platforms)
            bus.librarySlot.act { it.onSelectPlatform("nds") }
            assertEquals("Mario nds", picked)
            platforms[0] = ShelfPlatform("nds", 161)
        }
        ui.runOnIdle {
            assertEquals(161L, checkNotNull(bus.library).platforms.single().count)
            view.value = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("nds"))
        }
        ui.runOnIdle {
            assertTrue(checkNotNull(bus.library).platforms.single().selected)
            label.value = "DS"
            known.value = false
        }
        ui.runOnIdle {
            val current = checkNotNull(bus.library).platforms.single()
            assertEquals(ThorDeckPlatform("nds", "DS", null, selected = true), current)
        }
    }

    @Test fun lowerPlatformCountsFollowTheCurrentDisplayLocale() {
        val displayLocale = mutableStateOf(Locale.US)
        bus.library = state(DeckLibraryView.OTHER, "Nintendo DS", 1).copy(
            searchWords = "Mario", platforms = listOf(ThorDeckPlatform("nds", "DS", 1234, true)),
        )
        ui.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(displayLocale.value) }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(538.dp, 420.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    ThorDualDeckContent(theme, bus)
                }
            }
        }
        ui.onNodeWithText("DS (1,234)").assertIsDisplayed()
        ui.runOnIdle { displayLocale.value = Locale.GERMANY }
        ui.onNodeWithText("DS (1.234)").assertIsDisplayed()
        ui.onNodeWithText("DS (1,234)").assertDoesNotExist()
    }
}
