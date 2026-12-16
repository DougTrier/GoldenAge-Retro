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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    /** MusicBrainz + Cover Art Archive lookup (ON by default with off-switch; offline local art always works). */
    val onlineArtEnabled: Boolean = true,
    /** Configurable byte cap for persistent online-derived artwork cache (default 100 MB; never caps user overrides). */
    val artCacheCapBytes: Long = HopArtworkStore.DEFAULT_BYTE_CAP,
    /** Optional low-angle brushed-silver close-up listening view (false = classic walnut overhead default). */
    val lowAngleView: Boolean = false,
    /** Acrylic dust cover closed over the low-angle turntable chassis (true = closed, false = lifted open). */
    val dustCoverClosed: Boolean = false,
    /** Active listening presentation inside The Hop (Vinyl / CD / Tape); all share one single playback engine. */
    val deckMode: HopDeckMode = HopDeckMode.VINYL,
    /** Graphics quality / adaptive performance governor mode (`AUTO` targets 60fps with hysteresis). */
    val qualityMode: HopQualityMode = HopQualityMode.AUTO,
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
    private const val KEY_ONLINE_ART = "online-art-enabled"
    private const val KEY_ART_CACHE_CAP = "art-cache-cap-bytes"
    private const val KEY_LOW_ANGLE = "low-angle-view"
    private const val KEY_DUST_COVER = "dust-cover-closed"
    private const val KEY_DECK_MODE = "deck-mode"
    private const val KEY_QUALITY_MODE = "quality-mode"
    val ART_CACHE_CAP_CHOICES = listOf(50L * 1024 * 1024, 100L * 1024 * 1024, 250L * 1024 * 1024)
    @Volatile
    private var stateFlow: MutableStateFlow<HopSettings>? = null

    fun flow(context: Context): StateFlow<HopSettings> =
        (stateFlow ?: synchronized(this) {
            stateFlow ?: MutableStateFlow(load(context)).also { stateFlow = it }
        }).asStateFlow()

    fun load(context: Context): HopSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cap = prefs.getLong(KEY_ART_CACHE_CAP, HopArtworkStore.DEFAULT_BYTE_CAP)
            .takeIf { it in ART_CACHE_CAP_CHOICES } ?: HopArtworkStore.DEFAULT_BYTE_CAP
        val mode = prefs.getString(KEY_DECK_MODE, HopDeckMode.VINYL.name)
            ?.let { raw -> HopDeckMode.entries.firstOrNull { it.name == raw } }
            ?: HopDeckMode.VINYL
        val quality = prefs.getString(KEY_QUALITY_MODE, HopQualityMode.AUTO.name)
            ?.let { raw -> HopQualityMode.entries.firstOrNull { it.name == raw } }
            ?: HopQualityMode.AUTO
        return HopSettings(
            crackleEnabled = prefs.getBoolean(KEY_CRACKLE_ON, true),
            crackleIntensity = prefs.getFloat(KEY_CRACKLE_LEVEL, 0.30f).coerceIn(0f, 1f),
            mechanicalSfxEnabled = prefs.getBoolean(KEY_SFX_ON, true),
            authenticVinylDefault = prefs.getBoolean(KEY_AUTHENTIC, true),
            autoDropOnLoad = prefs.getBoolean(KEY_AUTO_DROP, true),
            autoReturnTonearm = prefs.getBoolean(KEY_AUTO_RETURN, true),
            backgroundPlayback = prefs.getBoolean(KEY_BACKGROUND, false),
            onlineArtEnabled = prefs.getBoolean(KEY_ONLINE_ART, true),
            artCacheCapBytes = cap,
            lowAngleView = prefs.getBoolean(KEY_LOW_ANGLE, false),
            dustCoverClosed = prefs.getBoolean(KEY_DUST_COVER, false),
            deckMode = mode,
            qualityMode = quality,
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
            putBoolean(KEY_ONLINE_ART, settings.onlineArtEnabled)
            putLong(KEY_ART_CACHE_CAP, settings.artCacheCapBytes)
            putBoolean(KEY_LOW_ANGLE, settings.lowAngleView)
            putBoolean(KEY_DUST_COVER, settings.dustCoverClosed)
            putString(KEY_DECK_MODE, settings.deckMode.name)
            putString(KEY_QUALITY_MODE, settings.qualityMode.name)
        }
        stateFlow?.value = settings
    }
}
