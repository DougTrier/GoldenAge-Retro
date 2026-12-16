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

/** Result of verifying host pairing and running app before issuing a host-wide Sunshine `/cancel` (INV-EX-12). */
internal sealed interface VerifiedQuitOutcome {
    data object Closed : VerifiedQuitOutcome
    data object HostGone : VerifiedQuitOutcome
    data object AlreadyIdle : VerifiedQuitOutcome
    data class DifferentAppRunning(val currentHost: GameStreamHost, val currentAppId: Int) : VerifiedQuitOutcome
    data object NoAnswer : VerifiedQuitOutcome
    data object Refused : VerifiedQuitOutcome
}

/** What the Library says about a PC still streaming after a Sunshine title (baseline 1149, INV-838, INV-EX-12). */
internal object LeftRunning {
    /** The running app's name as the host listed it, or null when it is not one Goldenage found there. */
    fun name(host: GameStreamHost, appId: Int): String? = host.apps[appId]

    /**
     * Re-verifies that [expectedHost] is still paired with the same address and pinned certificate and is still
     * streaming [expectedAppId] before sending `/cancel`, then post-verifies that the host returned to idle
     * (INV-EX-12). Never issues `/cancel` when the host was forgotten, re-paired, already idle, unreachable, or
     * switched to a different app.
     */
    fun executeVerifiedQuit(
        expectedHost: GameStreamHost,
        expectedAppId: Int,
        findPairedHost: (java.util.UUID) -> GameStreamHost?,
        queryRunningApp: (GameStreamHost) -> Int?,
        sendQuit: (GameStreamHost) -> Boolean?,
    ): VerifiedQuitOutcome {
        val currentHost = findPairedHost(expectedHost.id) ?: return VerifiedQuitOutcome.HostGone
        if (currentHost.address != expectedHost.address ||
            !currentHost.certificate.contentEquals(expectedHost.certificate)
        ) {
            return VerifiedQuitOutcome.HostGone
        }
        val runningBefore = queryRunningApp(currentHost) ?: return VerifiedQuitOutcome.NoAnswer
        if (runningBefore == 0) return VerifiedQuitOutcome.AlreadyIdle
        if (runningBefore != expectedAppId) {
            return VerifiedQuitOutcome.DifferentAppRunning(currentHost, runningBefore)
        }
        val cancelled = sendQuit(currentHost) ?: return VerifiedQuitOutcome.NoAnswer
        if (!cancelled) return VerifiedQuitOutcome.Refused
        val runningAfter = queryRunningApp(currentHost) ?: return VerifiedQuitOutcome.NoAnswer
        return if (runningAfter == 0) VerifiedQuitOutcome.Closed else VerifiedQuitOutcome.Refused
    }

    /** Refreshes the displayed row on resume; clears stale rows whenever the host is gone, unreachable, or idle. */
    fun resolveResumeRow(
        lastSentHostId: java.util.UUID?,
        pairedHosts: List<GameStreamHost>,
        queryRunningApp: (GameStreamHost) -> Int?,
    ): Pair<RunningStreamApp?, Boolean> {
        val hostId = lastSentHostId ?: return null to false
        val host = pairedHosts.firstOrNull { it.id == hostId } ?: return null to true
        val app = queryRunningApp(host) ?: return null to false
        return if (app == 0) null to true else RunningStreamApp(host, app) to false
    }
}

/**
 * Back on Goldenage after it sent a Sunshine title to Moonlight (baseline 1149; Doug, 2026-11-05: "it left Steam big
 * picture mode on the PC, I had to exit big picture mode"): Moonlight's Back only disconnects, and the host keeps the app
 * running. The paired host is asked once what it is streaming; while it is, the line names it with Quit it, which
 * re-verifies the paired host and running app before asking the host to quit (INV-EX-12). A host that does not answer
 * clears stale Quit rows rather than leaving an unverified remote cancellation control on screen.
 */
internal data class RunningStreamApp(val host: GameStreamHost, val appId: Int)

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
            val hostId = MoonlightStarts.lastSent
            if (hostId == null) {
                shown = null
                return@repeatOnLifecycle
            }
            val (resolved, clearLastSent) = withContext(Dispatchers.IO) {
                LeftRunning.resolveResumeRow(hostId, GameStreamHosts.all(context), GameStreamHosts::verifiedRunning)
            }
            if (clearLastSent) MoonlightStarts.lastSent = null
            shown = resolved
            if (resolved != null) said = null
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
                val outcome = withContext(Dispatchers.IO) {
                    LeftRunning.executeVerifiedQuit(
                        expectedHost = host,
                        expectedAppId = app,
                        findPairedHost = { id -> GameStreamHosts.all(context).firstOrNull { it.id == id } },
                        queryRunningApp = GameStreamHosts::verifiedRunning,
                        sendQuit = GameStreamHosts::quit,
                    )
                }
                quitting = false
                when (outcome) {
                    VerifiedQuitOutcome.Closed -> {
                        said = R.string.moonlight1149_quit_done
                        shown = null
                        MoonlightStarts.lastSent = null
                    }
                    VerifiedQuitOutcome.AlreadyIdle -> {
                        said = R.string.moonlight1149_already_closed
                        shown = null
                        MoonlightStarts.lastSent = null
                    }
                    VerifiedQuitOutcome.HostGone -> {
                        said = R.string.moonlight1147_no_host
                        shown = null
                        MoonlightStarts.lastSent = null
                    }
                    is VerifiedQuitOutcome.DifferentAppRunning -> {
                        shown = RunningStreamApp(outcome.currentHost, outcome.currentAppId)
                        said = R.string.moonlight1149_changed_app
                    }
                    VerifiedQuitOutcome.NoAnswer -> said = R.string.moonlight1149_quit_no_answer
                    VerifiedQuitOutcome.Refused -> said = R.string.moonlight1149_quit_refused
                }
            }
        }
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2) }
    }
}

internal const val STREAM_LEFT_RUNNING = "moonlight1149-left-running"
