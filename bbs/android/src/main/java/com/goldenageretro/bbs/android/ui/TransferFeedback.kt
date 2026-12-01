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

package com.goldenageretro.bbs.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

/** A saved-file notice belongs to the attempt begun on this screen, not an earlier file with the same name. */
internal class TransferFeedback {
    private var beforeAttempt by mutableLongStateOf(-1L)

    private var failuresBeforeAttempt by mutableIntStateOf(0)

    private var previousRequest by mutableStateOf<String?>(null)

    fun begin(completed: Long, failures: Int = 0, request: String? = null) {
        beforeAttempt = completed; failuresBeforeAttempt = failures; previousRequest = request
    }

    fun accepts(request: String): Boolean = beforeAttempt < 0 || request != previousRequest
    fun cancel() { beforeAttempt = -1; failuresBeforeAttempt = 0 }

    fun failed(total: Int, active: Boolean): Boolean = !active && total > failuresBeforeAttempt

    fun completed(files: List<String>, active: Boolean, refused: Boolean = false,
        revision: Long = files.size.toLong()): String? =
        files.lastOrNull()?.takeIf { !active && !refused && revision != beforeAttempt }
}

/** Fractions for the visual and accessible progress bar; malformed/unknown totals never imply completion. */
internal fun fileProgressFraction(done: Long, total: Long): Float =
    if (total <= 0) 0f else (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
