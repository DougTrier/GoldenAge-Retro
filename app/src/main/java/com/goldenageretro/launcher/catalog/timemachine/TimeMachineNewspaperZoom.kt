/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared zoom and 2D pan controller for the 4-page Broadsheet Newspaper.
 * Supports touchscreen pinch-to-zoom, single-finger drag when zoomed, L2/R2 trigger zoom,
 * and left/right analog stick navigation that seamlessly hands off vertical overflow to the page scroll.
 */
@Stable
internal class NewspaperZoomState {
    var scale by mutableFloatStateOf(MIN_SCALE)
        private set
    var panX by mutableFloatStateOf(0f)
        private set
    var panY by mutableFloatStateOf(0f)
        private set
    internal var viewportW: Float = 0f
        private set
    internal var viewportH: Float = 0f
        private set
    internal var activeScrollState: ScrollState? = null

    val isZoomed: Boolean get() = scale > ZOOMED_THRESHOLD
    val zoomPercent: Int get() = (scale * 100f).roundToInt()

    fun setViewport(widthPx: Float, heightPx: Float) {
        if (widthPx <= 0f || heightPx <= 0f) return
        viewportW = widthPx
        viewportH = heightPx
        clampPan()
    }

    fun applyScale(target: Float) {
        val next = target.coerceIn(MIN_SCALE, MAX_SCALE)
        if (next <= SNAP_ONE_THRESHOLD) {
            scale = MIN_SCALE
            panX = 0f
            panY = 0f
        } else {
            scale = next
            clampPan()
        }
    }

    fun zoomBy(factor: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        applyScale(scale * factor)
    }

    fun stepZoom(delta: Float) {
        applyScale(scale + delta)
    }

    fun toggleQuickZoom() {
        if (isZoomed) reset() else applyScale(QUICK_ZOOM_SCALE)
    }

    fun reset() {
        scale = MIN_SCALE
        panX = 0f
        panY = 0f
    }

    /**
     * Pans across the zoomed page within exact sheet bounds. Any vertical motion beyond the zoomed
     * window's top/bottom edge smoothly scrolls the underlying broadsheet so users can read entire
     * zoomed-in columns uninterrupted. At 1.0x, vertical input scrolls the sheet directly.
     */
    fun panOrScroll(dx: Float, dy: Float) {
        if (!isZoomed) {
            if (abs(dy) > 0.25f) activeScrollState?.dispatchRawDelta(-dy)
            return
        }
        val maxX = maxPanX()
        val maxY = maxPanY()
        panX = (panX + dx).coerceIn(-maxX, maxX)
        val rawY = panY + dy
        val clampedY = rawY.coerceIn(-maxY, maxY)
        val overflowY = rawY - clampedY
        panY = clampedY
        if (abs(overflowY) > 0.25f) {
            activeScrollState?.dispatchRawDelta(-overflowY / scale.coerceAtLeast(1f))
        }
    }

    private fun maxPanX(): Float = (viewportW * (scale - 1f) * 0.5f).coerceAtLeast(0f)
    private fun maxPanY(): Float = (viewportH * (scale - 1f) * 0.5f).coerceAtLeast(0f)

    private fun clampPan() {
        val maxX = maxPanX()
        val maxY = maxPanY()
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 2.6f
        const val QUICK_ZOOM_SCALE = 1.75f
        const val STEP_DELTA = 0.25f
        private const val ZOOMED_THRESHOLD = 1.02f
        private const val SNAP_ONE_THRESHOLD = 1.015f
    }
}

/** Handles digital controller keys (L2/R2 zoom, L1/R1 page flip, stick click reset, zoomed D-Pad pan). */
internal fun handleNewspaperKeyEvent(
    keyEvent: KeyEvent,
    zoomState: NewspaperZoomState,
    onFlipPage: (Int) -> Unit,
    onZoomTick: () -> Unit,
): Boolean {
    if (keyEvent.action != KeyEvent.ACTION_DOWN) return false
    return when (keyEvent.keyCode) {
        KeyEvent.KEYCODE_BUTTON_R2 -> {
            zoomState.stepZoom(NewspaperZoomState.STEP_DELTA)
            onZoomTick()
            true
        }
        KeyEvent.KEYCODE_BUTTON_L2 -> {
            zoomState.stepZoom(-NewspaperZoomState.STEP_DELTA)
            onZoomTick()
            true
        }
        KeyEvent.KEYCODE_BUTTON_R1 -> {
            zoomState.reset()
            onFlipPage(1)
            true
        }
        KeyEvent.KEYCODE_BUTTON_L1 -> {
            zoomState.reset()
            onFlipPage(-1)
            true
        }
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR -> {
            zoomState.toggleQuickZoom()
            onZoomTick()
            true
        }
        KeyEvent.KEYCODE_DPAD_UP -> if (zoomState.isZoomed) {
            zoomState.panOrScroll(0f, DPAD_PAN_STEP_PX)
            true
        } else false
        KeyEvent.KEYCODE_DPAD_DOWN -> if (zoomState.isZoomed) {
            zoomState.panOrScroll(0f, -DPAD_PAN_STEP_PX)
            true
        } else false
        KeyEvent.KEYCODE_DPAD_LEFT -> if (zoomState.isZoomed) {
            zoomState.panOrScroll(DPAD_PAN_STEP_PX, 0f)
            true
        } else false
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (zoomState.isZoomed) {
            zoomState.panOrScroll(-DPAD_PAN_STEP_PX, 0f)
            true
        } else false
        else -> false
    }
}

private const val DPAD_PAN_STEP_PX = 140f
private const val STICK_DEADZONE = 0.18f
private const val TRIGGER_DEADZONE = 0.20f

private class AnalogAxisHolder {
    var stickX: Float = 0f
    var stickY: Float = 0f
    var triggerZoom: Float = 0f
}

/**
 * Listens for smooth analog L2/R2 triggers and Left/Right analog sticks on the active dialog view
 * so handheld and Bluetooth gamepad users can zoom and pan across the broadsheet at 60-120 FPS.
 */
@Composable
internal fun NewspaperGamepadZoomEffect(
    zoomState: NewspaperZoomState,
    enabled: Boolean,
) {
    val view = LocalView.current
    val axes = remember { AnalogAxisHolder() }

    DisposableEffect(view, enabled) {
        if (!enabled) {
            axes.stickX = 0f
            axes.stickY = 0f
            axes.triggerZoom = 0f
            onDispose {}
        } else {
            val listener = android.view.View.OnGenericMotionListener { _, event ->
                val isPad = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
                    (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                if (!isPad || event.action != MotionEvent.ACTION_MOVE) return@OnGenericMotionListener false

                val lx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_X), STICK_DEADZONE)
                val ly = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Y), STICK_DEADZONE)
                val rx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Z), STICK_DEADZONE)
                val ry = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_RZ), STICK_DEADZONE)
                // Whichever thumbstick has stronger deflection drives navigation cleanly
                val useRight = (abs(rx) + abs(ry)) > (abs(lx) + abs(ly))
                axes.stickX = if (useRight) rx else lx
                axes.stickY = if (useRight) ry else ly

                val lTrig = applyDeadzone(
                    maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
                    TRIGGER_DEADZONE,
                )
                val rTrig = applyDeadzone(
                    maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)),
                    TRIGGER_DEADZONE,
                )
                axes.triggerZoom = rTrig - lTrig
                axes.stickX != 0f || axes.stickY != 0f || axes.triggerZoom != 0f
            }
            view.setOnGenericMotionListener(listener)
            onDispose {
                view.setOnGenericMotionListener(null)
                axes.stickX = 0f
                axes.stickY = 0f
                axes.triggerZoom = 0f
            }
        }
    }

    LaunchedEffect(enabled, zoomState) {
        if (!enabled) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            // Sleep quietly when analog sticks & triggers are idle (zero 60-120 Hz battery drain at rest).
            if (axes.stickX == 0f && axes.stickY == 0f && axes.triggerZoom == 0f) {
                lastNs = 0L
                kotlinx.coroutines.delay(48L)
                continue
            }
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    val z = axes.triggerZoom
                    if (z != 0f) {
                        zoomState.stepZoom(z * 1.15f * dt)
                    }
                    val sx = axes.stickX
                    val sy = axes.stickY
                    if (sx != 0f || sy != 0f) {
                        // Pulling stick right moves camera right (sheet pans left = negative panX)
                        val speedPx = if (zoomState.isZoomed) 760f else 640f
                        zoomState.panOrScroll(-sx * speedPx * dt, -sy * speedPx * dt)
                    }
                }
                lastNs = nowNs
            }
        }
    }
}

private fun applyDeadzone(raw: Float, deadzone: Float): Float {
    val mag = abs(raw)
    if (mag <= deadzone) return 0f
    val normalized = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
    return if (raw < 0f) -normalized else normalized
}

/**
 * Zero-conflict touchscreen pinch-to-zoom + zoomed drag panning:
 * - Two fingers always pinch-zoom & pan smoothly without fighting pager/scroll.
 * - One finger pans when zoomed (`> 1.02x`).
 * - One finger at `1.0x` passes straight through untouched so vertical scroll & page-curl swipes feel 100% native!
 */
internal fun Modifier.broadsheetPinchPan(zoomState: NewspaperZoomState): Modifier =
    this.pointerInput(zoomState) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pastTouchSlop = false
            var accumulatedPanX = 0f
            var accumulatedPanY = 0f
            var zoomAccum = 1f
            val slop = viewConfiguration.touchSlop

            do {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2) {
                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()
                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                    if (!pastTouchSlop) {
                        zoomAccum *= zoomChange
                        accumulatedPanX += panChange.x
                        accumulatedPanY += panChange.y
                        val zoomMotion = abs(1f - zoomAccum) * centroidSize
                        val panMotion = kotlin.math.hypot(accumulatedPanX.toDouble(), accumulatedPanY.toDouble()).toFloat()
                        if (zoomMotion > slop || panMotion > slop) pastTouchSlop = true
                    }
                    if (pastTouchSlop) {
                        if (zoomChange != 1f) zoomState.zoomBy(zoomChange)
                        if (panChange.x != 0f || panChange.y != 0f) {
                            zoomState.panOrScroll(panChange.x, panChange.y)
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } else if (pressedCount == 1 && zoomState.isZoomed) {
                    val panChange = event.calculatePan()
                    if (!pastTouchSlop) {
                        accumulatedPanX += panChange.x
                        accumulatedPanY += panChange.y
                        if (kotlin.math.hypot(accumulatedPanX.toDouble(), accumulatedPanY.toDouble()) > slop) {
                            pastTouchSlop = true
                        }
                    }
                    if (pastTouchSlop && (panChange.x != 0f || panChange.y != 0f)) {
                        zoomState.panOrScroll(panChange.x, panChange.y)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
