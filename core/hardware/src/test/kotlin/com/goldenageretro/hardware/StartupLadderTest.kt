/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Test

/** The start-up ladder (RECOVERY-PATTERNS §3, INV-23): the level after consecutive failed starts. */
class StartupLadderTest {
    @Test
    fun `each run of failed starts sheds one more level, ending at the minimal screen`() {
        val expected = listOf(StartupLevel.Normal, StartupLevel.Normal, StartupLevel.NoTheme, StartupLevel.NoProjection,
            StartupLevel.LastKnownGood, StartupLevel.Minimal, StartupLevel.Minimal)
        assertEquals(expected, (0..6).map { StartupLadder.levelFor(it) })
        assertEquals(StartupLevel.Minimal, StartupLadder.levelFor(1_000_000))
    }

    @Test
    fun `an unreadable or impossible counter means the minimal screen`() {
        assertEquals(StartupLevel.Minimal, StartupLadder.levelFor(null))
        assertEquals(StartupLevel.Minimal, StartupLadder.levelFor(-1))
    }
}
