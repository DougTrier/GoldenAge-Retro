/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


/** Synthetic fault/death callback only; no secret bytes or paths in diagnostics. */
internal object VaultPublicationProbe {
    @Volatile var callback: ((VaultPublicationStep) -> Unit)? = null
    fun reached(step: VaultPublicationStep) { callback?.invoke(step) }
}
