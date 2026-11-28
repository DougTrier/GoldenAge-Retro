/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.PlayMark.ScreenOff
import com.goldenageretro.persistence.PlayMark.ScreenOn
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The one playtime rule (baseline 497; T31, T32, T34): only intervals the launcher observed with the screen on and the
 * device awake are counted, on the uptime clock; known screen-off time is excluded; anything it could not observe
 * (process death, reboot, a late or missing screen broadcast, an end without a return) is uncertain and never counted.
 * Pure: fixed readings only, nothing read or written.
 */
class PlayAccountingTest {
    private val process = "process-a"

    /** A reading [elapsed] ms into boot 7, after [slept] ms of deep sleep since boot, with the wall clock at [wall]. */
    private fun at(elapsed: Long, slept: Long = 0, on: Boolean = true, wall: Long = 1_800_000_000_000 + elapsed,
        boot: Long? = 7, owner: String = process) = PlayPoint(boot, elapsed, elapsed - slept, wall, owner, on)

    private fun credit(start: PlayPoint, end: PlayPoint, vararg marks: Pair<PlayMark, PlayPoint>,
        ending: PlayEnding = PlayEnding.Returned, lost: Boolean = false) =
        PlayAccounting.credit(start, marks.toList(), end, ending, lost)

    private fun measured(active: Long) = PlayCredit(active, 0, PlayQuality.Measured)
    private fun incomplete(active: Long, uncertain: Long?) = PlayCredit(active, uncertain, PlayQuality.Incomplete)

    @Test fun `an observed session with the screen on throughout is measured in full`() {
        assertEquals(measured(600_000), credit(at(10_000), at(610_000)))
    }

    @Test fun `T31 known screen-off time is excluded whether or not the device slept`() {
        // Lid closed for an hour of deep sleep: off at 20 min, on again after the hour, return 10 min later.
        val asleep = credit(at(0), at(5_400_000, slept = 3_600_000),
            ScreenOff to at(1_200_000, on = false), ScreenOn to at(4_800_000, slept = 3_600_000))
        assertEquals(measured(1_800_000), asleep)
        // Charger kept the device awake with a dark screen: same marks, no sleep, the same measured time.
        val awake = credit(at(0), at(5_400_000), ScreenOff to at(1_200_000, on = false), ScreenOn to at(4_800_000))
        assertEquals(measured(1_800_000), awake)
    }

    @Test fun `T31 sleep inside an interval believed on is never counted`() {
        // No screen-off was seen, yet the device slept 30 min: when the screen went dark is unknown.
        assertEquals(incomplete(0, 3_600_000), credit(at(0), at(3_600_000, slept = 1_800_000)))
        // The sleep sits in the last interval; the one before it stays measured.
        assertEquals(incomplete(600_000, 3_000_000), credit(at(0), at(3_600_000, slept = 1_800_000),
            ScreenOff to at(600_000, on = false), ScreenOn to at(600_000, on = true)))
        // Within the reading tolerance it is not sleep.
        assertEquals(measured(599_000), credit(at(0), at(600_000, slept = 1_000)))
    }

    @Test fun `T31 the wall clock never changes the credit`() {
        val plain = credit(at(0), at(900_000), ScreenOff to at(300_000, on = false), ScreenOn to at(400_000))
        val jumped = credit(at(0, wall = 5_000), at(900_000, wall = 2_000), ScreenOff to at(300_000, on = false, wall = 9_999_999_999),
            ScreenOn to at(400_000, wall = 1))
        assertEquals(measured(800_000), plain)
        assertEquals("a manual or daylight-saving clock change does not move playtime", plain, jumped)
    }

    @Test fun `T32 the same observations always give the same credit`() {
        val marks = arrayOf(ScreenOff to at(300_000, on = false), ScreenOn to at(400_000))
        val first = credit(at(0), at(900_000), *marks)
        repeat(3) { assertEquals(first, credit(at(0), at(900_000), *marks)) }
    }

    @Test fun `T34 time after the launcher process died is uncertain, time before it is kept`() {
        // The process that sent the game saw the screen go off; a new process took the return.
        val restarted = credit(at(0), at(3_000_000, owner = "process-b"), ScreenOff to at(1_000_000, on = false))
        assertEquals(incomplete(1_000_000, 2_000_000), restarted)
        // With no mark at all, nothing was observed after the dispatch.
        assertEquals(incomplete(0, 3_000_000), credit(at(0), at(3_000_000, owner = "process-b")))
    }

    @Test fun `T34 a reboot leaves its length unknown and credits only what was seen before it`() {
        val rebooted = credit(at(0), at(60_000, boot = 8), ScreenOff to at(900_000, on = false))
        assertEquals(incomplete(900_000, null), rebooted)
        assertEquals("no boot identity at either end is not comparable", incomplete(0, null),
            credit(at(0, boot = null), at(60_000, boot = null)))
        assertEquals("clocks that went backwards are not comparable", incomplete(0, null),
            credit(at(500_000), at(400_000)))
    }

    @Test fun `T34 an end without an observed return or with lost marks credits nothing after the last mark`() {
        val marks = arrayOf(ScreenOff to at(1_000_000, on = false), ScreenOn to at(2_000_000))
        assertEquals(measured(1_000_000 + 1_000_000), credit(at(0), at(3_000_000), *marks))
        assertEquals(incomplete(1_000_000, 1_000_000), credit(at(0), at(3_000_000), *marks, ending = PlayEnding.Unobserved))
        assertEquals(incomplete(1_000_000, 1_000_000), credit(at(0), at(3_000_000), *marks, lost = true))
    }

    @Test fun `T34 a late or missing screen broadcast makes its interval uncertain`() {
        // A screen-off delivered after the screen was back on: when it went dark is unknown.
        assertEquals(incomplete(1_000_000, 2_000_000), credit(at(0), at(3_000_000), ScreenOff to at(2_000_000, on = true)))
        // Two screen-ons in a row: a screen-off was missed between them.
        assertEquals(incomplete(1_500_000, 500_000), credit(at(0), at(3_000_000), ScreenOff to at(1_000_000, on = false),
            ScreenOn to at(2_000_000), ScreenOn to at(2_500_000)))
        // A screen-on while the session believed the screen on: the off before it was missed.
        assertEquals(incomplete(2_000_000, 1_000_000), credit(at(0), at(3_000_000), ScreenOn to at(1_000_000)))
        // Off, then the return with no screen-on seen: when the screen came back is unknown.
        assertEquals(incomplete(1_000_000, 2_000_000), credit(at(0), at(3_000_000), ScreenOff to at(1_000_000, on = false)))
        // A screen-on delivered after the screen went dark again hides an unknown on period.
        assertEquals(incomplete(1_000_000, 1_000_000), credit(at(0), at(3_000_000),
            ScreenOff to at(1_000_000, on = false), ScreenOn to at(2_000_000, on = false), ScreenOn to at(3_000_000)))
        // A return read with the screen off is not a clean end.
        assertEquals(incomplete(0, 3_000_000), credit(at(0), at(3_000_000, on = false)))
    }
}
