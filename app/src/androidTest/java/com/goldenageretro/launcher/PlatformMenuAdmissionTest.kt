/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.scrape.PlatformMenu
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** INV-19/51/90: an unavailable platform target is never a silently discarded Hide command. */
@RunWith(AndroidJUnit4::class)
class PlatformMenuAdmissionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var fixture: GenreEditorFixture
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val games = mutableStateOf<List<LibraryGamePreview>?>(null)
    private val hides = AtomicInteger()
    private val dismissals = AtomicInteger()

    @Before fun ownOnlyDisposableInputs() {
        // The shared art owner belongs to the app, never to the disposable account/choice context.
        GameArt.shared(InstrumentationRegistry.getInstrumentation().targetContext)
        fixture = GenreEditorFixture()
    }
    @After fun releaseOwnedInputs() {
        ui.activity.setContent { }
        ui.waitForIdle()
        fixture.close()
    }

    private fun show() {
        ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) {
                PlatformMenu(theme, "Cloud Harbor", games.value, {},
                    { hides.incrementAndGet() }, { dismissals.incrementAndGet() }, screenScraperReady = true)
            }
        }
        ui.waitForIdle()
    }

    private fun ready() {
        val game = LibraryGamePreview(UUID.randomUUID(), "gba", "Cloud Harbor",
            LibraryTitleSource.SOURCE_LABEL, false, false, false, 0, 0, 1, true)
        ui.runOnIdle { games.value = listOf(game) }
        ui.waitForIdle()
    }

    @Test fun aLoadingPlatformHasNoHideActionButCancelRemainsAvailable() {
        show()
        ui.onNodeWithText(fixture.context.getString(R.string.batch_hide_platform)).assertHasNoClickAction()
        assertEquals(0, hides.get())
        ui.onNodeWithText(fixture.context.getString(R.string.scrape_cancel)).assertHasClickAction().performClick()
        ui.waitForIdle()
        assertEquals(1, dismissals.get())
        assertEquals(0, hides.get())
    }

    @Test fun theObservedReadyListEnablesExactlyOneExplicitHide() {
        show()
        ready()
        ui.onNodeWithText(fixture.context.getString(R.string.batch_hide_platform))
            .assertHasClickAction().performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(1, hides.get())
        assertEquals(0, dismissals.get())
    }
}
