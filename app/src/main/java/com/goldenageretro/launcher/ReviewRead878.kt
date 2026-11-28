/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** Main-thread page read tickets; disposal or explicit intent retires publication, never repeats the read. */
internal class ReviewRead878 {
    private var latest: Any? = null
    fun begin(): Any = Any().also { latest = it }
    fun accepts(ticket: Any): Boolean = latest === ticket
    fun retire() { latest = null }
}
