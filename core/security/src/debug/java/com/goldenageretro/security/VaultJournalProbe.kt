/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Test-only boundary observations; never a production recovery or authority bypass. */
internal object VaultJournalProbe {
    @Volatile var callback: ((VaultJournalStep, VaultWriterPolicy?) -> Unit)? = null
    @Volatile var failure: ((Throwable) -> Unit)? = null
    fun reached(step: VaultJournalStep, policy: VaultWriterPolicy? = null) { callback?.invoke(step, policy) }
    fun failed(error: Throwable) { failure?.invoke(error) }
}
