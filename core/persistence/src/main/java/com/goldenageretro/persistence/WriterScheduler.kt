/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Owner callbacks finish tickets only; they must not block, throw or submit nested work. */
internal interface WriterWork {
    suspend fun execute()
    fun complete()
    fun failed(error: Exception)
}
internal enum class CheckpointCadence { Immediate, Continuous }
internal interface CheckpointWork : WriterWork {
    val cadence: CheckpointCadence
    fun mayReplace(previous: CheckpointWork): Boolean
    fun superseded(by: CheckpointWork)
}
internal enum class SchedulerRefusal { Busy, Closed, InvalidRegistration, CannotReplace }
internal class CheckpointRegistration internal constructor(val slot: NavigationSlot, internal val token: UUID) {
    internal val restoration = NavigationRestoreCursor(slot, bound = true)
    internal var retiring = false // Guarded by the owning scheduler lock.
}
internal sealed interface RegistrationResult {
    data class Registered(val registration: CheckpointRegistration) : RegistrationResult
    data class Rejected(val reason: SchedulerRefusal) : RegistrationResult
}
internal data class WriterLoad(val foreground: Int, val pendingCheckpoints: Int, val registeredSlots: Int,
    val runningCheckpoint: Boolean, val closing: Boolean)

/** One bounded worker, separate logical lanes. No coroutine or timer is created per submission. */
internal class WriterScheduler {
    private data class Pending(val work: CheckpointWork, val due: Long)
    private data class Selection(val work: WriterWork? = null, val registration: CheckpointRegistration? = null,
        val waitMillis: Long? = null, val stop: Boolean = false)
    private val lock = Any()
    private val foreground = ArrayDeque<WriterWork>()
    private val registrations = mutableMapOf<NavigationSlot, CheckpointRegistration>()
    private val navigation = linkedMapOf<CheckpointRegistration, Pending>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lifetime = SupervisorJob()
    private var acceptedForeground = 0
    private var foregroundStreak = 0
    private var runningNavigation: CheckpointRegistration? = null
    private var closing = false
    private val worker = CoroutineScope(lifetime + Dispatchers.IO).launch {
        while (true) {
            val selection = synchronized(lock) { select() }
            if (selection.stop) break
            val item = selection.work
            if (item == null) {
                if (selection.waitMillis == null) wake.receive()
                else withTimeoutOrNull(selection.waitMillis) { wake.receive() }
                continue
            }
            var failure: Exception? = null
            try {
                item.execute()
            } catch (cancelled: CancellationException) {
                if (!coroutineContext.isActive) {
                    val stranded = synchronized(lock) {
                        if (selection.registration == null) acceptedForeground-- else runningNavigation = null
                        val remaining = ArrayList<WriterWork>(foreground.size + navigation.size)
                        while (foreground.isNotEmpty()) remaining.add(foreground.removeFirst())
                        acceptedForeground = 0
                        navigation.values.forEach { remaining.add(it.work) }
                        navigation.clear()
                        remaining
                    }
                    item.failed(cancelled)
                    stranded.forEach { it.failed(cancelled) }
                    throw cancelled
                }
                failure = cancelled
            } catch (error: Exception) {
                failure = error
            }
            synchronized(lock) {
                if (selection.registration == null) acceptedForeground-- else runningNavigation = null
            }
            // Release capacity before waking an awaiting owner. Owner callbacks are bounded ticket updates.
            if (failure == null) item.complete() else item.failed(failure)
        }
    }

    fun submit(work: WriterWork): SchedulerRefusal? = synchronized(lock) {
        if (closing) return@synchronized SchedulerRefusal.Closed
        if (acceptedForeground >= 128) return@synchronized SchedulerRefusal.Busy
        foreground.addLast(work); acceptedForeground++; wake.trySend(Unit)
        null
    }

    fun register(slot: NavigationSlot): RegistrationResult = synchronized(lock) {
        if (closing) return@synchronized RegistrationResult.Rejected(SchedulerRefusal.Closed)
        // A slot has one runtime owner. Re-registration cannot steal an existing owner's handle.
        if (slot in registrations || registrations.size >= 16) return@synchronized RegistrationResult.Rejected(SchedulerRefusal.Busy)
        val registration = CheckpointRegistration(slot, UUID.randomUUID())
        registrations[slot] = registration
        RegistrationResult.Registered(registration)
    }

    fun unregister(registration: CheckpointRegistration): SchedulerRefusal? {
        synchronized(lock) {
            if (closing) return SchedulerRefusal.Closed
            if (registrations[registration.slot] != registration || registration.retiring) return SchedulerRefusal.InvalidRegistration
            if (registration == runningNavigation || registration in navigation) return SchedulerRefusal.Busy
            // Keep the slot reserved so an overlapping close also sees and retires this cursor.
            registration.retiring = true
        }
        // StateFlow collectors may resume inline. Never emit cursor state under the scheduler lock.
        registration.restoration.retire()
        synchronized(lock) { registrations.remove(registration.slot, registration) }
        return null
    }

    fun submit(registration: CheckpointRegistration, work: CheckpointWork): SchedulerRefusal? = synchronized(lock) {
        if (closing) return@synchronized SchedulerRefusal.Closed
        if (registrations[registration.slot] != registration || registration.retiring) return@synchronized SchedulerRefusal.InvalidRegistration
        val previous = navigation[registration]
        if (previous != null && !work.mayReplace(previous.work)) return@synchronized SchedulerRefusal.CannotReplace
        val requested = now() + if (work.cadence == CheckpointCadence.Continuous) 250 else 0
        // Preserve first-pending deadline: this is bounded coalescing, not an idle debounce.
        val due = previous?.let { minOf(it.due, requested) } ?: requested
        previous?.work?.superseded(work)
        navigation[registration] = Pending(work, due)
        wake.trySend(Unit)
        null
    }

    fun load(): WriterLoad = synchronized(lock) {
        WriterLoad(acceptedForeground, navigation.size, registrations.size, runningNavigation != null, closing)
    }

    suspend fun close() = withContext(NonCancellable) {
        val retiring = synchronized(lock) { closing = true; wake.trySend(Unit); registrations.values.toList() }
        retiring.forEach { it.restoration.retire() }
        worker.join()
        lifetime.complete()
        synchronized(lock) { registrations.clear(); wake.close() }
    }

    private fun now(): Long = System.nanoTime() / 1_000_000
    private fun select(): Selection {
        val time = now()
        val earliest = navigation.entries.minByOrNull { it.value.due }
        val due = earliest?.takeIf { closing || it.value.due <= time }
        if (due != null && (foregroundStreak >= 8 || foreground.isEmpty())) {
            navigation.remove(due.key); runningNavigation = due.key; foregroundStreak = 0
            return Selection(due.value.work, due.key)
        }
        if (foreground.isNotEmpty()) {
            foregroundStreak = minOf(8, foregroundStreak + 1)
            return Selection(foreground.removeFirst())
        }
        if (closing) return Selection(stop = true)
        if (earliest == null) foregroundStreak = 0
        return Selection(waitMillis = earliest?.let { maxOf(1, it.value.due - time) })
    }
}
