/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The current render snapshot; action ownership remains on its separately remembered frame. */
internal class HelpResourceView(val catalog: HelpResourcesCatalog, val place: ManualPlace,
    val category: String?, val device: HelpResourceDevice?, val answer: ManualSearchResult) {
    val resource = catalog.resource(place.open)
    val home = resource == null && category == null && answer == ManualSearchResult.NoQuery
    val devices = resource == null && category == "your-device" && device == null &&
        answer == ManualSearchResult.NoQuery
    val deviceResources = device?.let { catalog.forDevice(it.id) }
    val matches = catalog.listed(category, answer).let { found ->
        if (deviceResources == null) found
        else catalog.listed(null, answer).filter { it in deviceResources.first }
    }
    val listed = when {
        home -> catalog.categories.map { "help.category.${it.id}" }
        devices -> catalog.devices.map { it.navigationId }
        else -> matches.map { it.navigationId }
    }
    val title = resource?.title ?: device?.title ?: catalog.categories.firstOrNull { it.id == category }?.title
}

@Composable
internal fun HelpResourceCategories(theme: Theme, view: HelpResourceView, rows: HelpResourceRows,
    frame: HelpResourceFrame, onPress: (Any, String) -> Unit) {
    Copy(stringResource(R.string.help_resources_intro), theme)
    Copy(stringResource(R.string.help_resources_categories), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    view.catalog.categories.forEach { category ->
        val id = "help.category.${category.id}"
        Column(Modifier.onGloballyPositioned { rows.anchors.row(id, it) }) {
            OwnedAction(category.title, theme, frame,
                modifier = Modifier.fillMaxWidth().focusRequester(rows.focusers.getValue(id))) {
                onPress(it, category.id)
            }
            Copy(category.description, theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

@Composable
internal fun HelpResourceMatches(theme: Theme, view: HelpResourceView, rows: HelpResourceRows,
    frame: HelpResourceFrame, onPress: (Any, HelpResource) -> Unit) {
    if (view.deviceResources?.second == true) {
        Copy(stringResource(R.string.help_resources_general), theme, color = ColorRole.ACCENT)
        Copy(stringResource(R.string.help_resources_general_hint), theme)
    }
    HelpResourceMatchNotice(theme, view)
    view.matches.forEach { row ->
        Column(Modifier.onGloballyPositioned { rows.anchors.row(row.navigationId, it) }) {
            OwnedAction(row.title, theme, frame,
                modifier = Modifier.fillMaxWidth().focusRequester(rows.focusers.getValue(row.navigationId))) { token ->
                onPress(token, row)
            }
            Copy(row.provider, theme, MetricRole.CAPTION, ColorRole.FOCUS)
            HelpResourceMetadata(theme, row)
            Copy(row.description, theme, MetricRole.CAPTION)
            HelpResourceReviewed(theme, row)
        }
    }
}

@Composable
private fun HelpResourceMatchNotice(theme: Theme, view: HelpResourceView) {
    when (view.answer) {
        ManualSearchResult.TooLong -> Copy(stringResource(R.string.manual_too_long), theme, color = ColorRole.ACCENT)
        ManualSearchResult.InvalidQuery ->
            Copy(stringResource(R.string.manual_invalid), theme, color = ColorRole.ACCENT)
        else -> if (view.matches.isEmpty()) Copy(stringResource(R.string.help_resources_none), theme)
    }
}

@Composable
internal fun HelpResourceDeviceRows(theme: Theme, catalog: HelpResourcesCatalog, anchors: ManualAnchors,
    frame: HelpResourceFrame, focusers: Map<String, FocusRequester>, onPress: (Any, HelpResourceDevice) -> Unit) {
    listOf("testbed" to R.string.help_resources_testbed, "phone-tv" to R.string.help_resources_phone_tv,
        "more" to R.string.help_resources_more_devices).forEach { (group, title) ->
        Copy(stringResource(title), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        catalog.devices.filter { it.group == group }.forEach { device ->
            Box(Modifier.onGloballyPositioned { anchors.row(device.navigationId, it) }) {
                OwnedAction(device.title, theme, frame,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusers.getValue(device.navigationId))) {
                    onPress(it, device)
                }
            }
        }
    }
}

@Composable
internal fun HelpResourceDetail(theme: Theme, resource: HelpResource, frame: HelpResourceFrame,
    onPress: (Any, Boolean) -> Unit) {
    Copy(resource.provider, theme, MetricRole.HEAD, ColorRole.FOCUS)
    HelpResourceMetadata(theme, resource)
    Copy(stringResource(when (resource.source) {
        HelpSourceKind.OFFICIAL -> R.string.help_resources_official
        HelpSourceKind.INDEPENDENT -> R.string.help_resources_independent
        HelpSourceKind.COMMUNITY -> R.string.help_resources_community_source
    }), theme, MetricRole.CAPTION, ColorRole.MUTED)
    Copy(resource.description, theme)
    if (resource.userNote.isNotBlank()) Copy(resource.userNote, theme)
    HelpResourceReviewed(theme, resource)
    OwnedAction(stringResource(R.string.help_resources_open), theme, frame) { onPress(it, false) }
    if (resource.kind == HelpResourceKind.VIDEO && HelpResourceUrls.youtubeVideo(resource.url) != null) {
        OwnedAction(stringResource(R.string.help_resources_cast), theme, frame) { onPress(it, true) }
        Copy(stringResource(R.string.help_resources_cast_hint), theme, MetricRole.CAPTION)
    }
}

@Composable
internal fun HelpResourceMetadata(theme: Theme, resource: HelpResource) {
    val kind = stringResource(when (resource.kind) {
        HelpResourceKind.GUIDE -> R.string.help_resources_guide
        HelpResourceKind.VIDEO -> R.string.help_resources_video
        HelpResourceKind.DOCUMENTATION -> R.string.help_resources_documentation
        HelpResourceKind.COMMUNITY -> R.string.help_resources_community
        HelpResourceKind.PDF -> R.string.help_resources_pdf
    })
    Copy(listOf(kind, resource.skillLevel.replaceFirstChar { it.uppercase() }).joinToString(" · "),
        theme, MetricRole.CAPTION, ColorRole.MUTED)
    Copy((resource.deviceTags + resource.systemTags).joinToString(" · ") { it.replace('-', ' ') },
        theme, MetricRole.CAPTION, ColorRole.MUTED)
}

@Composable
internal fun HelpResourceReviewed(theme: Theme, resource: HelpResource) {
    val locale = LocalConfiguration.current.locales[0]
    resource.lastVerified?.let { checked ->
        Copy(stringResource(R.string.help_resources_verified,
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(checked),
            java.net.URI(resource.url).host), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}
