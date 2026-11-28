/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** All mutable access belongs to Appearance's lock. Identity is a private capability, never browser authority. */
internal class ThemeTrialOwner(private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val timer: ThemeTrialTimer = HandlerTrialTimer()) {
    var active: ThemeTrialInfo? = null
        private set
    private var tried: Pair<ThemeWorkspaceCommand, String>? = null
    private var cancelled: ThemeWorkspaceCommand? = null
    private var heartbeat = 0L
    private var pending: Runnable? = null

    fun replay(command: ThemeWorkspaceCommand, state: ThemeWorkspaceState): ThemeWorkspaceOutcome? {
        val previous = listOfNotNull(tried?.first, cancelled).firstOrNull { it.id == command.id } ?: return null
        val same = previous == command
        val status = when {
            !same -> "conflict"
            command.action == "cancel" -> "cancelled"
            active?.id == tried?.second -> "trying"
            else -> "conflict"
        }
        return ThemeWorkspaceOutcome(status, state, same && status != "conflict")
    }

    fun begin(command: ThemeWorkspaceCommand, label: String, expire: (ThemeTrialOwner, String) -> Unit) {
        retire()
        val identity = UUID.randomUUID().toString().replace("-", "")
        active = ThemeTrialInfo(identity, label); tried = command to identity
        renew(); schedule(expire)
    }

    fun cancelled(command: ThemeWorkspaceCommand) { cancelled = command; retire() }

    fun retire() {
        pending?.let(timer::remove); pending = null; active = null
    }

    fun renew() { heartbeat = clock() }

    fun remaining(): Long {
        val age = clock() - heartbeat
        return if (age >= 0) (TIMEOUT_MS - age).coerceAtLeast(0) else 0
    }

    /** Exactly one queued task; renewal changes only the deadline, not queue size. */
    fun schedule(expire: (ThemeTrialOwner, String) -> Unit) {
        val identity = active?.id ?: return
        pending?.let(timer::remove)
        val task = Runnable { expire(this, identity) }
        pending = task; timer.post(task, remaining())
    }

    companion object { const val TIMEOUT_MS = 30_000L }
}

internal data class ThemeTrialInfo(val id: String, val label: String)

/** Tests can advance the monotonic clock and invoke a captured retired task without sleeping. */
internal interface ThemeTrialTimer {
    fun post(task: Runnable, delayMs: Long)
    fun remove(task: Runnable)
}

private class HandlerTrialTimer : ThemeTrialTimer {
    private val handler = Handler(Looper.getMainLooper())
    override fun post(task: Runnable, delayMs: Long) { check(handler.postDelayed(task, delayMs)) }
    override fun remove(task: Runnable) { handler.removeCallbacks(task) }
}
