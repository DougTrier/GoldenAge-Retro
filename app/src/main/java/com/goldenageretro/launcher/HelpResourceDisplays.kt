/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.provider.Settings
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
import kotlinx.coroutines.withContext

internal const val HELP_PANEL_MODE_SETTING = "dual_screen_display_mode"

/** A confirmed live pair, never a durable display ID or an inferred physical top. */
internal data class HelpDisplayPair(val observation: CapabilityObservation, val source: Int,
    val larger: Int, val smaller: Int)

internal object HelpResourceDisplays {
    private fun observe(context: Context, source: Int): HelpDisplayPair? {
        val supported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)
        if (!supported) return null
        val observation = AndroidCapabilityObserver(context).observe()
        val usable = UsableSurfaces.usable(observation)
        val complete = observation.displayOverflow == 0 && usable.size == 2 && usable.any { it.sessionId == source }
        return if (complete && !lowerPanelCovered(context)) pair(observation, source, usable) else null
    }

    /** The observed system single-panel mode can cover a display which Android still reports as On. */
    fun lowerPanelCovered(context: Context): Boolean = try {
        Settings.System.getString(context.contentResolver, HELP_PANEL_MODE_SETTING) == "1"
    } catch (_: SecurityException) {
        false // This optional value is inaccessible on some Android builds.
    }

    private fun pair(observation: CapabilityObservation, source: Int,
        usable: List<DisplayObservation>): HelpDisplayPair? {
        val areas = usable.mapNotNull { display -> area(display)?.let { display.sessionId to it } }
        return areas.takeIf { it.size == 2 && it[0].second != it[1].second }?.let {
            HelpDisplayPair(observation, source, it.maxBy { row -> row.second }.first,
                it.minBy { row -> row.second }.first)
        }
    }

    private fun area(display: DisplayObservation): Long? {
        val awake = (display.state as? Observed.Known)?.value == DisplayState.On
        val mode = (display.currentMode as? Observed.Known)?.value
        return if (awake) mode?.takeIf { it.widthPx > 0 && it.heightPx > 0 }?.let {
            it.widthPx.toLong() * it.heightPx
        } else null
    }

    /** Read only the existing arrangement. Missing, single, unreadable or unmatched choices are not confirmation. */
    suspend fun confirmed(context: Context, source: Int): HelpDisplayPair? = try {
        val pair = observe(context, source)
        if (pair == null) null else {
            val usable = UsableSurfaces.usable(pair.observation)
            val key = Arrangement.configurationKey(usable.map(DisplaySignature::of))
            val digest = DisplayArrangements.configurationDigest(key)
            val allowed = withContext(Dispatchers.IO) {
                val saved = DisplayArrangements.open(context).read(digest)
                val arrangement = saved?.let { ArrangementCodec.decode(it.encoded) }
                arrangement != null && arrangement.layout !is PhysicalLayout.Single &&
                    ArrangementResolver.resolve(pair.observation, listOf(arrangement),
                        gameplayActive = false) is Resolution.Apply
            }
            pair.takeIf { allowed && current(context, it, source) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun current(context: Context, pair: HelpDisplayPair, source: Int): Boolean = try {
        source == pair.source && observe(context, source) == pair
    } catch (_: RuntimeException) {
        false
    }

    fun open(context: Context, catalog: HelpResourcesCatalog, resource: HelpResource, pair: HelpDisplayPair,
        source: Int, settings: Boolean): Boolean {
        if (!current(context, pair, source) || catalog.resource(resource.navigationId) !== resource ||
            !HelpResourceUrls.admitted(resource.url, catalog.approvedHosts)) return false
        val intent = if (settings) Intent(Settings.ACTION_SETTINGS) else
            Intent(Intent.ACTION_VIEW, resource.url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        return CompanionLaunches.startHelp(context, intent, if (settings) pair.larger else pair.smaller)
    }
}
