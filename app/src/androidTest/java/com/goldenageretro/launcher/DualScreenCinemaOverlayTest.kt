/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumentation regression tests for [ThorUpperCinemaOverlay] non-clipping layout (with real tall artwork and video
 * on the upper display), touch-scrim isolation over underlying content, and working button input (including Sound) on
 * [GameDetailsCinemaDialog].
 */
@RunWith(AndroidJUnit4::class)
class DualScreenCinemaOverlayTest {

    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()

    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @After
    fun detach() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
    }

    private fun writeTallTestPng(): File {
        val file = File(ui.activity.cacheDir, "cinema-tall-test.png")
        val bitmap = Bitmap.createBitmap(600, 1200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.rgb(24, 92, 168))
        try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    @Test
    fun upperCinemaStageSitsStrictlyBetweenHeaderAndBottomAssetBarForImageAndVideo() {
        val art = GameArt(ui.activity)
        val bus = ThorDeckBus()
        val pngFile = writeTallTestPng()
        try {
            val tabs = listOf(
                MediaKind.BOX to "Box",
                MediaKind.SCREENSHOT to "Screenshot",
                MediaKind.VIDEO to "Video",
            )
            var selectedKind: MediaKind? = null
            var soundToggled = 0
            var underlyingClicks = 0
            bus.cinemaMedia = ThorCinemaMedia(
                title = "Chrono Trigger",
                kind = MediaKind.BOX,
                kindLabel = "Box",
                uri = Uri.fromFile(pngFile),
                tabs = tabs,
                art = art,
                gameFileName = "Chrono Trigger.sfc",
                pictureRevision = 1,
                onSelectKind = { selectedKind = it },
                onStep = {},
                onClose = {},
            )

            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    Box(Modifier.fillMaxSize()) {
                        Action("Underlying Action", theme, Modifier.align(Alignment.Center)) {
                            underlyingClicks++
                        }
                        ThorUpperCinemaOverlay(theme = theme, bus = bus)
                    }
                }
            }
            ui.waitForIdle()

            val headerBounds = ui.onNodeWithTag("thor-upper-cinema-header").getUnclippedBoundsInRoot()
            val stageBounds = ui.onNodeWithTag("thor-upper-cinema-stage").getUnclippedBoundsInRoot()
            val barBounds = ui.onNodeWithTag("thor-upper-cinema-bar").getUnclippedBoundsInRoot()

            assertTrue(
                "Expected stage top (${stageBounds.top}) >= header bottom (${headerBounds.bottom})",
                stageBounds.top >= headerBounds.bottom,
            )
            assertTrue(
                "Expected stage bottom (${stageBounds.bottom}) <= asset bar top (${barBounds.top})",
                stageBounds.bottom <= barBounds.top,
            )
            assertTrue(
                "Expected non-empty stage height (${stageBounds.bottom - stageBounds.top})",
                stageBounds.bottom > stageBounds.top,
            )

            // Actively tap the exact center of the stage over the centered underlying button; scrim must block it.
            val underlyingBounds = ui.onNodeWithText("Underlying Action").getUnclippedBoundsInRoot()
            val stageCenterX = (stageBounds.left + stageBounds.right) / 2f
            val stageCenterY = (stageBounds.top + stageBounds.bottom) / 2f
            assertTrue(
                "Expected stage center ($stageCenterX,$stageCenterY) to overlap Underlying Action ($underlyingBounds)",
                stageCenterX in underlyingBounds.left..underlyingBounds.right &&
                    stageCenterY in underlyingBounds.top..underlyingBounds.bottom,
            )
            ui.onNodeWithTag("thor-upper-cinema-stage").performTouchInput { click(center) }
            ui.runOnIdle { assertEquals(0, underlyingClicks) }

            ui.onNodeWithText("Video").performClick()
            ui.runOnIdle { assertEquals(MediaKind.VIDEO, selectedKind) }

            // Transition bus directly to MediaKind.VIDEO and verify upper stage mounts cleanly without clipping.
            ui.runOnIdle {
                bus.cinemaMedia = ThorCinemaMedia(
                    title = "Chrono Trigger",
                    kind = MediaKind.VIDEO,
                    kindLabel = "Video",
                    uri = Uri.parse("file:///nonexistent/preview.mp4"),
                    tabs = tabs,
                    art = art,
                    gameFileName = "Chrono Trigger.sfc",
                    pictureRevision = 1,
                    soundOn = true,
                    onToggleSound = { soundToggled++ },
                    onSelectKind = { selectedKind = it },
                    onStep = {},
                    onClose = {},
                )
            }
            ui.waitForIdle()

            val videoHeader = ui.onNodeWithTag("thor-upper-cinema-header").getUnclippedBoundsInRoot()
            val videoStage = ui.onNodeWithTag("thor-upper-cinema-stage").getUnclippedBoundsInRoot()
            val videoBar = ui.onNodeWithTag("thor-upper-cinema-bar").getUnclippedBoundsInRoot()
            assertTrue(videoStage.top >= videoHeader.bottom)
            assertTrue(videoStage.bottom <= videoBar.top)

            ui.onNodeWithText(ui.activity.getString(R.string.video_sound_on)).performClick()
            ui.runOnIdle {
                assertEquals(1, soundToggled)
                assertEquals(0, underlyingClicks)
            }
        } finally {
            pngFile.delete()
        }
    }

    @Test
    fun lowerCinemaDialogButtonsAndSoundToggleAllRespondToClicks() {
        val tabs = listOf(MediaKind.BOX, MediaKind.SCREENSHOT, MediaKind.VIDEO)
        val tabLabels = listOf(
            MediaKind.BOX to "Box",
            MediaKind.SCREENSHOT to "Screenshot",
            MediaKind.VIDEO to "Video",
        )
        val selected = mutableListOf<MediaKind>()
        val steps = mutableListOf<Int>()
        var soundToggles = 0
        var closed = 0
        val occurrence = Any()

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                GameDetailsCinemaDialog(
                    theme = theme,
                    title = "Chrono Trigger",
                    expandedKindLabel = "Video",
                    selected = MediaKind.VIDEO,
                    tabs = tabs,
                    cinemaTabLabels = tabLabels,
                    viewOccurrence = occurrence,
                    soundOn = true,
                    onToggleSound = { soundToggles++ },
                    onSelectKind = { selected += it },
                    onStepKind = { _, delta -> steps += delta },
                    onClose = { closed++ },
                )
            }
        }
        val closeLabel = ui.activity.getString(R.string.view_close)
        // Compose can publish the dialog's nodes before Android gives this window input.
        // Wait for the real host of the first control. Production must still reject unfocused input.
        ui.waitUntil(5_000) {
            val tab = ui.onAllNodes(hasText("Box")).fetchSemanticsNodes().singleOrNull()
            val host = (tab?.root as? ViewRootForTest)?.view
            host != null && ui.runOnIdle { host.isAttachedToWindow && host.hasWindowFocus() }
        }

        ui.onNodeWithText("Box").performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.cinema_prev_short)).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.cinema_next_short)).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.video_sound_on)).performClick()
        ui.onNodeWithText(closeLabel).performClick()
        ui.runOnIdle {
            assertEquals(listOf(MediaKind.BOX), selected)
            assertEquals(listOf(-1, 1), steps)
            assertEquals(1, soundToggles)
            assertEquals(1, closed)
        }
    }

    @Test
    fun ownedPressHonorsCrossDisplayInFrontPredicateEvenWithoutLocalWindowFocus() {
        val occurrence = Any()
        var fired = 0
        var companionInFront = true
        val press = OwnedPress(occurrence).apply {
            action = { if (it === occurrence) fired++ }
            inFront = { companionInFront }
        }
        // host is null (no local window focus), yet cross-display lease reports inFront == true.
        press.act()
        assertEquals(1, fired)
        companionInFront = false
        press.act()
        assertEquals(1, fired)
    }
}
