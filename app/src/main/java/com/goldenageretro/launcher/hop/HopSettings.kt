/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import androidx.core.content.edit

/**
 * Persisted user preferences for The Hop record player.
 *
 * Stored in the dedicated `goldenage-hop` preferences file so turntable behavior (crackle, mechanical SFX,
 * authentic vinyl physics, auto-drop, auto-return, and background playback) survives restarts and upgrades.
 */
internal data class HopSettings(
    val crackleEnabled: Boolean = true,
    val crackleIntensity: Float = 0.30f,
    val mechanicalSfxEnabled: Boolean = true,
    val authenticVinylDefault: Boolean = true,
    val autoDropOnLoad: Boolean = true,
    val autoReturnTonearm: Boolean = true,
    val backgroundPlayback: Boolean = false,
)

internal object HopSettingsStore {
    private const val PREFS = "goldenage-hop"
    private const val KEY_CRACKLE_ON = "crackle-enabled"
    private const val KEY_CRACKLE_LEVEL = "crackle-intensity"
    private const val KEY_SFX_ON = "mechanical-sfx-enabled"
    private const val KEY_AUTHENTIC = "authentic-vinyl-default"
    private const val KEY_AUTO_DROP = "auto-drop-on-load"
    private const val KEY_AUTO_RETURN = "auto-return-tonearm"
    private const val KEY_BACKGROUND = "background-playback"

    fun load(context: Context): HopSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return HopSettings(
            crackleEnabled = prefs.getBoolean(KEY_CRACKLE_ON, true),
            crackleIntensity = prefs.getFloat(KEY_CRACKLE_LEVEL, 0.30f).coerceIn(0f, 1f),
            mechanicalSfxEnabled = prefs.getBoolean(KEY_SFX_ON, true),
            authenticVinylDefault = prefs.getBoolean(KEY_AUTHENTIC, true),
            autoDropOnLoad = prefs.getBoolean(KEY_AUTO_DROP, true),
            autoReturnTonearm = prefs.getBoolean(KEY_AUTO_RETURN, true),
            backgroundPlayback = prefs.getBoolean(KEY_BACKGROUND, false),
        )
    }

    fun save(context: Context, settings: HopSettings) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_CRACKLE_ON, settings.crackleEnabled)
            putFloat(KEY_CRACKLE_LEVEL, settings.crackleIntensity.coerceIn(0f, 1f))
            putBoolean(KEY_SFX_ON, settings.mechanicalSfxEnabled)
            putBoolean(KEY_AUTHENTIC, settings.authenticVinylDefault)
            putBoolean(KEY_AUTO_DROP, settings.autoDropOnLoad)
            putBoolean(KEY_AUTO_RETURN, settings.autoReturnTonearm)
            putBoolean(KEY_BACKGROUND, settings.backgroundPlayback)
        }
    }
}
