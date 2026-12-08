/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/**
 * A Needs review trial (IMP-32.22, INV-796; Doug, 2026-11-04: "Look at game => Select System => Test that game on that
 * system => if works then we save, if not try next system and test"). The trial a person sent is remembered for this
 * process, so the question is waiting when they come back from the emulator; nothing about it is saved.
 */
internal object ReviewTrials {
    data class Trial(val documentId: String, val gameId: String, val system: NeedsReviewService.System)
    var asking by mutableStateOf<Trial?>(null)
}

/** The installed emulators for every system, read once off the main thread; empty until read (INV-798). */
@Composable
internal fun rememberEmulatorNames(review: NeedsReviewService): Map<String, List<String>> {
    val context = LocalContext.current.applicationContext
    return androidx.compose.runtime.produceState(emptyMap<String, List<String>>(), review) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.goldenageretro.launcher.launch.InstalledEmulators.bySystem(context, review.allSystems().map { it.platformId })
        }
    }.value
}

/**
 * Every system for the full list, those this device has an emulator for first (each group by name), with what plays
 * each beneath it or that none is installed yet (INV-798; Doug: "for people who do not know").
 */
internal fun emulatorChoices(all: List<NeedsReviewService.System>, names: Map<String, List<String>>, none: String):
    Pair<List<NeedsReviewService.System>, Map<String, String>> {
    if (names.isEmpty()) return all to emptyMap()
    val sorted = all.sortedWith(compareBy({ names[it.platformId].isNullOrEmpty() }, { it.displayName }))
    return sorted to all.associate { it.platformId to (names[it.platformId]?.takeIf { n -> n.isNotEmpty() }?.joinToString(", ") ?: none) }
}

/**
 * Why a trial found nothing to test with, said as it is (the hands-on walkthrough on the Thor, November 28, 2026): an
 * installed RetroArch whose cores are not checked yet, or that lacks the core, is never "no emulator installed", which
 * read as nothing to play it with beside the line naming RetroArch as what plays it.
 */
internal fun nothingToTest(res: android.content.res.Resources, choices: RouteChoices, system: String): String = when {
    choices.unknownCoresIn.isNotEmpty() && choices.coreAccessRequests.isNotEmpty() ->
        res.getString(R.string.trial1122_cores_unchecked, choices.unknownCoresIn.joinToString(", "), system)
    choices.unknownCoresIn.isNotEmpty() ->
        res.getString(R.string.trial1122_cores_uncheckable, choices.unknownCoresIn.joinToString(", "))
    choices.missingCoresIn.isNotEmpty() ->
        res.getString(R.string.trial1122_cores_missing, choices.missingCoresIn.joinToString(", "))
    else -> res.getString(R.string.trial1122_no_emulator, system)
}

/** Test a system before keeping it: one game's row choices, its trial, and the question after it. */
@Composable
internal fun ReviewFileRow1122(theme: Theme, review: NeedsReviewService, group: NeedsReviewService.Group,
    file: NeedsReviewService.File, where: String, quick: List<NeedsReviewService.System>,
    // Test seam: production sends the trial through the real launcher.
    send: (suspend (LaunchTarget, String?) -> LaunchOutcome)? = null,
    /** The installed emulators for each system (INV-798); empty while unread. */
    names: Map<String, List<String>> = emptyMap(),
    keep: (NeedsReviewService.System) -> Unit) {
    val context = LocalContext.current
    val res = LocalResources.current
    val host = LocalView.current
    val scope = rememberCoroutineScope()
    val launcher = remember { if (send == null) GameLauncher.open(context.applicationContext) else null }
    DisposableEffect(launcher) { onDispose { launcher?.close() } }
    var selected by remember(file.documentId) { mutableStateOf<NeedsReviewService.System?>(null) }
    var emulators by remember(file.documentId) { mutableStateOf<List<RouteOption>?>(null) }
    var message by remember(file.documentId) { mutableStateOf<String?>(null) }
    var sending by remember(file.documentId) { mutableStateOf(false) }
    val name = file.name ?: file.documentId
    val title = name.substringBeforeLast('.', name).ifBlank { name }

    fun test(system: NeedsReviewService.System, routeId: String?) {
        if (sending) return
        sending = true; message = null
        scope.launch {
            val target = LaunchTarget(file.gameId, system.platformId)
            val outcome = send?.invoke(target, routeId)
                ?: checkNotNull(launcher) { "GameLauncher required when custom send hook is absent" }
                    .trial(target, routeId) { host.hasWindowFocus() }
            when (outcome) {
                is LaunchOutcome.Sent -> { emulators = null; selected = null
                    ReviewTrials.asking = ReviewTrials.Trial(file.documentId, file.gameId, system) }
                is LaunchOutcome.NeedsChoice -> emulators = outcome.choices.options.filter { it.fingerprint != null }
                    .takeIf { it.isNotEmpty() }
                    .also { if (it == null) message = nothingToTest(res, outcome.choices, system.displayName) }
                is LaunchOutcome.Refused -> message = res.getString(R.string.trial1122_stopped,
                    launchMessage(res, outcome, system.displayName) ?: res.getString(R.string.launch_unavailable))
                LaunchOutcome.Busy -> Unit
            }
            sending = false
        }
    }

    Copy(title, theme, MetricRole.BODY, ColorRole.ACCENT, maxLines = 2)
    Copy(where, theme, color = ColorRole.MUTED)
    val asking = ReviewTrials.asking?.takeIf { it.documentId == file.documentId }
    if (asking != null) {
        // Back from the trial: the person says whether it started; only Yes keeps the system.
        Copy(stringResource(R.string.trial1122_ask, title, asking.system.displayName), theme, MetricRole.BODY)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OwnedAction(stringResource(R.string.trial1122_yes, asking.system.displayName), theme, asking, primary = true, compact = true) {
                if (it === asking && host.hasWindowFocus()) { ReviewTrials.asking = null; keep(asking.system) }
            }
            OwnedAction(stringResource(R.string.trial1122_no), theme, asking, compact = true) {
                if (it === asking && host.hasWindowFocus()) ReviewTrials.asking = null
            }
        }
        return
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (system in quick) OwnedAction(system.displayName, theme, file, compact = true, primary = system == selected) {
            if (it === file && host.hasWindowFocus()) { selected = system; emulators = null; message = null }
        }
        val (every, under) = emulatorChoices(review.allSystems(), names, stringResource(R.string.names1123_none))
        ReviewSystemPicker879(theme, ReviewMenu879(Triple(review, group, file), stringResource(R.string.review1121_other), name, null,
            every, every, stringResource(R.string.trial1122_select), under), compact = true) { system ->
            selected = system; emulators = null; message = null
        }
    }
    val chosen = selected ?: run { message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }; return }
    // What will play it here, so a person who does not know the system's emulators sees it (INV-798).
    val plays = names[chosen.platformId]
    Copy(when {
        plays == null -> stringResource(R.string.trial1122_selected, chosen.displayName)
        plays.isEmpty() -> stringResource(R.string.names1123_selected_none, chosen.displayName)
        // Said as a list in the person's language, with the verb for one or more (INV-835).
        else -> androidx.compose.ui.res.pluralStringResource(R.plurals.names1123_selected, plays.size, chosen.displayName,
            android.icu.text.ListFormatter.getInstance().format(plays))
    }, theme, MetricRole.CAPTION, ColorRole.MUTED)
    val list = emulators
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (list == null) OwnedAction(stringResource(R.string.trial1122_test, chosen.displayName), theme, chosen, primary = true, compact = true) {
            if (it === chosen && host.hasWindowFocus()) test(chosen, null)
        } else for (option in list) OwnedAction(stringResource(R.string.trial1122_test_with, option.label), theme, option, primary = true, compact = true) {
            if (it === option && host.hasWindowFocus()) test(chosen, option.routeId)
        }
        OwnedAction(stringResource(R.string.trial1122_keep, chosen.displayName), theme, chosen to file, compact = true) {
            if (host.hasWindowFocus()) { selected = null; keep(chosen) }
        }
    }
    if (list != null) Copy(stringResource(R.string.trial1122_which, chosen.displayName), theme, MetricRole.CAPTION, ColorRole.MUTED)
    message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}
