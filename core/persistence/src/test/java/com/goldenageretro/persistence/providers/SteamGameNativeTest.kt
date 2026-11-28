/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Public installed-game markers and explicit title requests; no fake gameplay or entire-account qualification. */
class SteamGameNativeTest {
    @Test fun exactInstalledMarker() {
        assertEquals(SteamMarker(620, "Portal 2"), parse("Portal 2.steam", "620"))
    }

    @Test fun positiveIntBoundary() {
        assertEquals(Int.MAX_VALUE, parse("Boundary.steam", "2147483647")?.appId)
    }

    @Test fun zeroNegativeOverflowRejected() {
        listOf("0", "-1", "2147483648").forEach { assertNull("invalid App ID $it", parse("Game.steam", it)) }
    }

    @Test fun nonCanonicalDigitsRejected() {
        listOf("0620", "+620", "６２０", "٦٢٠").forEach { assertNull(parse("Game.steam", it)) }
    }

    @Test fun whitespaceAndBomRejected() {
        listOf("620\n", " 620", "620 ", "\uFEFF620").forEach { assertNull(parse("Game.steam", it)) }
    }

    @Test fun executablePayloadRejected() {
        listOf("steam://run/620", "intent:620", "620;cmd", "https://bad").forEach {
            assertNull("export data cannot supply an executable request", parse("Game.steam", it))
        }
    }

    @Test fun emptyOversizePayloadRejected() {
        assertNull(parse("Game.steam", ""))
        assertNull(parse("Game.steam", "1".repeat(17)))
    }

    @Test fun foreignStoreExtensionRejected() {
        assertNull("pcgame is not a Steam export", parse("Portal 2.pcgame", "620"))
        assertNull(parse("Portal 2.epic", "620"))
        assertNull(parse("Portal 2.STEAM", "620"))
    }

    @Test fun filenameCannotSupplyPath() {
        listOf("../Game.steam", "folder/Game.steam", "folder\\Game.steam", "bad\u0000.steam").forEach {
            assertNull("only a public export basename is accepted", parse(it, "620"))
        }
    }

    @Test fun emptyOrOversizeFilenameRejected() {
        assertNull(parse(".steam", "620"))
        assertNull(parse("  .steam", "620"))
        assertNull(parse("a".repeat(513) + ".steam", "620"))
    }

    @Test fun renamedMarkerRetainsAppIdentity() {
        assertEquals(parse("Original.steam", "620")?.appId, parse("Renamed.steam", "620")?.appId)
    }

    @Test fun duplicateLabelsDeduplicateByAppId() {
        val first = SteamMarker(620, "Portal 2")
        val renamed = SteamMarker(620, "Alternate")
        val sameTitleOtherGame = SteamMarker(730, "Portal 2")
        val batch = SteamGameNativeExports.batch(listOf(first, renamed, first, sameTitleOtherGame))
        assertEquals("duplicate exports cannot multiply targets", listOf(620, 730), batch.observed.map { it.appId })
        assertEquals("Alternate", batch.observed.first().observedTitle)
        assertEquals(batch, SteamGameNativeExports.batch(listOf(sameTitleOtherGame, first, renamed)))
    }

    @Test fun oversizedBatchRejected() {
        assertThrows("export batches remain bounded", IllegalArgumentException::class.java) {
            SteamGameNativeExports.batch(List(257) { SteamMarker(it + 1, "Game") })
        }
    }

    @Test fun emptyBatchDoesNotEstablishUninstall() {
        assertFalse("a resync gap cannot establish uninstall",
            SteamGameNativeExports.batch(emptyList()).absenceAuthoritative)
    }

    @Test fun exactTitleRouteAndProfile() {
        val request = SteamGameNativeLaunch.describe(candidate()) ?: error("qualified Steam route was refused")
        assertEquals("app.gamenative", request.packageName)
        assertEquals("app.gamenative.MainActivity", request.activityName)
        assertEquals("app.gamenative.LAUNCH_GAME", request.action)
        assertEquals(7L, request.userSerial)
        assertEquals(mapOf("app_id" to 620), request.integerExtras)
        assertEquals("the exact Steam source is mandatory", mapOf("game_source" to "STEAM"), request.stringExtras)
    }

    @Test fun unavailableTargetsRefused() {
        ProviderAvailability.entries.filter { it != ProviderAvailability.Ready }.forEach {
            assertNull("unavailable routes never receive a request", SteamGameNativeLaunch.describe(candidate(it)))
        }
    }

    @Test fun unsupportedTargetRefused() {
        assertNull(SteamGameNativeLaunch.describe(candidate().copy(supported = false)))
    }

    @Test fun unqualifiedTargetRefused() {
        assertNull("imports do not qualify a title route",
            SteamGameNativeLaunch.describe(candidate().copy(qualified = false)))
    }

    @Test fun foreignProviderRefused() {
        val target = GameProviderTarget(UUID.randomUUID(), UUID.randomUUID(),
            GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "Android"), "620",
            AndroidGameLocator("app.gamenative", "app.gamenative.MainActivity", 7))
        assertNull("an Android app is not a Steam title", SteamGameNativeLaunch.describe(
            ProviderCandidate(target, ProviderAvailability.Ready, supported = true, qualified = true)))
    }

    @Test fun invalidProfileAndIdRefused() {
        assertThrows(IllegalArgumentException::class.java) { GameNativeSteamLocator(0, 7) }
        assertThrows(IllegalArgumentException::class.java) { GameNativeSteamLocator(620, -1) }
    }

    @Test fun storedItemMustAgreeWithTypedRoute() {
        val original = candidate()
        val mismatched = original.copy(target = original.target.copy(itemId = "730"))
        assertNull("stored Steam identity must match the launch locator", SteamGameNativeLaunch.describe(mismatched))
    }

    private fun parse(name: String, content: String) = SteamGameNativeExports.parse(name, content.toByteArray())

    private fun candidate(availability: ProviderAvailability = ProviderAvailability.Ready): ProviderCandidate {
        val locator = GameNativeSteamLocator(620, 7)
        val instance = GameProviderInstance(UUID.randomUUID(), locator.kind, "Steam via GameNative")
        val target = GameProviderTarget(UUID.randomUUID(), UUID.randomUUID(), instance, "620", locator)
        return ProviderCandidate(target, availability, supported = true, qualified = true)
    }
}
