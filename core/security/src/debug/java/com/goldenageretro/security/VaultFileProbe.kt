/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Synthetic failure evidence only; callbacks are absent from release. */
internal object VaultFileProbe {
    @Volatile var callback: ((VaultFileStep) -> Unit)? = null
    @Volatile var failure: ((Throwable) -> Unit)? = null
    fun reached(step: VaultFileStep) { callback?.invoke(step) }
    fun failed(error: Throwable) { failure?.invoke(error) }
}
