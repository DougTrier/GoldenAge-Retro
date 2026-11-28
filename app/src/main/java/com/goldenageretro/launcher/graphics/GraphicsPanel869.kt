/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import com.goldenageretro.launcher.themedSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.ManualContextHelpSlot
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Sections and exact emulator identity replace the unbounded stack; no new driver or report preference is stored. */
@Composable
internal fun GraphicsPanel869(theme: Theme, view: GraphicsView?, savedReports: List<GraphicsReport>,
    notices: Map<String, String>, packageLine: List<String>?, onOpen: (EmulatorBuild) -> Unit,
    onReport: (EmulatorBuild, GraphicsResult) -> Unit, onChoosePackage: () -> Unit) {
    var sectionName by rememberSaveable { mutableStateOf(GraphicsSection869.Device.name) }
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    val section = GraphicsSection869.entries.firstOrNull { it.name == sectionName } ?: GraphicsSection869.Device
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frame = remember(theme, LocalDensity.current, maxWidth, maxHeight, view,
            savedReports, notices,
            packageLine, section, selectedPackage,
            onOpen, onReport, onChoosePackage) {
            GraphicsFrame869(view, savedReports.toList(), notices.toMap(), packageLine?.toList(),
                section, selectedPackage)
        }
        val current by rememberUpdatedState(frame)
        var opening by remember(frame) { mutableStateOf<GraphicsOpening869?>(null) }
        fun owned(token: Any, action: () -> Unit) { if (token === current) action() }
        val sections = GraphicsSection869.entries.map { GraphicsOption869(it.name, stringResource(it.label)) }
        val emulators = view?.emulators.orEmpty().map { (_, build) ->
            GraphicsOption869(build.packageName, build.label, "${build.versionName} · ${build.packageName}")
        }
        val results = GraphicsResult.entries.map { GraphicsOption869(it.name, stringResource(resultLabel(it))) }
        val sectionTitle = stringResource(R.string.graphics869_sections)
        val emulatorTitle = stringResource(R.string.graphics550_emulators_heading)
        val reportTitle = stringResource(R.string.graphics550_results_heading)
        val selected = frame.selected
        val compact = maxWidth < (theme.metric(MetricRole.ACTION) * WIDE_ACTION_COLUMNS).dp ||
            LocalDensity.current.fontScale > NORMAL_FONT_SCALE
        Column(Modifier.fillMaxSize()
            .themedSurface(theme)
            .padding((theme.metric(MetricRole.PADDING) * INSET_SCALE).dp),
            verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
            GraphicsHeader869(theme, frame,
                onSection = { token -> owned(token) {
                    opening = GraphicsOpening869(frame, sectionTitle, sections, section.name) { sectionName = it }
                } },
                onEmulator = { token -> owned(token) {
                    opening = GraphicsOpening869(frame, emulatorTitle, emulators, selected?.second?.packageName) {
                        selectedPackage = it
                    }
                } },
                onOpen = { token, build -> owned(token) { onOpen(build) } },
                onPackage = { token -> owned(token, onChoosePackage) })
            ManualContextHelpSlot()
            Box(Modifier.weight(1f).fillMaxWidth()) { GraphicsInformation869(theme, frame, compact) }
            GraphicsReports869(theme, frame, compact,
                onChoices = { token -> owned(token) {
                    opening = reportOpening869(frame, reportTitle, results, onReport)
                } },
                onReport = { token, build, result -> owned(token) { onReport(build, result) } })
        }
        opening?.let { shown ->
            GraphicsActiveChoices869(theme, shown, current, { opening === shown }, { opening = null })
        }
    }
}

private fun reportOpening869(frame: GraphicsFrame869, title: String, results: List<GraphicsOption869>,
    onReport: (EmulatorBuild, GraphicsResult) -> Unit): GraphicsOpening869 {
    val build = frame.selected?.second
    return GraphicsOpening869(frame, title, results, build?.let { frame.lastReport(it)?.result?.name }) { id ->
        if (build != null) GraphicsResult.entries.firstOrNull { it.name == id }?.let { onReport(build, it) }
    }
}

@Composable
private fun GraphicsActiveChoices869(theme: Theme, shown: GraphicsOpening869, current: GraphicsFrame869,
    isOpen: () -> Boolean, clear: () -> Unit) {
    fun eligible(token: Any) = token === shown && shown.live && shown.frame === current && isOpen()
    GraphicsChoices869(theme, shown,
        onPick = { token, id ->
            if (eligible(token) && shown.options.any { it.id == id }) {
                clear()
                shown.choose(id)
                shown.retire()
            }
        },
        onClose = { if (eligible(it)) { clear(); shown.retire() } },
        onInputLost = { if (isOpen()) { clear(); shown.retire() } })
}

@Composable
private fun GraphicsHeader869(theme: Theme, frame: GraphicsFrame869, onSection: (Any) -> Unit,
    onEmulator: (Any) -> Unit, onOpen: (Any, EmulatorBuild) -> Unit, onPackage: (Any) -> Unit) {
    val selected = frame.selected
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
        Copy(stringResource(R.string.graphics550_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
        Dropdown869(theme, stringResource(frame.section.label), frame, onSection)
        if (frame.section == GraphicsSection869.Emulators && !frame.view?.emulators.isNullOrEmpty()) {
            Dropdown869(theme, selected?.second?.label ?: stringResource(R.string.graphics869_choose_emulator),
                frame, onEmulator)
            selected?.second?.let { build ->
                OwnedAction(stringResource(R.string.graphics869_open), theme, frame, compact = true,
                    description = stringResource(R.string.graphics550_open, build.label)) { onOpen(it, build) }
            }
        }
        if (frame.section == GraphicsSection869.Package) {
            OwnedAction(stringResource(R.string.graphics550_package_choose), theme, frame, onPress = onPackage)
        }
    }
}

@Composable
private fun GraphicsReports869(theme: Theme, frame: GraphicsFrame869, compact: Boolean,
    onChoices: (Any) -> Unit, onReport: (Any, EmulatorBuild, GraphicsResult) -> Unit) {
    val selected = frame.selected ?: return
    if (frame.section != GraphicsSection869.Emulators) return
    if (compact) Dropdown869(theme, stringResource(R.string.graphics550_results_heading), frame, onChoices)
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
        GraphicsResult.entries.forEach { result ->
            OwnedAction(stringResource(resultLabel(result)), theme, frame) { onReport(it, selected.second, result) }
        }
    }
}

/** Existing themed action/press policy, with a visible selected value and a conventional dropdown marker. */
@Composable
private fun Dropdown869(theme: Theme, label: String, frame: GraphicsFrame869, choose: (Any) -> Unit) {
    OwnedAction(stringResource(R.string.graphics869_dropdown, label), theme, frame, compact = true, onPress = choose)
}

private const val WIDE_ACTION_COLUMNS = 15
private const val NORMAL_FONT_SCALE = 1.1f
private const val INSET_SCALE = 2f / 3f
