/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Unit tests for the consistent haptic feedback policy, rate limits, hardware gating, and pattern scaling. */
class HapticFeedbackEngineTest {
    private val handheldCaps = HapticCapabilities(hasDeviceMotor = true, isTelevision = false, rumbleControllers = 0)
    private val tvNoMotorCaps = HapticCapabilities(hasDeviceMotor = false, isTelevision = true, rumbleControllers = 0)
    private val tvWithControllerCaps = HapticCapabilities(hasDeviceMotor = false, isTelevision = true, rumbleControllers = 1)
    private val externalPadCaps = HapticCapabilities(hasDeviceMotor = false, isTelevision = false, rumbleControllers = 1)

    @Before
    fun setUp() {
        HapticFeedbackEngine.resetForTest()
    }

    @After
    fun tearDown() {
        HapticFeedbackEngine.resetForTest()
    }

    @Test
    fun intensityCyclesCleanlyAndParsesStorage() {
        assertEquals(HapticIntensity.LIGHT, HapticIntensity.OFF.next())
        assertEquals(HapticIntensity.MEDIUM, HapticIntensity.LIGHT.next())
        assertEquals(HapticIntensity.STRONG, HapticIntensity.MEDIUM.next())
        assertEquals(HapticIntensity.OFF, HapticIntensity.STRONG.next())
        assertEquals(HapticIntensity.MEDIUM, HapticIntensity.fromStorage(null))
        assertEquals(HapticIntensity.MEDIUM, HapticIntensity.fromStorage("unknown"))
        HapticIntensity.entries.forEach { level ->
            assertEquals(level, HapticIntensity.fromStorage(level.storageKey))
        }
    }

    @Test
    fun uiHapticsAndArcadeRumbleAreIndependent() {
        // UI OFF still allows Arcade Rumble when ON
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.BUTTON_CLICK, HapticIntensity.OFF, arcadeRumble = true, handheldCaps, nowMs = 100L,
            ),
        )
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.SLOT_REEL_STOP, HapticIntensity.OFF, arcadeRumble = true, handheldCaps, nowMs = 100L,
            ),
        )

        // Arcade Rumble OFF still allows UI Haptics when ON
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.BUTTON_CLICK, HapticIntensity.MEDIUM, arcadeRumble = false, handheldCaps, nowMs = 100L,
            ),
        )
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.SLOT_JACKPOT, HapticIntensity.STRONG, arcadeRumble = false, handheldCaps, nowMs = 100L,
            ),
        )
    }

    @Test
    fun tvAndMotorlessHardwareFallBackGracefully() {
        assertFalse(tvNoMotorCaps.canPulse)
        assertFalse(tvWithControllerCaps.canPulse)
        assertTrue(handheldCaps.canPulse)
        assertFalse(externalPadCaps.canPulse)
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.LAUNCH_GAME, HapticIntensity.STRONG, arcadeRumble = true, tvNoMotorCaps, nowMs = 200L,
            ),
        )
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.BUTTON_CLICK, HapticIntensity.MEDIUM, arcadeRumble = true, externalPadCaps, nowMs = 200L,
            ),
        )
        // First cue at boot uptime 0ms is never dropped by throttle initialization.
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.DPAD_NAV, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 0L,
            ),
        )
    }

    @Test
    fun rapidDpadAndSlotTicksAreRateLimitedToPreventMotorFlood() {
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.DPAD_NAV, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 1_000L,
            ),
        )
        // 10 ms later -> throttled
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.DPAD_NAV, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 1_010L,
            ),
        )
        // 40 ms later -> admitted again
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.DPAD_NAV, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 1_040L,
            ),
        )

        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.SLOT_SPIN_TICK, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 2_000L,
            ),
        )
        assertFalse(
            HapticFeedbackEngine.shouldFire(
                HapticCue.SLOT_SPIN_TICK, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 2_030L,
            ),
        )
        assertTrue(
            HapticFeedbackEngine.shouldFire(
                HapticCue.SLOT_SPIN_TICK, HapticIntensity.MEDIUM, arcadeRumble = true, handheldCaps, nowMs = 2_080L,
            ),
        )
    }

    @Test
    fun allTenCuesProduceExpectedPulseCounts() {
        assertEquals(0, HapticFeedbackEngine.patternFor(HapticCue.BUTTON_CLICK, HapticIntensity.OFF).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.DPAD_NAV, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.BUTTON_CLICK, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.PLATFORM_SWITCH, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.LAUNCH_GAME, HapticIntensity.STRONG).size)
        assertEquals(2, HapticFeedbackEngine.patternFor(HapticCue.FAVORITE_ADD, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.BACK_CANCEL, HapticIntensity.LIGHT).size)
        assertEquals(2, HapticFeedbackEngine.patternFor(HapticCue.ERROR_INVALID, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.SLOT_SPIN_TICK, HapticIntensity.MEDIUM).size)
        assertEquals(1, HapticFeedbackEngine.patternFor(HapticCue.SLOT_REEL_STOP, HapticIntensity.MEDIUM).size)
        assertEquals(3, HapticFeedbackEngine.patternFor(HapticCue.SLOT_JACKPOT, HapticIntensity.STRONG).size)
    }
}
