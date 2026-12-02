/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.update

import org.junit.Assert.*
import org.junit.Test

class UpdateNoticePolicyTest {
    private fun release(code: Long) = ReleaseFeed.Release("v1.33.0.0+$code", ReleaseFeed.Version(1, 33, 0, code, 0),
        ReleaseFeed.Asset("fixture.apk", "https://github.com/fixture/app/releases/download/v1.33.0.0+$code/fixture.apk", 4096),
        "0".repeat(64), null)

    @Test fun launchChecksOnceAndEarlyReturnsDoNotResetTheHourlyDeadline() {
        val p = UpdateNoticePolicy(21)
        assertTrue(p.begin(100, true))
        assertFalse(p.begin(120, true))
        assertFalse(p.begin(1_800_100, true))
        assertEquals(1_800_000L, p.remaining(1_800_100))
        assertTrue(p.begin(3_600_100, true))
    }

    @Test fun anHourReachedDuringGameplayWaitsForTheActualReturn() {
        val p = UpdateNoticePolicy(21)
        assertFalse(p.begin(0, false))
        assertTrue(p.begin(100, true))
        assertFalse(p.begin(3_700_000, false))
        assertTrue(p.begin(3_800_000, true))
        assertFalse(p.begin(3_800_001, true))
    }

    @Test fun aLiveEmulatorProcessDoesNotMatterWhenGoldenAgeIsActive() {
        val p = UpdateNoticePolicy(21)
        p.answer(release(22))
        assertNull(p.visible(false))
        assertEquals(22L, p.visible(true)?.version?.code)
        assertNull(p.visible(false))
        assertEquals(22L, p.visible(true)?.version?.code)
    }

    @Test fun dismissalHidesOnlyThatBuildAndSurvivesLoadingTheSavedPreference() {
        val p = UpdateNoticePolicy(21)
        p.preferences(true, 22)
        p.answer(release(22)); assertNull(p.visible(true))
        p.answer(release(23)); assertEquals(23L, p.visible(true)?.version?.code)
    }

    @Test fun neverNotifyStopsChecksAndPresentationUntilExplicitlyEnabled() {
        val p = UpdateNoticePolicy(21)
        p.preferences(false, 22)
        p.answer(release(23))
        assertFalse(p.begin(0, true)); assertNull(p.visible(true))
        p.preferences(true, 22)
        assertTrue(p.begin(1, true)); assertNotNull(p.visible(true))
    }

    @Test fun sameNameWithANewerBuildIsOfferedButOlderAndEqualBuildsAreNot() {
        val p = UpdateNoticePolicy(21)
        p.answer(release(21)); assertNull(p.visible(true))
        p.answer(release(20)); assertNull(p.visible(true))
        p.answer(release(22)); assertNotNull(p.visible(true))
    }

    @Test fun theNextProcessChecksOnLaunchAndNoWallClockIsUsedForHourlyTiming() {
        val before = UpdateNoticePolicy(21)
        assertTrue(before.begin(5_000, true))
        val restarted = UpdateNoticePolicy(21)
        restarted.preferences(true, 22)
        assertTrue(restarted.begin(0, true))
        assertEquals(UpdateNoticePolicy.HOUR_MS, restarted.nextCheckAt)
    }
}
