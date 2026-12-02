/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.update

import android.content.Context
import android.os.SystemClock
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class UpdateNoticeState(val enabled: Boolean = true, val release: ReleaseFeed.Release? = null,
    val nextCheckAt: Long = 0)

/** Availability only: no APK, installer, background service, timer or operating-system notification. */
internal object UpdateNotices {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val policy = UpdateNoticePolicy(BuildConfig.VERSION_CODE.toLong())
    private val mutable = MutableStateFlow(UpdateNoticeState())
    val state: StateFlow<UpdateNoticeState> = mutable

    private fun prefs(context: Context) = context.getSharedPreferences("update-notices", Context.MODE_PRIVATE)
    private fun read(context: Context) {
        val saved = prefs(context)
        policy.preferences(saved.getBoolean("enabled", true), saved.getLong("dismissed-through", 0))
    }
    private fun publish() { mutable.value = UpdateNoticeState(policy.enabled, policy.visible(true),
        policy.nextCheckAt) }

    fun nextDelay(): Long = (state.value.nextCheckAt - SystemClock.elapsedRealtime()).coerceAtLeast(1_000)

    /** Called by a resumed and focused main surface. IO can finish quietly after focus leaves. */
    fun foreground(context: Context, stillForeground: () -> Boolean): Job? {
        val source = UpdateFeed.source ?: return null
        val app = context.applicationContext
        return scope.launch {
            lock.withLock {
                read(app)
                val active = withContext(Dispatchers.Main.immediate) { stillForeground() }
                if (!policy.begin(SystemClock.elapsedRealtime(), foreground = active)) { publish(); return@withLock }
                publish()
                val downloader = UpdateDownloader(UpdateDownloader.directory(app), AppProviderPauses.client(app))
                // Existing strict feed bounds/source checks and provider pauses also apply to availability checks.
                when (val result = downloader.latest(source)) {
                    is Fetched.Ok -> policy.answer(result.value)
                    is Fetched
                        .Failed -> Unit // Offline, rate-limited and malformed replies stay quiet; no immediate retry.
                }
                publish()
            }
        }
    }

    /** Settings reads the preference without initiating a network check. */
    fun settingsOpened(context: Context) {
        val app = context.applicationContext
        scope.launch { lock.withLock { read(app); publish() } }
    }

    /** A failed durable write leaves the notice available so the person can retry. */
    suspend fun dismiss(context: Context, code: Long, never: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            read(context)
            val edit = prefs(context).edit().putLong("dismissed-through", maxOf(policy.dismissedThrough, code))
            if (never) edit.putBoolean("enabled", false)
            val saved = edit.commit()
            if (saved) { read(context); publish() }
            saved
        }
    }

    suspend fun setEnabled(context: Context, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val saved = prefs(context).edit().putBoolean("enabled", enabled).commit()
            if (saved) { read(context); publish() }
            saved
        }
    }
}
