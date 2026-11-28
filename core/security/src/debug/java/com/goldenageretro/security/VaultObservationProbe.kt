/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Read-race/cancellation injection only; no names, descriptors or bytes reach diagnostics. */
internal object VaultObservationProbe {
    @Volatile var callback: ((VaultObservationStep) -> Unit)? = null
    fun reached(step: VaultObservationStep) { callback?.invoke(step) }
}
