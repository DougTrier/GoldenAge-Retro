/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-794 on a game's page: its system is shown, and Change system opens the list with that system first; nothing is
 * chosen here (no confirmation is pressed). Doug, 2026-11-04: "if a system is selected and they get it wrong they
 * should be able to easily change it when looking at the game".
 */
@RunWith(AndroidJUnit4::class)
class GameSystemChoice1121Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val id = UUID.randomUUID()
    private val game = LibraryGamePreview(id, "dreamcast", "Resident Evil (USA)", LibraryTitleSource.UNKNOWN,
        unavailable = false, favorite = null, hidden = null, favoriteRevision = 0, hiddenRevision = 0,
        identityLinkRevision = 0, editable = false)

    @Test fun theSystemIsShownAndCanBeChangedFromTheGame1121() {
        val file = NeedsReviewService.File(id.toString(), "system1121-doc", "Resident Evil (USA).m3u", "system1121-root")
        ui.setContent { Column { GameSystemChoice(theme, game, fileOf = { file }) } }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(app.getString(R.string.system1121_change))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(app.getString(R.string.system1121_line, "Dreamcast"))).assertExists()
        ui.onNode(hasText(app.getString(R.string.system1121_change))).performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(app.getString(R.string.system1121_detail))).fetchSemanticsNodes().isNotEmpty() }
        // The game's current system is offered first; nothing is applied until Use this system is pressed.
        assertEquals(1, ui.onAllNodes(hasText("Dreamcast")).fetchSemanticsNodes().size)
        ui.onNode(hasText(app.getString(R.string.system1121_use))).assertDoesNotExist()
    }

    @Test fun aGameWithNoFileOffersNoChange1121() {
        ui.setContent { Column { GameSystemChoice(theme, game, fileOf = { null }) } }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(app.getString(R.string.system1121_line, "Dreamcast"))).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(500); ui.waitForIdle()
        ui.onNode(hasText(app.getString(R.string.system1121_change))).assertDoesNotExist()
    }
}
