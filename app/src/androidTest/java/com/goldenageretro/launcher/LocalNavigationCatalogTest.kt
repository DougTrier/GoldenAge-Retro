/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NavigationCatalog
import com.goldenageretro.hardware.NavigationCompletion
import com.goldenageretro.hardware.NavigationHit
import com.goldenageretro.hardware.NavigationIssuance
import com.goldenageretro.hardware.NavigationKind
import com.goldenageretro.hardware.NavigationRequests
import com.goldenageretro.hardware.NavigationResult
import com.goldenageretro.hardware.NavigationRoute
import com.goldenageretro.hardware.NavigationSearch
import com.goldenageretro.launcher.LocalNavigationDestination.ADVANCED_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.APPS_PAGE
import com.goldenageretro.launcher.LocalNavigationDestination.ARRANGE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.ARTWORK_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.BBS_PAGE
import com.goldenageretro.launcher.LocalNavigationDestination.COVER_STYLE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.HISTORY_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.HOME_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.FOLDERS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.IGNORED_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.LIBRARY_PAGE
import com.goldenageretro.launcher.LocalNavigationDestination.MANUAL_PAGE
import com.goldenageretro.launcher.LocalNavigationDestination.REVIEW_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.SETTINGS_PAGE
import com.goldenageretro.launcher.LocalNavigationDestination.VOICE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.APPEARANCE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.BACKUP_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.CUSTOM_SOURCE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.GRAPHICS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.PANELS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.RECORDINGS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.RETRO_ACHIEVEMENTS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.STEAM_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.STORAGE_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.TRANSFER_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.BIOS_TILE
import com.goldenageretro.launcher.LocalNavigationDestination.SHARE_TILE
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** [value] as a [T], or an assertion failure naming what it was: a wrong shape is a red, never a cast error. */
private inline fun <reified T> shaped(value: Any?): T =
    value as? T ?: throw AssertionError("expected ${T::class.simpleName}, got $value")

/** The route [destination] names. */
private fun route(destination: LocalNavigationDestination) = NavigationRoute(destination.kind, destination.key)

/** The aliases each destination ships with, written out here independently of the resource file. */
private val SHIPPED_ALIASES = mapOf(
    BBS_PAGE to listOf("private bbs"),
    LIBRARY_PAGE to listOf("games"),
    APPS_PAGE to listOf("applications"),
    SETTINGS_PAGE to listOf("setting"),
    MANUAL_PAGE to listOf("help", "user guide"),
    FOLDERS_TILE to listOf("folders", "add games"),
    ARRANGE_TILE to listOf("screens", "display settings"),
    VOICE_TILE to listOf("voice", "search"),
    REVIEW_TILE to listOf("review"),
    IGNORED_TILE to listOf("ignored"),
    ARTWORK_TILE to listOf("artwork", "game art", "game artwork"),
    ADVANCED_TILE to listOf("advanced settings"),
    COVER_STYLE_TILE to listOf("cover style", "cover styles", "game covers"),
    HISTORY_TILE to listOf("playtime", "most played", "my most played"),
    HOME_TILE to listOf("home app", "default home", "default launcher"),
    // Appended October 13 and 14 (IMP-04, 26, 14, 09, 08, 11, 24, 16), each tile's shipped words.
    GRAPHICS_TILE to listOf("gpu", "graphics driver", "driver", "renderer"),
    PANELS_TILE to listOf("continue playing", "recently added", "clock", "battery"),
    RETRO_ACHIEVEMENTS_TILE to listOf("RetroAchievements", "Achievements", "RA", "Trophies"),
    STEAM_TILE to listOf("Steam", "PC games", "Steam Link"),
    STORAGE_TILE to listOf("Storage", "Clear cache", "Free space", "Space"),
    CUSTOM_SOURCE_TILE to listOf("Custom art source", "Custom scraper", "Custom provider"),
    APPEARANCE_TILE to listOf("Appearance", "Theming", "Buttons", "Theme", "Colours", "Colors", "Wallpaper", "Background"),
    BACKUP_TILE to listOf("Backup", "Restore", "Export settings", "Move to new device"),
    RECORDINGS_TILE to listOf("Recordings", "Record", "Capture", "Clips"),
    TRANSFER_TILE to listOf("File Transfer", "Transfer", "Copy games", "Wi-Fi transfer", "Bluetooth"),
    // Appended in baseline 1051.
    BIOS_TILE to listOf("BIOS", "BIOS files", "Firmware"),
    // Appended in baseline 1062.
    SHARE_TILE to listOf("Share Goldenage", "Share app", "Install on another device", "Pass it on"),
)

/** What each availability exposes, defined here from the contract rather than from the enum's own rule. */
private fun expectedExposed(library: Boolean, review: Boolean): Set<LocalNavigationDestination> = buildSet {
    addAll(listOf(BBS_PAGE, LIBRARY_PAGE, APPS_PAGE, SETTINGS_PAGE, MANUAL_PAGE, ARRANGE_TILE, ARTWORK_TILE,
        ADVANCED_TILE))
    // Baseline 284: always exposed, like the shipped tile, even while its store is unavailable.
    add(COVER_STYLE_TILE)
    // Baseline 521: always exposed, as its tile is.
    add(HISTORY_TILE)
    // Baseline 524: always exposed, as its tile is (only highlighted when found).
    add(HOME_TILE)
    // October 13 and 14: the ten appended tiles are always exposed, as their tiles are.
    addAll(listOf(GRAPHICS_TILE, PANELS_TILE, RETRO_ACHIEVEMENTS_TILE, STEAM_TILE, STORAGE_TILE, CUSTOM_SOURCE_TILE, APPEARANCE_TILE, BACKUP_TILE, RECORDINGS_TILE, TRANSFER_TILE))
    // Baseline 1051: always exposed, as its tile is.
    add(BIOS_TILE)
    // Baseline 1062: always exposed, as its tile is.
    add(SHARE_TILE)
    if (library) addAll(listOf(FOLDERS_TILE, VOICE_TILE))
    if (library && review) addAll(listOf(REVIEW_TILE, IGNORED_TILE))
}

/** One destination's fixed data as the contract states it, written out independently of the enum. */
private data class Expected(val name: String, val kind: NavigationKind, val key: String, val label: Int,
    val aliases: Int, val needsLibrary: Boolean = false, val needsReview: Boolean = false)

/** The original twelve (baseline 128), in their shipped order: the frozen prefix every later catalog keeps. */
private val ORIGINAL_TWELVE = listOf(
    Expected("BBS_PAGE", NavigationKind.PAGE, "page.bbs", R.string.bbs_tab, R.array.navigation_aliases_bbs),
    Expected("LIBRARY_PAGE", NavigationKind.PAGE, "page.library", R.string.library, R.array.navigation_aliases_library),
    Expected("APPS_PAGE", NavigationKind.PAGE, "page.apps", R.string.apps, R.array.navigation_aliases_apps),
    Expected("SETTINGS_PAGE", NavigationKind.PAGE, "page.settings", R.string.settings,
        R.array.navigation_aliases_settings),
    Expected("MANUAL_PAGE", NavigationKind.PAGE, "page.manual", R.string.manual, R.array.navigation_aliases_manual),
    Expected("FOLDERS_TILE", NavigationKind.SETTING, "setting.folders", R.string.folders_tile,
        R.array.navigation_aliases_folders, needsLibrary = true),
    Expected("ARRANGE_TILE", NavigationKind.SETTING, "setting.arrange", R.string.arrange_title,
        R.array.navigation_aliases_arrange),
    Expected("VOICE_TILE", NavigationKind.SETTING, "setting.voice", R.string.voice_title,
        R.array.navigation_aliases_voice, needsLibrary = true),
    Expected("REVIEW_TILE", NavigationKind.SETTING, "setting.review", R.string.review_title,
        R.array.navigation_aliases_review, needsLibrary = true, needsReview = true),
    Expected("IGNORED_TILE", NavigationKind.SETTING, "setting.ignored", R.string.ignored_open,
        R.array.navigation_aliases_ignored, needsLibrary = true, needsReview = true),
    Expected("ARTWORK_TILE", NavigationKind.SETTING, "setting.artwork", R.string.scraper_title,
        R.array.navigation_aliases_artwork),
    Expected("ADVANCED_TILE", NavigationKind.SETTING, "setting.advanced", R.string.advanced,
        R.array.navigation_aliases_advanced),
)

/** The one destination baseline 284 appends after the original twelve. */
private val APPENDED = listOf(
    Expected("COVER_STYLE_TILE", NavigationKind.SETTING, "setting.cover-style", R.string.cover_style_tile_title_283,
        R.array.navigation_aliases_cover_style_284),
)

/** The destination baseline 521 appends after Game cover style. */
private val APPENDED_521 = listOf(
    Expected("HISTORY_TILE", NavigationKind.SETTING, "setting.history", R.string.history497_tile_title,
        R.array.navigation_aliases_history_521),
)

/** The destination baseline 524 appends after Play history (Doug, 2026-10-11). */
private val APPENDED_524 = listOf(
    Expected("HOME_TILE", NavigationKind.SETTING, "setting.home", R.string.tile_home, R.array.navigation_aliases_home_524),
)

/** The ten destinations appended on October 13 and 14, after Android Home, in shipped order. */
private val APPENDED_OCTOBER = listOf(
    Expected("GRAPHICS_TILE", NavigationKind.SETTING, "setting.graphics", R.string.graphics550_tile, R.array.navigation_aliases_graphics_550),
    Expected("PANELS_TILE", NavigationKind.SETTING, "setting.panels", R.string.panels_title, R.array.navigation_aliases_panels_2607),
    Expected("RETRO_ACHIEVEMENTS_TILE", NavigationKind.SETTING, "setting.retroachievements", R.string.ra_title, R.array.navigation_aliases_ra_2606),
    Expected("STEAM_TILE", NavigationKind.SETTING, "setting.steam", R.string.steam_title, R.array.navigation_aliases_steam_2605),
    Expected("STORAGE_TILE", NavigationKind.SETTING, "setting.storage", R.string.storage_title, R.array.navigation_aliases_storage_1401),
    Expected("CUSTOM_SOURCE_TILE", NavigationKind.SETTING, "setting.custom-source", R.string.custom_title, R.array.navigation_aliases_custom_0904),
    Expected("APPEARANCE_TILE", NavigationKind.SETTING, "setting.appearance", R.string.look_title, R.array.navigation_aliases_look_0802),
    Expected("BACKUP_TILE", NavigationKind.SETTING, "setting.backup", R.string.backup_title, R.array.navigation_aliases_backup_1101),
    Expected("RECORDINGS_TILE", NavigationKind.SETTING, "setting.recordings", R.string.capture_title, R.array.navigation_aliases_capture_2401),
    Expected("TRANSFER_TILE", NavigationKind.SETTING, "setting.transfer", R.string.transfer_title, R.array.navigation_aliases_transfer_1601),
    Expected("BIOS_TILE", NavigationKind.SETTING, "setting.bios", R.string.bios1051_title, R.array.navigation_aliases_bios_1051),
    Expected("SHARE_TILE", NavigationKind.SETTING, "setting.share", R.string.share1062_title, R.array.navigation_aliases_share_1062),
)

/** A fatal test error planted in a resource read; it must escape the build as this very object. */
private class PlantedFault : Error("planted test fault")

/**
 * The actual shipped [real] resources, except that a label in [strings] or an alias array in [arrays] answers with its
 * planted value or fault instead. Test-owned; it never changes the device's resources or any setting.
 */
private class FaultResources : Resources {
    private val real: Resources
    private val strings: Map<Int, () -> String>
    private val arrays: Map<Int, () -> Array<String>>

    // Resources has no other public constructor a subclass can use; it is deprecated for apps that would build their
    // own resources, and is used here only so a test can plant faults in two reads of the real ones.
    @Suppress("DEPRECATION")
    constructor(real: Resources, strings: Map<Int, () -> String> = emptyMap(),
        arrays: Map<Int, () -> Array<String>> = emptyMap()) :
        super(real.assets, real.displayMetrics, real.configuration) {
        this.real = real
        this.strings = strings
        this.arrays = arrays
    }

    override fun getString(id: Int): String = strings[id]?.invoke() ?: real.getString(id)

    override fun getStringArray(id: Int): Array<String> = arrays[id]?.invoke() ?: real.getStringArray(id)
}

/** A read of a resource that is not there. */
private fun missing(): Nothing = throw Resources.NotFoundException("planted missing resource")

// T-case coverage (baseline 649): IA-12, IA-13.
/**
 * The shipped local navigation catalog and its closed destinations (IMP-28.08, baseline 128; baseline 284;
 * INV-130/163/165/204): the five pages and eight Goldenage Settings tiles, the original twelve as a frozen prefix and
 * Game cover style appended, with their shipped labels and aliases, exposed only as the caller's actual availability
 * allows. A route resolves only to the one fixed destination of its exact kind and key; nothing else ever falls back to
 * another, and a destination is data, never an action. Actual shipped resources only.
 */
@RunWith(AndroidJUnit4::class)
class LocalNavigationCatalogTest {
    private val resources: Resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    private fun build(library: Boolean = true, review: Boolean = true): LocalNavigationCatalog =
        shaped<LocalNavigationBuild.Ready>(
            LocalNavigationCatalog.build(resources, LocalNavigationAvailability(library, review))).snapshot

    private fun goTo(catalog: NavigationCatalog, words: String) = NavigationSearch.find(catalog, "go to $words")

    /** [destination] resolved through the shared exact go-to of [words], or null when that finds no single route. */
    private fun reached(snapshot: LocalNavigationCatalog, words: String): LocalNavigationDestination? =
        (goTo(snapshot.catalog, words) as? NavigationResult.GoTo)?.let { snapshot.resolve(it.route) }

    /** One shipped destination: its fixed data, its actual label, the shared exact go-to and the closed resolve. */
    private fun assertShipped(destination: LocalNavigationDestination, kind: NavigationKind, key: String,
        @StringRes label: Int) {
        assertEquals(kind, destination.kind)
        assertEquals(key, destination.key)
        assertEquals(label, destination.label)
        val snapshot = build()
        val text = resources.getString(label)
        val direct = shaped<NavigationResult.GoTo>(goTo(snapshot.catalog, text))
        assertEquals(NavigationRoute(kind, key), direct.route)
        assertSame(destination, snapshot.resolve(direct.route))
        val hits = shaped<NavigationResult.Search>(NavigationSearch.find(snapshot.catalog, text)).hits
        assertEquals(NavigationHit(NavigationRoute(kind, key), text), hits.first())
    }

    /** The original twelve-destination contract (baseline 128), now asserted as the exact, unchanged prefix. */
    @Test fun exactlyTwelveDestinationsFivePagesAndSevenSettingsTiles() {
        val original = LocalNavigationDestination.entries.take(12)
        assertEquals(listOf("page.bbs", "page.library", "page.apps", "page.settings", "page.manual",
            "setting.folders", "setting.arrange", "setting.voice", "setting.review", "setting.ignored",
            "setting.artwork", "setting.advanced"), original.map { it.key })
        assertEquals(5, original.count { it.kind == NavigationKind.PAGE })
        assertEquals(7, original.count { it.kind == NavigationKind.SETTING })
        assertTrue(build().catalog.size >= 12)
    }

    /**
     * Baseline 284: thirteen, five pages and eight settings, Game cover style appended after Advanced; since baseline
     * 521 the exact, unchanged prefix of the fourteen.
     */
    @Test fun exactlyThirteenDestinationsFivePagesAndEightSettingsTiles() {
        val all = LocalNavigationDestination.entries.take(13)
        assertEquals(listOf("page.bbs", "page.library", "page.apps", "page.settings", "page.manual",
            "setting.folders", "setting.arrange", "setting.voice", "setting.review", "setting.ignored",
            "setting.artwork", "setting.advanced", "setting.cover-style"), all.map { it.key })
        assertEquals(5, all.count { it.kind == NavigationKind.PAGE })
        assertEquals(8, all.count { it.kind == NavigationKind.SETTING })
        assertTrue(build().catalog.size >= 13)
        assertEquals(11, ADVANCED_TILE.ordinal)
        assertEquals(12, COVER_STYLE_TILE.ordinal)
        assertSame(COVER_STYLE_TILE, all.last())
    }

    /** Baseline 521 (INV-435): fourteen, five pages and nine settings, Play history appended; since 524 the prefix. */
    @Test fun exactlyFourteenDestinationsFivePagesAndNineSettingsTiles() {
        val all = LocalNavigationDestination.entries.take(14)
        assertEquals(listOf("page.bbs", "page.library", "page.apps", "page.settings", "page.manual",
            "setting.folders", "setting.arrange", "setting.voice", "setting.review", "setting.ignored",
            "setting.artwork", "setting.advanced", "setting.cover-style", "setting.history"), all.map { it.key })
        assertEquals(5, all.count { it.kind == NavigationKind.PAGE })
        assertEquals(9, all.count { it.kind == NavigationKind.SETTING })
        assertTrue(build().catalog.size >= 14)
        assertEquals(13, HISTORY_TILE.ordinal)
        assertSame(HISTORY_TILE, all.last())
    }

    /** Baseline 524 (INV-435, Doug 2026-10-11): fifteen, five pages and ten settings, Android Home appended last. */
    @Test fun exactlyFifteenDestinationsFivePagesAndTenSettingsTiles() {
        val all = LocalNavigationDestination.entries
        assertEquals(listOf("page.bbs", "page.library", "page.apps", "page.settings", "page.manual",
            "setting.folders", "setting.arrange", "setting.voice", "setting.review", "setting.ignored",
            "setting.artwork", "setting.advanced", "setting.cover-style", "setting.history", "setting.home"),
            all.take(15).map { it.key })
        assertEquals(5, all.take(15).count { it.kind == NavigationKind.PAGE })
        assertEquals(10, all.take(15).count { it.kind == NavigationKind.SETTING })
        assertEquals(14, HOME_TILE.ordinal)
    }

    /** October 13 and 14: twenty-five, five pages and twenty settings, then BIOS files (baseline 1051) and Share Goldenage
     *  (baseline 1062) appended; the fifteen stay the frozen prefix. */
    @Test fun exactlyTwentySevenDestinationsFivePagesAndTwentyTwoSettingsTiles() {
        val all = LocalNavigationDestination.entries
        assertEquals(listOf("setting.graphics", "setting.panels", "setting.retroachievements", "setting.steam", "setting.storage", "setting.custom-source", "setting.appearance", "setting.backup", "setting.recordings", "setting.transfer", "setting.bios", "setting.share"), all.drop(15).map { it.key })
        assertEquals(5, all.count { it.kind == NavigationKind.PAGE })
        assertEquals(22, all.count { it.kind == NavigationKind.SETTING })
        assertEquals(27, build().catalog.size)
        assertSame(SHARE_TILE, all.last())
    }

    /** Baseline 524 (INV-435, Doug 2026-10-11): Android Home is reached by its label and by every alias, alone. */
    @Test fun androidHomeIsReachedByItsLabelAndEveryAlias() {
        val snapshot = build()
        assertSame(HOME_TILE, reached(snapshot, resources.getString(R.string.tile_home)))
        for (alias in listOf("home app", "default home", "default launcher")) assertSame(alias, HOME_TILE, reached(snapshot, alias))
    }

    /** Baseline 521 (INV-435): Play history is reached by its label and by every alias, alone. */
    @Test fun playHistoryIsReachedByItsLabelAndEveryAlias() {
        val snapshot = build()
        assertSame(HISTORY_TILE, reached(snapshot, resources.getString(R.string.history497_tile_title)))
        for (alias in listOf("playtime", "most played", "my most played")) assertSame(alias, HISTORY_TILE, reached(snapshot, alias))
    }

    /** Every original position, name, kind, key, label, alias resource and availability rule is unchanged. */
    @Test fun theOriginalTwelveKeepTheirPositionsKindsKeysAndResources() {
        val expected = ORIGINAL_TWELVE + APPENDED + APPENDED_521 + APPENDED_524 + APPENDED_OCTOBER
        val actual = LocalNavigationDestination.entries
        assertEquals(expected.size, actual.size)
        for ((index, want) in expected.withIndex()) {
            val got = actual[index]
            assertEquals(want.name, want.name, got.name)
            assertEquals(want.name, want.kind, got.kind)
            assertEquals(want.name, want.key, got.key)
            assertEquals(want.name, want.label, got.label)
            assertEquals(want.name, want.aliases, got.aliases)
            assertEquals(want.name, want.needsLibrary, got.needsLibrary)
            assertEquals(want.name, want.needsReview, got.needsReview)
        }
    }

    @Test fun keysAreUniqueAndEachRouteResolvesToItsOwnDestination() {
        val all = LocalNavigationDestination.entries
        assertEquals(all.size, all.map { it.key }.toSet().size)
        assertEquals(all.size, all.map { route(it) }.toSet().size)
        val snapshot = build()
        for (destination in all) assertSame(destination, snapshot.resolve(route(destination)))
    }

    @Test fun theBBSPage() = assertShipped(BBS_PAGE, NavigationKind.PAGE, "page.bbs", R.string.bbs_tab)

    @Test fun theLibraryPage() =
        assertShipped(LIBRARY_PAGE, NavigationKind.PAGE, "page.library", R.string.library)

    @Test fun theAppsPage() = assertShipped(APPS_PAGE, NavigationKind.PAGE, "page.apps", R.string.apps)

    @Test fun theSettingsPage() =
        assertShipped(SETTINGS_PAGE, NavigationKind.PAGE, "page.settings", R.string.settings)

    @Test fun theManualPage() = assertShipped(MANUAL_PAGE, NavigationKind.PAGE, "page.manual", R.string.manual)

    @Test fun theGameFoldersTile() =
        assertShipped(FOLDERS_TILE, NavigationKind.SETTING, "setting.folders", R.string.folders_tile)

    @Test fun theArrangeTile() =
        assertShipped(ARRANGE_TILE, NavigationKind.SETTING, "setting.arrange", R.string.arrange_title)

    @Test fun theVoiceSearchTile() =
        assertShipped(VOICE_TILE, NavigationKind.SETTING, "setting.voice", R.string.voice_title)

    @Test fun theNeedsReviewTile() =
        assertShipped(REVIEW_TILE, NavigationKind.SETTING, "setting.review", R.string.review_title)

    @Test fun theIgnoredFilesTile() =
        assertShipped(IGNORED_TILE, NavigationKind.SETTING, "setting.ignored", R.string.ignored_open)

    @Test fun theArtworkTile() =
        assertShipped(ARTWORK_TILE, NavigationKind.SETTING, "setting.artwork", R.string.scraper_title)

    @Test fun theAdvancedTile() =
        assertShipped(ADVANCED_TILE, NavigationKind.SETTING, "setting.advanced", R.string.advanced)

    @Test fun theGameCoverStyleTile() = assertShipped(COVER_STYLE_TILE, NavigationKind.SETTING, "setting.cover-style",
        R.string.cover_style_tile_title_283)

    /** The new tile's actual shipped label and aliases, spelled here independently of the resource files. */
    @Test fun theGameCoverStyleTileShipsItsLabelAndAliases() {
        assertEquals(R.array.navigation_aliases_cover_style_284, COVER_STYLE_TILE.aliases)
        assertEquals("Game cover style", resources.getString(COVER_STYLE_TILE.label))
        assertEquals(listOf("cover style", "cover styles", "game covers"),
            resources.getStringArray(R.array.navigation_aliases_cover_style_284).toList())
        val snapshot = build()
        for (words in listOf("Game cover style", "game cover style", "GAME COVER STYLE", "cover style", "Cover Styles",
            "game covers")) {
            assertEquals(words, NavigationResult.GoTo(route(COVER_STYLE_TILE)), goTo(snapshot.catalog, words))
            assertSame(words, COVER_STYLE_TILE, reached(snapshot, words))
        }
    }

    @Test fun everyShippedAliasReachesExactlyItsOwnDestination() {
        val snapshot = build()
        assertEquals(LocalNavigationDestination.entries.toSet(), SHIPPED_ALIASES.keys)
        for ((destination, aliases) in SHIPPED_ALIASES) {
            assertEquals(destination.name, aliases, resources.getStringArray(destination.aliases).toList())
            for (alias in aliases) {
                assertEquals(alias, NavigationResult.GoTo(route(destination)), goTo(snapshot.catalog, alias))
                assertSame(alias, destination, reached(snapshot, alias))
            }
        }
    }

    @Test fun theSingularSettingGoesToTheSettingsPage() {
        val snapshot = build()
        assertEquals(NavigationResult.GoTo(route(SETTINGS_PAGE)), goTo(snapshot.catalog, "setting"))
        assertSame(SETTINGS_PAGE, reached(snapshot, "Setting"))
    }

    @Test fun gamesGoesToTheLibraryPage() {
        assertSame(LIBRARY_PAGE, reached(build(), "games"))
        assertSame(LIBRARY_PAGE, reached(build(library = false, review = false), "Games"))
    }

    @Test fun artworkAliasesNameOnlyTheArtworkTile() {
        val snapshot = build()
        for (alias in listOf("artwork", "game art", "Game Artwork", "ScreenScraper")) {
            assertEquals(alias, NavigationResult.GoTo(route(ARTWORK_TILE)), goTo(snapshot.catalog, alias))
            assertSame(alias, ARTWORK_TILE, reached(snapshot, alias))
        }
        assertEquals(NavigationKind.SETTING, ARTWORK_TILE.kind)
        assertNull(snapshot.resolve(NavigationRoute(NavigationKind.PAGE, "page.artwork")))
        assertNull(snapshot.resolve(NavigationRoute(NavigationKind.PAGE, "page.scraper")))
    }

    @Test fun screensAndDisplaySettingsGoToTheArrangeTile() {
        val snapshot = build()
        assertSame(ARRANGE_TILE, reached(snapshot, "screens"))
        assertSame(ARRANGE_TILE, reached(snapshot, "display settings"))
        assertSame(ADVANCED_TILE, reached(snapshot, "advanced settings"))
        assertSame(SETTINGS_PAGE, reached(snapshot, "settings"))
    }

    @Test fun foldersAndAddGamesGoToTheGameFoldersTile() {
        val snapshot = build()
        assertSame(FOLDERS_TILE, reached(snapshot, "folders"))
        assertSame(FOLDERS_TILE, reached(snapshot, "Add games"))
        assertSame(LIBRARY_PAGE, reached(snapshot, "games"))
    }

    @Test fun aQueryOrCurrentValueCanaryIsInNoDescriptorAndCannotBePutIn() {
        val canary = "zq-canary-value-128"
        val snapshot = build()
        assertEquals(NavigationResult.Search(emptyList()), NavigationSearch.find(snapshot.catalog, canary))
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, canary))
        val texts = LocalNavigationDestination.entries.flatMap {
            listOf(resources.getString(it.label)) + resources.getStringArray(it.aliases)
        }
        assertTrue(texts.none { it.contains("canary") })
        val inputs = LocalNavigationCatalog.Companion::class.java.declaredMethods.filter { !it.isSynthetic }
            .flatMap { it.parameterTypes.toList() }
        assertFalse("$inputs", inputs.any { it == String::class.java || CharSequence::class.java.isAssignableFrom(it) })
    }

    @Test fun mutatingASeparatelyReadAliasArrayCannotChangeTheFrozenCatalog() {
        val before = build()
        val copy = resources.getStringArray(LIBRARY_PAGE.aliases)
        copy[0] = "zq-mutated"
        val after = build()
        for (snapshot in listOf(before, after)) {
            assertSame(LIBRARY_PAGE, reached(snapshot, "games"))
            assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "zq-mutated"))
        }
        assertEquals(listOf("games"), resources.getStringArray(LIBRARY_PAGE.aliases).toList())
    }

    @Test fun mutatingASeparatelyReadCoverAliasArrayCannotChangeTheFrozenCatalog() {
        val before = build()
        val copy = resources.getStringArray(COVER_STYLE_TILE.aliases)
        copy[0] = "zq-mutated-cover"
        val after = build()
        for (snapshot in listOf(before, after)) {
            assertSame(COVER_STYLE_TILE, reached(snapshot, "cover style"))
            assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "zq-mutated-cover"))
        }
        assertEquals(listOf("cover style", "cover styles", "game covers"),
            resources.getStringArray(COVER_STYLE_TILE.aliases).toList())
    }

    @Test fun aRebuiltEqualCatalogInvalidatesARequestBegunOnTheOldOne() {
        val first = build()
        val second = build()
        assertNotSame(first.catalog, second.catalog)
        val issued = shaped<NavigationIssuance.Issued>(
            NavigationRequests.beginTyped(NavigationRequests.initial(), 1, first.catalog))
        val completion = NavigationRequests.complete(issued.state, issued.ticket, 1, second.catalog, "go to library")
        assertNull(shaped<NavigationCompletion.Ignored>(completion).state.active)
        assertEquals(goTo(first.catalog, "library"), goTo(second.catalog, "library"))
    }

    @Test fun aRequestForCoverStyleBegunOnAnOlderCatalogIsNotDelivered() {
        val first = build()
        val second = build()
        val issued = shaped<NavigationIssuance.Issued>(
            NavigationRequests.beginTyped(NavigationRequests.initial(), 1, first.catalog))
        val completion = NavigationRequests.complete(issued.state, issued.ticket, 1, second.catalog, "go to cover style")
        assertNull(shaped<NavigationCompletion.Ignored>(completion).state.active)
        assertEquals(goTo(first.catalog, "cover style"), goTo(second.catalog, "cover style"))
    }

    @Test fun withoutReviewTheReviewAndIgnoredTilesAreHidden() {
        val snapshot = build(library = true, review = false)
        for (label in listOf(R.string.review_title, R.string.ignored_open)) {
            assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, resources.getString(label)))
            assertEquals(NavigationResult.Search(emptyList()),
                NavigationSearch.find(snapshot.catalog, resources.getString(label)))
        }
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "review"))
        assertSame(FOLDERS_TILE, reached(snapshot, "folders"))
        assertSame(VOICE_TILE, reached(snapshot, "voice"))
    }

    @Test fun hiddenReviewRoutesResolveToNothing() {
        val snapshot = build(library = true, review = false)
        assertNull(snapshot.resolve(route(REVIEW_TILE)))
        assertNull(snapshot.resolve(route(IGNORED_TILE)))
        assertSame(FOLDERS_TILE, snapshot.resolve(route(FOLDERS_TILE)))
    }

    @Test fun withoutTheLibraryTheLibraryTilesAreHidden() {
        val snapshot = build(library = false, review = true)
        for (words in listOf("game folders", "folders", "add games", "voice search", "voice", "needs review",
            "ignored files")) {
            assertEquals(words, NavigationResult.Missing, goTo(snapshot.catalog, words))
        }
        assertSame(ARRANGE_TILE, reached(snapshot, "screens"))
        assertSame(ARTWORK_TILE, reached(snapshot, "artwork"))
        assertSame(ADVANCED_TILE, reached(snapshot, "advanced"))
    }

    @Test fun hiddenLibraryRoutesResolveToNothing() {
        val snapshot = build(library = false, review = true)
        for (hidden in listOf(FOLDERS_TILE, VOICE_TILE, REVIEW_TILE, IGNORED_TILE)) {
            assertNull(hidden.name, snapshot.resolve(route(hidden)))
        }
    }

    @Test fun allFivePagesStayAvailableWithoutTheLibrary() {
        val snapshot = build(library = false, review = false)
        for (page in listOf(BBS_PAGE, LIBRARY_PAGE, APPS_PAGE, SETTINGS_PAGE, MANUAL_PAGE)) {
            assertSame(page.name, page, reached(snapshot, resources.getString(page.label)))
            assertSame(page.name, page, snapshot.resolve(route(page)))
        }
    }

    /** Like the shipped tile, Game cover style is offered under every availability; its page offers Retry. */
    @Test fun theCoverStyleTileStaysAvailableUnderAllFourAvailabilities() {
        assertFalse(COVER_STYLE_TILE.needsLibrary)
        assertFalse(COVER_STYLE_TILE.needsReview)
        for (library in listOf(true, false)) for (review in listOf(true, false)) {
            val snapshot = build(library, review)
            assertSame("$library/$review", COVER_STYLE_TILE, snapshot.resolve(route(COVER_STYLE_TILE)))
            for (words in listOf("game cover style", "cover style", "cover styles", "game covers")) {
                assertSame("$library/$review $words", COVER_STYLE_TILE, reached(snapshot, words))
            }
            assertEquals("$library/$review", listOf(NavigationHit(route(COVER_STYLE_TILE), "Game cover style")),
                shaped<NavigationResult.Search>(NavigationSearch.find(snapshot.catalog, "cover style")).hits)
        }
    }

    @Test fun aTurkishDefaultLocaleLeavesMatchingUnchanged() {
        val original = Locale.getDefault()
        val english = build()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val turkish = build()
            for (words in listOf("IGNORED FILES", "LIBRARY", "ADVANCED SETTINGS", "Display Settings", "I",
                "GAME COVER STYLE", "COVER STYLES", "GAME COVERS")) {
                assertEquals(words, goTo(english.catalog, words), goTo(turkish.catalog, words))
            }
            assertSame(IGNORED_TILE, reached(turkish, "IGNORED FILES"))
            assertSame(LIBRARY_PAGE, reached(turkish, "LIBRARY"))
            assertSame(COVER_STYLE_TILE, reached(turkish, "GAME COVER STYLE"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun aStrongGameTitleKeepsGoToWordsASearch() {
        val snapshot = build()
        val result = NavigationSearch.find(snapshot.catalog, "go to library", strongGameTitle = true)
        assertFalse(result is NavigationResult.GoTo)
        assertEquals(NavigationResult.Search(emptyList()), result)
        assertEquals(NavigationResult.GoTo(route(LIBRARY_PAGE)), goTo(snapshot.catalog, "library"))
        assertFalse(NavigationSearch.find(snapshot.catalog, "go to cover style", strongGameTitle = true)
            is NavigationResult.GoTo)
    }

    /** Bare cover words are only a ranked search; only a whole "go to" with an exact name navigates. */
    @Test fun bareCoverStyleWordsAreASearchAndOnlyAnExactGoToNavigates() {
        val snapshot = build()
        val hit = NavigationHit(route(COVER_STYLE_TILE), "Game cover style")
        for (words in listOf("cover style", "Game cover style", "game covers", "cover styles", "cover")) {
            assertEquals(words, NavigationResult.Search(listOf(hit)), NavigationSearch.find(snapshot.catalog, words))
        }
        assertEquals(NavigationResult.GoTo(route(COVER_STYLE_TILE)),
            NavigationSearch.find(snapshot.catalog, "goto cover style"))
        for (words in listOf("cover", "covers", "style", "game cover", "cover style please", "the cover style",
            "cover-style settings", "box art")) {
            assertEquals(words, NavigationResult.Missing, goTo(snapshot.catalog, words))
            assertNull(words, reached(snapshot, words))
        }
    }

    /** A command-like or quoted query names no action: it is searched literally or refused, and never sets a style. */
    @Test fun commandLikeAndQuotedCoverQueriesNeverActOrSetAStyle() {
        val snapshot = build()
        val hit = NavigationHit(route(COVER_STYLE_TILE), "Game cover style")
        for (words in listOf("set cover style to 3d box", "change cover style to cartridge", "select box3d",
            "use flat covers", "cover style = physical", "go to cover style and set box3d")) {
            val result = NavigationSearch.find(snapshot.catalog, words)
            assertFalse(words, result is NavigationResult.GoTo)
            // A bare command is an empty search; a "go to" one names nothing.
            assertTrue("$words: $result", result == NavigationResult.Search(emptyList()) ||
                result == NavigationResult.Missing)
        }
        assertEquals(NavigationResult.Search(listOf(hit)), NavigationSearch.find(snapshot.catalog, "\"cover style\""))
        assertEquals(NavigationResult.GoTo(route(COVER_STYLE_TILE)), goTo(snapshot.catalog, "\"cover style\""))
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "cover style; drop table user_field"))
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "setting.cover-style?style=box3d"))
        val texts = listOf(resources.getString(COVER_STYLE_TILE.label)) +
            resources.getStringArray(COVER_STYLE_TILE.aliases)
        for (value in listOf("flat", "box3d", "physical", "3d", "cartridge", "disc")) {
            assertTrue(value, texts.none { it.split(' ').contains(value) })
        }
    }

    @Test fun theManualPageWorksAndNoManualTopicsExist() {
        val snapshot = build()
        assertSame(MANUAL_PAGE, reached(snapshot, "manual"))
        assertSame(MANUAL_PAGE, reached(snapshot, "help"))
        assertSame(MANUAL_PAGE, reached(snapshot, "user guide"))
        assertTrue(LocalNavigationDestination.entries.none { it.kind == NavigationKind.MANUAL })
        for (key in listOf("manual.controls", "manual.voice", "manual.manual")) {
            assertNull(key, snapshot.resolve(NavigationRoute(NavigationKind.MANUAL, key)))
        }
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "manual controls"))
    }

    @Test fun anUnknownCanonicalRouteResolvesToNothing() {
        val snapshot = build()
        for (route in listOf(NavigationRoute(NavigationKind.PAGE, "page.weather"),
            NavigationRoute(NavigationKind.SETTING, "setting.volume"),
            NavigationRoute(NavigationKind.SETTING, "setting.android-home"),
            NavigationRoute(NavigationKind.SETTING, "setting.file-transfer"))) {
            assertNull("$route", snapshot.resolve(route))
        }
    }

    /** Only the exact SETTING route names the new tile: no page, manual topic or near spelling of its key. */
    @Test fun anUnknownOrNearCoverStyleRouteResolvesToNothing() {
        val snapshot = build()
        for (route in listOf(NavigationRoute(NavigationKind.PAGE, "page.cover-style"),
            NavigationRoute(NavigationKind.PAGE, "setting.cover-style"),
            NavigationRoute(NavigationKind.MANUAL, "manual.cover_style"),
            NavigationRoute(NavigationKind.MANUAL, "setting.cover-style"),
            NavigationRoute(NavigationKind.SETTING, "setting.cover_style"),
            NavigationRoute(NavigationKind.SETTING, "setting.coverstyle"),
            NavigationRoute(NavigationKind.SETTING, "setting.cover-styles"),
            NavigationRoute(NavigationKind.SETTING, "setting.cover-style "),
            NavigationRoute(NavigationKind.SETTING, "SETTING.COVER-STYLE"),
            NavigationRoute(NavigationKind.SETTING, "setting.cover-style.box3d"),
            NavigationRoute(NavigationKind.SETTING, "appearance.coverStyle"))) {
            assertNull("$route", snapshot.resolve(route))
        }
        assertSame(COVER_STYLE_TILE, snapshot.resolve(NavigationRoute(NavigationKind.SETTING, "setting.cover-style")))
        assertEquals(NavigationResult.Missing, goTo(snapshot.catalog, "page cover style"))
    }

    @Test fun aKnownKeyUnderTheWrongKindResolvesToNothing() {
        val snapshot = build()
        for (destination in LocalNavigationDestination.entries) {
            for (kind in NavigationKind.entries.filter { it != destination.kind }) {
                assertNull("$kind ${destination.key}", snapshot.resolve(NavigationRoute(kind, destination.key)))
            }
        }
    }

    @Test fun aHostileIntentOrURIKeyResolvesToNothing() {
        val snapshot = build()
        val hostile = listOf("intent://settings#Intent;end", "content://com.android.settings/page.library",
            "android.settings.SETTINGS", "page.library?open=1", "page.library ", " page.library", "PAGE.LIBRARY",
            "page.library/", "page.library#", "")
        for (key in hostile) {
            for (kind in NavigationKind.entries) assertNull("$kind $key", snapshot.resolve(NavigationRoute(kind, key)))
        }
    }

    @Test fun destinationsAndSnapshotsCarryNoActionsServicesOrCurrentValues() {
        val allowed = setOf(NavigationKind::class.java, String::class.java, Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType)
        val destinationFields = LocalNavigationDestination::class.java.declaredFields
            .filter { !it.isSynthetic && !it.isEnumConstant && !Modifier.isStatic(it.modifiers) }
        assertEquals(listOf("aliases", "key", "kind", "label", "needsLibrary", "needsReview"),
            destinationFields.map { it.name }.sorted())
        assertTrue("$destinationFields", destinationFields.all { it.type in allowed })
        val snapshotFields = LocalNavigationCatalog::class.java.declaredFields
            .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
        assertEquals(listOf("catalog", "routes"), snapshotFields.map { it.name }.sorted())
        val forbidden = listOf(Function::class.java, Runnable::class.java, android.content.Intent::class.java,
            android.net.Uri::class.java, android.content.Context::class.java, Resources::class.java)
        for (field in destinationFields + snapshotFields) {
            assertTrue("${field.name}", forbidden.none { it.isAssignableFrom(field.type) })
        }
        assertTrue(snapshotFields.none { Modifier.isPublic(it.modifiers) })
    }

    @Test fun theFactoryTakesOnlyResourcesAndAvailability() {
        val factories = LocalNavigationCatalog.Companion::class.java.declaredMethods.filter { !it.isSynthetic }
        assertEquals(listOf("build"), factories.map { it.name })
        assertEquals(listOf(Resources::class.java, LocalNavigationAvailability::class.java),
            factories.single().parameterTypes.toList())
        // The source constructor is private; Kotlin's synthetic default-marker bridge is compiler output, not API.
        val constructors = LocalNavigationCatalog::class.java.declaredConstructors.filter { !it.isSynthetic }
        assertEquals(1, constructors.size)
        assertTrue(Modifier.isPrivate(constructors.single().modifiers))
        assertEquals(listOf(NavigationCatalog::class.java, Map::class.java),
            constructors.single().parameterTypes.toList())
        assertTrue(LocalNavigationCatalog::class.java.declaredConstructors
            .none { !it.isSynthetic && Modifier.isPublic(it.modifiers) })
        assertEquals(listOf(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            LocalNavigationAvailability::class.java.declaredConstructors.single { !it.isSynthetic }
                .parameterTypes.toList())
        val all = LocalNavigationAvailability(libraryAvailable = true, reviewAvailable = true)
        fun built(faulty: Resources) = LocalNavigationCatalog.build(faulty, all)
        val control = shaped<LocalNavigationBuild.Ready>(built(FaultResources(resources))).snapshot
        // Twenty-five since October 14 (fifteen since baseline 524): the original twelve, Game cover style, Play
        // history, Android Home and the ten appended tiles; twenty-six with BIOS files (baseline 1051), twenty-seven with
        // Share Goldenage (baseline 1062).
        assertEquals(27, control.catalog.size)
        assertSame(VOICE_TILE, reached(control, "voice search"))
        val unavailable = LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.RESOURCE_MISSING)
        assertEquals(unavailable, built(FaultResources(resources, strings = mapOf(R.string.voice_title to ::missing))))
        assertEquals(unavailable,
            built(FaultResources(resources, arrays = mapOf(R.array.navigation_aliases_artwork to ::missing))))
        assertEquals(LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.CATALOG_REFUSED),
            built(FaultResources(resources, strings = mapOf(R.string.apps to { "" }))))
        val planted = PlantedFault()
        val fatal: () -> Nothing = { throw planted }
        assertSame(planted, runCatching { built(FaultResources(resources, strings = mapOf(R.string.manual to fatal))) }
            .exceptionOrNull())
        assertSame(planted, runCatching {
            built(FaultResources(resources, arrays = mapOf(R.array.navigation_aliases_library to fatal)))
        }.exceptionOrNull())
    }

    /** A missing or empty new resource refuses the whole catalog, and a fatal error in its read escapes unchanged. */
    @Test fun aMissingOrBrokenCoverStyleResourceRefusesTheWholeCatalog() {
        val all = LocalNavigationAvailability(libraryAvailable = true, reviewAvailable = true)
        fun built(faulty: Resources) = LocalNavigationCatalog.build(faulty, all)
        val unavailable = LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.RESOURCE_MISSING)
        assertEquals(unavailable,
            built(FaultResources(resources, strings = mapOf(R.string.cover_style_tile_title_283 to ::missing))))
        assertEquals(unavailable,
            built(FaultResources(resources, arrays = mapOf(R.array.navigation_aliases_cover_style_284 to ::missing))))
        assertEquals(LocalNavigationBuild.Unavailable(LocalNavigationUnavailable.CATALOG_REFUSED),
            built(FaultResources(resources, strings = mapOf(R.string.cover_style_tile_title_283 to { "" }))))
        val planted = PlantedFault()
        val fatal: () -> Nothing = { throw planted }
        assertSame(planted, runCatching {
            built(FaultResources(resources, strings = mapOf(R.string.cover_style_tile_title_283 to fatal)))
        }.exceptionOrNull())
        assertSame(planted, runCatching {
            built(FaultResources(resources, arrays = mapOf(R.array.navigation_aliases_cover_style_284 to fatal)))
        }.exceptionOrNull())
    }

    @Test fun typedAndHeardRequestsResolveToTheSameDestination() {
        val snapshot = build()
        fun deliver(issuance: NavigationIssuance, text: String): LocalNavigationDestination? {
            val issued = shaped<NavigationIssuance.Issued>(issuance)
            val delivered = shaped<NavigationCompletion.Delivered>(
                NavigationRequests.complete(issued.state, issued.ticket, 1, snapshot.catalog, text))
            return snapshot.resolve(shaped<NavigationResult.GoTo>(delivered.result).route)
        }
        val typed = deliver(NavigationRequests.beginTyped(NavigationRequests.initial(), 1, snapshot.catalog),
            "Go to Game Folders")
        val heard = deliver(NavigationRequests.beginHeard(NavigationRequests.initial(), 1, snapshot.catalog, 1),
            "go to game folders.")
        assertSame(FOLDERS_TILE, typed)
        assertSame(typed, heard)
        val typedCover = deliver(NavigationRequests.beginTyped(NavigationRequests.initial(), 1, snapshot.catalog),
            "Go to Game cover style")
        val heardCover = deliver(NavigationRequests.beginHeard(NavigationRequests.initial(), 1, snapshot.catalog, 1),
            "go to cover style.")
        assertSame(COVER_STYLE_TILE, typedCover)
        assertSame(typedCover, heardCover)
    }

    @Test fun everyDestinationsExposureMatchesAllFourAvailabilities() {
        for (library in listOf(true, false)) for (review in listOf(true, false)) {
            val snapshot = build(library, review)
            val expected = expectedExposed(library, review)
            val resolved = LocalNavigationDestination.entries.filter { snapshot.resolve(route(it)) != null }.toSet()
            val reachable = LocalNavigationDestination.entries
                .filter { reached(snapshot, resources.getString(it.label)) == it }.toSet()
            assertEquals("$library/$review", expected, resolved)
            assertEquals("$library/$review", expected, reachable)
            // Twenty-five since October 14, twenty-six with BIOS files (baseline 1051), twenty-seven with Share Goldenage
            // (baseline 1062): hidden destinations stay in the frozen catalog, unexposed.
            assertEquals(27, snapshot.catalog.size)
        }
    }

    @Test fun repeatedConstructionIsDeterministicAndSharesNothingMutable() {
        val queries = listOf("library", "games", "settings", "artwork", "voice", "review", "weather", "", "cover style")
        fun answers(snapshot: LocalNavigationCatalog) =
            queries.map { goTo(snapshot.catalog, it) to reached(snapshot, it) }
        val full = answers(build(library = true, review = true))
        val bare = answers(build(library = false, review = false))
        assertTrue("the two availabilities differ", full != bare)
        val catalogs = Collections.newSetFromMap(IdentityHashMap<NavigationCatalog, Boolean>())
        repeat(16) { round ->
            val shown = round % 2 == 0
            val snapshot = build(library = shown, review = shown)
            assertEquals("round $round", if (shown) full else bare, answers(snapshot))
            catalogs += snapshot.catalog
        }
        assertEquals(16, catalogs.size)
        assertEquals(listOf("getCatalog", "resolve"), LocalNavigationCatalog::class.java.declaredMethods
            .filter { !it.isSynthetic && Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) }
            .map { it.name }.sorted())
    }

    @Test fun aMissingTargetStaysMissingOrEmptyAndNeverPicksADefault() {
        val snapshot = build()
        // "android home" left this list in baseline 524: Doug, 2026-10-11, "Yes, highlight Android Home like Artwork"; it
        // now reaches its tile, which is only highlighted (androidHomeIsReachedByItsLabelAndEveryAlias). "home" alone stays
        // missing: it is no label or alias.
        // "file transfer" left this list on October 14: it now names the File Transfer tile.
        assertSame(TRANSFER_TILE, reached(snapshot, "file transfer"))
        for (words in listOf("weather", "home", "volume", "printer", "manual controls")) {
            assertEquals(words, NavigationResult.Missing, goTo(snapshot.catalog, words))
        }
        assertEquals(NavigationResult.Missing, NavigationSearch.find(snapshot.catalog, "go to"))
        assertEquals(NavigationResult.Search(emptyList()), NavigationSearch.find(snapshot.catalog, ""))
        assertEquals(NavigationResult.Search(emptyList()), NavigationSearch.find(snapshot.catalog, "weather"))
        assertNull(reached(snapshot, "weather"))
    }
}
