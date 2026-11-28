/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * The start-up recovery ladder (RECOVERY-PATTERNS §3, INV-23; IMPLEMENTATION-BASELINE-54): how much a start sheds after
 * consecutive failed starts. No level deletes anything; the last reads nothing at all.
 */
enum class StartupLevel { Normal, NoTheme, NoProjection, LastKnownGood, Minimal }

/** Chooses the start-up level from the count of consecutive failed starts. */
object StartupLadder {
    /** Consecutive failed starts at which the minimal screen is shown. */
    const val MINIMAL_AT: Int = 5

    /**
     * The level for a start that follows [failedStarts] consecutive failed starts, or null when the counter could not be
     * read, which is itself a reason for the minimal screen: the safe reading of an unreadable signal is that something is
     * wrong (LAUNCH-AND-RETURN §3.3 rule 1).
     */
    fun levelFor(failedStarts: Int?): StartupLevel = when {
        failedStarts == null || failedStarts < 0 -> StartupLevel.Minimal
        failedStarts >= MINIMAL_AT -> StartupLevel.Minimal
        failedStarts == 4 -> StartupLevel.LastKnownGood
        failedStarts == 3 -> StartupLevel.NoProjection
        failedStarts == 2 -> StartupLevel.NoTheme
        else -> StartupLevel.Normal
    }
}
