/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** No production callback fields/setters; parameters retained for identical call sites. */
internal object VaultJournalProbe {
    fun reached(step: VaultJournalStep, policy: VaultWriterPolicy? = null) = Unit
    fun failed(error: Throwable) = Unit
}
