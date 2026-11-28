/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Hostile persisted data cannot acquire executable capability or replace a different provider title. */
class GameProviderLocatorCodecTest {
    private val host = UUID(1, 2)
    private val steam = GameNativeSteamLocator(620, 7)

    @Test fun existingLocalIdentityRoundTrip() = roundTrip(LocalGameLocator(host))

    @Test fun exactAndroidComponentAndProfileRoundTrip() =
        roundTrip(AndroidGameLocator("com.example.game", "com.example.game.Main", 8))

    @Test fun moonlightVerifiedIdRoundTrip() =
        roundTrip(MoonlightGameLocator(host, MoonlightApplication.VerifiedId(7)))

    @Test fun moonlightExactUnicodeNameRoundTrip() =
        roundTrip(MoonlightGameLocator(host, MoonlightApplication.ExactName("Game: 日本 Complete Edition")))

    @Test fun steamTitleAndProfileRoundTrip() = roundTrip(steam)

    @Test fun ownedSteamGameRoundTripAndNeverReadAsGameNative() {
        roundTrip(SteamLibraryLocator(570, 7))
        val bytes = encode(SteamLibraryLocator(570, 7))
        ByteBuffer.wrap(bytes).putInt(4, 5)
        assertEquals("the same fields under type 5 are a GameNative title, so the type is what keeps them apart",
            GameNativeSteamLocator(570, 7), GameProviderLocatorCodec.decode(bytes))
        assertArrayEquals(encode(SteamLibraryLocator(570, 7)), encode(SteamLibraryLocator(570, 7)))
    }

    @Test fun appShortcutAndProfileRoundTrip() {
        roundTrip(AppShortcutLocator("com.limelight", "Game: 日本 | id", 9))
        val bytes = encode(AppShortcutLocator("com.limelight", "game-1", 9))
        ByteBuffer.wrap(bytes).putInt(4, 5)
        assertNull("a shortcut's bytes never read as a Steam title", GameProviderLocatorCodec.decode(bytes))
        bytes.indices.forEach {
            assertNull("truncated shortcut length $it",
                GameProviderLocatorCodec.decode(encode(AppShortcutLocator("com.limelight", "game-1", 9)).copyOf(it)))
        }
    }

    @Test fun deterministicBytes() {
        assertArrayEquals(encode(steam), encode(steam.copy()))
    }

    @Test fun unknownVersionRejected() {
        val bytes = encode(steam)
        ByteBuffer.wrap(bytes).putInt(0, 2)
        assertNull("unknown codec version has no executable route", GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun unknownTypeRejected() {
        val bytes = encode(steam)
        ByteBuffer.wrap(bytes).putInt(4, 99)
        assertNull("unknown stored type cannot be interpreted as Steam", GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun allTruncationsRejected() {
        val bytes = encode(MoonlightGameLocator(host, MoonlightApplication.ExactName("Exact title")))
        bytes.indices.forEach {
            assertNull("truncated locator length $it", GameProviderLocatorCodec.decode(bytes.copyOf(it)))
        }
    }

    @Test fun trailingFieldsRejected() {
        assertNull("trailing fields cannot change versioned semantics",
            GameProviderLocatorCodec.decode(encode(steam) + 0))
    }

    @Test fun oversizedBlobRejected() {
        assertNull(GameProviderLocatorCodec.decode(ByteArray(4097)))
    }

    @Test fun hostileLengthRejectedBeforeAllocation() {
        val bytes = encode(AndroidGameLocator("example", "Main", 0))
        ByteBuffer.wrap(bytes).putInt(8, Int.MAX_VALUE)
        assertNull("hostile text length refuses before allocation", GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun malformedUtf8Rejected() {
        val bytes = encode(AndroidGameLocator("example", "Main", 0))
        bytes[12] = 0xFF.toByte()
        assertNull("malformed UTF8 must not normalize launch identity", GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun invalidSteamIdentityRejected() {
        val bytes = encode(steam)
        ByteBuffer.wrap(bytes).putInt(8, 0)
        assertNull("persisted Steam identity remains positive", GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun invalidProfileRejected() {
        val bytes = encode(steam)
        ByteBuffer.wrap(bytes).putLong(12, -1)
        assertNull(GameProviderLocatorCodec.decode(bytes))
    }

    @Test fun unregisteredLocatorCannotEncode() {
        val locator = object : GameProviderLocator { override val kind = GameProviderKind("future") }
        assertNull("unregistered providers cannot acquire an executable codec",
            GameProviderLocatorCodec.encode(locator))
    }

    @Test fun malformedUtf16CannotChangeExactName() {
        val locator = MoonlightGameLocator(host, MoonlightApplication.ExactName("Game\uD800"))
        assertNull("encoding cannot normalize an exact host app name", GameProviderLocatorCodec.encode(locator))
    }

    @Test fun oversizedKnownShapeCannotAcquireLocator() {
        val name = ByteArray(4100) { 'A'.code.toByte() }
        val bytes = ByteBuffer.allocate(28 + name.size).putInt(1).putInt(4)
            .putLong(host.mostSignificantBits).putLong(host.leastSignificantBits)
            .putInt(name.size).put(name).array()
        assertNull("provider locator admission stays bounded", GameProviderLocatorCodec.decode(bytes))
    }

    private fun encode(locator: GameProviderLocator) = requireNotNull(GameProviderLocatorCodec.encode(locator))

    private fun roundTrip(locator: GameProviderLocator) {
        assertEquals("provider identity/profile must survive persistence", locator,
            GameProviderLocatorCodec.decode(encode(locator)))
    }
}
