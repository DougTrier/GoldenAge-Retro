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
import kotlin.math.abs

/**
 * Pure-Kotlin state publication policy for [HopMediaSession] (`INV-GB-06`).
 *
 * Publishes fresh playback position & speed on track switches, seeks, direction/rate changes,
 * state transitions, and periodic heartbeats — and commits cached snapshots ONLY when the
 * platform setter actually succeeds so transient failures remain eligible for retry.
 */
internal class HopMediaSessionTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    data class MetadataSnapshot(
        val trackKey: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
    )

    data class StateSnapshot(
        val trackKey: String,
        val stateCode: Int,
        val positionMs: Long,
        val speed: Float,
    )

    private var lastMetadata: MetadataSnapshot? = null
    private var lastState: StateSnapshot? = null
    private var lastStatePublishedAtMs: Long = Long.MIN_VALUE

    fun publishIfNeeded(
        trackKey: String,
        title: String,
        artist: String,
        album: String,
        stateCode: Int,
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        applyMetadata: (MetadataSnapshot) -> Boolean,
        applyState: (StateSnapshot) -> Boolean,
    ) {
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        val meta = MetadataSnapshot(trackKey, title, artist, album, safeDur)
        val trackChanged = lastMetadata?.trackKey != trackKey
        if (meta != lastMetadata) {
            if (applyMetadata(meta)) {
                lastMetadata = meta
            }
        }
        val nowMs = clockMs()
        val prev = lastState
        val stateChanged = prev == null ||
            prev.stateCode != stateCode ||
            prev.trackKey != trackKey ||
            trackChanged ||
            abs(prev.speed - playbackSpeed) > SPEED_EPSILON
        val seekOrDrift = if (prev != null && !stateChanged) {
            val elapsedMs = (nowMs - lastStatePublishedAtMs).coerceAtLeast(0L)
            val expectedPos = (prev.positionMs + (elapsedMs * prev.speed).toLong()).coerceAtLeast(0L)
            abs(safePos - expectedPos) > SEEK_DISCONTINUITY_MS ||
                (stateCode == PlaybackState.STATE_PLAYING && elapsedMs >= HEARTBEAT_INTERVAL_MS)
        } else {
            false
        }
        if (stateChanged || seekOrDrift) {
            val snap = StateSnapshot(trackKey, stateCode, safePos, playbackSpeed)
            if (applyState(snap)) {
                lastState = snap
                lastStatePublishedAtMs = nowMs
            }
        }
    }

    fun publishStopped(applyState: (StateSnapshot) -> Boolean) {
        val prev = lastState
        if (prev?.stateCode == PlaybackState.STATE_STOPPED && prev.positionMs == 0L && prev.speed == 0f) return
        val snap = StateSnapshot("", PlaybackState.STATE_STOPPED, 0L, 0f)
        if (applyState(snap)) {
            lastState = snap
            lastStatePublishedAtMs = clockMs()
        }
    }

    companion object {
        const val SEEK_DISCONTINUITY_MS = 750L
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        const val SPEED_EPSILON = 0.02f
    }
}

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

    private val tracker = HopMediaSessionTracker()

    fun setActive(active: Boolean) {
        runCatching { session.isActive = active }
    }

    private fun applyPlaybackState(snap: HopMediaSessionTracker.StateSnapshot): Boolean = runCatching {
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
                .setState(snap.stateCode, snap.positionMs, snap.speed)
                .build(),
        )
    }.isSuccess

    fun setStopped() {
        tracker.publishStopped(::applyPlaybackState)
    }

    fun update(
        title: String,
        artist: String,
        album: String,
        playing: Boolean,
        positionMs: Long,
        durationMs: Long,
        trackKey: String = "$title|$artist|$album",
        playbackSpeed: Float = if (playing) 1f else 0f,
    ) {
        val stateCode = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val effectiveSpeed = if (playing) playbackSpeed else 0f
        tracker.publishIfNeeded(
            trackKey = trackKey,
            title = title,
            artist = artist,
            album = album,
            stateCode = stateCode,
            positionMs = positionMs,
            durationMs = durationMs,
            playbackSpeed = effectiveSpeed,
            applyMetadata = { meta ->
                runCatching {
                    session.setMetadata(
                        MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, meta.title)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST, meta.artist)
                            .putString(MediaMetadata.METADATA_KEY_ALBUM, meta.album)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, meta.durationMs)
                            .build(),
                    )
                }.isSuccess
            },
            applyState = ::applyPlaybackState,
        )
    }

    override fun close() {
        runCatching {
            session.isActive = false
            session.release()
        }
    }
}
