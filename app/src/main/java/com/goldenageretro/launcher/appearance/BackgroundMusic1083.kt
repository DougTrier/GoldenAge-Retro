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
    /** One thread for opening and stopping the file, never the main one. */
    private val worker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "goldenage-music") }
    /** Other music can still be finishing when Goldenage returns from a game; it is checked again this many times. */
    private const val QUIET_CHECKS = 5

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

    /** Whether the music is playing now. */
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
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change -> focusChanged(context, change) }.build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        val made = try {
            MediaPlayer().apply {
                setAudioAttributes(attributes)
                setDataSource(context, uri)
                isLooping = true
                prepare()
            }
        } catch (_: Exception) {
            audio.abandonAudioFocusRequest(request)
            return
        }
        synchronized(lock) {
            val occupied = player != null || !front
            if (occupied || !on(context) || file(context) != uri) {
                made.release(); audio.abandonAudioFocusRequest(request); return
            }
            player = made
            focus = request
            made.start()
        }
    }

    /** Called by Android when another sound needs focus, and in tests the same way. */
    internal fun focusChanged(context: Context, change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> worker.execute { stop(context) }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> synchronized(lock) { player?.takeIf { it.isPlaying }?.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> synchronized(lock) { player?.setVolume(0.2f, 0.2f) }
            AudioManager.AUDIOFOCUS_GAIN -> synchronized(lock) {
                player?.let { it.setVolume(1f, 1f); if (front && !it.isPlaying) it.start() }
            }
        }
    }

    fun stop(context: Context) {
        val (stopped, request) = synchronized(lock) {
            val pair = player to focus
            player = null
            focus = null
            pair
        }
        stopped?.let { runCatching { it.stop() }; it.release() }
        request?.let { context.applicationContext.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it) }
    }

}

/** State-free platform adapters; lifecycle, playback and publication stay in their existing owners. */
private fun release(context: Context, uri: Uri) {
    runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}

private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(AppearanceMotion.PREFS, Context.MODE_PRIVATE)
