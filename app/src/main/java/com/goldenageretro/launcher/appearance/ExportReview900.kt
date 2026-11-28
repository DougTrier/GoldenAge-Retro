/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.themedSurface
import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.DialogPress
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole

private enum class ExportDetail900(val label: Int) {
    Included(R.string.look900_included), Credits(R.string.look900_credits), Excluded(R.string.look900_excluded)
}

/** Existing modal/input/rendering policy, with an independently bounded reader and pinned owned actions. */
@Composable
internal fun ExportReview900(theme: Theme, ready: LookExportPreview900, publishing: Boolean,
    onBack: () -> Unit, onConfirm: () -> Unit) {
    val density = LocalDensity.current
    val back = remember(ready) { FocusRequester() }
    val press = remember(ready) { DialogPress { ready } }
    var detail by remember(ready) { mutableStateOf(ExportDetail900.Included) }
    DisposableEffect(ready) { onDispose { press.ended() } }
    CompanionDialog(onDismissRequest = { if (press.token(ready) === ready) onBack() }, dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(press)
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * REVIEW_WIDTH_ACTIONS).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    AppearanceButtons872(theme) {
                        Copy(stringResource(R.string.look900_review), theme, MetricRole.HEAD, ColorRole.ACCENT)
                        LookDropdown872(theme, stringResource(detail.label),
                            ExportDetail900.entries.map { LookOption872(it.name, stringResource(it.label)) },
                            detail.name, ready) { id -> detail = ExportDetail900.valueOf(id) }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        ExportDetails900(theme, ready, detail, publishing)
                    }
                    ExportActions900(theme, ready, publishing, back, onBack, onConfirm)
                }
            }
            LaunchedEffect(back) { focusIfPossible(back) }
        }
    }
}

@Composable
private fun ExportActions900(theme: Theme, ready: LookExportPreview900, publishing: Boolean, back: FocusRequester,
    onBack: () -> Unit, onConfirm: () -> Unit) {
    val host = LocalView.current
    if (publishing) Copy(stringResource(R.string.look900_publishing), theme, color = ColorRole.ACCENT)
    else AppearanceButtons872(theme) {
        OwnedAction(stringResource(R.string.look_import_back), theme, ready, modifier = Modifier.focusRequester(back)) {
            if (eligibleExportAction900(it, ready, host)) onBack()
        }
        if (ready.canPublish) OwnedAction(stringResource(R.string.look900_confirm), theme, ready, primary = true) {
            if (eligibleExportAction900(it, ready, host)) onConfirm()
        }
    }
}

@Composable
private fun ExportDetails900(theme: Theme, ready: LookExportPreview900, detail: ExportDetail900, publishing: Boolean) {
    when (detail) {
        ExportDetail900.Included -> ExportIncluded900(theme, ready, publishing)
        ExportDetail900.Credits -> {
            Copy(stringResource(R.string.look900_credits), theme, color = ColorRole.ACCENT)
            Copy(ready.credits.ifBlank { stringResource(R.string.look900_no_credits) }, theme, MetricRole.CAPTION)
        }
        ExportDetail900.Excluded -> {
            Copy(stringResource(R.string.look900_excluded), theme, color = ColorRole.ACCENT)
            for (id in listOf(R.string.look900_excluded_icons, R.string.look900_excluded_accounts,
                R.string.look900_excluded_library, R.string.look900_excluded_device)) {
                Copy(stringResource(id), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
    }
}

@Composable
private fun ExportIncluded900(theme: Theme, ready: LookExportPreview900, publishing: Boolean) {
    val context = LocalContext.current
    Copy(ready.name, theme, color = ColorRole.ACCENT)
    if (ready.author.isNotBlank()) Copy(stringResource(R.string.look900_by, ready.author), theme, MetricRole.CAPTION)
    Copy(stringResource(if (publishing) R.string.look900_writing_selection else R.string.look900_fixed_selection),
        theme, MetricRole.CAPTION, ColorRole.MUTED)
    ready.problem?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    ready.input.selection?.let { selection ->
        Copy(pluralStringResource(R.plurals.look955_selected_count, selection.ids.size, selection.ids.size), theme, MetricRole.CAPTION)
        for (key in selection.ids - LookParts955.present(ready.input.look)) {
            Copy(stringResource(R.string.look955_inherit, componentLabel955(key)), theme, MetricRole.CAPTION)
        }
    }
    for ((key, value) in ready.properties) {
        Copy(stringResource(R.string.look900_property, propertyName900(context, key), value), theme, MetricRole.CAPTION)
    }
    for ((scope, present) in ready.backgrounds) {
        val label = when (scope) {
            ScreenScope.BOTH -> R.string.look_scope_both
            ScreenScope.MAIN -> R.string.look_scope_main
            ScreenScope.COMPANION -> R.string.look_scope_companion
        }
        Copy(stringResource(if (present) R.string.look900_background else R.string.look900_background_missing,
            stringResource(label)), theme, MetricRole.CAPTION)
    }
    ready.input.look.iconDependency?.let { icon ->
        Copy(icon.packageName?.let { stringResource(R.string.look984_icon_dependency, it) }
            ?: stringResource(R.string.look984_icon_own), theme, MetricRole.CAPTION)
    }
    Copy(stringResource(R.string.look900_pictures, ready.pictures), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

internal fun propertyName900(context: Context, key: String): String =
    themingPartName1052(context, key) ?: context.getString(propertyLabel900(key))

internal fun propertyLabel900(key: String): Int = ColorRole.entries.firstOrNull { "color.${it.key}" == key }?.let { colourLabel872(it) }
        ?: MetricRole.entries.firstOrNull { "metric.${it.key}" == key }?.let { metricLabel872(it) }
        ?: TypeRole.entries.firstOrNull { "font.${it.key}" == key }?.let { fontLabel872(it) }
        ?: EXTRA_LABELS900[key] ?: R.string.look900_other_property

private fun eligibleExportAction900(owner: Any, ready: LookExportPreview900, host: View): Boolean =
    owner === ready && host.hasWindowFocus()

private val EXTRA_LABELS900 = mapOf(
    IconDependency984.KEY to R.string.look_icon_packs,
    "image.backdrop" to R.string.look900_image_backdrop, "image.cabinet" to R.string.look900_image_cabinet,
    "brand.gradient" to R.string.look900_brand_gradient, "brand.shadow" to R.string.look900_brand_shadow,
    "brand.shadowOffset" to R.string.look900_brand_offset, "brand.shadowStroke" to R.string.look900_brand_shadow_stroke,
    "brand.stroke" to R.string.look900_brand_stroke, "brand.wordSpacing" to R.string.look900_brand_spacing,
    "brand.designSize" to R.string.look900_brand_size, "brand.swash" to R.string.look900_brand_swash,
    "brand.swashStroke" to R.string.look900_brand_swash_stroke, "brand.initials" to R.string.look900_brand_initials,
    "brand.solidScale" to R.string.look900_brand_scale,
)

private const val REVIEW_WIDTH_ACTIONS = 14
