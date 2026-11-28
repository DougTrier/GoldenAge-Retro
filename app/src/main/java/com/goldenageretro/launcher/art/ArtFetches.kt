/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * One game's art fetch that outlives the screen that asked for it (baseline 1059, INV-657; Doug, October 29: "test that a
 * screen rotation wont cause issues especially on a phone"). Turning the device rebuilds the game view; a fetch tied to
 * the view was cut off between saving the pictures and telling the screen, so the picture stayed "No picture" and the
 * result line was lost until the app restarted (emulator, API 30). Here the work runs in the process's own scope to the
 * end, does its own follow-up (such as telling the cards to read the art again), and leaves its outcome under its key
 * for whichever view of that game is showing, before or after a rotation, to take once.
 */
internal object ArtFetches {
    sealed interface State {
        data object Working : State
        data class Done(val outcome: Any) : State
    }

    internal const val MAX_DONE = 256

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = LinkedHashMap<String, State>()
    private val state = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = state

    /** Starts [work] under [key] unless one is already working there; false when one is. [work] runs to its end. */
    fun start(key: String, work: suspend () -> Any): Boolean {
        val started = synchronized(lock) {
            if (entries[key] is State.Working) false
            else {
                entries.remove(key)
                entries[key] = State.Working
                publishLocked()
                true
            }
        }
        if (!started) return false
        scope.launch {
            val outcome = try { work() } catch (failure: Exception) { failure }
            synchronized(lock) {
                entries.remove(key)
                entries[key] = State.Done(outcome)
                evictOverflowDoneLocked()
                publishLocked()
            }
        }
        return true
    }

    /** Takes [key]'s finished outcome, once; null while it works or when there is none. */
    fun take(key: String): Any? = synchronized(lock) {
        val done = entries[key] as? State.Done ?: return@synchronized null
        entries.remove(key)
        publishLocked()
        done.outcome
    }

    private fun evictOverflowDoneLocked() {
        var doneCount = entries.values.count { it is State.Done }
        if (doneCount <= MAX_DONE) return
        val iterator = entries.entries.iterator()
        while (doneCount > MAX_DONE && iterator.hasNext()) {
            val next = iterator.next()
            if (next.value is State.Done) {
                iterator.remove()
                doneCount--
            }
        }
    }

    private fun publishLocked() {
        state.value = LinkedHashMap(entries)
    }
}
