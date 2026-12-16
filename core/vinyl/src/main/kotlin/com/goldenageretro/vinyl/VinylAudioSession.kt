/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * The engine's place among the device's other sounds: audio focus, headphones pulled out, and an output
 * device that disappears while playing.
 *
 * Music holds focus as media, so it never competes silently with a game, a call or another player. Losing
 * focus or the headphones stops the platter through [onInterrupted]; nothing resumes by itself after a
 * permanent loss.
 */
class VinylAudioSession(context: Context, private val engine: VinylEngine, private val onInterrupted: () -> Unit) {
    private val app = context.applicationContext
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var listening = false
    private var music = 1.0
    private var effects = 1.0
    private var ducked = false

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onInterrupted()
        }
    }

    /** The gains the listener chose; ducking scales these and restores them. */
    @Synchronized fun setGains(musicGain: Double, effectsGain: Double) {
        music = musicGain
        effects = effectsGain
        val scale = if (ducked) DUCK else 1.0
        engine.setGains(music * scale, effects * scale)
    }

    /** Takes focus and opens the output. Returns the device sample rate, or a negative value when refused. */
    @Synchronized fun start(): Int {
        val manager = audio ?: return -1
        if (request == null) {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val made = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(::focusChanged).build()
            if (manager.requestAudioFocus(made) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return -1
            request = made
        }
        if (!listening) {
            // A protected system broadcast; from Android 13 the receiver is also marked not exported.
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(noisy, filter)
            }
            listening = true
        }
        val rate = engine.startStream()
        if (rate <= 0) {
            stop()
            return rate
        }
        return rate
    }

    /** Reopens the output on whatever device is current after the old one went away. True when it did. */
    @Synchronized fun reviveIfDisconnected(): Boolean {
        if (request == null || !engine.streamInfo().disconnected) return false
        return engine.startStream() > 0
    }

    @Synchronized fun stop() {
        engine.stopStream()
        ducked = false
        if (listening) { app.unregisterReceiver(noisy); listening = false }
        request?.let { audio?.abandonAudioFocusRequest(it) }
        request = null
    }

    @Synchronized private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                ducked = false
                onInterrupted()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                engine.setGains(music * DUCK, effects * DUCK)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                ducked = false
                engine.setGains(music, effects)
            }
        }
    }

    private companion object { const val DUCK = 0.2 }
}
