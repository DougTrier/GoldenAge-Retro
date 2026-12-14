/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.goldenageretro.launcher.HapticIntensity

/** Selects whether Discover opens the mechanical Time Machine or Classic Discover. */
internal enum class DiscoverPresentationMode(val storageKey: String) {
    TIME_MACHINE("time_machine"),
    CLASSIC_DISCOVER("classic"),
    ;

    fun next(): DiscoverPresentationMode = when (this) {
        TIME_MACHINE -> CLASSIC_DISCOVER
        CLASSIC_DISCOVER -> TIME_MACHINE
    }

    companion object {
        fun fromStorage(raw: String?): DiscoverPresentationMode =
            entries.firstOrNull { it.storageKey == raw } ?: TIME_MACHINE
    }
}

/** Controls warp cinematic pacing & motion intensity. */
internal enum class TimeMachineCinematicMode(val storageKey: String, val totalWarpMs: Long) {
    FULL("full", 3_900L),
    REDUCED("reduced", 1_800L),
    INSTANT("instant", 0L),
    ;

    fun next(): TimeMachineCinematicMode = when (this) {
        FULL -> REDUCED
        REDUCED -> INSTANT
        INSTANT -> FULL
    }

    companion object {
        fun fromStorage(raw: String?): TimeMachineCinematicMode =
            entries.firstOrNull { it.storageKey == raw } ?: FULL
    }
}

/** Dual-screen display placement preference for the Time Machine console. */
internal enum class TimeMachinePlacement(val storageKey: String) {
    AUTO("auto"),
    PRIMARY("primary"),
    SECONDARY("secondary"),
    ;

    fun next(): TimeMachinePlacement = when (this) {
        AUTO -> SECONDARY
        SECONDARY -> PRIMARY
        PRIMARY -> AUTO
    }

    companion object {
        fun fromStorage(raw: String?): TimeMachinePlacement =
            entries.firstOrNull { it.storageKey == raw } ?: AUTO
    }
}

/** Newspaper historical perspective mode. */
internal enum class NewspaperEditionMode(val storageKey: String) {
    YEAR_IN_REVIEW("year_in_review"),
    POINT_IN_TIME("point_in_time"),
    ;

    fun next(): NewspaperEditionMode = when (this) {
        YEAR_IN_REVIEW -> POINT_IN_TIME
        POINT_IN_TIME -> YEAR_IN_REVIEW
    }

    companion object {
        fun fromStorage(raw: String?): NewspaperEditionMode =
            entries.firstOrNull { it.storageKey == raw } ?: YEAR_IN_REVIEW
    }
}

/** Persistent preferences for Discover: The Time Machine & Interactive Newspaper. */
internal data class TimeMachineConfig(
    val discoverMode: DiscoverPresentationMode = DiscoverPresentationMode.TIME_MACHINE,
    val cinematicMode: TimeMachineCinematicMode = TimeMachineCinematicMode.FULL,
    val placement: TimeMachinePlacement = TimeMachinePlacement.AUTO,
    val mechanicalSounds: Boolean = true,
    val warpAudio: Boolean = true,
    val soundVolume: Float = 0.80f,
    val hapticsEnabled: Boolean = true,
    val hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM,
    val ambientAnimation: Boolean = true,
    val gaugeAnimation: Boolean = true,
    val easterEggsEnabled: Boolean = true,
    val skipRepeatedEasterEggs: Boolean = false,
    val respectReducedMotion: Boolean = true,
    val reducedFlashing: Boolean = false,
    val newspaperEditionMode: NewspaperEditionMode = NewspaperEditionMode.YEAR_IN_REVIEW,
    val newspaperOnlineEnrichment: Boolean = true,
    val newspaperPaperSounds: Boolean = true,
    val newspaperCacheLimitMb: Int = 100,
)

internal object TimeMachineSettingsStore {
    private const val PREFS_NAME = "goldenage-time-machine"
    private const val KEY_MODE = "discover_mode"
    private const val KEY_CINEMATIC = "cinematic_mode"
    private const val KEY_PLACEMENT = "placement"
    private const val KEY_MECH_SOUNDS = "mech_sounds"
    private const val KEY_WARP_AUDIO = "warp_audio"
    private const val KEY_VOLUME = "sound_volume"
    private const val KEY_HAPTICS = "haptics_enabled"
    private const val KEY_HAPTIC_INT = "haptic_intensity"
    private const val KEY_AMBIENT = "ambient_animation"
    private const val KEY_GAUGES = "gauge_animation"
    private const val KEY_EASTER_EGGS = "easter_eggs"
    private const val KEY_SKIP_REPEAT = "skip_repeat_eggs"
    private const val KEY_REDUCED_MOTION = "reduced_motion"
    private const val KEY_REDUCED_FLASH = "reduced_flashing"
    private const val KEY_NP_MODE = "np_edition_mode"
    private const val KEY_NP_ONLINE = "np_online_enrichment"
    private const val KEY_NP_SOUNDS = "np_paper_sounds"
    private const val KEY_NP_CACHE_MB = "np_cache_mb"

    private var live by mutableStateOf<TimeMachineConfig?>(null)

    fun config(context: Context): TimeMachineConfig {
        live?.let { return it }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = TimeMachineConfig(
            discoverMode = DiscoverPresentationMode.fromStorage(prefs.getString(KEY_MODE, null)),
            cinematicMode = TimeMachineCinematicMode.fromStorage(prefs.getString(KEY_CINEMATIC, null)),
            placement = TimeMachinePlacement.fromStorage(prefs.getString(KEY_PLACEMENT, null)),
            mechanicalSounds = prefs.getBoolean(KEY_MECH_SOUNDS, true),
            warpAudio = prefs.getBoolean(KEY_WARP_AUDIO, true),
            soundVolume = prefs.getFloat(KEY_VOLUME, 0.80f).coerceIn(0f, 1f),
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
            hapticIntensity = HapticIntensity.fromStorage(prefs.getString(KEY_HAPTIC_INT, null)),
            ambientAnimation = prefs.getBoolean(KEY_AMBIENT, true),
            gaugeAnimation = prefs.getBoolean(KEY_GAUGES, true),
            easterEggsEnabled = prefs.getBoolean(KEY_EASTER_EGGS, true),
            skipRepeatedEasterEggs = prefs.getBoolean(KEY_SKIP_REPEAT, false),
            respectReducedMotion = prefs.getBoolean(KEY_REDUCED_MOTION, true),
            reducedFlashing = prefs.getBoolean(KEY_REDUCED_FLASH, false),
            newspaperEditionMode = NewspaperEditionMode.fromStorage(prefs.getString(KEY_NP_MODE, null)),
            newspaperOnlineEnrichment = prefs.getBoolean(KEY_NP_ONLINE, true),
            newspaperPaperSounds = prefs.getBoolean(KEY_NP_SOUNDS, true),
            newspaperCacheLimitMb = prefs.getInt(KEY_NP_CACHE_MB, 100).coerceIn(25, 500),
        )
        live = loaded
        return loaded
    }

    fun update(context: Context, transform: (TimeMachineConfig) -> TimeMachineConfig) {
        val next = transform(config(context))
        live = next
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            putString(KEY_MODE, next.discoverMode.storageKey)
            putString(KEY_CINEMATIC, next.cinematicMode.storageKey)
            putString(KEY_PLACEMENT, next.placement.storageKey)
            putBoolean(KEY_MECH_SOUNDS, next.mechanicalSounds)
            putBoolean(KEY_WARP_AUDIO, next.warpAudio)
            putFloat(KEY_VOLUME, next.soundVolume)
            putBoolean(KEY_HAPTICS, next.hapticsEnabled)
            putString(KEY_HAPTIC_INT, next.hapticIntensity.storageKey)
            putBoolean(KEY_AMBIENT, next.ambientAnimation)
            putBoolean(KEY_GAUGES, next.gaugeAnimation)
            putBoolean(KEY_EASTER_EGGS, next.easterEggsEnabled)
            putBoolean(KEY_SKIP_REPEAT, next.skipRepeatedEasterEggs)
            putBoolean(KEY_REDUCED_MOTION, next.respectReducedMotion)
            putBoolean(KEY_REDUCED_FLASH, next.reducedFlashing)
            putString(KEY_NP_MODE, next.newspaperEditionMode.storageKey)
            putBoolean(KEY_NP_ONLINE, next.newspaperOnlineEnrichment)
            putBoolean(KEY_NP_SOUNDS, next.newspaperPaperSounds)
            putInt(KEY_NP_CACHE_MB, next.newspaperCacheLimitMb.coerceIn(25, 500))
        }
    }

    @Composable
    fun rememberConfig(): TimeMachineConfig {
        val context = LocalContext.current.applicationContext
        return live ?: config(context)
    }
}
