/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.goldenageretro.bbs.BbsEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The BBS while the SYSOP has it on (BBS-SERVICE.md §1; INV-140, INV-276): a foreground service, type specialUse on
 * Android 14+, with one ongoing notification that says so and can turn it off.
 *
 * - **Only by the SYSOP.** [turnOn] is called by a Goldenage screen in front; Android 12+ refuses a foreground service
 *   started from the background, and that refusal is reported, never retried behind the user's back.
 * - **Never restarted by Android.** START_NOT_STICKY: if Android or a battery manager ends it, the BBS stays off until
 *   the SYSOP turns it on again. Nothing records that it was on.
 * - **Off at once.** Turn off, [turnOff] or the service ending closes the engine: friends told, sessions wiped, relays left.
 *
 * The app gives this device's identity through [identity]; the engine is made here ([AndroidBbs.engine]). Tests give a
 * whole engine through [factory] instead, on a local relay, never the public ones.
 */
class BbsService : Service() {
    /** Why the BBS could not turn on. */
    enum class Problem { NO_IDENTITY, STORAGE_UNAVAILABLE, STILL_STOPPING }

    private val serviceLock = Any()
    private var destroyed = false
    private var engine: BbsEngine? = null
    /** Dedicated off-main-thread starter so onStartCommand never blocks Android's Main Thread (DEF-02). */
    private var starter: Thread? = null
    /** Looks at the engine each second for the in-game notice (INV-296); ends with the service. */
    private var watcher: Thread? = null
    /** Tells the engine when the network is lost, returns or moves (QA-09.16); ends with the service. */
    private var network: AutoCloseable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TURN_OFF) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION, notification())
        }
        // A BBS turned off a moment ago may still be finishing; a new one never runs beside it on the same stores.
        // Said, never waited for on the main thread and never retried unseen (INV-858). Decided before the screens'
        // lock, which a screen may hold while it waits for that old worker (INV-885).
        val previous = stopping
        val shouldStart = synchronized(serviceLock) {
            if (destroyed || engine != null || starter != null) return@synchronized false
            if (previous != null && !previous.stopped) {
                problem = Problem.STILL_STOPPING
                return@synchronized null
            }
            true
        }
        if (shouldStart == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (shouldStart) {
            val thread = Thread({ startEngineOffMainThread(startId) }, STARTER_NAME).apply { isDaemon = true }
            synchronized(serviceLock) {
                if (destroyed || engine != null || starter != null) return START_NOT_STICKY
                starter = thread
            }
            thread.start()
        }
        return START_NOT_STICKY
    }

    /** Constructs and starts the BBS engine strictly off Android's Main Thread (DEF-02). */
    private fun startEngineOffMainThread(startId: Int) {
        val app = applicationContext
        var made: BbsEngine? = null
        var failureProblem: Problem? = null
        try {
            synchronized(AndroidBbs.lock) {
                if (synchronized(serviceLock) { destroyed }) return
                stopping = null
                made = try {
                    factory.takeIf { DebugHookGuard.isDebuggable(applicationContext) }?.invoke(app)
                        ?: identity?.invoke(app)?.let { AndroidBbs.engine(app, it) }
                } catch (_: java.io.IOException) {
                    failureProblem = Problem.STORAGE_UNAVAILABLE
                    null
                }
                if (made == null && failureProblem == null) failureProblem = Problem.NO_IDENTITY
            }
            val ready = made
            if (ready == null) {
                synchronized(serviceLock) {
                    starter = null
                    if (!destroyed) problem = failureProblem
                }
                stopSelf(startId)
                return
            }
            val accepted = synchronized(serviceLock) {
                starter = null
                if (destroyed) {
                    false
                } else {
                    problem = null
                    engine = ready.also { it.start() }
                    network = AndroidNetworkWatch.subscribe(app, ready::networkChanged)
                    publishEngine(ready)
                    val notices = BbsNotices(app)
                    watcher = Thread({
                        try {
                            while (!Thread.currentThread().isInterrupted && current === ready) {
                                notices.look(ready)
                                Thread.sleep(WATCH_MS)
                            }
                        } catch (_: InterruptedException) { }
                    }, WATCHER_NAME).apply { isDaemon = true; start() }
                    true
                }
            }
            if (!accepted) {
                // Service was destroyed while constructing the engine; discard without publishing.
                stopping = ready
                try { ready.stop() } finally {
                    Thread({ ready.awaitStopped() }, CLOSER_NAME).apply { isDaemon = true; start() }
                }
            }
        } catch (error: Throwable) {
            synchronized(serviceLock) { starter = null }
            val created = made
            if (created != null && synchronized(serviceLock) { engine !== created }) {
                try { created.stop() } catch (_: Throwable) { }
            }
            stopSelf(startId)
            if (error is Error) throw error
        }
    }

    override fun onDestroy() {
        val old: BbsEngine?
        val oldWatcher: Thread?
        val oldStarter: Thread?
        val oldNetwork: AutoCloseable?
        synchronized(serviceLock) {
            destroyed = true
            old = engine
            engine = null
            oldWatcher = watcher
            watcher = null
            oldStarter = starter
            starter = null
            oldNetwork = network
            network = null
        }
        oldStarter?.interrupt()
        oldWatcher?.interrupt()
        oldNetwork?.close()
        // Off at once on the main thread; the wait for the worker happens on its own thread, so Android's main thread
        // never sits in it (INV-858, INV-140). Without the screens' lock: a screen may hold it while it waits for this
        // engine's worker, and turning off never waits for that (INV-885).
        // The engine stops admitting before the screens are told it is off (INV-906): nothing queued can start and
        // apply once a screen shows the BBS off.
        if (old != null) stopping = old
        try {
            old?.stop()
        } finally {
            publishEngine(null)
            if (old != null) Thread({ old.awaitStopped() }, CLOSER_NAME).apply { isDaemon = true; start() }
            super.onDestroy()
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        // Low importance: shown in the shade and the status bar, never a sound or a pop-up over a game (INV-146, INV-213).
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.bbs_channel), NotificationManager.IMPORTANCE_LOW))
        val off = PendingIntent.getService(this, 0, Intent(this, BbsService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.bbs_notification)
            .setContentTitle(getString(R.string.bbs_on_title))
            .setContentText(getString(R.string.bbs_on_text))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.bbs_turn_off), off).build())
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL = "goldenage-bbs"
        /** The notice watcher's thread name, for tests of INV-306. */
        const val WATCHER_NAME = "goldenage-bbs-notices"
        /** The off-main-thread starter's name (DEF-02). */
        const val STARTER_NAME = "goldenage-bbs-starter"
        const val NOTIFICATION = 0x0BB5
        const val ACTION_TURN_OFF = "com.goldenageretro.bbs.TURN_OFF"
        private const val WATCH_MS = 1_000L

        /** This device's identity, or null when it cannot be used; set by the app, which owns the Keystore key. */
        @Volatile var identity: ((Context) -> com.goldenageretro.peer.IdentityKey?)? = null

        /** Tests only: a whole engine (a local relay), used instead of [identity]'s real one. */
        @Volatile var factory: ((Context) -> BbsEngine)? = null

        /** Why the BBS could not turn on the last time, for the screen; null after it turned on. */
        @Volatile var problem: Problem? = null
            private set

        /** The engine while the BBS is on, for the screens; null when it is off. */
        @Volatile var current: BbsEngine? = null
            private set

        private val _runningFlow = MutableStateFlow<BbsEngine?>(null)

        /** Reactive stream of the live BBS engine so UI prompts stay completely idle when BBS is off. */
        val runningFlow: StateFlow<BbsEngine?> = _runningFlow.asStateFlow()

        internal fun publishEngine(next: BbsEngine?) {
            current = next
            _runningFlow.value = next
        }

        /**
         * The engine last turned off, until a turn-on finds its worker finished; a turn-on before then is refused
         * (INV-858).
         */
        @Volatile internal var stopping: BbsEngine? = null
            private set

        /** The thread that waits for a turned-off engine's worker, for tests of INV-858. */
        const val CLOSER_NAME = "goldenage-bbs-closer"

        /** True while a BBS turned off is still finishing its last work; a turn-on now would be refused (INV-858). */
        val finishing: Boolean get() = stopping?.stopped == false

        /**
         * Turns the BBS on; call only from a Goldenage screen in front. False when Android refused to start it (it was
         * called from the background on Android 12+), which the screen says rather than trying again unseen.
         */
        fun turnOn(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, BbsService::class.java))
            true
        } catch (_: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (Android 12+) is an IllegalStateException.
            false
        }

        fun turnOff(context: Context) {
            context.stopService(Intent(context, BbsService::class.java))
        }
    }
}
