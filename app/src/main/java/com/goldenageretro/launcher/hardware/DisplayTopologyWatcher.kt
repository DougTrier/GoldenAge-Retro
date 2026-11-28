/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import android.hardware.display.DisplayManager
import android.os.Handler
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.Resolution

/**
 * Re-resolves the arrangement each time Android reports a display added, removed or changed
 * (docs/baselines/IMPLEMENTATION-BASELINE-14.md). It only reads and reports: it persists nothing, moves nothing
 * itself and never touches a running game; the caller decides what to show from each [Resolution].
 */
class DisplayTopologyWatcher(
    private val displays: DisplayManager,
    private val observer: AndroidCapabilityObserver,
    private val records: () -> Collection<Arrangement>,
    private val gameplayActive: () -> Boolean,
    private val launcherSessionId: () -> Int?,
    private val onResolution: (Resolution) -> Unit,
) {
    private var current: Resolution? = null
    private var registered = false

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }

    /** Starts listening on [handler]'s thread and reports the current resolution at once. */
    fun start(handler: Handler) {
        check(!registered) { "Already started" }
        displays.registerDisplayListener(listener, handler)
        registered = true
        refresh()
    }

    fun stop() {
        if (registered) displays.unregisterDisplayListener(listener)
        registered = false
    }

    fun refresh() {
        val resolution = ArrangementResolver.resolve(observer.observe(), records(), gameplayActive(), current, launcherSessionId())
        // A deferral keeps what is on screen; only a real change is remembered as current.
        if (resolution !is Resolution.Deferred) current = resolution
        onResolution(resolution)
    }
}
