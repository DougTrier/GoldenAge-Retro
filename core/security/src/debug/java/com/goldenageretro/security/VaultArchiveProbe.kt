/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


/** Fault/death injection without source paths, bytes or authority. Absent from release. */
internal object VaultArchiveProbe {
    @Volatile var callback: ((VaultArchiveStep) -> Unit)? = null
    fun reached(step: VaultArchiveStep) { callback?.invoke(step) }
}
