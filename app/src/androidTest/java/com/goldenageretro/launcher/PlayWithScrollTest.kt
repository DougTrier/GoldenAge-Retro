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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Choosing an emulator at the end of a long list must reveal confirmation without another scroll. */
class PlayWithScrollTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After fun detach() { ui.runOnUiThread { ui.activity.setContent { } } }

    @Test fun choosingTheLastEmulatorStartsConfirmationAtTheTop() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val game = LibraryGamePreview(UUID.randomUUID(), "nes", "Scroll QA", LibraryTitleSource.SOURCE_LABEL,
            false, null, null, 0, 0, 1, true)
        val absent = LaunchPreference(null, null, null, 1)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, game.gameId.toString(), "nes",
            UUID.randomUUID(), 1, absent, absent)
        val choices = RouteChoices(snapshot, List(60) {
            RouteOption("scroll.$it", "Scroll emulator $it", false, "a".repeat(64))
        }, RouteChoiceReason.Unchosen)
        val sheet = LibraryPlayWithSheet(game, "nes", PlayWithAuthority(Any(), "", false,
            LocalSearchScope.GAMES, null, 0, null, 0), PlayWithOrigin.DETAILS)
        sheet.begin(LibraryPlayWithState.Ready(choices))
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                LibraryPlayWithDialog(theme, sheet, "Scroll QA", onPick = { _, option ->
                sheet.begin(LibraryPlayWithState.Review(choices, option, LaunchChoiceScope.Game, false))
            }, onConfirm = {}, onScope = { _, _ -> }, onAsk = {}, onRetryRead = {}, onInputLost = {}, onClose = {})
            }
        } }
        ui.onNodeWithText("Scroll emulator 59").performScrollTo().assertIsDisplayed().performClick()
        ui.waitForIdle()
        val confirm = context.getString(R.string.launch264_confirm, "Scroll emulator 59")
        ui.onNodeWithText(confirm).assertIsDisplayed()
        val action = ui.onNodeWithText(confirm).fetchSemanticsNode()
        assertTrue("The whole confirmation action must be visible, not a clipped strip: " +
            "${action.boundsInRoot.height}/${action.size.height}",
            action.boundsInRoot.height >= action.size.height - 1f)
    }
}
