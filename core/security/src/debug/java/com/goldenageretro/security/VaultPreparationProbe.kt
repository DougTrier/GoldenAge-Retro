/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Debug-only fault/measurement hook at actual preparation boundaries; never a production controller. */
internal object VaultPreparationProbe {
    @Volatile var callback: ((VaultPreparationStep, Long) -> Unit)? = null
    fun reached(step: VaultPreparationStep, pages: Long = 0) { callback?.invoke(step, pages) }
}
