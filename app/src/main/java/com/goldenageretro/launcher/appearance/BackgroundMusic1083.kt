/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.net.toUri

/**
 * Background music (IMP-32.08, baseline 1083), off by default: one audio file the person chose, looped while Goldenage
 * is in front. It plays only while Goldenage holds audio focus, so a game that starts takes it away, and it never
 * starts over music already playing, such as the person's own player (INV-703). It stops whenever Goldenage leaves
 * the front, a game included, and pauses or quietens while another sound briefly needs focus.
 */
internal object BackgroundMusic {
    private const val ON = "music-on"
    private const val FILE = "music-file"
    private val lock = Any()
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var front = false
    private val focusState = BackgroundMusicFocusState()
    /** One thread for opening and stopping the file, never the main one. */
    private val worker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "goldenage-music") }
    /** Other music can still be finishing when Goldenage returns from a game; it is checked again this many times. */
    private const val QUIET_CHECKS = 5

    /**
     * Optional hook supplied by the launcher entrypoint to check whether another subsystem
     * (such as BBS file shares) still holds a persisted read grant for a URI (X06).
     */
    @Volatile
    var externalUriInUseCheck: ((Context, String) -> Boolean)? = null

    fun on(context: Context): Boolean = Appearance.motionFor(context)?.musicOn ?: prefs(context).getBoolean(ON, false)
    fun file(context: Context): Uri? {
        val saved = Appearance.motionFor(context)
        return (if (saved == null) prefs(context).getString(FILE, null) else saved.song)?.toUri()
    }

    /** Turns the music on or off; durable before it is played or stopped. */
    fun set(context: Context, on: Boolean): Boolean {
        Appearance.updateMotion(context) { it.copy(musicOn = on) }?.let { return it }
        val written = prefs(context).edit().putBoolean(ON, on).commit()
        refresh(context)
        return written
    }

    /**
     * Keeps [uri] as the music, with lasting read permission where Android grants one.
     * Undo can retain older grants.
     */
    fun choose(context: Context, uri: Uri): Boolean = Appearance.withSongPermissionUpdate {
        val resolver = context.contentResolver
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        Appearance.updateMotion(context) { it.copy(song = uri.toString()) }?.let { written ->
            // A write said not saved may still be on storage (its folder could not be synced after the rename), so the
            // new song's grant is kept rather than taken from a song the saved look may name; an unused grant is only
            // a grant (the inventory sweep after Codex's seventeenth re-audit).
            return@withSongPermissionUpdate written
        }
        val previous = file(context)
        val written = prefs(context).edit().putString(FILE, uri.toString()).commit()
        if (written && previous != null && previous != uri) {
            release(context, previous)
        }
        worker.execute { stop(context) }
        refresh(context)
        written
    }

    fun settingsChanged(context: Context, songChanged: Boolean, retired: Set<String>) {
        retired.forEach { release(context, it.toUri()) }
        if (songChanged) worker.execute { stop(context) }
        refresh(context)
    }

    /** Goldenage came to the front or left it: the music follows. */
    fun front(context: Context, inFront: Boolean) {
        synchronized(lock) { front = inFront }
        refresh(context)
    }

    /**
     * Whether [uriText] is still referenced as background music in current settings, saved Appearance, or undo history (X06).
     * Fails closed (`true`) when appearance/preferences cannot be read safely.
     */
    fun isUriStillReferenced(context: Context, uriText: String): Boolean {
        if (uriText.isBlank()) return false
        return try {
            if (file(context)?.toString() == uriText) return true
            if (prefs(context).getString(FILE, null) == uriText) return true
            uriText in Appearance.referencedSongUris(context)
        } catch (_: Exception) {
            true
        }
    }
    val playing: Boolean get() = synchronized(lock) { player?.isPlaying == true }

    private fun refresh(context: Context) {
        val app = context.applicationContext
        worker.execute { follow(app) }
    }

    private fun follow(app: Context, checks: Int = 0) {
        val wanted = synchronized(lock) { front } && on(app) && file(app) != null
        if (!wanted) { stop(app); return }
        if (synchronized(lock) { player != null }) return
        // Never over music already playing: the person's own player keeps the room (INV-703). A game's sound still
        // finishing as Goldenage returns is waited out, once a second, before the music gives way for this visit.
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        if (audio.isMusicActive) {
            if (checks < QUIET_CHECKS) worker.schedule({ follow(app, checks + 1) }, 1, java.util.concurrent.TimeUnit.SECONDS)
            return
        }
        start(app)
    }

    private fun start(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val uri = file(context) ?: return
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val token = synchronized(lock) { focusState.beginFocusAttempt() }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change -> focusChangedForToken(context, token, change) }.build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            synchronized(lock) { focusState.cancelAttempt(token) }
            return
        }
        var created: MediaPlayer? = null
        val made = try {
            val nextPlayer = MediaPlayer()
            created = nextPlayer
            nextPlayer.setAudioAttributes(attributes)
            nextPlayer.setDataSource(context, uri)
            nextPlayer.isLooping = true
            nextPlayer.prepare()
            created = null
            nextPlayer
        } catch (_: Exception) {
            // INV-FA-20: Release partially initialized MediaPlayer and abandon focus on prepare failure.
            created?.let { runCatching { it.release() } }
            synchronized(lock) { focusState.cancelAttempt(token) }
            audio.abandonAudioFocusRequest(request)
            return
        }
        var shouldAbandon = false
        synchronized(lock) {
            val occupied = player != null || !front
            val decision = focusState.onPrepared(token, eligible = !occupied && on(context) && file(context) == uri)
            if (decision == BackgroundMusicFocusState.PreparedAction.DISCARD) {
                runCatching { made.release() }
                shouldAbandon = true
                return@synchronized
            }
            player = made
            focus = request
            if (decision == BackgroundMusicFocusState.PreparedAction.START_DUCKED ||
                decision == BackgroundMusicFocusState.PreparedAction.HOLD_PAUSED_DUCKED
            ) {
                runCatching { made.setVolume(0.2f, 0.2f) }
            }
            if (decision == BackgroundMusicFocusState.PreparedAction.START ||
                decision == BackgroundMusicFocusState.PreparedAction.START_DUCKED
            ) {
                val startedOk = runCatching { made.start() }.isSuccess
                if (!startedOk) {
                    player = null
                    focus = null
                    focusState.retire()
                    runCatching { made.release() }
                    shouldAbandon = true
                }
            }
        }
        if (shouldAbandon) audio.abandonAudioFocusRequest(request)
    }

    /** Called by Android when another sound needs focus, and in tests the same way. */
    internal fun focusChanged(context: Context, change: Int) {
        val currentToken = synchronized(lock) { focusState.activeToken }
        focusChangedForToken(context, currentToken, change)
    }

    internal fun focusChangedForToken(context: Context, token: Long, change: Int) {
        val action = synchronized(lock) { focusState.onFocusChange(token, change, front) }
        when (action) {
            BackgroundMusicFocusState.FocusAction.IGNORE -> Unit
            BackgroundMusicFocusState.FocusAction.STOP -> worker.execute { stop(context) }
            BackgroundMusicFocusState.FocusAction.PAUSE -> synchronized(lock) { player?.takeIf { it.isPlaying }?.pause() }
            BackgroundMusicFocusState.FocusAction.DUCK -> synchronized(lock) { player?.setVolume(0.2f, 0.2f) }
            BackgroundMusicFocusState.FocusAction.RESUME -> synchronized(lock) {
                player?.let { it.setVolume(1f, 1f); if (front && !it.isPlaying) it.start() }
            }
        }
    }

    fun stop(context: Context) {
        val (stopped, request) = synchronized(lock) {
            focusState.retire()
            val pair = player to focus
            player = null
            focus = null
            pair
        }
        stopped?.let { runCatching { it.stop() }; runCatching { it.release() } }
        request?.let { context.applicationContext.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it) }
    }

}

/**
 * Request-bound audio focus state machine for [BackgroundMusic] (INV-FA-21).
 * Tracks the active focus-request token and transient/permanent loss state across asynchronous MediaPlayer preparation
 * so transient loss during `prepare()` holds playback paused until matching `AUDIOFOCUS_GAIN` and callbacks from
 * retired requests are ignored.
 */
internal class BackgroundMusicFocusState {
    enum class PreparedAction { DISCARD, START, START_DUCKED, HOLD_PAUSED, HOLD_PAUSED_DUCKED }
    enum class FocusAction { IGNORE, STOP, PAUSE, DUCK, RESUME }

    var activeToken: Long = 0L
        private set
    private var focusOwned: Boolean = false
    private var focusLostPermanently: Boolean = false
    private var ducked: Boolean = false

    fun beginFocusAttempt(): Long {
        activeToken++
        focusOwned = true
        focusLostPermanently = false
        ducked = false
        return activeToken
    }

    fun cancelAttempt(token: Long) {
        if (token == activeToken) {
            activeToken++
            focusOwned = false
            focusLostPermanently = false
            ducked = false
        }
    }

    fun retire() {
        activeToken++
        focusOwned = false
        focusLostPermanently = false
        ducked = false
    }

    fun onFocusChange(token: Long, change: Int, inFront: Boolean): FocusAction {
        if (token == 0L || token != activeToken) return FocusAction.IGNORE
        return when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusOwned = false
                focusLostPermanently = true
                ducked = false
                FocusAction.STOP
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusOwned = false
                FocusAction.PAUSE
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                FocusAction.DUCK
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusOwned = true
                focusLostPermanently = false
                ducked = false
                if (inFront) FocusAction.RESUME else FocusAction.IGNORE
            }
            else -> FocusAction.IGNORE
        }
    }

    fun onPrepared(token: Long, eligible: Boolean): PreparedAction {
        if (!eligible || token != activeToken || focusLostPermanently) {
            cancelAttempt(token)
            return PreparedAction.DISCARD
        }
        return when {
            !focusOwned && ducked -> PreparedAction.HOLD_PAUSED_DUCKED
            !focusOwned -> PreparedAction.HOLD_PAUSED
            ducked -> PreparedAction.START_DUCKED
            else -> PreparedAction.START
        }
    }
}

/** State-free platform adapters; lifecycle, playback and publication stay in their existing owners. */
private fun release(context: Context, uri: Uri) {
    // X06: Never revoke a persisted read grant that is still shared in another subsystem (e.g. BBS) or referenced by Appearance.
    val uriText = uri.toString()
    val stillHeld = try {
        (BackgroundMusic.externalUriInUseCheck?.invoke(context, uriText) ?: false) ||
            BackgroundMusic.isUriStillReferenced(context, uriText)
    } catch (_: Exception) {
        true
    }
    if (!stillHeld) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}

private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(AppearanceMotion.PREFS, Context.MODE_PRIVATE)
