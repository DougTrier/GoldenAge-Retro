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
import android.app.ActivityOptions
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.DisplayObservation
import com.goldenageretro.hardware.DisplayState
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Resolution
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext

/**406: size chooses an initial content role only; it never infers the physical top or rewrites a choice. */
internal fun initialLargerMain(observation: CapabilityObservation, current: Int): Int? {
    val usable = UsableSurfaces.usable(observation)
    val completePair = observation.displayOverflow == 0 && usable.size == 2
    val sourcePresent = usable.any { it.sessionId == current }
    if (!completePair || !sourcePresent) return null
    val areas = usable.mapNotNull { display -> awakePixelArea(display)?.let { display.sessionId to it } }
    return areas.takeIf { it.size == 2 && it[0].second != it[1].second }
        ?.maxBy { it.second }?.first?.takeIf { it != current }
}

private fun awakePixelArea(display: DisplayObservation): Long? {
    val awake = (display.state as? Observed.Known)?.value == DisplayState.On
    val mode = (display.currentMode as? Observed.Known)?.value
    return if (awake) mode?.takeIf { it.widthPx > 0 && it.heightPx > 0 }?.let {
        it.widthPx.toLong() * it.heightPx
    } else null
}

/** Exact read/placement basis; unrelated late observations cannot silently change the destination. */
private data class InitialMainTarget(val observation: CapabilityObservation, val source: Int,
    val configurationDigest: String)

private fun initialTarget(activity: MainActivity): InitialMainTarget? = try {
    val observation = AndroidCapabilityObserver(activity).observe()
    val usable = UsableSurfaces.usable(observation)
    val source = activity.display?.displayId
    val completePair = observation.displayOverflow == 0 && usable.size == 2
    val sourcePresent = usable.any { it.sessionId == source }
    val awake = usable.all { (it.state as? Observed.Known)?.value == DisplayState.On }
    if (!completePair || !sourcePresent || !awake) null
    else {
        val key = Arrangement.configurationKey(usable.map(DisplaySignature::of))
        InitialMainTarget(observation, requireNotNull(source), DisplayArrangements.configurationDigest(key))
    }
} catch (_: RuntimeException) { null }

private fun savedLibraryDisplay(observation: CapabilityObservation, encoded: String): Int? =
    ArrangementCodec.decode(encoded)?.let { arrangement ->
        if (arrangement.layout is PhysicalLayout.Single) null
        else {
            val resolved = ArrangementResolver.resolve(observation, listOf(arrangement),
                gameplayActive = false) as? Resolution.Apply
            resolved?.assignment?.get(arrangement.roles.libraryOn)
        }
    }

/** A setup question can name only two distinct, awake displays in this exact hardware session. */
internal fun setupScreenPair(observation: CapabilityObservation): Map<Int, DisplaySignature>? {
    val usable = UsableSurfaces.usable(observation)
    if (observation.displayOverflow != 0 || usable.size != 2 ||
        usable.any { (it.state as? Observed.Known)?.value != DisplayState.On }) return null
    val pair = usable.associate { it.sessionId to DisplaySignature.of(it) }
    return pair.takeIf { it.values.toSet().size == 2 }
}

/** Resolve a just-acknowledged setup choice once. Never guess after a screen has left or been replaced. */
internal fun setupLibraryDisplay(observation: CapabilityObservation, source: Int, saved: Arrangement): Int? {
    val pair = setupScreenPair(observation) ?: return null
    if (source !in pair || saved.configurationKey != Arrangement.configurationKey(pair.values)) return null
    val applied = ArrangementResolver.resolve(observation, listOf(saved), gameplayActive = false) as? Resolution.Apply
    return applied?.assignment?.get(saved.roles.libraryOn)?.takeUnless { it == source }
}

/**
 * One foreground entry opportunity. A late read, interaction, stop or focus loss retires it;
 * a recreated foreground instance reads saved roles afresh, never an old activation or absent default.
 * The original task remains the safe fallback.
 */
internal class InitialMainPlacement(private val activity: MainActivity) {
    private var eligible = false
    private var allowDefault = false
    private var read: Job? = null
    private var readOwner: Any? = null
    fun enableStart(ordinary: Boolean, fresh: Boolean) {
        retire()
        eligible = ordinary
        allowDefault = ordinary && fresh
    }

    fun enableLauncherEntry() {
        retire()
        eligible = true
        allowDefault = false
    }

    fun retire() {
        eligible = false
        readOwner = null
        read?.cancel()
        read = null
    }

    private fun foreground() = activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun applyConfirmed(saved: Arrangement) {
        retire()
        if (!foreground()) return
        val target = initialTarget(activity) ?: return
        val destination = setupLibraryDisplay(target.observation, target.source, saved) ?: return
        try {
            launchOn(destination)
        } catch (_: RuntimeException) {
            // Android can withdraw the destination between observation and launch. Keep the current task.
        }
    }

    fun consider() {
        if (!eligible || read != null || !foreground()) return
        // Consume once: later topology events cannot replay an entry.
        eligible = false
        val target = initialTarget(activity) ?: return
        val defaultAllowed = allowDefault
        val owner = Any()
        readOwner = owner
        read = activity.lifecycleScope.launch {
            try {
                route(target, defaultAllowed, owner)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Read or platform refusal retains the working task; a start call is not placement proof.
            } finally {
                if (readOwner === owner) {
                    readOwner = null
                    read = null
                }
            }
        }
    }

    private fun stillCurrent(target: InitialMainTarget): Boolean {
        val sameSource = activity.display?.displayId == target.source
        val sameDisplays = AndroidCapabilityObserver(activity).observe().displays == target.observation.displays
        return foreground() && sameSource && sameDisplays
    }

    private suspend fun route(target: InitialMainTarget, defaultAllowed: Boolean, owner: Any) {
        val destination = withContext(Dispatchers.IO) {
            val saved = DisplayArrangements.open(activity).read(target.configurationDigest)
            if (saved == null) {
                if (defaultAllowed) initialLargerMain(target.observation, target.source) else null
            } else {
                savedLibraryDisplay(target.observation, saved.encoded)
            }
        }
        currentCoroutineContext().ensureActive()
        if (destination == null || destination == target.source) return
        if (readOwner === owner && stillCurrent(target)) {
            launchOn(destination)
        }
    }

    private fun launchOn(destination: Int) {
        // Component-only reuse cannot replay a Home request, BBS notice or game launch payload.
        val intent = Intent(activity, MainActivity::class.java)
        val manager = activity.getSystemService(ActivityManager::class.java)
        if (manager?.isActivityStartAllowedOnDisplay(activity, destination, intent) == true) {
            activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(destination).toBundle())
        }
    }
}
