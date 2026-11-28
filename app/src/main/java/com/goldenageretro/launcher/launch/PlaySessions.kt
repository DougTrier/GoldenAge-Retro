/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.PlayHistory
import com.goldenageretro.persistence.PlayMark
import com.goldenageretro.persistence.PlayPoint
import com.goldenageretro.persistence.PlayStart
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Play history's side of launching (IMPLEMENTATION-BASELINE-497; INV-31–INV-35). A session opens when the journal has
 * acknowledged a dispatch and closes at the return the launcher sees; screen changes in between become marks. Every
 * write is submitted to one ordered lane after the launch or return has already been decided, so a history failure,
 * a full lane or recording turned off never changes what a launch or a return reports. [point] reads the device's
 * clocks; [observe] registers this process's screen observer before the first reading it must cover.
 */
internal class PlaySessions(private val history: PlayHistory, private val observe: () -> Unit = {},
    private val point: () -> PlayPoint) {

    /** Before dispatch: the screen observer is registered first, so readings after it are covered by it. */
    fun prepare() {
        try { observe() } catch (_: RuntimeException) {
            // Unregistered: readings then carry no shared process identity, so nothing they bound is counted.
        }
    }

    /** The clocks now, or null when they cannot be read; no session is opened or closed without a reading. */
    fun now(): PlayPoint? = try { point() } catch (_: RuntimeException) { null }

    /** The acknowledged dispatch of [launchId] opens its session with the game as it was sent. */
    fun started(launchId: String, gameId: String, platformId: String, title: String?, emulatorPackage: String,
        at: PlayPoint) {
        val shown = title?.takeIf { it.isNotBlank() && it.length <= TITLE_LIMIT }
        PlayLane.submit(history) { start(PlayStart(launchId, gameId, platformId, shown, emulatorPackage, at)) }
    }

    /** The return the launcher saw closes [record]'s session; with nothing claimed, open sessions close without one. */
    fun returned(record: LaunchRecord?, at: PlayPoint) {
        PlayLane.submit(history) { if (record != null) end(record.launchId, at) else settle(at) }
    }

    /** Waits until every write submitted before it has finished; wiring tests only. */
    suspend fun settled() = PlayLane.settled()

    companion object {
        /** Longest title kept with a session; a longer or blank one is kept as no title. */
        private const val TITLE_LIMIT = 512

        fun open(context: Context, launches: GameLaunches): PlaySessions {
            val app = context.applicationContext
            val history = launches.history()
            return PlaySessions(history, { PlayObserver.register(app, history) }, { PlayObserver.read(app) })
        }
    }
}

/**
 * The one ordered write lane for play history in this process. Bounded: a write that does not fit is dropped and
 * remembered, and the next write queued after it first flags every open session, so time after a missing mark is never
 * counted.
 */
internal object PlayLane {
    private const val CAPACITY = 64
    private val work = Channel<suspend () -> Unit>(CAPACITY)
    /** A write was dropped and no write queued since carries the flag; used only under this lane's lock. */
    private var lost = false

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (job in work) {
                try { job() } catch (_: Exception) {
                    // A failed history write changes nothing else; an unclosed session closes later without an end.
                    // Only this lane's own cancellation, which never happens in a living process, ends the loop.
                    ensureActive()
                }
            }
        }
    }

    /**
     * Queues [job] on [history]; false when the lane was full and the write was dropped. A drop is carried by the next
     * write queued after it, never by one already waiting: that one may open the session the dropped mark belonged to,
     * and a flag taken before the session exists is lost (baseline 525).
     */
    @Synchronized
    fun submit(history: PlayHistory, job: suspend PlayHistory.() -> Unit): Boolean {
        val carried = lost
        val queued = work.trySend {
            if (carried) history.marksLost()
            history.job()
        }.isSuccess
        lost = !queued
        return queued
    }

    /** Suspends until every write queued before this call has run. */
    suspend fun settled() {
        val done = CompletableDeferred<Unit>()
        work.send { done.complete(Unit) }
        done.await()
    }
}

/**
 * This process's screen observer and clock reader. A reading carries the process identity only once the observer is
 * registered; before that, or if registering failed, every reading gets an identity of its own, so no interval it
 * bounds can look observed (INV-34). The boot count cannot change while a process lives, so it is read once.
 */
internal object PlayObserver {
    private val process = UUID.randomUUID().toString()
    private val registered = AtomicBoolean(false)
    @Volatile private var boot: Long? = null
    @Volatile private var bootRead = false

    fun register(context: Context, history: PlayHistory) {
        if (!registered.compareAndSet(false, true)) return
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            // Never unregistered: it lives exactly as long as this process, which is what its readings claim. Screen
            // changes are protected system broadcasts; from Android 13 the receiver is also marked not exported.
            val marks = ScreenMarks(history)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(marks, screen, Context.RECEIVER_NOT_EXPORTED)
            } else context.registerReceiver(marks, screen)
        } catch (failed: RuntimeException) {
            registered.set(false)
            throw failed
        }
    }

    fun read(context: Context): PlayPoint {
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        return PlayPoint(boot(context), SystemClock.elapsedRealtime(), SystemClock.uptimeMillis(),
            System.currentTimeMillis(), if (registered.get()) process else UUID.randomUUID().toString(), interactive)
    }

    private fun boot(context: Context): Long? {
        if (!bootRead) {
            boot = try {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).toLong()
            } catch (_: Settings.SettingNotFoundException) { null }
            bootRead = true
        }
        return boot
    }

    /** Each screen change becomes a mark, read the moment it arrives; whether it arrived late is in its reading. */
    private class ScreenMarks(private val history: PlayHistory) : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val kind = when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> PlayMark.ScreenOff
                Intent.ACTION_SCREEN_ON -> PlayMark.ScreenOn
                else -> return
            }
            val at = read(context)
            PlayLane.submit(history) { mark(kind, at) }
        }
    }
}
