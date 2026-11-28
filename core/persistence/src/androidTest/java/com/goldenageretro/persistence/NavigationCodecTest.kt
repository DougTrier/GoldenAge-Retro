/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationCodecTest {
    private val game = UUID.fromString("bb822b3e-a39b-4e71-bb32-b9d0b709322c")
    private val platform = UUID.fromString("0a031cb4-6c28-4bea-aac9-b76ed729a41a")
    private val manual = ManualLocation(NavigationToken("appearance.import"), 3, "Español 日本語 中文 🎮",
        ContentAnchor(NavigationToken("pictures.alpha"), 630), ManualFocus.Link, NavigationToken("goto.wallpaper"))
    private val settings = SettingsLocation(SettingsSection.Appearance, field = SettingKey.Wallpaper,
        query = "wallpaper", anchor = ContentAnchor(NavigationToken("appearance.wallpaper"), 210), focus = SettingsFocus.Control)
    private val browse = BrowseLocation(BrowseTab.Discover, platform, "F-Zero", BrowseSort.TitleAscending,
        LibraryAvailability.NotInLibrary, 85, platform, game, GameAnchor(game, 425), BrowseFocus.SelectedDetails,
        AlphabetPosition(AlphabetBucket.F, BrowseSort.CommunityRating))

    private fun state(payload: NavigationPayload): NavigationState = (NavigationCodec.decode(payload.bytes()) as NavigationDecoded.State).value
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected validation refusal") } catch (_: IllegalArgumentException) { }
    }
    private fun replace(bytes: ByteArray, from: String, to: String, occurrence: Int = 0): ByteArray {
        require(from.length == to.length)
        val pattern = from.toByteArray(); val positions = (0..bytes.size - pattern.size).filter { start ->
            pattern.indices.all { bytes[start + it] == pattern[it] }
        }
        return bytes.copyOf().also { to.toByteArray().copyInto(it, positions[occurrence]) }
    }

    @Test fun everyPaneRetainsStableIdentityQueryAnchorsFocusAndHistory() {
        val states = listOf(
            PaneNavigation(manual, listOf(ManualLocation(NavigationToken("welcome"), 1))),
            PaneNavigation(settings, listOf(SettingsLocation(SettingsSection.Home))),
            PaneNavigation(browse, listOf(BrowseLocation(BrowseTab.Library), BrowseLocation(BrowseTab.Favorites))),
        )
        for (original in states) {
            val payload = NavigationCodec.encode(original)
            assertEquals(original, state(payload))
            assertArrayEquals(payload.bytes(), NavigationCodec.encode(state(payload)).bytes())
        }
        val restored = (state(NavigationCodec.encode(states[2])) as PaneNavigation).current as BrowseLocation
        assertEquals(game, restored.selectedGameId); assertEquals(platform, restored.platformId)
        assertEquals(AlphabetBucket.F, restored.alphabet!!.bucket)
        assertEquals(BrowseSort.CommunityRating, restored.alphabet.priorSort)
        assertEquals(BrowseFocus.SelectedDetails, restored.focus)
    }

    @Test fun activePaneMetadataAndPanePayloadsAreIndependent() {
        val left = NavigationCodec.encode(PaneNavigation(manual)).bytes()
        val right = NavigationCodec.encode(PaneNavigation(settings)).bytes()
        for (active in NavigationPane.entries) {
            assertEquals(WorkspaceNavigation(active), state(NavigationCodec.encode(WorkspaceNavigation(active))))
            assertArrayEquals(left, NavigationCodec.encode(PaneNavigation(manual)).bytes())
            assertArrayEquals(right, NavigationCodec.encode(PaneNavigation(settings)).bytes())
        }
        assertNotEquals(NavigationSlot(game, NavigationSurface.Primary, CheckpointKind.Manual),
            NavigationSlot(game, NavigationSurface.Secondary, CheckpointKind.Manual))
        assertNotEquals(NavigationSlot(game, NavigationSurface.Primary, CheckpointKind.Manual),
            NavigationSlot(game, NavigationSurface.Primary, CheckpointKind.Settings))
    }

    @Test fun workspaceWireFormatIsVersionedAndDeterministic() {
        val encoded = NavigationCodec.encode(WorkspaceNavigation(NavigationPane.Manual)).bytes()
        assertEquals("4741524e0000000100000009576f726b7370616365000000064d616e75616c",
            encoded.joinToString("") { "%02x".format(it.toInt() and 255) })
    }

    @Test fun historyHasOnePaneKindAndThirtyTwoEntryBound() {
        val location = ManualLocation(NavigationToken("welcome"), 1)
        assertEquals(32, (state(NavigationCodec.encode(PaneNavigation(location, List(32) { location }))) as PaneNavigation).history.size)
        rejects { PaneNavigation(location, List(33) { location }) }
        rejects { PaneNavigation(location, listOf(settings)) }
        val mutable = mutableListOf<NavigationLocation>(location)
        val original = PaneNavigation(location, mutable)
        repeat(32) { mutable += location }
        rejects { NavigationCodec.encode(original) } // Revalidate mutable caller-owned collections at admission.
        val encoded = NavigationCodec.encode(PaneNavigation(location)).bytes()
        ByteBuffer.wrap(encoded, encoded.size - 4, 4).putInt(Int.MAX_VALUE)
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(encoded))
    }

    @Test fun exactPayloadLimitRejectsOverflowWithoutTruncation() {
        val empty = ManualLocation(NavigationToken("welcome"), 1)
        val base = NavigationCodec.encode(PaneNavigation(empty, List(32) { empty })).size
        var remaining = NavigationCodec.MAX_BYTES - base
        val locations = List(33) {
            val size = minOf(1024, remaining); remaining -= size
            empty.copy(query = "x".repeat(size))
        }
        assertEquals(0, remaining)
        val original = PaneNavigation(locations.first(), locations.drop(1))
        val payload = NavigationCodec.encode(original)
        assertEquals(NavigationCodec.MAX_BYTES, payload.size); assertEquals(original, state(payload))
        val expanded = locations.toMutableList(); val index = expanded.indexOfFirst { it.query.length < 1024 }
        expanded[index] = expanded[index].copy(query = expanded[index].query + "y")
        rejects { NavigationCodec.encode(PaneNavigation(expanded.first(), expanded.drop(1))) }
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(payload.bytes() + 0.toByte()))
    }

    @Test fun textLimitsUseUtf8AndIdentityTokensCannotBePathsOrCommands() {
        assertEquals(1024, ManualLocation(NavigationToken("welcome"), 1, "🎮".repeat(256)).query.toByteArray().size)
        rejects { manual.copy(query = "🎮".repeat(257)) }
        rejects { manual.copy(query = "\uD800") }; rejects { manual.copy(query = "a\u0000b") }
        for (token in listOf("", "../manual", "file:///private", "https://example.test", "a/b", "a\\b", "a..b", "a".repeat(97))) {
            rejects { NavigationToken(token) }
        }
        assertEquals("article.section-2", NavigationToken("article.section-2").value)
        rejects { ContentAnchor(NavigationToken("welcome"), -1) }; rejects { GameAnchor(game, 1001) }
        rejects { manual.copy(contentRevision = 0) }
    }

    @Test fun settingsFieldScopeAndFocusMustMatchItsRegisteredOwner() {
        for ((field, section) in mapOf(SettingKey.ManualFollow to SettingsSection.Manual,
            SettingKey.ReducedMotion to SettingsSection.Accessibility, SettingKey.UiSound to SettingsSection.Accessibility,
            SettingKey.Wallpaper to SettingsSection.Appearance, SettingKey.ManualCover to SettingsSection.Appearance)) {
            val original = PaneNavigation(SettingsLocation(section, field = field, focus = SettingsFocus.Control))
            assertEquals(original, state(NavigationCodec.encode(original)))
        }
        rejects { settings.copy(section = SettingsSection.Security) }
        rejects { settings.copy(scope = NavigationScope.Game(game)) }
        rejects { SettingsLocation(SettingsSection.Appearance, focus = SettingsFocus.Control) }
        for (scope in listOf(NavigationScope.Global, NavigationScope.Game(game), NavigationScope.Platform(platform), NavigationScope.DeviceProfile(game))) {
            val original = PaneNavigation(SettingsLocation(SettingsSection.Emulators, scope))
            assertEquals(original, state(NavigationCodec.encode(original)))
        }
    }

    @Test fun browseFilterAndAlphabetStateCannotEncodeContradictoryNavigation() {
        rejects { browse.copy(minimumRatingTenths = -1) }; rejects { browse.copy(minimumRatingTenths = 101) }
        rejects { browse.copy(sort = BrowseSort.Popularity) }
        rejects { browse.copy(selectedGameId = null) }
        val zero = PaneNavigation(browse.copy(minimumRatingTenths = 0, query = ""))
        val absent = PaneNavigation(browse.copy(minimumRatingTenths = null, query = ""))
        assertNotEquals(state(NavigationCodec.encode(zero)), state(NavigationCodec.encode(absent)))
        for (bucket in AlphabetBucket.entries) {
            val value = PaneNavigation(browse.copy(alphabet = AlphabetPosition(bucket, BrowseSort.PersonalPlaytime)))
            assertEquals(value, state(NavigationCodec.encode(value)))
        }
    }

    @Test fun truncatedTrailingAndOversizedDataNeverDecodes() {
        val encoded = NavigationCodec.encode(PaneNavigation(browse, listOf(BrowseLocation(BrowseTab.Library)))).bytes()
        for (size in encoded.indices) assertEquals("Truncated at $size", NavigationDecoded.Invalid,
            NavigationCodec.decode(encoded.copyOf(size)))
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(encoded + byteArrayOf(1, 2, 3)))
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(ByteArray(NavigationCodec.MAX_BYTES + 1)))
        val length = encoded.copyOf(); ByteBuffer.wrap(length, 8, 4).putInt(Int.MAX_VALUE)
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(length))
        ByteBuffer.wrap(length, 8, 4).putInt(-1)
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(length))
    }

    @Test fun newerVersionIsDistinctWhileUnknownKindsEnumsAndFieldsFailClosed() {
        val bytes = NavigationCodec.encode(WorkspaceNavigation(NavigationPane.Manual)).bytes()
        val newer = bytes.copyOf(); ByteBuffer.wrap(newer, 4, 4).putInt(2)
        assertEquals(NavigationDecoded.UnsupportedVersion(2), NavigationCodec.decode(newer))
        val invalid = bytes.copyOf(); ByteBuffer.wrap(invalid, 4, 4).putInt(0)
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(invalid))
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(replace(bytes, "Workspace", "ShellExec")))
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(replace(bytes, "Manual", "Launch")))
        val setting = NavigationCodec.encode(PaneNavigation(settings)).bytes()
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(replace(setting, "appearance.wallpaper", "appearance.wallpapex")))
        val pane = NavigationCodec.encode(PaneNavigation(manual)).bytes()
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(replace(pane, "Manual", "Browse")))
    }

    @Test fun malformedUtf8UuidAndNonBooleanFlagsAreNotNormalizedIntoValidState() {
        val encoded = NavigationCodec.encode(PaneNavigation(manual.copy(query = "abcd"))).bytes()
        val corrupt = replace(encoded, "abcd", "wxyz")
        val offset = corrupt.indices.first { index -> index + 3 < corrupt.size && corrupt.copyOfRange(index, index + 4).contentEquals("wxyz".toByteArray()) }
        corrupt[offset] = 0xc0.toByte(); corrupt[offset + 1] = 0xaf.toByte()
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(corrupt))
        val gameBytes = NavigationCodec.encode(PaneNavigation(browse)).bytes()
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(replace(gameBytes, game.toString(), game.toString().uppercase())))
        val linkless = NavigationCodec.encode(PaneNavigation(ManualLocation(NavigationToken("welcome"), 1))).bytes()
        linkless[linkless.size - 5] = 2 // Optional focused-link flag immediately precedes history count.
        assertEquals(NavigationDecoded.Invalid, NavigationCodec.decode(linkless))
    }

    @Test fun payloadOwnsItsBytesAndCannotAliasLaterMutableCallerState() {
        val history = mutableListOf<NavigationLocation>(ManualLocation(NavigationToken("welcome"), 1))
        val payload = NavigationCodec.encode(PaneNavigation(manual, history))
        val expected = PaneNavigation(manual, history.toList())
        val exposed = payload.bytes(); exposed.fill(0); history.clear()
        assertEquals(expected, state(payload))
        assertNotEquals(exposed.toList(), payload.bytes().toList())
    }
}
