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

import com.goldenageretro.bbs.DeviceChoices.Choice
import org.junit.Assert.assertEquals
import org.junit.Test

/** INV-558 (baseline 654): a friend connecting or leaving never moves another choice on Trusted devices. */
class DeviceChoicesTest {
    @Test fun aFriendLeavingMovesNoOtherChoice() {
        for (paused in listOf(false, true)) for (approved in listOf(false, true)) {
            val on = DeviceChoices.of(blocked = false, paused = paused, connected = true, approved = approved)
            val off = DeviceChoices.of(blocked = false, paused = paused, connected = false, approved = approved)
            assertEquals("everything but Kick stays where it was", off, on.dropLast(1))
            assertEquals("Kick is last", Choice.KICK, on.last())
        }
    }

    @Test fun theChoicesAreTheSameAsBefore() {
        assertEquals(listOf(Choice.PAUSE, Choice.REMOVE, Choice.BLOCK, Choice.KICK), DeviceChoices.of(false, false, true, true))
        assertEquals(listOf(Choice.RESUME, Choice.BLOCK), DeviceChoices.of(false, true, false, false))
        assertEquals(listOf(Choice.UNBLOCK), DeviceChoices.of(true, false, true, true))
    }
}
