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
import android.view.InputDevice
import android.view.KeyEvent
import com.goldenageretro.persistence.ControllerLayouts

/** Exact current physical controller identity; never inferred from a model or synthetic key code. */
internal data class ControllerLearningDevice(val deviceId: Int, val digest: String)

/** Actual public-store access; the controlled test seam does not prove physical input or durable writes. */
internal interface ControllerLearningAccess {
    suspend fun all(): Map<String, Int>
    suspend fun learn(digest: String, yKeyCode: Int)
}

internal fun controllerLearningAccess(context: Context): ControllerLearningAccess {
    val layouts = ControllerLayouts.open(context.applicationContext)
    return object : ControllerLearningAccess {
        override suspend fun all(): Map<String, Int> = layouts.all()
        override suspend fun learn(digest: String, yKeyCode: Int) = layouts.learn(digest, yKeyCode)
    }
}

/** Android must still advertise this exact device and gamepad source when the event is received. */
internal fun controllerLearningDevice(event: KeyEvent): ControllerLearningDevice? {
    if (!event.isFromSource(InputDevice.SOURCE_GAMEPAD)) return null
    val current = InputDevice.getDevice(event.deviceId) ?: return null
    if (!current.supportsSource(InputDevice.SOURCE_GAMEPAD) || current.descriptor.isBlank()) return null
    return ControllerLearningDevice(current.id, ControllerLayouts.digest(current.descriptor))
}

/** A current advertised keyboard/D-pad/gamepad may explicitly decline; never infer an input device from a key alone. */
internal fun controllerQuestionCommandDevice(event: KeyEvent): Int? {
    if (event.deviceId < 0) return null
    val current = InputDevice.getDevice(event.deviceId) ?: return null
    if (current.id != event.deviceId || current.descriptor.isBlank()) return null
    val sources = intArrayOf(InputDevice.SOURCE_GAMEPAD, InputDevice.SOURCE_KEYBOARD, InputDevice.SOURCE_DPAD)
    return current.id.takeIf { sources.any { event.isFromSource(it) && current.supportsSource(it) } }
}
