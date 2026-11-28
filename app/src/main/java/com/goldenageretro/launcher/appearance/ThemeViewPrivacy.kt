/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

/** Native producer consent, independent of peer authorization; private content never becomes a recorded source. */
internal class ThemeViewPrivacy {
    private data class State(val owner: Any?, val epoch: Long, val allowed: Boolean,
        val proof: (suspend () -> Boolean)?)
    private val state = AtomicReference(State(null, 0, false, null))
    private var source: AutoCloseable? = null
    var revision by mutableLongStateOf(0)
        private set

    @Synchronized fun producer(): Producer {
        val owner = Any()
        change(owner, false)
        return Producer(owner)
    }

    fun permits(epoch: Long): Boolean = state.get().let { it.allowed && it.epoch == epoch }

    /** Suspended verification belongs to this exact lease; late success cannot approve its replacement. */
    suspend fun verify(epoch: Long): Boolean {
        val before = state.get()
        if (!before.allowed || before.epoch != epoch) return false
        val allowed = try { before.proof?.invoke() ?: true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
        return allowed && state.get() === before
    }

    @Synchronized fun attach(epoch: Long, lease: AutoCloseable) {
        if (permits(epoch)) { source?.close(); source = lease } else lease.close()
    }

    private fun change(owner: Any?, allowed: Boolean, proof: (suspend () -> Boolean)? = null) {
        val next = State(owner, state.get().epoch + 1, allowed, proof)
        state.set(next)
        source?.close(); source = null
        revision = next.epoch
    }

    private @Synchronized fun publish(owner: Any, allowed: Boolean, proof: (suspend () -> Boolean)?) {
        val before = state.get()
        val changed = before.allowed != allowed || before.proof !== proof
        if (before.owner === owner && changed) change(owner, allowed, proof)
    }

    private @Synchronized fun retire(owner: Any) {
        if (state.get().owner === owner) change(null, false)
    }

    /** Identity prevents disposal of an older Library composition from revoking its successor. */
    inner class Producer internal constructor(private val owner: Any) : AutoCloseable {
        fun publish(allowed: Boolean) { this@ThemeViewPrivacy.publish(owner, allowed, null) }
        fun publishVerified(proof: suspend () -> Boolean) { this@ThemeViewPrivacy.publish(owner, true, proof) }
        override fun close() { retire(owner) }
    }
}
