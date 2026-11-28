/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.scrape.ScrapedGame
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-723 (baseline 1096): ScreenScraper's title, description and publisher are cleaned and bounded as a person's own
 * edits are, so an answer's text of any length or with control characters never reaches the screen as it came.
 */
@RunWith(AndroidJUnit4::class)
class ScrapedText1096Test {
    private fun text(value: String) = JSONArray().put(JSONObject().put("region", "wor").put("langue", "en").put("text", value))

    @Test fun answerTextIsCleanedAndBounded() {
        val game = ScrapedGame.read(JSONObject()
            .put("noms", text("A\u0007 title ".repeat(1_000)))
            .put("synopsis", text("Line\r\n".repeat(5_000)))
            .put("editeur", JSONObject().put("text", "P".repeat(10_000))))
        assertTrue("a bounded title", (game.title?.length ?: 0) in 1..GameEdits.MAX_TITLE)
        assertTrue("no control characters", game.title.orEmpty().none { it.isISOControl() })
        assertTrue("a bounded description", (game.description?.length ?: 0) in 1..GameEdits.MAX_DESCRIPTION)
        assertEquals("a bounded publisher", GameEdits.MAX_TITLE, game.publisher?.length)
    }

    @Test fun blankAnswerTextIsAbsent() {
        val game = ScrapedGame.read(JSONObject().put("noms", text("   ")).put("editeur", JSONObject().put("text", "\u0000")))
        assertNull(game.title)
        assertNull(game.publisher)
    }
}
