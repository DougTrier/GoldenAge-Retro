/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.ManualContextHelpSlot
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

// Games stored twice is not offered in 1.33.0.0 (Doug, 2026-11-25, after Codex's eighth release re-audit: "Turn the
// machinery off"): every file is its own card and nothing is hidden as a copy of another.
internal enum class StorageArea873(@StringRes val label: Int) {
    Cleanup(R.string.storage873_cleanup), Copies(R.string.copies_title),
}
internal enum class StorageCache873(@StringRes val label: Int, @StringRes val amount: Int, @StringRes val clear: Int) {
    Extras(R.string.storage873_extras, R.string.storage_extras, R.string.storage_clear_extras),
    Fingerprints(R.string.storage873_fingerprints, R.string.storage_fingerprints, R.string.storage_clear_fingerprints),
    Temporary(R.string.storage873_temporary, R.string.storage_temporary, R.string.storage_clear_temporary),
}

/** State/jobs are held at the page occurrence, while only the selected content enters the viewport. */
internal data class StorageContent873(
    val notice: Int?, val working: Boolean = false, val content: @Composable () -> Unit,
)

@Composable
internal fun StorageShell873(theme: Theme, area: StorageArea873, onArea: (StorageArea873) -> Unit,
    notices: List<Int>, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Copy(stringResource(R.string.storage_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            LookDropdown872(theme, stringResource(area.label),
                StorageArea873.entries.map { LookOption872(it.name, stringResource(it.label)) }, area.name, area) {
                onArea(StorageArea873.valueOf(it))
            }
        }
        ManualContextHelpSlot()
        notices.distinct().forEach { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

/** Finite readers: default wide pages use adjacent information/actions; enlarged text keeps readable scrolling. */
@Composable
internal fun StorageColumns873(theme: Theme, information: @Composable () -> Unit, controls: @Composable () -> Unit) {
    StorageColumns873(theme, glass = false, information = information, controls = controls)
}

/** An explicit surface role preserves old solid callers and the existing account-panel glass property. */
@Composable
internal fun StorageColumns873(theme: Theme, glass: Boolean, information: @Composable () -> Unit,
    controls: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS).dp &&
            LocalDensity.current.fontScale <= NORMAL_TEXT
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Column(Modifier.weight(INFO_SHARE).verticalScroll(rememberScrollState())) {
                    StorageCard873(theme, glass, information)
                }
                Column(Modifier.weight(1f - INFO_SHARE).verticalScroll(rememberScrollState())) {
                    StorageCard873(theme, glass, controls)
                }
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            StorageCard873(theme, glass, information); StorageCard873(theme, glass, controls)
        }
    }
}

@Composable
private fun StorageCard873(theme: Theme, glass: Boolean, content: @Composable () -> Unit) {
    val surface = if (glass) theme.glass() else theme.ink(ColorRole.SURFACE)
    Column(Modifier.fillMaxWidth().background(surface,
        RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .padding((theme.metric(MetricRole.PADDING) * PANEL_PADDING_SHARE).dp),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) { content() }
}

@Composable
internal fun StorageCleanup873(theme: Theme, use: StorageUse?, selected: StorageCache873,
    onSelect: (StorageCache873) -> Unit, artLimit: Long? = null, onArtLimit: ((Long?) -> Unit)? = null,
    onClear: (StorageCache873) -> Unit) {
    val context = LocalContext.current
    fun bytes(value: Long) = Formatter.formatShortFileSize(context, value)
    StorageColumns873(theme, information = {
        Copy(stringResource(R.string.storage_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (use != null) {
            Copy(stringResource(R.string.storage_free, bytes(use.free), bytes(use.total)), theme)
            Copy(stringResource(R.string.storage_art, bytes(use.art)), theme, MetricRole.CAPTION)
            Copy(stringResource(R.string.storage_box_art, bytes(use.downloaded.box)), theme, MetricRole.CAPTION)
            Copy(stringResource(R.string.storage_other_images, bytes(use.downloaded.images)), theme, MetricRole.CAPTION)
            Copy(stringResource(R.string.storage_art_details, bytes(use.downloaded.details)), theme, MetricRole.CAPTION)
            Copy(stringResource(R.string.storage_databases, bytes(use.databases)), theme, MetricRole.CAPTION)
        }
        // The person's limit on downloaded art (IMP-32.01, baseline 1055, INV-643); No limit is the default.
        if (onArtLimit != null) {
            val none = stringResource(R.string.art_limit_none)
            Copy(stringResource(R.string.art_limit_label), theme, weight = 600)
            LookDropdown872(theme, artLimit?.let(::bytes) ?: none,
                listOf(LookOption872(NO_LIMIT, none)) + ArtLimit.CHOICES.map { LookOption872(it.toString(), bytes(it)) },
                artLimit?.toString() ?: NO_LIMIT, artLimit ?: NO_LIMIT) { picked -> onArtLimit(picked.toLongOrNull()) }
            val together = use?.let { bytes(it.art + it.extras) } ?: ""
            Copy(stringResource(R.string.art_limit_line, together), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }) {
        if (use == null) Copy(stringResource(R.string.storage_measuring), theme, MetricRole.CAPTION, ColorRole.MUTED)
        else {
            LookDropdown872(theme, stringResource(selected.label),
                StorageCache873.entries.map { LookOption872(it.name, stringResource(it.label)) }, selected.name,
                listOf(use, selected)) { onSelect(StorageCache873.valueOf(it)) }
            val count = when (selected) {
                StorageCache873.Extras -> use.extras
                StorageCache873.Fingerprints -> use.fingerprints
                StorageCache873.Temporary -> use.temporary
            }
            Copy(stringResource(selected.amount, bytes(count)), theme, MetricRole.CAPTION)
            androidx.compose.runtime.key(selected) {
                Action(stringResource(selected.clear), theme, compact = true) { onClear(selected) }
            }
        }
    }
}

private const val WIDE_ACTIONS = 12
private const val NO_LIMIT = "none"
private const val NORMAL_TEXT = 1.1f
private const val INFO_SHARE = 0.45f

private const val PANEL_PADDING_SHARE = 2f / 3f
