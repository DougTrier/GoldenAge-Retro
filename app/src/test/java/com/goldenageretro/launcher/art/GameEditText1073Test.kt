/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.saveLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * IMP-32.04 (baseline 1073): what a hand edit keeps (INV-686), that it is shown above everything found (INV-684), and
 * that the editor's line tells the latest change's own outcome (INV-687).
 */
class GameEditText1073Test {
    @Test fun aTitleIsOneCleanLineWithinItsLimit() {
        assertEquals("Final Fantasy VII", GameEdits.cleanTitle("  Final\nFantasy\t\tVII \r\n"))
        // Bidirectional embedding, override and isolate characters, and other controls, are taken out (Trojan Source).
        assertEquals("Zelda gpj.exe", GameEdits.cleanTitle("Zelda \u202Egpj.exe\u202C"))
        assertEquals("Mario Kart", GameEdits.cleanTitle("Mario\u2066 Kart\u2069\u0007\u0000"))
        assertEquals("ab", GameEdits.cleanTitle("a\u202Eb"))
        assertNull(GameEdits.cleanTitle(" \u202E\n\t "))
        val long = "x".repeat(GameEdits.MAX_TITLE + 50)
        assertEquals(GameEdits.MAX_TITLE, GameEdits.cleanTitle(long)?.length)
        // A character outside the basic plane is never cut in half at the limit.
        val emoji = "x".repeat(GameEdits.MAX_TITLE - 1) + "🎮"
        assertEquals("x".repeat(GameEdits.MAX_TITLE - 1), GameEdits.cleanTitle(emoji))
        // Letters of right-to-left scripts and joiners stay.
        assertEquals("ماريو\u200Dكارت", GameEdits.cleanTitle("ماريو\u200Dكارت"))
    }

    @Test fun aDescriptionKeepsItsLinesAndNothingHidden() {
        assertEquals("One\nTwo\nThree", GameEdits.cleanDescription("One\r\nTwo\rThree\u202D"))
        assertEquals("Tab here", GameEdits.cleanDescription("Tab\there"))
        assertNull(GameEdits.cleanDescription("\n\n  \u2067"))
        assertEquals(GameEdits.MAX_DESCRIPTION, GameEdits.cleanDescription("y".repeat(GameEdits.MAX_DESCRIPTION + 1))?.length)
    }

    @Test fun thePersonsEditsComeBeforeEverythingFound() {
        val found = GameMedia("Scraped name", "Scraped words", "1997", "Square", null)
        val edit = GameMedia("My name", null, null, null, null)
        val shown = GameEdits.overlay(edit, found)
        assertEquals("My name", shown?.title)
        assertEquals("A field the person left alone shows what was found", "Scraped words", shown?.description)
        assertEquals("1997", shown?.year)
        assertEquals("Square", shown?.publisher)
        assertEquals("Scraped name", GameEdits.overlay(null, found)?.title)
        assertEquals("My name", GameEdits.overlay(edit, null)?.title)
        assertNull(GameEdits.overlay(null, null))
    }

    @Test fun theSaveLineIsTheLatestChangesOwnOutcome() {
        assertNull("Nothing changed yet", saveLine(false, null, null))
        assertEquals(R.string.edit1073_saving, saveLine(true, 5, GameEditWrites.State.Saving(5)))
        assertEquals("An older write's success never says the latest is kept", R.string.edit1073_saving,
            saveLine(true, 5, GameEditWrites.State.Saved(4)))
        assertEquals(R.string.edit1073_saved, saveLine(true, 5, GameEditWrites.State.Saved(5)))
        assertEquals(R.string.edit1073_not_saved, saveLine(true, 5, GameEditWrites.State.Failed(5)))
    }
}
