/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** In-process instrumentation fault boundary; no exported component, Intent or release setter. */
internal object UpgradeProbe {
    @Volatile var onStep: (UpgradeStep) -> Unit = {}
    fun reached(step: UpgradeStep) { onStep(step) }
}
