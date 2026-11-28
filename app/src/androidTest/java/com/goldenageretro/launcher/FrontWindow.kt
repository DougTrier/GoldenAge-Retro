/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.app.ActivityManager
import android.hardware.display.DisplayManager
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap

/**
 * The activity under test in front before a person's real input is injected into its window (baseline 555; QA-09.17;
 * INV-325). Neither the rule nor Compose proves it: `ActivityScenario.launch` (androidx.test core 1.7.0) returns once
 * the activity reaches any steady state, stopped included, and Compose's test registry (ui-test 1.12.1) keeps
 * answering semantic queries for a root that was resumed once, even after it is stopped behind another task. Injected
 * input goes where Android sends it: a touch to display 0 (`MotionEvent.obtain` gives every event
 * `Display.DEFAULT_DISPLAY`; `setDisplayId` is hidden) and a key to the focused window. So before each real input aimed
 * at the activity's own window, [require] proves it is in front: resumed, its window focused, on display 0.
 *
 * Only a launch that never reached the front, watched from its creation and never focused, has its own task brought
 * forward, once (`ActivityManager.AppTask.moveToFront`: no intent is delivered and nothing in the task is cleared).
 * An activity that held the front for earlier input and lost it is a failure of the run, never brought back: the
 * test's own input, the app or Android moved it. One that never held it is a named prerequisite. Each failure says
 * what Android had in front.
 */
internal object FrontWindow {
    /** Where an injected touch lands: `MotionEvent.obtain` makes every event for `Display.DEFAULT_DISPLAY`. */
    const val INPUT_DISPLAY = Display.DEFAULT_DISPLAY

    /** The bound the real-input harnesses already gave the window's focus. */
    const val WAIT_MS = 20_000L

    /** How long a launch is given to reach the front by itself before its own task is brought forward. */
    const val SETTLE_MS = 3_000L

    private const val POLL_MS = 50L
    private const val TAG = "GoldenageFrontWindow"
    private const val EVIDENCE_LINES = 12
    private const val EVIDENCE_WIDTH = 200

    /** What Android says about the activity now, read on its main thread. */
    data class Reading(val state: Lifecycle.State, val focused: Boolean, val display: Int?, val finishing: Boolean,
        val task: Int) {
        /** Resumed, its window focused, on the display injected touches land on, and not finishing. */
        val front: Boolean get() = state == Lifecycle.State.RESUMED && focused && display == INPUT_DISPLAY && !finishing

        override fun toString() =
            "lifecycle $state, window focus $focused, display $display, finishing $finishing, task $task"
    }

    /** The window's focus as far as this process watched it. */
    enum class History { NEVER_FOCUSED, FOCUSED_BEFORE, NOT_WATCHED }

    enum class Verdict { FRONT, WAIT, BRING_FORWARD, PREREQUISITE, LOST }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val lock = Any()
    private val fromLaunch = weakSet()
    private val focusedOnce = weakSet()
    private val listening = weakSet()
    private val heldFront = weakSet()
    private val forwarded = weakSet()
    private var watching = false

    // Held here: the monitor keeps its callbacks only weakly.
    private val callback = ActivityLifecycleCallback { activity, stage -> seen(activity, stage) }

    private fun weakSet(): MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())

    /**
     * Watches every activity's window focus from its creation, once per process. Harnesses call it when they are
     * constructed, before their rule launches the activity, so a launch's whole history is known.
     */
    fun watch() {
        synchronized(lock) {
            if (watching) return
            watching = true
        }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        if (Looper.myLooper() == Looper.getMainLooper()) monitor.addLifecycleCallback(callback)
        else instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
    }

    private fun seen(activity: Activity, stage: Stage) {
        synchronized(lock) {
            if (stage == Stage.PRE_ON_CREATE) fromLaunch += activity
            if (activity in listening) return
            // Peeked, never created: making a decor early could change the window an activity has not set up yet.
            val decor = activity.window?.peekDecorView() ?: return
            listening += activity
            if (activity.hasWindowFocus()) focusedOnce += activity
            decor.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
                if (focused) synchronized(lock) { focusedOnce += activity }
            }
        }
    }

    /** What Android says about [activity] now. */
    fun read(activity: ComponentActivity): Reading {
        var reading: Reading? = null
        instrumentation.runOnMainSync {
            reading = Reading(activity.lifecycle.currentState, activity.hasWindowFocus(), activity.display?.displayId,
                activity.isFinishing, activity.taskId)
        }
        return checkNotNull(reading)
    }

    fun history(activity: Activity): History = synchronized(lock) {
        when (activity) {
            in focusedOnce -> History.FOCUSED_BEFORE
            in fromLaunch -> History.NEVER_FOCUSED
            else -> History.NOT_WATCHED
        }
    }

    /** Whether [activity]'s own task was brought forward by [require]. */
    fun broughtForward(activity: Activity): Boolean = synchronized(lock) { activity in forwarded }

    /**
     * The rule itself, kept apart for its forced reds: what to do with [reading] after [waited] of [waitMs] ms, for an
     * activity that [held] the front for earlier input or not, with its [history] and whether its task was already
     * [forward]ed. A task is brought forward only for a first input, only once, only on the input display, and only
     * when its window never had focus since launch, so nothing a test or the app did is ever undone.
     */
    fun verdict(reading: Reading, held: Boolean, history: History, forward: Boolean, waited: Long, waitMs: Long) =
        when {
            reading.front -> Verdict.FRONT
            !held && history == History.NEVER_FOCUSED && !forward && reading.display == INPUT_DISPLAY &&
                !reading.finishing && waited >= SETTLE_MS -> Verdict.BRING_FORWARD
            waited < waitMs -> Verdict.WAIT
            held -> Verdict.LOST
            else -> Verdict.PREREQUISITE
        }

    /**
     * Before a real input, [what], aimed at [activity]'s own window: returns once the activity is in front, waiting up
     * to [waitMs]. Otherwise it throws: a front held earlier and lost is a failure, a front never held a prerequisite.
     * Called on the test's thread; it never requests focus and never moves anything but the never-focused launch above.
     */
    fun require(activity: ComponentActivity, what: String, waitMs: Long = WAIT_MS) {
        watch()
        val start = SystemClock.uptimeMillis()
        while (true) {
            val reading = read(activity)
            val waited = SystemClock.uptimeMillis() - start
            val held = synchronized(lock) { activity in heldFront }
            when (verdict(reading, held, history(activity), broughtForward(activity), waited, waitMs)) {
                Verdict.FRONT -> {
                    synchronized(lock) {
                        heldFront += activity
                        focusedOnce += activity
                    }
                    if (!held) Log.i(TAG, "in front for its first input, $what, after $waited ms: $reading")
                    return
                }
                Verdict.WAIT -> SystemClock.sleep(POLL_MS)
                Verdict.BRING_FORWARD -> bringForward(activity, reading, what)
                Verdict.LOST -> throw AssertionError(lost(what, reading, waitMs, evidence()))
                Verdict.PREREQUISITE -> throw AssertionError(
                    prerequisite(what, reading, history(activity), broughtForward(activity), waitMs, evidence()))
            }
        }
    }

    private fun bringForward(activity: Activity, reading: Reading, what: String) {
        synchronized(lock) { forwarded += activity }
        val moved = try {
            val own = activity.getSystemService(ActivityManager::class.java)?.appTasks
                ?.firstOrNull { it.taskInfo?.taskId == reading.task }
            own?.moveToFront()
            own != null
        } catch (_: IllegalArgumentException) {
            false // The task went away while it was being read.
        } catch (_: SecurityException) {
            false
        }
        // A refusal is Android's own log line ("moveTaskToFront blocked"); the next reading decides either way.
        Log.w(TAG, "never in front since launch before $what ($reading); its own task brought forward: $moved")
    }

    fun prerequisite(what: String, reading: Reading, history: History, forward: Boolean, waitMs: Long,
        evidence: String) =
        "prerequisite: the activity under test was never in front (resumed, its window focused, on display " +
            "$INPUT_DISPLAY where injected touches land) for its first real input, $what, within $waitMs ms. Read: " +
            "$reading. Since launch: ${since(history, forward)}. Android: $evidence"

    private fun since(history: History, forward: Boolean) = when (history) {
        History.NEVER_FOCUSED -> "its window never had focus" +
            if (forward) "; its own task was brought forward once" else "; not brought forward"
        History.FOCUSED_BEFORE -> "its window had focus, then lost it before this input (not brought forward)"
        History.NOT_WATCHED -> "not watched from its launch (not brought forward)"
    }

    fun lost(what: String, reading: Reading, waitMs: Long, evidence: String) =
        "the activity under test held the front for earlier real input and lost it before $what, not back within " +
            "$waitMs ms: the test's own input, the app or Android moved it (on Android 12+ Back at the root of a task " +
            "started as a launcher entry sends that task behind). Read: $reading. Android: $evidence"

    /** What Android has in front now, read through the shell; a read that fails says so. */
    private fun evidence(): String = try {
        val focus = shell("dumpsys window").lineSequence()
            .filter { "mTopFocusedDisplayId" in it || "mCurrentFocus" in it || "mFocusedApp" in it }
        val resumed = shell("dumpsys activity activities").lineSequence().filter { "ResumedActivity" in it }
        val displays = instrumentation.targetContext.getSystemService(DisplayManager::class.java)?.displays
            ?.map { it.displayId }
        val overlay = shell("settings get global overlay_display_devices").trim()
        (focus + resumed).map { it.trim().take(EVIDENCE_WIDTH) }.distinct().take(EVIDENCE_LINES)
            .joinToString(" | ") + " | displays $displays | overlay_display_devices=$overlay"
    } catch (failure: IOException) {
        "its window state could not be read: $failure"
    } catch (failure: IllegalStateException) {
        "its window state could not be read: $failure"
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /**
     * For [FrontWindowTest] only: [activity]'s record becomes a launch watched from its creation whose window never had
     * focus and never held the front, the history of a launch that never reached the front.
     */
    fun forgetFocus(activity: Activity) {
        synchronized(lock) {
            fromLaunch += activity
            focusedOnce -= activity
            heldFront -= activity
            forwarded -= activity
        }
    }
}
