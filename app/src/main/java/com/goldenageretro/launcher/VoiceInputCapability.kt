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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.goldenageretro.hardware.VoiceInput

/**
 * Normalized audio device descriptor for observation events (INV-376).
 * Decouples observation and tests from concrete AudioDeviceInfo instances.
 */
internal data class AudioDeviceDescription(val isSource: Boolean, val type: Int) {
    val isEligibleMicrophone: Boolean get() = VoiceInputCapability.isEligibleMicrophone(isSource, type)
}

/**
 * Listener for audio device topology changes (INV-376).
 */
internal interface AudioDeviceListener {
    fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>)
    fun onAudioDevicesAdded(devices: List<AudioDeviceDescription>)
}

/**
 * Per-surface injectable observer for audio device lifecycle events (INV-376).
 * Production maps public [AudioManager] callbacks to this interface.
 */
internal interface AudioDeviceObserver {
    fun register(context: Context, listener: AudioDeviceListener): Boolean
    fun unregister(context: Context, listener: AudioDeviceListener)
}

/**
 * Real production observer using public [AudioManager.registerAudioDeviceCallback].
 */
internal object DefaultAudioDeviceObserver : AudioDeviceObserver {
    private class Registration(val manager: AudioManager) {
        var active = true
        lateinit var callback: AudioDeviceCallback
    }
    private val callbacks = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<AudioDeviceListener, Registration>()
    )

    override fun register(context: Context, listener: AudioDeviceListener): Boolean {
        val audioManager = try {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (_: RuntimeException) { null } ?: return false
        val registration = Registration(audioManager)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (!registration.active) return
                val list = removedDevices?.map { AudioDeviceDescription(it.isSource, it.type) } ?: emptyList()
                listener.onAudioDevicesRemoved(list)
            }

            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (!registration.active) return
                val list = addedDevices?.map { AudioDeviceDescription(it.isSource, it.type) } ?: emptyList()
                listener.onAudioDevicesAdded(list)
            }
        }
        registration.callback = callback
        return try {
            audioManager.registerAudioDeviceCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
            callbacks[listener] = registration
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun unregister(context: Context, listener: AudioDeviceListener) {
        val registration = callbacks.remove(listener) ?: return
        registration.active = false
        try {
            registration.manager.unregisterAudioDeviceCallback(registration.callback)
        } catch (_: RuntimeException) {}
    }
}

/**
 * Shared microphone input capability adapter (INV-376; baseline 279).
 * Inspects public [AudioManager] input device inventory and [AudioManager.isMicrophoneMute].
 * Only microphone input classes are counted; external microphones are supported even if
 * the built-in microphone feature is absent. Unknown, uncheckable or refused observations
 * report [VoiceInput.Unknown].
 */
internal object VoiceInputCapability {

    /**
     * Checks current microphone availability and usability.
     * Uses public AudioManager APIs only without hidden reflection or privileged permissions.
     */
    fun check(context: Context): VoiceInput {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return VoiceInput.Unknown
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val hasMic = devices.any { isEligibleMicrophone(it) }
            if (!hasMic) {
                VoiceInput.Missing
            } else if (audioManager.isMicrophoneMute) {
                VoiceInput.Muted
            } else {
                VoiceInput.Available
            }
        } catch (_: RuntimeException) {
            VoiceInput.Unknown
        }
    }

    /**
     * Identifies eligible microphone source devices.
     * Eligible: built-in mic, wired headset, USB headset, USB audio source, Bluetooth SCO, and BLE headset.
     * Excluded: outputs, line analog/digital, HDMI, tuner, remote submix, echo reference, telephony.
     */
    fun isEligibleMicrophone(device: AudioDeviceInfo): Boolean =
        isEligibleMicrophone(device.isSource, device.type)

    fun isEligibleMicrophone(isSource: Boolean, type: Int): Boolean {
        if (!isSource) return false
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_DEVICE -> true
            else -> Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }
}
