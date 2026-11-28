/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.goldenageretro.hardware.Observed
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** These are navigation sections, not alternative GPU/driver preferences. */
internal enum class GraphicsSection869(@StringRes val label: Int) {
    Device(R.string.graphics550_gpu_heading),
    Emulators(R.string.graphics550_emulators_heading),
    Package(R.string.graphics550_package_heading),
}

/** One immutable rendering owns both its actions and any choice opening. */
internal class GraphicsFrame869(val view: GraphicsView?, val reports: List<GraphicsReport>,
    val notices: Map<String, String>, val packageLines: List<String>?, val section: GraphicsSection869,
    val desiredPackage: String?) {
    val selected: Pair<EmulatorGraphics, EmulatorBuild>?
        get() = if (desiredPackage == null) view?.emulators?.firstOrNull()
            else view?.emulators?.firstOrNull { it.second.packageName == desiredPackage }

    fun lastReport(build: EmulatorBuild): GraphicsReport? {
        val renderer = (view?.gpu?.glRenderer as? Observed.Known)?.value
        return reports.lastOrNull {
            it.packageName == build.packageName && it.versionCode == build.versionCode && it.renderer == renderer
        }
    }
}

/** Only information scrolls; navigation, Open, reporting and package picking stay outside this reader. */
@Composable
internal fun GraphicsInformation869(theme: Theme, frame: GraphicsFrame869, compact: Boolean) {
    val gap = theme.tight() / 2
    val selected = frame.selected
    if (frame.section == GraphicsSection869.Emulators && selected != null && !compact) {
        Row(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                EmulatorGuidance869(theme, selected.first, selected.second)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                EmulatorReportInfo869(theme, frame, selected.first, selected.second)
            }
        }
    } else Column(Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap)) {
        when {
            frame.view == null && frame.section != GraphicsSection869.Package -> {
                Copy(stringResource(R.string.graphics550_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            frame.section == GraphicsSection869.Device -> {
                Copy(stringResource(R.string.graphics550_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
                frame.view?.let { GpuSection(theme, it.gpu) }
                CatalogNotice869(theme, frame)
            }
            frame.section == GraphicsSection869.Package -> {
                Copy(stringResource(R.string.graphics550_package_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                frame.packageLines?.forEach { Copy(it, theme, MetricRole.CAPTION, ColorRole.TEXT) }
            }
            selected == null -> Copy(stringResource(if (frame.desiredPackage == null)
                R.string.graphics550_no_emulators else R.string.graphics869_emulator_unavailable),
                theme, MetricRole.CAPTION, ColorRole.MUTED)
            else -> {
                EmulatorGuidance869(theme, selected.first, selected.second)
                EmulatorReportInfo869(theme, frame, selected.first, selected.second)
            }
        }
    }
}

/** Preserve support, steps and scope without inferring that an emulator loaded this process's driver. */
@Composable
private fun EmulatorGuidance869(theme: Theme, entry: EmulatorGraphics, build: EmulatorBuild) {
    Copy(stringResource(R.string.graphics550_build_line, build.label, build.versionName), theme)
    Copy(stringResource(when (entry.support) {
        DriverSupport.CustomDriver -> R.string.graphics550_support_custom
        DriverSupport.RendererOnly -> R.string.graphics550_support_renderer
        DriverSupport.None -> R.string.graphics550_support_none
        DriverSupport.Unknown -> R.string.graphics550_support_unknown
    }), theme, MetricRole.CAPTION)
    Copy(stringResource(entry.steps), theme, MetricRole.CAPTION)
    Copy(stringResource(entry.scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

/** Saved reports remain build/GPU-bound and explicitly user-reported, including failed-save notices. */
@Composable
private fun EmulatorReportInfo869(theme: Theme, frame: GraphicsFrame869, entry: EmulatorGraphics,
    build: EmulatorBuild) {
    CatalogNotice869(theme, frame)
    if (entry.checkedFrom != null && !GraphicsGuidance.checked(entry, build)) {
        Copy(stringResource(R.string.graphics550_not_checked), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
    Copy(stringResource(R.string.graphics550_results_heading), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    Copy(stringResource(R.string.graphics550_results_line, build.label), theme, MetricRole.CAPTION, ColorRole.MUTED)
    frame.lastReport(build)?.let {
        Copy(stringResource(R.string.graphics550_last_result, stringResource(resultLabel(it.result))),
            theme, MetricRole.CAPTION)
    }
    frame.notices[build.packageName]?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}

@Composable
private fun CatalogNotice869(theme: Theme, frame: GraphicsFrame869) {
    if (frame.view?.catalogReadable == false) Copy(stringResource(R.string.graphics550_catalog_unknown),
        theme, MetricRole.CAPTION, ColorRole.ACCENT)
}
