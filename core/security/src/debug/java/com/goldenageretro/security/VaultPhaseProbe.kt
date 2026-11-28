/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Synthetic transition checkpoints only, absent as callbacks in release. */
internal object VaultPhaseProbe {
    @Volatile var callback: ((VaultPhaseStep) -> Unit)? = null
    fun reached(step: VaultPhaseStep) { callback?.invoke(step) }
}
