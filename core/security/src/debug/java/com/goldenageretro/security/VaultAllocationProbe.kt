/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Debug-only deterministic interruption at actual empty-candidate allocation boundaries. */
internal object VaultAllocationProbe {
    @Volatile var callback: ((VaultAllocationStep) -> Unit)? = null
    fun reached(step: VaultAllocationStep) { callback?.invoke(step) }
}
