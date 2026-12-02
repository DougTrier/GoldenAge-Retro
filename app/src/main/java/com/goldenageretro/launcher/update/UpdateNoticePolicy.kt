/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.update

/** A metadata check is allowed on launch and hourly in front, never because an emulator process exits. */
internal class UpdateNoticePolicy(private val installed: Long) {
    var enabled = true
        private set
    var dismissedThrough = 0L
        private set
    private var attemptedAt: Long? = null
    var offered: ReleaseFeed.Release? = null
        private set
    val nextCheckAt: Long get() = attemptedAt?.plus(HOUR_MS) ?: 0

    fun preferences(enabled: Boolean, dismissedThrough: Long) {
        this.enabled = enabled
        this.dismissedThrough = dismissedThrough.coerceAtLeast(0)
    }

    /** Monotonic time is scoped to this process. A fresh process always gets its launch check. */
    fun begin(now: Long, foreground: Boolean): Boolean {
        if (!foreground || !enabled || remaining(now) > 0) return false
        attemptedAt = now
        return true
    }

    fun remaining(now: Long): Long = attemptedAt?.let { (HOUR_MS - (now - it).coerceAtLeast(0)).coerceAtLeast(0) } ?: 0
    fun answer(release: ReleaseFeed.Release?) { offered = release?.takeIf { it.version.code > installed } }
    fun visible(foreground: Boolean): ReleaseFeed.Release? =
        offered?.takeIf { foreground && enabled && it.version.code > dismissedThrough }

    companion object { const val HOUR_MS = 60L * 60 * 1000 }
}
