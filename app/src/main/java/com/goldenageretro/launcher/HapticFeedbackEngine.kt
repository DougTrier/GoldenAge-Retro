/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.View
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** User-selectable UI haptic intensity. Persisted immediately with no Save button. */
internal enum class HapticIntensity(val storageKey: String) {
    OFF("off"),
    LIGHT("light"),
    MEDIUM("medium"),
    STRONG("strong"),
    ;

    fun next(): HapticIntensity = when (this) {
        OFF -> LIGHT
        LIGHT -> MEDIUM
        MEDIUM -> STRONG
        STRONG -> OFF
    }

    companion object {
        fun fromStorage(raw: String?): HapticIntensity =
            entries.firstOrNull { it.storageKey == raw } ?: MEDIUM
    }
}

/** Distinct tactile cues across GoldenAge Retro navigation, actions, and arcade features. */
internal enum class HapticCue(val isArcadeRumble: Boolean = false) {
    DPAD_NAV,
    BUTTON_CLICK,
    PLATFORM_SWITCH,
    LAUNCH_GAME,
    FAVORITE_ADD,
    BACK_CANCEL,
    ERROR_INVALID,
    SLOT_SPIN_TICK(isArcadeRumble = true),
    SLOT_REEL_STOP(isArcadeRumble = true),
    SLOT_JACKPOT(isArcadeRumble = true),
    TYPEWRITER_KEY,
    TYPEWRITER_SPACE,
    TYPEWRITER_BACKSPACE,
    TYPEWRITER_RETURN,
    TYPEWRITER_BELL,
    MODEM_RELAY_CLICK,
    MODEM_RING,
    MODEM_CARRIER_LOCK,
    MODEM_HANGUP,
    MODEM_ERROR,
    TIME_DIAL_DETENT,
    TIME_SWITCH_TOGGLE,
    TIME_WARP_ENGAGE,
    TIME_ARRIVAL,
    TIME_ANOMALY,
    HOP_SWITCH,
    HOP_NEEDLE_DROP,
    HOP_ARM_LIFT,
    HOP_GROOVE,
    HOP_ARM_REST,
}

/** Detected vibration & controller rumble capability snapshot for graceful handheld/TV behavior. */
internal data class HapticCapabilities(
    val hasDeviceMotor: Boolean,
    val isTelevision: Boolean,
    val rumbleControllers: Int,
) {
    /** True when the device has an addressable built-in haptic motor (non-TV). */
    val canPulse: Boolean get() = !isTelevision && hasDeviceMotor
}

/**
 * Consistent, non-blocking haptic feedback engine for GoldenAge Retro.
 *
 * - Independent settings for UI haptics intensity (`Off` / `Light` / `Medium` / `Strong`) and
 *   in-launcher arcade rumble (Slot Machine spin, reel stop, jackpot).
 * - Uses zero-permission native [View.performHapticFeedback] so no manifest permissions change
 *   and TVs / devices without motors degrade cleanly with zero exceptions.
 * - Rate-limits rapid D-pad and slot ticks, cancels queued sequences on pause or emulator launch,
 *   and never interferes with emulator-controlled gameplay rumble.
 */
internal object HapticFeedbackEngine {
    private const val PREFS = "goldenage-haptics"
    private const val KEY_UI_INTENSITY = "ui_intensity"
    private const val KEY_ARCADE_RUMBLE = "arcade_rumble"
    private const val DPAD_MIN_INTERVAL_MS = 35L
    private const val SPIN_TICK_MIN_INTERVAL_MS = 75L
    private const val TYPEWRITER_KEY_MIN_INTERVAL_MS = 22L

    @Volatile private var uiInitialized = false
    @Volatile private var arcadeInitialized = false
    private var uiState by mutableStateOf(HapticIntensity.MEDIUM)
    private var arcadeState by mutableStateOf(true)
    @Volatile private var cachedCaps: HapticCapabilities? = null
    private val throttleLock = Any()
    private var lastDpadAtMs = -DPAD_MIN_INTERVAL_MS
    private var lastSpinTickAtMs = -SPIN_TICK_MIN_INTERVAL_MS
    private var lastTypewriterKeyAtMs = -TYPEWRITER_KEY_MIN_INTERVAL_MS
    private val pendingRunnables = ArrayList<Runnable>(4)
    @Volatile private var mainHandler: Handler? = null

    fun uiIntensity(context: Context): HapticIntensity {
        if (!uiInitialized) {
            val loaded = HapticIntensity.fromStorage(
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_UI_INTENSITY, HapticIntensity.MEDIUM.storageKey),
            )
            uiInitialized = true
            if (uiState != loaded) uiState = loaded
        }
        return uiState
    }

    fun warmCapabilities(context: Context) {
        if (cachedCaps == null) probeCapabilities(context)
    }

    fun setUiIntensity(context: Context, intensity: HapticIntensity): Boolean {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_UI_INTENSITY, intensity.storageKey)
        }
        uiInitialized = true
        uiState = intensity
        return true
    }

    fun arcadeRumbleEnabled(context: Context): Boolean {
        if (!arcadeInitialized) {
            val loaded = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ARCADE_RUMBLE, true)
            arcadeInitialized = true
            if (arcadeState != loaded) arcadeState = loaded
        }
        return arcadeState
    }

    fun setArcadeRumbleEnabled(context: Context, enabled: Boolean): Boolean {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_ARCADE_RUMBLE, enabled)
        }
        arcadeInitialized = true
        arcadeState = enabled
        return true
    }

    /** Clears cached hardware probe (called on controller connect/disconnect and Activity start). */
    fun invalidateCapabilities() {
        cachedCaps = null
    }

    /** Probes local vibration hardware and connected rumble-capable controllers safely. */
    fun probeCapabilities(context: Context): HapticCapabilities {
        val app = context.applicationContext
        val uiMode = runCatching {
            (app.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        }.getOrNull()
        val isTv = uiMode == Configuration.UI_MODE_TYPE_TELEVISION
        val hasMotor = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.hasVibrator() == true
            } else {
                @Suppress("DEPRECATION")
                val vibrator = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.hasVibrator() == true
            }
        }.getOrDefault(false)
        val controllerCount = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                InputDevice.getDeviceIds().count { id ->
                    val dev = InputDevice.getDevice(id) ?: return@count false
                    if (dev.isVirtual) return@count false
                    val sources = dev.sources
                    val isPad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                        (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                    isPad && dev.vibratorManager.vibratorIds.isNotEmpty()
                }
            } else 0
        }.getOrDefault(0)
        return HapticCapabilities(hasDeviceMotor = hasMotor, isTelevision = isTv, rumbleControllers = controllerCount)
            .also { cachedCaps = it }
    }

    /** Policy check: determines whether [cue] should fire given preferences, hardware, and rate limits. */
    internal fun shouldFire(
        cue: HapticCue,
        uiIntensity: HapticIntensity,
        arcadeRumble: Boolean,
        capabilities: HapticCapabilities,
        nowMs: Long,
    ): Boolean {
        if (!capabilities.canPulse) return false
        if (cue.isArcadeRumble) {
            if (!arcadeRumble) return false
        } else if (uiIntensity == HapticIntensity.OFF) {
            return false
        }
        return synchronized(throttleLock) {
            when (cue) {
                HapticCue.DPAD_NAV -> {
                    if (nowMs - lastDpadAtMs < DPAD_MIN_INTERVAL_MS) false
                    else {
                        lastDpadAtMs = nowMs
                        true
                    }
                }
                HapticCue.SLOT_SPIN_TICK -> {
                    if (nowMs - lastSpinTickAtMs < SPIN_TICK_MIN_INTERVAL_MS) false
                    else {
                        lastSpinTickAtMs = nowMs
                        true
                    }
                }
                HapticCue.TYPEWRITER_KEY,
                HapticCue.TYPEWRITER_SPACE,
                HapticCue.TYPEWRITER_BACKSPACE,
                HapticCue.TIME_DIAL_DETENT,
                HapticCue.HOP_GROOVE -> {
                    if (nowMs - lastTypewriterKeyAtMs < TYPEWRITER_KEY_MIN_INTERVAL_MS) false
                    else {
                        lastTypewriterKeyAtMs = nowMs
                        true
                    }
                }
                else -> true
            }
        }
    }

    /** Cancels any pending multi-pulse sequence (e.g. before emulator launch or on Activity pause). */
    fun cancelPending() {
        val handler = mainHandler ?: return
        synchronized(pendingRunnables) {
            pendingRunnables.forEach { handler.removeCallbacks(it) }
            pendingRunnables.clear()
        }
    }

    /** Fires a non-blocking tactile response for [cue] on [view]. Safe to call on TVs and headless devices. */
    fun emit(view: View?, context: Context, cue: HapticCue) {
        emitInternal(view, context, cue, overrideIntensity = null)
    }

    /** Fires [cue] with an explicit intensity override (used by independent Keyboard Haptics settings). */
    fun emitWithIntensity(view: View?, context: Context, cue: HapticCue, intensity: HapticIntensity) {
        emitInternal(view, context, cue, overrideIntensity = intensity)
    }

    private fun emitInternal(view: View?, context: Context, cue: HapticCue, overrideIntensity: HapticIntensity?) {
        if (cue == HapticCue.LAUNCH_GAME) {
            cancelPending()
        }
        if (view == null || !view.isAttachedToWindow) return
        val globalUi = uiIntensity(context)
        val arcade = arcadeRumbleEnabled(context)
        if (cue.isArcadeRumble && !arcade) return
        // Global Haptics: Off acts as master kill switch for all non-arcade UI haptics (including Typewriter & Time Machine).
        if (!cue.isArcadeRumble && globalUi == HapticIntensity.OFF) return
        val intensity = overrideIntensity ?: globalUi
        if (!cue.isArcadeRumble && intensity == HapticIntensity.OFF) return
        val caps = cachedCaps ?: probeCapabilities(context)
        val now = SystemClock.uptimeMillis()
        if (!shouldFire(cue, intensity, arcade, caps, now)) return
        val effective = if (cue.isArcadeRumble && intensity == HapticIntensity.OFF) {
            HapticIntensity.MEDIUM
        } else {
            intensity
        }
        val steps = patternFor(cue, effective)
        if (steps.isEmpty()) return
        dispatchConstant(view, steps[0].second)
        if (steps.size > 1) {
            // Replace any prior pending multi-step burst so rapid taps never accumulate unbounded Runnables.
            cancelPending()
            val handler = mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }
            for (i in 1 until steps.size) {
                val (delayMs, constant) = steps[i]
                val task = object : Runnable {
                    override fun run() {
                        synchronized(pendingRunnables) { pendingRunnables.remove(this) }
                        if (view.isAttachedToWindow) dispatchConstant(view, constant)
                    }
                }
                synchronized(pendingRunnables) { pendingRunnables.add(task) }
                handler.postDelayed(task, delayMs)
            }
        }
    }

    internal fun patternFor(cue: HapticCue, intensity: HapticIntensity): List<Pair<Long, Int>> {
        val confirm = HapticFeedbackConstants.CONFIRM
        val reject = HapticFeedbackConstants.REJECT
        val light = HapticFeedbackConstants.CLOCK_TICK
        val click = HapticFeedbackConstants.KEYBOARD_TAP
        val firm = HapticFeedbackConstants.VIRTUAL_KEY
        val strong = HapticFeedbackConstants.LONG_PRESS
        val scaledPrimary = when (intensity) {
            HapticIntensity.OFF -> return emptyList()
            HapticIntensity.LIGHT -> light
            HapticIntensity.MEDIUM -> click
            HapticIntensity.STRONG -> firm
        }
        val scaledStrong = when (intensity) {
            HapticIntensity.OFF -> return emptyList()
            HapticIntensity.LIGHT -> click
            HapticIntensity.MEDIUM -> confirm
            HapticIntensity.STRONG -> strong
        }
        return when (cue) {
            HapticCue.DPAD_NAV -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.BUTTON_CLICK -> listOf(0L to scaledPrimary)
            HapticCue.PLATFORM_SWITCH -> listOf(0L to if (intensity == HapticIntensity.LIGHT) light else confirm)
            HapticCue.LAUNCH_GAME -> listOf(0L to scaledStrong)
            HapticCue.FAVORITE_ADD -> listOf(0L to light, 70L to scaledPrimary)
            HapticCue.BACK_CANCEL -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.ERROR_INVALID -> listOf(0L to reject, 85L to scaledPrimary)
            HapticCue.SLOT_SPIN_TICK -> listOf(0L to light)
            HapticCue.SLOT_REEL_STOP -> listOf(0L to scaledPrimary)
            HapticCue.SLOT_JACKPOT -> listOf(0L to light, 85L to firm, 185L to scaledStrong)
            HapticCue.TYPEWRITER_KEY -> listOf(0L to scaledPrimary)
            HapticCue.TYPEWRITER_SPACE -> listOf(0L to if (intensity == HapticIntensity.LIGHT) click else firm)
            HapticCue.TYPEWRITER_BACKSPACE -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.TYPEWRITER_RETURN -> listOf(0L to scaledStrong)
            HapticCue.TYPEWRITER_BELL -> listOf(0L to scaledPrimary, 65L to light)
            HapticCue.MODEM_RELAY_CLICK -> listOf(0L to scaledPrimary)
            HapticCue.MODEM_RING -> listOf(0L to light, 95L to scaledPrimary)
            HapticCue.MODEM_CARRIER_LOCK -> listOf(0L to light, 80L to scaledStrong)
            HapticCue.MODEM_HANGUP -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.MODEM_ERROR -> listOf(0L to reject, 85L to scaledPrimary)
            HapticCue.TIME_DIAL_DETENT -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.TIME_SWITCH_TOGGLE -> listOf(0L to scaledPrimary)
            HapticCue.TIME_WARP_ENGAGE -> listOf(0L to firm, 85L to scaledStrong)
            HapticCue.TIME_ARRIVAL -> listOf(0L to scaledStrong, 90L to light)
            HapticCue.TIME_ANOMALY -> listOf(0L to reject, 75L to firm, 155L to reject)
            HapticCue.HOP_SWITCH -> listOf(0L to scaledPrimary)
            HapticCue.HOP_NEEDLE_DROP -> listOf(0L to scaledStrong, 60L to light)
            HapticCue.HOP_ARM_LIFT -> listOf(0L to if (intensity == HapticIntensity.STRONG) click else light)
            HapticCue.HOP_GROOVE -> listOf(0L to light)
            HapticCue.HOP_ARM_REST -> listOf(0L to scaledPrimary)
        }
    }

    private fun dispatchConstant(view: View, constant: Int) {
        runCatching {
            view.performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
        }
    }

    internal fun resetForTest() {
        cancelPending()
        uiInitialized = false
        arcadeInitialized = false
        uiState = HapticIntensity.MEDIUM
        arcadeState = true
        cachedCaps = null
        synchronized(throttleLock) {
            lastDpadAtMs = -DPAD_MIN_INTERVAL_MS
            lastSpinTickAtMs = -SPIN_TICK_MIN_INTERVAL_MS
            lastTypewriterKeyAtMs = -TYPEWRITER_KEY_MIN_INTERVAL_MS
        }
    }
}

@Composable
internal fun rememberUiHapticIntensity(): HapticIntensity {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(context) { withContext(Dispatchers.IO) { HapticFeedbackEngine.warmCapabilities(context) } }
    return HapticFeedbackEngine.uiIntensity(context)
}

@Composable
internal fun rememberArcadeRumbleEnabled(): Boolean =
    HapticFeedbackEngine.arcadeRumbleEnabled(LocalContext.current.applicationContext)

/**
 * Smooth 120 ms GPU-accelerated tactile button motion:
 * - Pressed: subtle inward depression (0.965x scale + 1 dp press offset + softer brightness).
 * - Focused (Polished mode): subtle 1.015x elevation.
 * - Disabled: subdued 0.48 alpha.
 * Automatically honors Android's Reduce Motion via [LocalReducedMotion].
 */
@Composable
internal fun Modifier.tactileButtonMotion(
    pressed: Boolean,
    focused: Boolean,
    enabled: Boolean = true,
    polished: Boolean = true,
): Modifier {
    val density = LocalDensity.current
    val reduceMotion = LocalReducedMotion.current
    val spec = if (reduceMotion) snap<Float>() else tween<Float>(durationMillis = 120, easing = FastOutSlowInEasing)
    val targetScale = when {
        !enabled -> 1f
        pressed -> 0.965f
        focused && polished -> 1.015f
        else -> 1f
    }
    val targetShiftPx = with(density) { if (pressed && enabled) 1.dp.toPx() else 0f }
    val targetAlpha = when {
        !enabled -> 0.48f
        pressed -> 0.92f
        else -> 1f
    }
    val animScale by animateFloatAsState(targetScale, spec, label = "tactileScale")
    val animShift by animateFloatAsState(targetShiftPx, spec, label = "tactileShift")
    val animAlpha by animateFloatAsState(targetAlpha, spec, label = "tactileAlpha")
    return graphicsLayer {
        scaleX = animScale
        scaleY = animScale
        translationY = animShift
        alpha = animAlpha
    }
}
