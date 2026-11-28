/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.saveable.SaverScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryPlatformFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PlatformLibraryCollectionViewTest {

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun restoresLegacy3() {
        val restored = PlatformLibraryView.Saver.restore(listOf("LOCAL_FAVORITES_VISIBLE", "platform", "nes"))
        assertEquals(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, restored?.scope)
        assertEquals("nes", restored?.filter?.platformId)
        assertNull(restored?.collection)
    }

    @Test
    fun restoresSelected5() {
        val uuidString = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val uuid = UUID.fromString(uuidString)
        val restored = PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", uuidString))
        assertEquals(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, restored?.scope)
        assertEquals("snes", restored?.filter?.platformId)
        assertEquals(uuid, restored?.collection?.collectionId)
    }

    @Test
    fun restoresSelected5_canonical() {
        val uuid = UUID(0L, 1L)
        val view = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("gb"), LibraryCollectionSelector(uuid))
        val saved = with(PlatformLibraryView.Saver) { scope.save(view) }
        assertEquals(listOf("collection2", "LIBRARY_VISIBLE", "platform", "gb", "00000000-0000-0000-0000-000000000001"), saved)

        val restored = PlatformLibraryView.Saver.restore(requireNotNull(saved))
        assertEquals(LibraryBrowseScope.LIBRARY_VISIBLE, restored?.scope)
        assertEquals("gb", restored?.filter?.platformId)
        assertEquals(uuid, restored?.collection?.collectionId)
    }

    @Test
    fun unknownVersion() {
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection3", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("legacy", "LOCAL_FAVORITES_VISIBLE", "platform", "snes")))
    }

    @Test
    fun wrongFieldTypes() {
        assertNull(PlatformLibraryView.Saver.restore(listOf(1, 2, 3)))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", 2, "platform", "snes", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", 3, "snes", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", 4, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", 5)))
    }

    @Test
    fun utf8ByteCapAndControlCharacters() {
        val controlInId = "snes\u0000"
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", controlInId, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        val oversizedId = "a".repeat(257)
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", oversizedId, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
        // Multi-byte UTF8 exceeding 256 bytes but <= 256 chars
        val multiByteOversized = "€".repeat(90) // 90 chars * 3 bytes = 270 bytes
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", multiByteOversized, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")))
    }

    @Test
    fun malformedOrWrongArity() {
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("LOCAL_FAVORITES_VISIBLE")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("LOCAL_FAVORITES_VISIBLE", "platform", "snes", "extra")))
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", "extra")))
    }

    @Test
    fun malformedBoundaries() {
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", "not-a-uuid")))
        val upper = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", upper)))
        val wrongLength = "aaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", wrongLength)))
        val withSpaces = " aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee "
        assertNull(PlatformLibraryView.Saver.restore(listOf("collection2", "LOCAL_FAVORITES_VISIBLE", "platform", "snes", withSpaces)))
    }

    @Test
    fun savesLegacy3WhenNoCollection() {
        val view = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("gb"), null)
        val saved = with(PlatformLibraryView.Saver) { scope.save(view) }
        assertEquals(listOf("LIBRARY_VISIBLE", "platform", "gb"), saved)
    }
}
