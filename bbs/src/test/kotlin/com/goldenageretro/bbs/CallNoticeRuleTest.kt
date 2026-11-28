/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The call notice and Keep my BBS on (baseline 653; INV-45, INV-286 and INV-296 as amended). */
class CallNoticeRuleTest {
    @Test fun aLockedDeviceNeverLetsAnyoneInButMayDecline() {
        assertFalse("let in while locked", CallNoticeRule.carriedOut(letIn = true, deviceLocked = true))
        assertTrue("let in while unlocked", CallNoticeRule.carriedOut(letIn = true, deviceLocked = false))
        assertTrue("decline while locked", CallNoticeRule.carriedOut(letIn = false, deviceLocked = true))
        assertTrue("decline while unlocked", CallNoticeRule.carriedOut(letIn = false, deviceLocked = false))
    }

    /** Baseline 655: kept only while the caller can be waiting, never longer, and withdrawn as soon as they stop. */
    @Test fun theNoticeIsKeptOnlyWhileTheCallerWaits() {
        assertEquals("the desk's own live wait", BbsDesk.Limits().liveWaitMs, CallNoticeRule.KEPT_MS)
        assertEquals("Mike let in, Ann still waiting", setOf("mike"), CallNoticeRule.withdrawn(setOf("mike", "ann"), setOf("ann", "sam")))
        assertEquals("nobody left", emptySet<String>(), CallNoticeRule.withdrawn(setOf("ann"), setOf("ann")))
    }

    @Test fun theBbsTurnsItselfOnOnlyWhenKeptOnOnceARunAndNotWhenOn() {
        assertTrue(CallNoticeRule.turnOnAtStart(keptOn = true, alreadyOn = false, triedThisRun = false))
        assertFalse("not kept on: off by default", CallNoticeRule.turnOnAtStart(keptOn = false, alreadyOn = false, triedThisRun = false))
        assertFalse("already on", CallNoticeRule.turnOnAtStart(keptOn = true, alreadyOn = true, triedThisRun = false))
        assertFalse("turned off during the run stays off", CallNoticeRule.turnOnAtStart(keptOn = true, alreadyOn = false, triedThisRun = true))
    }
}
