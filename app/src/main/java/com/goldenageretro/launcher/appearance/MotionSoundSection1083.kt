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
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Appearance's Motion and sound section (IMP-32.08, baseline 1083): background music, off by default. */
@Composable
internal fun MotionSoundSection1083(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val stored = Appearance.motionShown.collectAsState().value
    var legacyOn by remember { mutableStateOf(BackgroundMusic.on(context)) }
    var legacyFile by remember { mutableStateOf(BackgroundMusic.file(context)) }
    val on = stored?.musicOn ?: legacyOn
    val file = if (stored == null) legacyFile else stored.song?.toUri()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && BackgroundMusic.choose(context, uri)) legacyFile = uri
    }
    val name by produceState<String?>(null, file) { value = file?.let { withContext(Dispatchers.IO) { shownName(context, it) } } }
    AppearancePanel872(theme) {
        Copy(stringResource(R.string.sound1083_music_title), theme, MetricRole.BODY, ColorRole.ACCENT)
        Copy(stringResource(R.string.sound1083_music_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        AppearanceButtons872(theme) {
            Action(stringResource(if (on) R.string.sound1083_music_on else R.string.sound1083_music_off), theme,
                compact = true) { if (BackgroundMusic.set(context, !on)) legacyOn = !on }
            Action(stringResource(R.string.sound1083_choose), theme, compact = true) { picker.launch(arrayOf("audio/*")) }
        }
        Copy(name?.let { stringResource(R.string.sound1083_file, it) } ?: stringResource(R.string.sound1083_no_file),
            theme, MetricRole.CAPTION)
    }
    MotionChoice1084(theme, MotionSound.Choice.COVER_SPIN, R.string.motion1084_spin_title, R.string.motion1084_spin_line,
        R.string.motion1084_spin_on, R.string.motion1084_spin_off)
    MotionChoice1084(theme, MotionSound.Choice.UI_SOUNDS, R.string.motion1084_sounds_title, R.string.motion1084_sounds_line,
        R.string.motion1084_sounds_on, R.string.motion1084_sounds_off)
    MotionChoice1084(theme, MotionSound.Choice.LAUNCH, R.string.motion1085_launch_title, R.string.motion1085_launch_line,
        R.string.motion1085_launch_on, R.string.motion1085_launch_off)
    AppearancePanel872(theme) {
        Copy(stringResource(R.string.intro1085_title), theme, MetricRole.BODY, ColorRole.ACCENT)
        Copy(stringResource(R.string.intro1085_where), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    com.goldenageretro.launcher.hop.HopSettingsPanel(theme)
}

/** One Motion and sound choice: its title, what it does, and its On or Off, kept at once (baseline 1084). */
@Composable
private fun MotionChoice1084(theme: Theme, choice: MotionSound.Choice, title: Int, line: Int, onLabel: Int, offLabel: Int) {
    val context = LocalContext.current.applicationContext
    val on = MotionSound.rememberOn(choice)
    AppearancePanel872(theme) {
        Copy(stringResource(title), theme, MetricRole.BODY, ColorRole.ACCENT)
        Copy(stringResource(line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        AppearanceButtons872(theme) {
            Action(stringResource(if (on) onLabel else offLabel), theme, compact = true) {
                MotionSound.set(context, choice, !on)
            }
        }
    }
}

/** The chosen file's name as its provider shows it; its last path part when the provider says none. */
private fun shownName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()
