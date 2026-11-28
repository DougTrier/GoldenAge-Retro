/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** Process-local diagnostic IDs. No query words, ROM paths or personal metadata. */
internal object SearchStabilityTrace {
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    fun id() = if (BuildConfig.DEBUG) sequence.incrementAndGet() else 0L
    inline fun record(message: () -> String) {
        if (BuildConfig.DEBUG) android.util.Log.i("GaSearchStability",
            "ns=${android.os.SystemClock.elapsedRealtimeNanos()} ${message()}")
    }

    fun profile(stage: String) {
        android.util.Log.i("GaOdinProfile", "$stage ns=${android.os.SystemClock.elapsedRealtimeNanos()}")
    }
}
