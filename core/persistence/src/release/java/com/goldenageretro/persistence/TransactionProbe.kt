/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal object TransactionProbe {
    fun reached(step: TransactionStep, policy: WriterPolicy? = null) = Unit
    fun failed(error: Exception) = Unit
}
