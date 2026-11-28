/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


/** No callback field, registration path or logging in the release adapter. */
internal object VaultArchiveProbe {
    fun reached(step: VaultArchiveStep) = Unit
}
