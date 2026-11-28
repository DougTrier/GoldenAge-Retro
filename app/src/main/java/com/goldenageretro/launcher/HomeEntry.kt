/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.app.ActivityManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import java.lang.ref.WeakReference

/**
 * Navigation headers only. Extras/data never become authority, and headers cannot confer the Home role. The arriving
 * intent itself is read in one place, [incomingNavigation] (IMP-17.03), which asks this.
 */
internal fun homeNavigationRequest(roleHeld: Boolean, action: String?, categories: Set<String>): Boolean =
    roleHeld && action == "android.intent.action.MAIN" && "android.intent.category.HOME" in categories

/**412: main-thread lifecycle entries only; Android may create Home beside a normal singleTask entry. */
internal object HomeEntries {
    private val entries = mutableListOf<WeakReference<MainActivity>>()
    private val transfers = mutableListOf<HomeEntryTransfer>()

    fun register(entry: MainActivity, home: Boolean): HomeEntryTransfer? {
        entries.removeAll { it.get()?.isDestroyed != false }
        val prior = entries.mapNotNull { it.get() }.filter {
            it !== entry && !it.isFinishing && !it.isChangingConfigurations
        }.singleOrNull()
        entries.add(WeakReference(entry))
        return if (home && prior != null) HomeEntryTransfer(entry, prior).also { transfers.add(it) } else null
    }

    fun focused(entry: MainActivity) {
        transfers.toList().forEach { it.ownerFocused(entry) }
        transfers.removeAll { it.retired }
    }

    fun remove(entry: MainActivity) {
        entries.removeAll { it.get() == null || it.get() === entry }
        transfers.toList().forEach { it.destroyed(entry) }
        transfers.removeAll { it.retired }
    }
}

/**
 * One explicit foreground Home request; a live owner must acknowledge actual focus before retirement.
 *
 * Android 11 (October 14, INV-184, INV-186): for a few seconds after a Home press Android 11 refuses to bring any task
 * to the front ("Move to front request ... stopped"), and a Main started from another launcher's icon lives in an
 * ordinary task that can never become the Home task. There the Home entry stays as the one instance and the original's
 * task is removed; moving the original forward would be refused now and repeated at every later Home press. Android
 * 12 and later let the app in front move its own task, and keep the original as before. On any version, a move not
 * acknowledged within [MOVE_BOUND_MS] starts the Home entry, so Home never waits on a move that will not come.
 */
internal class HomeEntryTransfer(entry: MainActivity, owner: MainActivity) {
    private val entry = WeakReference(entry)
    private val owner = WeakReference(owner)
    private val taskId = owner.taskId
    private var requested = false
    var retired = false
        private set

    private fun foreground(activity: MainActivity) = !activity.isFinishing && !activity.isDestroyed &&
        activity.hasWindowFocus() && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun consider() {
        if (retired || requested) return
        val incoming = entry.get() ?: return
        if (!foreground(incoming)) return
        val original = owner.get()
        if (!incoming.currentHomeRequest() || original == null || original.isDestroyed || original.isFinishing ||
            original.isChangingConfigurations || original.taskId != taskId) {
            fallback(); return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) { replaceOwner(original); return }
        try {
            val task = incoming.getSystemService(ActivityManager::class.java)?.appTasks?.singleOrNull {
                val info = it.taskInfo
                info?.taskId == taskId && info.baseIntent.component == original.componentName
            }
            if (task == null) { fallback(); return }
            requested = true
            original.acceptHomeNavigation()
            task.moveToFront()
            // A refused move is silent: unacknowledged within the bound, the Home entry starts as it would alone.
            incoming.window.decorView.postDelayed({ if (!retired) fallback() }, MOVE_BOUND_MS)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            fallback()
        }
    }

    fun ownerFocused(activity: MainActivity) {
        if (retired || !requested || owner.get() !== activity || !foreground(activity)) return
        val incoming = entry.get() ?: return
        if (!incoming.currentHomeRequest() || activity.taskId != taskId) { fallback(); return }
        retired = true
        incoming.finish() // Only the redundant entry; the existing Library and external emulator stay alive.
    }

    fun destroyed(activity: MainActivity) {
        if (entry.get() === activity) retired = true
        else if (owner.get() === activity && !retired) fallback()
    }

    private fun fallback() {
        retired = true
        entry.get()?.resumeOrdinaryHomeStartup()
    }

    /** Android 11: the Home entry is the one instance; the original's task goes, its process and the Library stay. */
    private fun replaceOwner(original: MainActivity) {
        retired = true
        original.finishAndRemoveTask()
        entry.get()?.resumeOrdinaryHomeStartup()
    }

    companion object {
        /** Long enough for a permitted move to show the original (it takes well under a second); never a dead end. */
        const val MOVE_BOUND_MS = 2_000L
    }
}
