/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.os.Process
import android.system.Os
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal Main composition only; no content replacement or production rendering hook. */
@RunWith(AndroidJUnit4::class)
class ThemeMain996Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private var originals: Map<String, ByteArray?> = emptyMap()

    @Before fun ownLookOnly996() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("theme996-mode"))
        ui.waitUntil(STARTUP_MS) {
            ui.onAllNodesWithText(context.getString(R.string.library)).fetchSemanticsNodes().isNotEmpty()
        }
        requireFront996()
        originals = listOf("appearance.json", "appearance.json.bak").associateWith { name ->
            File(context.filesDir, name).takeIf { it.exists() }?.readBytes()
        }
        root = File(context.cacheDir, "theme-main996-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned996()
        AppearancePictures.testRoot = File(root, "pictures")
        Appearance.load(File(root, "appearance.json"))
        ui.waitForIdle()
    }

    @After fun restoreLookOwner996() {
        try {
            AppearancePictures.testRoot = null
            Appearance.load(context)
            ui.waitForIdle()
            for ((name, bytes) in originals) {
                val original = File(context.filesDir, name)
                if (bytes == null) assertFalse(original.exists()) else assertArrayEquals(bytes, original.readBytes())
            }
        } finally {
            if (::root.isInitialized) {
                assertOwned996()
                check(root.deleteRecursively())
            }
        }
    }

    @Test fun normalMainRendersPartialLookAndMissingPictureFallback996() {
        val bundled = selectedFrame996("default")
        requireInk996(bundled, BUNDLED_FOCUS)
        requireInk996(tabFrame996(R.string.manual), BUNDLED_TEXT)
        // Real default pixels must fail the custom-color oracle: a stale/default bridge cannot pass it.
        assertThrows(AssertionError::class.java) { requireInk996(bundled, CUSTOM_FOCUS) }
        assertTrue(Appearance.set("color.focus", CUSTOM_VALUE))
        ui.waitForIdle()
        val edited = selectedFrame996("partial")
        requireInk996(edited, CUSTOM_FOCUS)
        requireInk996(tabFrame996(R.string.manual), BUNDLED_TEXT)
        assertTrue("backdrop-bearing top padding varies", edited.pixels.take(edited.width).toSet().size > 1)
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, MISSING_HASH))
        ui.waitForIdle()
        assertSameFrame996(edited, selectedFrame996("unavailable996"))
        Appearance.load(File(root, "appearance.json"))
        ui.waitForIdle()
        assertEquals(CUSTOM_VALUE, Appearance.shown.value.overrides["color.focus"])
        assertEquals(MISSING_HASH, Appearance.shown.value.backdrops[ScreenScope.MAIN])
        assertSameFrame996(edited, selectedFrame996("reload"))
        requireInk996(tabFrame996(R.string.manual), BUNDLED_TEXT)
    }

    private fun selectedFrame996(label: String): Pixels996 {
        requireFront996()
        tab996(R.string.library).assertIsDisplayed().assertIsSelected()
        tab996(R.string.manual).assertIsDisplayed().assertIsNotSelected()
        val image = ui.onRoot().captureToImage()
        File(context.cacheDir, "theme996-$label.png").outputStream().use {
            check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return tabFrame996(R.string.library)
    }

    private fun tab996(id: Int): SemanticsNodeInteraction = ui.onNode(
        hasText(context.getString(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    )

    private fun tabFrame996(id: Int): Pixels996 {
        val image = tab996(id).captureToImage()
        val pixels = image.toPixelMap()
        return Pixels996(image.width, image.height, IntArray(image.width * image.height) { index ->
            pixels[index % image.width, index / image.width].toArgb()
        })
    }

    private fun requireInk996(frame: Pixels996, color: Int) {
        val hex = color.toUInt().toString(16)
        assertTrue("expected opaque ink $hex", frame.pixels.count { it == color } >= MIN_INK)
    }

    private fun assertSameFrame996(before: Pixels996, after: Pixels996) {
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        assertArrayEquals("normal tab/backdrop pixels unchanged", before.pixels, after.pixels)
    }

    private fun assertOwned996() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }

    private fun requireFront996() {
        ui.waitUntil(STARTUP_MS) {
            ui.activity.hasWindowFocus() &&
                ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                ui.activity.window.decorView.display?.displayId == 0
        }
        assertTrue("prerequisite: normal Main window must own focus", ui.activity.hasWindowFocus())
    }

    private data class Pixels996(val width: Int, val height: Int, val pixels: IntArray)

    private companion object {
        const val STARTUP_MS = 20_000L
        const val MIN_INK = 30
        // Independent literals from the committed bundled default.properties; no resolver oracle.
        const val BUNDLED_FOCUS = 0xFF6AF5EB.toInt()
        const val BUNDLED_TEXT = 0xFFEEF4FF.toInt()
        const val CUSTOM_FOCUS = 0xFF42E0FF.toInt()
        const val CUSTOM_VALUE = "#42E0FF"
        val MISSING_HASH = "a".repeat(64)
    }
}
