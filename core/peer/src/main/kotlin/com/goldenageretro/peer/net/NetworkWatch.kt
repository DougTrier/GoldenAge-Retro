/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.net

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The device's default network, reduced to the two things the connection stack acts on (IMPLEMENTATION-BASELINE-541;
 * QA-09.16, AV-10). The platform's watcher (Android's default-network callback) reports what it sees; this decides what
 * it means, so it can be tested without a device:
 *
 * - **LOST** only when the network in use is lost and nothing has replaced it. A loss reported for a network that is no
 *   longer the one in use is ignored: on a Wi-Fi to mobile switch Android may report the new network first and the old
 *   one's loss afterwards, and taking that for "offline" is the failure others shipped.
 * - **AVAILABLE** when a network becomes the default after none, or a different one replaces it. Android gives a network a
 *   new identity each time it connects, so a network that returns is a new one and connections made before it are stale.
 * - Nothing is claimed until the platform has said something: unknown counts as online, so a watcher that could not be
 *   registered never shows "no network" falsely. The first report is the starting point, not a change, except that
 *   starting with no network at all is told as LOST.
 *
 * Listeners are told on the platform's thread and must only note the event (set a flag, queue work). One that throws is
 * skipped, never allowed to stop the others or the platform's thread. At most [MAX_LISTENERS] at once.
 */
class NetworkWatch {
    enum class Event { LOST, AVAILABLE }

    private var known = false
    private var current: Any? = null
    private val listeners = CopyOnWriteArrayList<(Event) -> Unit>()

    /** False only when the platform has said there is no default network. */
    val online: Boolean @Synchronized get() = !known || current != null

    /** How many listeners are registered now (tests, and the bound). */
    val listening: Int get() = listeners.size

    /** The platform's answer when the watcher started (its default network, or null for none). Ignored after any report. */
    fun initial(network: Any?) {
        val lost = synchronized(this) {
            if (known) return
            known = true
            current = network
            network == null
        }
        if (lost) tell(Event.LOST)
    }

    /** [network] became the default network. */
    fun available(network: Any) {
        val changed = synchronized(this) {
            val first = !known
            known = true
            if (current == network) return
            current = network
            !first
        }
        if (changed) tell(Event.AVAILABLE)
    }

    /** [network] is no longer the default; only the one in use counts (see the class note). */
    fun lost(network: Any) {
        synchronized(this) {
            if (!known || current != network) return
            current = null
        }
        tell(Event.LOST)
    }

    /** The platform's watcher stopped: nothing is known until it starts again. */
    @Synchronized fun reset() { known = false; current = null }

    /**
     * Adds [listener]; closing the result removes it. A listener added while there is known to be no network is told LOST
     * at once, so a call or a BBS started offline says so from the start.
     */
    @Synchronized fun listen(listener: (Event) -> Unit): AutoCloseable {
        check(listeners.size < MAX_LISTENERS) { "too many network listeners" }
        listeners += listener
        if (!online) deliver(listener, Event.LOST)
        return AutoCloseable { listeners.remove(listener) }
    }

    private fun tell(event: Event) = listeners.forEach { deliver(it, event) }

    private fun deliver(listener: (Event) -> Unit, event: Event) {
        try { listener(event) } catch (_: RuntimeException) { /* One listener's fault never stops the others or the platform's thread. */ }
    }

    companion object {
        const val MAX_LISTENERS = 16
    }
}
