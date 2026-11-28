/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job

/**
 * One admitted press (IMPLEMENTATION-BASELINE-249). Its identity is the object itself, never equal game/route values
 * or a counter that could roll over, so an older press with the same title can never act as a newer one.
 * Every field is read and written only while [LaunchOwnership]'s lock is held.
 */
internal class LaunchTicket internal constructor() {
    /** Retired by a newer press, a return, cancellation or completion; a retired ticket never starts anything again. */
    internal var retired = false
    /** A return happened while this press was in flight: whatever it sent may already be over, so it is not repeated. */
    internal var returnSeen = false
    /** Initial Android start returned normally; a handoff-caused stop must preserve journal acknowledgment. */
    internal var accepted = false
    /** The RetroArch repeat callback has run once; any later or duplicate callback does nothing. */
    internal var repeatClaimed = false
    /** The repeat's own bounded work, created only when a repeat is authorized and cancelled when the ticket retires. */
    internal var repeatJob: CompletableJob? = null
}

/**
 * Who may send a game right now, across the whole process (INV-11 to INV-17, INV-183; baseline 249).
 *
 * One lock guards admission, retirement and the actual synchronous start, so no press can be admitted, retired or
 * returned from between the "still current?" check and the start itself. The lock is never held across IO: only the
 * synchronous startActivity call runs inside it. A press arriving while a start is underway is Busy at once rather
 * than waiting behind it, which keeps a held or repeated button from queueing a second dispatch.
 */
internal object LaunchOwnership {
    private val lock = ReentrantLock()

    /** True only while a start runs inside the lock: an arriving press is then Busy instead of waiting. */
    @Volatile private var sending = false

    /** The press being sent now, from admission until its launch call ends. */
    private var active: LaunchTicket? = null

    /** The one press whose RetroArch repeat is still authorized; at most one exists. */
    private var delayed: LaunchTicket? = null

    /**
     * Admits a new press, or null (Busy) when one is already in flight. Busy creates no ticket and no Job. An admitted
     * press retires any older delayed repeat at once, before any IO, even if this press later refuses (baseline 249).
     */
    fun admit(): LaunchTicket? {
        if (!lock.tryLock()) {
            if (sending) return null
            // Another short bookkeeping step holds the lock (never IO); wait for it rather than report a false Busy.
            lock.lock()
        }
        try {
            if (active != null) return null
            delayed?.let { retireLocked(it, cancel = true) }
            return LaunchTicket().also { active = it }
        } finally {
            lock.unlock()
        }
    }

    /**
     * A return from the emulator retires any delayed repeat, and marks the press in flight so it will not schedule one:
     * the game it sends may be the one the user just left, and repeating it would replay an old title (INV-21).
     */
    fun returned() {
        lock.withLock {
            delayed?.let { retireLocked(it, cancel = true) }
            active?.returnSeen = true
        }
    }

    /**
     * Runs [send] only while [ticket] is still current and its [caller] is still active, inside the lock, so nothing can
     * retire or replace it in between. For a [repeat], current means it is the authorized delayed owner and its own
     * Job is live. True only once [send] returned normally (Android accepted the start); false when not current.
     * Whatever [send] throws, including cancellation, propagates unchanged to the caller's stage handling.
     */
    fun startIfCurrent(ticket: LaunchTicket, caller: Job?, repeat: Boolean, send: () -> Unit): Boolean {
        lock.withLock {
            val current = if (repeat) delayed === ticket && ticket.repeatJob?.isActive == true else active === ticket
            if (!current || ticket.retired || caller?.isActive == false) return false
            sending = true
            try {
                send()
                if (!repeat) ticket.accepted = true
            } finally {
                sending = false
            }
            return true
        }
    }

    /**
     * Retires only a current unsent press. False only while its initial Android dispatch was already accepted:
     * the activity stop caused by that handoff must not abort its journal or documented repeat (root249C3).
     */
    fun retireBeforeDispatch(ticket: LaunchTicket): Boolean = lock.withLock {
        if (active !== ticket || ticket.retired) return true
        if (ticket.accepted) return false
        retireLocked(ticket, cancel = true)
        true
    }

    /** Whether [ticket] may still close its own prepared record: admitted, in flight and not retired. */
    fun owns(ticket: LaunchTicket): Boolean = lock.withLock { active === ticket && !ticket.retired }

    /**
     * Authorizes [ticket]'s single RetroArch repeat and gives its bounded Job, or null when the press was retired,
     * saw a return or its caller was cancelled meanwhile. Only an in-flight press can authorize, so a newer press
     * (which cannot be admitted while this one is active) always retires it later rather than racing it.
     */
    fun authorizeRepeat(ticket: LaunchTicket, caller: Job?): Job? {
        lock.withLock {
            if (active !== ticket || ticket.retired || ticket.returnSeen || caller?.isActive == false) return null
            delayed?.let { retireLocked(it, cancel = true) }
            return Job().also { ticket.repeatJob = it; delayed = ticket }
        }
    }

    /** The once-only claim for the repeat callback: its Job the first time while still authorized, else null. */
    fun claimRepeat(ticket: LaunchTicket): Job? {
        lock.withLock {
            if (delayed !== ticket || ticket.retired || ticket.repeatClaimed) return null
            ticket.repeatClaimed = true
            return ticket.repeatJob
        }
    }

    /** Whether the repeat callback has already run, as it does when a scheduler calls it at once. */
    fun repeatClaimed(ticket: LaunchTicket): Boolean = lock.withLock { ticket.repeatClaimed }

    /** Retires [ticket] (newer press, cancellation, scheduling failure): its repeat Job is cancelled. */
    fun retire(ticket: LaunchTicket) {
        lock.withLock { retireLocked(ticket, cancel = true) }
    }

    /** The repeat's own work finished: its Job completes and only this ticket's ownership is released. */
    fun finishRepeat(ticket: LaunchTicket) {
        lock.withLock { retireLocked(ticket, cancel = false) }
    }

    /**
     * The launch call for [ticket] ended. It stops being the press in flight; unless it is still the authorized
     * delayed owner waiting for its callback, it is retired so no ticket or Job outlives its use.
     */
    fun release(ticket: LaunchTicket) {
        lock.withLock {
            if (active === ticket) active = null
            if (delayed !== ticket) retireLocked(ticket, cancel = true)
        }
    }

    private fun retireLocked(ticket: LaunchTicket, cancel: Boolean) {
        ticket.retired = true
        ticket.repeatJob?.let { if (cancel) it.cancel() else it.complete() }
        if (delayed === ticket) delayed = null
    }
}
