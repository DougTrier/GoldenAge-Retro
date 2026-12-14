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

package com.goldenageretro.bbs.android.ui.modem

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.goldenageretro.bbs.ModemPresentationMode
import com.goldenageretro.bbs.ModemTimingProfile

/** Immutable snapshot of all synchronized vintage Smartmodem preferences. */
internal data class ModemConfig(
    val enabled: Boolean = true,
    val presentation: ModemPresentationMode = ModemPresentationMode.AUTO,
    val timingProfile: ModemTimingProfile = ModemTimingProfile.AUTHENTIC,
    val soundsEnabled: Boolean = true,
    val volume: Float = 0.85f,
    val incomingRingEnabled: Boolean = true,
    val handshakeSoundsEnabled: Boolean = true,
    val disconnectSoundsEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val showWhileConnected: Boolean = true,
    val showRealActivity: Boolean = true,
    val autoHideSingleScreen: Boolean = true,
    val respectReducedMotion: Boolean = true,
)

/** Persistent SharedPreferences store for vintage Hayes Smartmodem BBS settings. */
internal object ModemSettingsStore {
    private const val PREFS_NAME = "goldenage-bbs-modem"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRESENTATION = "presentation"
    private const val KEY_TIMING = "timing_profile"
    private const val KEY_SOUNDS = "sounds_enabled"
    private const val KEY_VOLUME = "volume"
    private const val KEY_INCOMING_RING = "incoming_ring"
    private const val KEY_HANDSHAKE_SOUND = "handshake_sound"
    private const val KEY_DISCONNECT_SOUND = "disconnect_sound"
    private const val KEY_HAPTICS = "haptics_enabled"
    private const val KEY_SHOW_CONNECTED = "show_while_connected"
    private const val KEY_REAL_ACTIVITY = "show_real_activity"
    private const val KEY_AUTO_HIDE_SINGLE = "auto_hide_single"
    private const val KEY_REDUCED_MOTION = "respect_reduced_motion"

    private var live by mutableStateOf<ModemConfig?>(null)

    fun config(context: Context): ModemConfig {
        live?.let { return it }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = ModemConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            presentation = ModemPresentationMode.fromStorage(prefs.getString(KEY_PRESENTATION, null)),
            timingProfile = ModemTimingProfile.fromStorage(prefs.getString(KEY_TIMING, null)),
            soundsEnabled = prefs.getBoolean(KEY_SOUNDS, true),
            volume = prefs.getFloat(KEY_VOLUME, 0.85f).coerceIn(0f, 1f),
            incomingRingEnabled = prefs.getBoolean(KEY_INCOMING_RING, true),
            handshakeSoundsEnabled = prefs.getBoolean(KEY_HANDSHAKE_SOUND, true),
            disconnectSoundsEnabled = prefs.getBoolean(KEY_DISCONNECT_SOUND, true),
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
            showWhileConnected = prefs.getBoolean(KEY_SHOW_CONNECTED, true),
            showRealActivity = prefs.getBoolean(KEY_REAL_ACTIVITY, true),
            autoHideSingleScreen = prefs.getBoolean(KEY_AUTO_HIDE_SINGLE, true),
            respectReducedMotion = prefs.getBoolean(KEY_REDUCED_MOTION, true),
        )
        live = loaded
        return loaded
    }

    fun update(context: Context, transform: (ModemConfig) -> ModemConfig) {
        val next = transform(config(context))
        live = next
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_ENABLED, next.enabled)
            putString(KEY_PRESENTATION, next.presentation.storageKey)
            putString(KEY_TIMING, next.timingProfile.storageKey)
            putBoolean(KEY_SOUNDS, next.soundsEnabled)
            putFloat(KEY_VOLUME, next.volume)
            putBoolean(KEY_INCOMING_RING, next.incomingRingEnabled)
            putBoolean(KEY_HANDSHAKE_SOUND, next.handshakeSoundsEnabled)
            putBoolean(KEY_DISCONNECT_SOUND, next.disconnectSoundsEnabled)
            putBoolean(KEY_HAPTICS, next.hapticsEnabled)
            putBoolean(KEY_SHOW_CONNECTED, next.showWhileConnected)
            putBoolean(KEY_REAL_ACTIVITY, next.showRealActivity)
            putBoolean(KEY_AUTO_HIDE_SINGLE, next.autoHideSingleScreen)
            putBoolean(KEY_REDUCED_MOTION, next.respectReducedMotion)
        }
    }

    @Composable
    fun rememberConfig(): ModemConfig {
        val context = LocalContext.current.applicationContext
        return live ?: config(context)
    }
}
