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

package com.goldenageretro.bbs.android

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Verifies [BbsService.runningFlow] stays synchronized with [BbsService.current] across standby/live transitions. */
class BbsServiceRunningFlowTest {
    @After fun reset() {
        BbsService.publishEngine(null)
    }

    @Test fun runningFlowStartsNullAndClearsCleanly() = runBlocking {
        BbsService.publishEngine(null)
        assertNull(BbsService.current)
        assertNull(BbsService.runningFlow.value)
        assertNull(BbsService.runningFlow.first())
        assertSame(BbsService.current, BbsService.runningFlow.value)
    }
}
