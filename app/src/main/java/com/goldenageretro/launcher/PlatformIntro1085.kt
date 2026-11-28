/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.goldenageretro.launcher.appearance.MotionSound

/**
 * Platform intro videos (IMP-32.08, baseline 1085): a video file the person chose for a platform, played full screen when
 * they open that platform in the Library. None by default; any button or a tap skips it, the end or an unreadable file
 * closes it at once, and it takes audio focus only briefly, so background music pauses and comes back (INV-705).
 */
internal object PlatformIntros {
    private const val PREFS = "platform-intros"

    fun video(context: Context, platform: String): Uri? =
        prefs(context).getString(platform, null)?.toUri()

    /** Keeps [uri] as [platform]'s intro, or takes it away when null; the previous file's read permission is given back. */
    @Synchronized
    fun set(context: Context, platform: String, uri: Uri?): Boolean {
        val resolver = context.contentResolver
        if (uri != null) {
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            // Another app's video is kept only with lasting permission to read it: without one the earlier intro
            // stays, and its permission with it (Codex release re-audit 18, finding 18-09). A file of this app's own
            // needs none.
            val granted = uri.scheme != android.content.ContentResolver.SCHEME_CONTENT || runCatching {
                resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            }.getOrDefault(false)
            if (!granted) return false
        }
        val previous = video(context, platform)
        val edit = prefs(context).edit()
        val written = (if (uri == null) edit.remove(platform) else edit.putString(platform, uri.toString())).commit()
        // Given back only when no other platform's intro is that same file (the inventory sweep after Codex's
        // seventeenth re-audit): one video can open several platforms.
        val stillNamed = previous != null && prefs(context).all.values.any { it == previous.toString() }
        if (written && previous != null && previous != uri && !stillNamed) {
            runCatching { resolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        return written
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** The video over the whole screen until it ends, fails or the person skips it; [onDone] runs once. */
@Composable
internal fun PlatformIntroVideo(uri: Uri, onDone: () -> Unit) {
    val done by rememberUpdatedState(onDone)
    val once = remember(uri) { java.util.concurrent.atomic.AtomicBoolean(false) }
    fun finish() { if (once.compareAndSet(false, true)) done() }
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black).testTag(INTRO_TAG)
        .focusRequester(focus).focusable()
        .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) finish(); true }
        .clickable { finish() }, contentAlignment = Alignment.Center) {
        AndroidView(factory = { context ->
            VideoView(context).apply {
                // Brief focus: background music pauses for the intro and comes back after it (INV-703, INV-705).
                setAudioFocusRequest(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                setOnCompletionListener { finish() }
                setOnErrorListener { _, _, _ -> finish(); true }
                setVideoURI(uri)
                start()
            }
        }, onRelease = { it.stopPlayback() })
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

internal const val INTRO_TAG = "platform-intro"

/**
 * The options a game starts with (baseline 1085): with the launch animation on, the game's window grows in as it opens
 * (Android's own custom window animation, skipped by Android when its animations are off); on a named screen, that
 * screen. Null when neither applies, so a start is exactly as it was before.
 */
internal fun launchOptions(context: Context, displayId: Int?, animate: Boolean =
    MotionSound.on(context, MotionSound.Choice.LAUNCH)): ActivityOptions? {
    if (!animate && displayId == null) return null
    val options = if (animate) ActivityOptions.makeCustomAnimation(context, R.anim.launch1085_enter, R.anim.launch1085_exit)
        else ActivityOptions.makeBasic()
    if (displayId != null) options.setLaunchDisplayId(displayId)
    return options
}
