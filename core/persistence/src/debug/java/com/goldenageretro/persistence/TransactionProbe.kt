/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** In-process test hook. There is no release setter or runtime component that accepts fault commands. */
internal object TransactionProbe {
    @Volatile var onStep: (TransactionStep, WriterPolicy?) -> Unit = { _, _ -> }
    @Volatile var onFailure: (Exception) -> Unit = {}
    fun reached(step: TransactionStep, policy: WriterPolicy? = null) { onStep(step, policy) }
    fun failed(error: Exception) {
        try { onFailure(error) } catch (_: Exception) { /* Observation cannot change the operation's result. */ }
    }
}
