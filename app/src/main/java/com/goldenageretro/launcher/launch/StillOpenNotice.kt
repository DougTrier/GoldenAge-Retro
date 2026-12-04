/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.themedSurface
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * Coming back from a game (Doug, 2026-11-03: "if someone plays a game and returns to GoldenAge retro we should notify
 * them and ask if they would like Golden Age Retro to close tha game and emulator"; INV-770). Goldenage cannot see
 * whether another app is still open, nor close it: Android 14 and later let an app stop only its own processes, and
 * Android advises against touching another app's even on older versions. So the person is told the game may still be
 * open and offered Android's own Force stop for that emulator, after saving in the game, since an emulator stopped from
 * outside can lose progress since the last save. Goldenage never closes a game itself (the October 6 exit policy).
 */
internal object StillOpenNotice {
    /** The game sent most recently, by launch, so the return can name it; held in memory only. */
    @Volatile private var sent: Pair<String, String?>? = null

    /** The notice the shell shows now, set once per claimed return; cleared by either answer. */
    var showing by androidx.compose.runtime.mutableStateOf<Shown?>(null)

    /** A dispatch the journal acknowledged: [launchId] sent [title] (null when unknown). */
    fun sent(launchId: String, title: String?) {
        // The title as the Library shows it, without the file's region, language tags or extension.
        sent = launchId to title?.let { com.goldenageretro.launcher.GameTitles.split(it).first }?.takeIf { it.isNotBlank() }
    }

    /** What to say for a return of [launchId] from [emulatorPackage]; null when that emulator is not installed here. */
    fun forReturn(context: Context, launchId: String, emulatorPackage: String): Shown? {
        if (emulatorPackage.isBlank() || emulatorPackage == context.packageName) return null
        val title = sent?.takeIf { it.first == launchId }?.second
        val emulator = try {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(emulatorPackage, 0)).toString() }
        } catch (_: Exception) { return null }
        return Shown(launchId, emulatorPackage, title, emulator)
    }

    /** Android's own app page for [emulatorPackage], where Force stop is; false when it cannot be opened. */
    fun openForceStop(context: Context, emulatorPackage: String): Boolean = try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", emulatorPackage, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    /** One return's notice: the game and emulator by name when known. */
    data class Shown(val launchId: String, val emulatorPackage: String, val title: String?, val emulator: String)

    /** The sentence for [shown]: the game by name when known (a cold return after Android closed Goldenage has none). */
    fun line(context: Context, shown: Shown): String =
        if (shown.title != null) context.getString(R.string.still_open_game_in, shown.title, shown.emulator)
        else context.getString(R.string.still_open_in, shown.emulator)
}

/** The player can resume through Recent apps, stay in the library, or open Android's app info. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StillOpenDialog(theme: Theme, shown: StillOpenNotice.Shown,
    // Read-only wiring-test observation of the actual dialog view; null in production, never input authority.
    observeWindow: ((View?) -> Unit)? = null, onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val first = remember(shown) { FocusRequester() }
    CompanionDialog(onDismissRequest = onDone) {
        val window = LocalView.current
        DisposableEffect(window, observeWindow) {
            observeWindow?.invoke(window)
            onDispose { observeWindow?.invoke(null) }
        }
        Column(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * NOTICE_WIDTH_ACTIONS).dp).fillMaxWidth()
            .padding(theme.metric(MetricRole.GAP).dp).themedSurface(theme)
            .verticalScroll(rememberScrollState()).padding(theme.metric(MetricRole.GAP).dp),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
            Copy(StillOpenNotice.line(context, shown), theme, MetricRole.HEAD, ColorRole.ACCENT)
            Copy(stringResource(com.goldenageretro.launcher.R.string.still_open_save_first), theme, MetricRole.CAPTION, ColorRole.MUTED)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
                Action(stringResource(R.string.still_open_leave), theme, Modifier.focusRequester(first), primary = true) { onDone() }
                Action(stringResource(R.string.still_open_close), theme) {
                    StillOpenNotice.openForceStop(context, shown.emulatorPackage)
                    onDone()
                }
            }
        }
    }
    LaunchedEffect(shown) { runCatching { first.requestFocus() } }
}

private const val NOTICE_WIDTH_ACTIONS = 12
