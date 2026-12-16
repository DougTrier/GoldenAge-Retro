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
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState

/**
 * Platform [MediaSession] bridge for The Hop (zero external Media3 dependency).
 *
 * Publishes active turntable metadata and playback state so Bluetooth headsets, handheld media buttons, and
 * Android system controls cleanly control Play/Pause/Stop/Next/Previous on the GoldenAge Records deck.
 */
internal class HopMediaSession(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onStop: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
) : AutoCloseable {
    private val session = MediaSession(context.applicationContext, "GoldenAgeHop").apply {
        setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = onPlay.invoke()
                override fun onPause() = onPause.invoke()
                override fun onStop() = onStop.invoke()
                override fun onSkipToNext() = onNext.invoke()
                override fun onSkipToPrevious() = onPrevious.invoke()
            },
        )
        isActive = true
    }

    private var lastTitle: String? = null
    private var lastArtist: String? = null
    private var lastAlbum: String? = null
    private var lastDurationMs: Long = -1L
    private var lastState: Int = PlaybackState.STATE_NONE

    fun setActive(active: Boolean) {
        runCatching { session.isActive = active }
    }

    fun setStopped() {
        lastState = PlaybackState.STATE_STOPPED
        runCatching {
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_STOP or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                    )
                    .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                    .build(),
            )
        }
    }

    fun update(title: String, artist: String, album: String, playing: Boolean, positionMs: Long, durationMs: Long) {
        val safeDur = durationMs.coerceAtLeast(0L)
        if (title != lastTitle || artist != lastArtist || album != lastAlbum || safeDur != lastDurationMs) {
            lastTitle = title
            lastArtist = artist
            lastAlbum = album
            lastDurationMs = safeDur
            runCatching {
                session.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, safeDur)
                        .build(),
                )
            }
        }
        val stateCode = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        if (stateCode != lastState) {
            lastState = stateCode
            runCatching {
                session.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(
                            PlaybackState.ACTION_PLAY or
                                PlaybackState.ACTION_PAUSE or
                                PlaybackState.ACTION_PLAY_PAUSE or
                                PlaybackState.ACTION_STOP or
                                PlaybackState.ACTION_SKIP_TO_NEXT or
                                PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                        )
                        .setState(stateCode, positionMs.coerceAtLeast(0L), if (playing) 1f else 0f)
                        .build(),
                )
            }
        }
    }

    override fun close() {
        runCatching {
            session.isActive = false
            session.release()
        }
    }
}
