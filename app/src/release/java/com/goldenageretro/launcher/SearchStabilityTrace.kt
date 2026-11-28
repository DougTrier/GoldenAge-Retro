/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** The release search path leaves no diagnostic trace. */
@Suppress("UNUSED_PARAMETER")
internal object SearchStabilityTrace {
    fun id(): Long = 0L
    inline fun record(message: () -> String) = Unit
    fun profile(stage: String) = Unit
}
