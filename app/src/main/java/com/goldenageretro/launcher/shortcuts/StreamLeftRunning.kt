/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Library says about a PC still streaming after a Sunshine title (baseline 1149, INV-838). */
internal object LeftRunning {
    /** The running app's name as the host listed it, or null when it is not one Goldenage found there. */
    fun name(host: GameStreamHost, appId: Int): String? = host.apps[appId]
}

/**
 * Back on Goldenage after it sent a Sunshine title to Moonlight (baseline 1149; Doug, 2026-11-05: "it left Steam big
 * picture mode on the PC, I had to exit big picture mode"): Moonlight's Back only disconnects, and the host keeps the app
 * running. The paired host is asked once what it is streaming; while it is, the line names it with Quit it, which asks
 * the host to quit (its own undo steps close the app and put the display back). A host that does not answer says
 * nothing; nothing is asked again until Goldenage sends another title.
 */
private data class RunningStreamApp(val host: GameStreamHost, val appId: Int)

@Composable
internal fun StreamLeftRunning(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<RunningStreamApp?>(null) }
    var quitting by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val hostId = MoonlightStarts.lastSent ?: return@repeatOnLifecycle
            val host = withContext(Dispatchers.IO) { GameStreamHosts.all(context) }.firstOrNull { it.id == hostId }
            if (host == null) { MoonlightStarts.lastSent = null; return@repeatOnLifecycle }
            val app = withContext(Dispatchers.IO) { GameStreamHosts.running(host) } ?: return@repeatOnLifecycle
            if (app == 0) {
                MoonlightStarts.lastSent = null
                shown = null
            } else {
                said = null
                shown = RunningStreamApp(host, app)
            }
        }
    }
    val current = shown
    if (current == null) {
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2) }
        return
    }
    val (host, app) = current
    FlowRow(Modifier.fillMaxWidth().testTag(STREAM_LEFT_RUNNING), itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val name = LeftRunning.name(host, app)
        Copy(if (name != null) stringResource(R.string.moonlight1149_running, name, host.name)
            else stringResource(R.string.moonlight1149_running_unnamed, host.name), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2)
        Action(stringResource(if (quitting) R.string.moonlight1149_quitting else R.string.moonlight1149_quit), theme,
            compact = true) {
            if (quitting) return@Action
            quitting = true
            scope.launch {
                val quit = withContext(Dispatchers.IO) { GameStreamHosts.quit(host) }
                val after = if (quit == true) withContext(Dispatchers.IO) { GameStreamHosts.running(host) } else null
                quitting = false
                when {
                    quit == true && after == 0 -> { said = R.string.moonlight1149_quit_done; shown = null; MoonlightStarts.lastSent = null }
                    quit == null -> said = R.string.moonlight1149_quit_no_answer
                    else -> said = R.string.moonlight1149_quit_refused
                }
            }
        }
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2) }
    }
}

internal const val STREAM_LEFT_RUNNING = "moonlight1149-left-running"
