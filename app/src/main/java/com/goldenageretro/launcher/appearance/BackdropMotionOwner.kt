/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentResolver
import android.database.ContentObserver
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** Main-thread lifetime independent of paused Compose frames; it owns only one rendered background's motion. */
internal class BackdropMotionOwner(
    private val drawable: AnimatedImageDrawable,
    private val resolver: ContentResolver,
    private val lifecycle: Lifecycle,
    private val permission: (Boolean) -> Unit,
) : AutoCloseable {
    private var closed = false
    private var watching = false
    private var presented = false
    private var permitted = false
    private val changes = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!closed && watching) refresh()
        }
    }
    private val events = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) { observe(); refresh() }
        override fun onPause(owner: LifecycleOwner) { publish(false); unobserve() }
        override fun onDestroy(owner: LifecycleOwner) { close() }
    }

    /** Called once by the composition effect; lifecycle callbacks run even when its frame clock is paused. */
    fun attach() {
        if (closed) return
        lifecycle.addObserver(events)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) observe()
        refresh()
    }

    /** A decoded drawable alone never grants permission to start; its actual view must be presented. */
    fun presented(value: Boolean) {
        if (closed) return
        presented = value
        applyMotion()
    }

    private fun observe() {
        if (closed || watching || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        watching = try {
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false, changes)
            true
        } catch (_: SecurityException) { false }
    }

    private fun unobserve() {
        if (!watching) return
        watching = false
        resolver.unregisterContentObserver(changes)
    }

    private fun refresh() {
        if (closed) return
        val scale = try {
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: SecurityException) { 0f }
        publish(watching && BackdropMotion.plays(true, scale,
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)))
    }

    private fun publish(value: Boolean) {
        permitted = value
        applyMotion()
        permission(value)
    }

    private fun applyMotion() {
        if (permitted && presented && !closed) {
            if (!drawable.isRunning) drawable.start()
        } else drawable.stop()
    }

    /** Idempotent retirement fences late callbacks, stops native work and releases both observers. */
    override fun close() {
        if (closed) return
        closed = true
        presented = false
        publish(false)
        try { unobserve() } finally { lifecycle.removeObserver(events) }
    }
}
