/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Release has no callback field or registration path. */
internal object VaultFileProbe {
    fun reached(step: VaultFileStep) = Unit
    fun failed(error: Throwable) = Unit
}
