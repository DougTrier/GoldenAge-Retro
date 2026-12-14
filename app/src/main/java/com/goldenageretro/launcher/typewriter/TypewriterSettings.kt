/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.goldenageretro.launcher.HapticIntensity

/** Selects whether GoldenAge Retro uses the native mechanical typewriter or Android's system IME. */
internal enum class KeyboardEngineMode(val storageKey: String) {
    TYPEWRITER("typewriter"),
    ANDROID_SYSTEM("android"),
    ;

    fun next(): KeyboardEngineMode = when (this) {
        TYPEWRITER -> ANDROID_SYSTEM
        ANDROID_SYSTEM -> TYPEWRITER
    }

    companion object {
        fun fromStorage(raw: String?): KeyboardEngineMode =
            entries.firstOrNull { it.storageKey == raw } ?: TYPEWRITER
    }
}

/** Visual presentation density of the mechanical typewriter assembly. */
internal enum class TypewriterPresentation(val storageKey: String) {
    AUTO("auto"),
    COMPACT("compact"),
    FULL_MECHANICAL("full"),
    KEYS_ONLY("keys_only"),
    ;

    fun next(): TypewriterPresentation = when (this) {
        AUTO -> COMPACT
        COMPACT -> FULL_MECHANICAL
        FULL_MECHANICAL -> KEYS_ONLY
        KEYS_ONLY -> AUTO
    }

    companion object {
        fun fromStorage(raw: String?): TypewriterPresentation =
            entries.firstOrNull { it.storageKey == raw } ?: AUTO
    }
}

/** Dual-screen display placement preference for the typewriter keyboard. */
internal enum class TypewriterPlacement(val storageKey: String) {
    AUTO("auto"),
    PRIMARY("primary"),
    SECONDARY("secondary"),
    ;

    fun next(): TypewriterPlacement = when (this) {
        AUTO -> SECONDARY
        SECONDARY -> PRIMARY
        PRIMARY -> AUTO
    }

    companion object {
        fun fromStorage(raw: String?): TypewriterPlacement =
            entries.firstOrNull { it.storageKey == raw } ?: AUTO
    }
}

/** Overall keycap and housing scale preset. */
internal enum class TypewriterSize(val storageKey: String, val scaleFactor: Float) {
    SMALL("small", 0.88f),
    MEDIUM("medium", 1.0f),
    LARGE("large", 1.14f),
    ;

    fun next(): TypewriterSize = when (this) {
        SMALL -> MEDIUM
        MEDIUM -> LARGE
        LARGE -> SMALL
    }

    companion object {
        fun fromStorage(raw: String?): TypewriterSize =
            entries.firstOrNull { it.storageKey == raw } ?: MEDIUM
    }
}

/** Immutable snapshot of all mechanical typewriter preferences. */
internal data class TypewriterConfig(
    val engineMode: KeyboardEngineMode = KeyboardEngineMode.TYPEWRITER,
    val presentation: TypewriterPresentation = TypewriterPresentation.AUTO,
    val placement: TypewriterPlacement = TypewriterPlacement.AUTO,
    val size: TypewriterSize = TypewriterSize.MEDIUM,
    val animationsEnabled: Boolean = true,
    val respectReducedMotion: Boolean = true,
    val soundEnabled: Boolean = true,
    val soundVolume: Float = 0.75f,
    val bellEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM,
    val keyRepeatEnabled: Boolean = true,
) {
    val typewriterEnabled: Boolean get() = engineMode == KeyboardEngineMode.TYPEWRITER
}

/**
 * Resolves the effective presentation mode for the actual viewport dimensions.
 * Small single-screen handhelds automatically choose [TypewriterPresentation.COMPACT] to keep
 * search results visible, while dedicated secondary decks and tall screens choose [TypewriterPresentation.FULL_MECHANICAL].
 */
internal fun resolveTypewriterPresentation(
    requested: TypewriterPresentation,
    availableWidthDp: Float,
    availableHeightDp: Float,
    onSecondaryDisplay: Boolean,
): TypewriterPresentation {
    if (requested != TypewriterPresentation.AUTO) return requested
    if (onSecondaryDisplay) {
        return if (availableHeightDp >= 280f) TypewriterPresentation.FULL_MECHANICAL
        else TypewriterPresentation.COMPACT
    }
    return when {
        availableHeightDp >= 340f && availableWidthDp >= 340f -> TypewriterPresentation.FULL_MECHANICAL
        availableHeightDp < 300f -> TypewriterPresentation.KEYS_ONLY
        else -> TypewriterPresentation.COMPACT
    }
}

/**
 * Resolves whether the typewriter should route to the secondary Command Center display.
 * Always falls back cleanly to the primary display if no secondary deck is currently available.
 */
internal fun shouldUseSecondaryTypewriter(
    placement: TypewriterPlacement,
    secondaryAvailable: Boolean,
): Boolean = when (placement) {
    TypewriterPlacement.PRIMARY -> false
    TypewriterPlacement.SECONDARY -> secondaryAvailable
    TypewriterPlacement.AUTO -> secondaryAvailable
}

/**
 * Persistent preferences backing the Mechanical Typewriter Keyboard.
 * Stored in private SharedPreferences so settings survive restarts and upgrades cleanly.
 */
internal object TypewriterSettingsStore {
    private const val PREFS = "goldenage-typewriter"
    private const val KEY_ENGINE = "engine_mode"
    private const val KEY_PRESENTATION = "presentation"
    private const val KEY_PLACEMENT = "placement"
    private const val KEY_SIZE = "size"
    private const val KEY_ANIMATIONS = "animations"
    private const val KEY_REDUCED_MOTION = "respect_reduced_motion"
    private const val KEY_SOUND = "sound_enabled"
    private const val KEY_VOLUME = "sound_volume"
    private const val KEY_BELL = "bell_enabled"
    private const val KEY_HAPTICS = "haptics_enabled"
    private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
    private const val KEY_REPEAT = "key_repeat"

    @Volatile private var initialized = false
    private var state by mutableStateOf(TypewriterConfig())

    fun config(context: Context): TypewriterConfig {
        if (!initialized) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            state = TypewriterConfig(
                engineMode = KeyboardEngineMode.fromStorage(prefs.getString(KEY_ENGINE, null)),
                presentation = TypewriterPresentation.fromStorage(prefs.getString(KEY_PRESENTATION, null)),
                placement = TypewriterPlacement.fromStorage(prefs.getString(KEY_PLACEMENT, null)),
                size = TypewriterSize.fromStorage(prefs.getString(KEY_SIZE, null)),
                animationsEnabled = prefs.getBoolean(KEY_ANIMATIONS, true),
                respectReducedMotion = prefs.getBoolean(KEY_REDUCED_MOTION, true),
                soundEnabled = prefs.getBoolean(KEY_SOUND, true),
                soundVolume = prefs.getFloat(KEY_VOLUME, 0.75f).coerceIn(0f, 1f),
                bellEnabled = prefs.getBoolean(KEY_BELL, true),
                hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
                hapticIntensity = HapticIntensity.fromStorage(prefs.getString(KEY_HAPTIC_INTENSITY, null)),
                keyRepeatEnabled = prefs.getBoolean(KEY_REPEAT, true),
            )
            initialized = true
        }
        return state
    }

    fun update(context: Context, transform: (TypewriterConfig) -> TypewriterConfig): TypewriterConfig {
        val next = transform(config(context))
        val clamped = next.copy(soundVolume = next.soundVolume.coerceIn(0f, 1f))
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_ENGINE, clamped.engineMode.storageKey)
            putString(KEY_PRESENTATION, clamped.presentation.storageKey)
            putString(KEY_PLACEMENT, clamped.placement.storageKey)
            putString(KEY_SIZE, clamped.size.storageKey)
            putBoolean(KEY_ANIMATIONS, clamped.animationsEnabled)
            putBoolean(KEY_REDUCED_MOTION, clamped.respectReducedMotion)
            putBoolean(KEY_SOUND, clamped.soundEnabled)
            putFloat(KEY_VOLUME, clamped.soundVolume)
            putBoolean(KEY_BELL, clamped.bellEnabled)
            putBoolean(KEY_HAPTICS, clamped.hapticsEnabled)
            putString(KEY_HAPTIC_INTENSITY, clamped.hapticIntensity.storageKey)
            putBoolean(KEY_REPEAT, clamped.keyRepeatEnabled)
        }
        initialized = true
        state = clamped
        return clamped
    }

    internal fun resetForTest() {
        initialized = false
        state = TypewriterConfig()
    }
}

@Composable
internal fun rememberTypewriterConfig(): TypewriterConfig =
    TypewriterSettingsStore.config(LocalContext.current.applicationContext)
