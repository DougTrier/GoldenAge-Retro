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

/**
 * A device's choices on Trusted devices, in the order they are shown (IMPLEMENTATION-BASELINE-654; INV-558). Kick, the one
 * that comes and goes as the friend connects and leaves, is last, so a friend leaving never slides Block under the
 * person's finger. Found October 14, 2026 on the Thor: Kick vanished as the friend hung up, and a press meant for Remove
 * trust blocked them.
 */
object DeviceChoices {
    enum class Choice { UNBLOCK, PAUSE, RESUME, REMOVE, BLOCK, KICK }

    fun of(blocked: Boolean, paused: Boolean, connected: Boolean, approved: Boolean): List<Choice> {
        if (blocked) return listOf(Choice.UNBLOCK)
        return buildList {
            add(if (paused) Choice.RESUME else Choice.PAUSE)
            if (approved) add(Choice.REMOVE)
            add(Choice.BLOCK)
            if (connected) add(Choice.KICK)
        }
    }
}
