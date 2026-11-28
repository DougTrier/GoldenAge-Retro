/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** A late display read cannot dispatch after the source's focus, lifecycle or topology generation changed. */
internal object HelpResourceRequests {
    suspend fun <T> read(generation: Int, current: () -> Int, read: suspend () -> T, accept: (T) -> Unit) {
        val result = read()
        if (current() == generation) accept(result)
    }
}
