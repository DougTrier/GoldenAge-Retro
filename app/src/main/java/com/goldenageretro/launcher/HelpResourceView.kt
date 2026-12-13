/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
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

/**
 * Self-contained interactive card wrapping a category, device, or resource together with all of its
 * metadata inside a single clear boundary so it is unmistakable which description belongs to which button.
 */
@Composable
private fun HelpResourceSelectableCard(
    theme: Theme,
    occurrence: Any,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onPress: (Any) -> Unit,
    content: @Composable ColumnScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val view = LocalView.current
    val press = rememberOwnedPress(occurrence) { token ->
        HapticFeedbackEngine.emit(view, view.context, HapticCue.BUTTON_CLICK)
        onPress(token)
    }
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.BUTTON)
    val btnStyle = theme.element(ThemeElement.BUTTON)
    val shape = elementShape(theme, btnStyle.round)
    val surface = if (polished) {
        Modifier.clip(shape).goldDeckButtonFrame(
            shape = shape,
            selectedOrFocused = focused,
            accent = false,
            focusColor = theme.ink(ColorRole.FOCUS),
            borderWidth = if (focused) 2.2.dp else 1.5.dp,
        )
    } else {
        val customFill = btnStyle.fill?.let { androidx.compose.ui.graphics.Color(it) }
        val customEdge = btnStyle.border?.let { androidx.compose.ui.graphics.Color(it) }
        val bg = if (focused) theme.ink(ColorRole.FOCUS).copy(alpha = 0.18f)
        else (customFill ?: theme.ink(ColorRole.INSET)).copy(alpha = btnStyle.opacity ?: 0.84f)
        val edge = if (focused) theme.ink(ColorRole.FOCUS)
        else customEdge ?: theme.ink(ColorRole.ACCENT).copy(alpha = 0.45f)
        Modifier.clip(shape).background(bg, shape).border(if (focused) 2.dp else 1.dp, edge, shape)
    }
    Column(
        modifier
            .defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .then(surface)
            .ownedPress(press, Role.Button)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content(focused)
    }
}

@Composable
private fun HelpResourceMetaPill(
    theme: Theme,
    label: String,
    role: ColorRole,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.background(theme.ink(role).copy(alpha = 0.14f), shape)
            .border(1.dp, theme.ink(role).copy(alpha = 0.45f), shape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Copy(label, theme, MetricRole.CAPTION, role, weight = 700, maxLines = 1, scale = 0.80f)
    }
}

@Composable
internal fun HelpResourceCategories(theme: Theme, view: HelpResourceView, rows: HelpResourceRows,
    frame: HelpResourceFrame, onPress: (Any, String) -> Unit) {
    Copy(stringResource(R.string.help_resources_intro), theme, color = ColorRole.MUTED)
    Copy(stringResource(R.string.help_resources_categories), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        view.catalog.categories.forEach { category ->
            val id = "help.category.${category.id}"
            val countLabel = if (category.id == "your-device") {
                pluralStringResource(
                    R.plurals.help_resources_device_count, view.catalog.devices.size, view.catalog.devices.size,
                )
            } else {
                val n = view.catalog.active.count { it.belongsTo(category.id) }
                pluralStringResource(R.plurals.help_resources_item_count, n, n)
            }
            HelpResourceSelectableCard(
                theme = theme,
                occurrence = frame,
                focusRequester = rows.focusers.getValue(id),
                modifier = Modifier.fillMaxWidth().onGloballyPositioned { rows.anchors.row(id, it) },
                onPress = { onPress(it, category.id) },
            ) { focused ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(end = 10.dp)) {
                        Copy(
                            category.title, theme, MetricRole.BODY,
                            if (focused) ColorRole.FOCUS else ColorRole.TEXT, weight = 700,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HelpResourceMetaPill(theme, countLabel, ColorRole.FOCUS)
                        Copy(
                            stringResource(R.string.help_resources_open_item_hint), theme, MetricRole.CAPTION,
                            if (focused) ColorRole.FOCUS else ColorRole.ACCENT, weight = 700, maxLines = 1,
                        )
                    }
                }
                Copy(category.description, theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
    }
}

@Composable
internal fun HelpResourceMatches(theme: Theme, view: HelpResourceView, rows: HelpResourceRows,
    frame: HelpResourceFrame, onPress: (Any, HelpResource) -> Unit) {
    if (view.deviceResources?.second == true) {
        val noteShape = RoundedCornerShape(10.dp)
        Column(
            Modifier.fillMaxWidth()
                .background(theme.ink(ColorRole.ACCENT).copy(alpha = 0.12f), noteShape)
                .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.45f), noteShape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Copy(stringResource(R.string.help_resources_general), theme, color = ColorRole.ACCENT, weight = 700)
            Copy(stringResource(R.string.help_resources_general_hint), theme, MetricRole.CAPTION)
        }
    }
    HelpResourceMatchNotice(theme, view)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        view.matches.forEach { row ->
            HelpResourceSelectableCard(
                theme = theme,
                occurrence = frame,
                focusRequester = rows.focusers.getValue(row.navigationId),
                modifier = Modifier.fillMaxWidth().onGloballyPositioned { rows.anchors.row(row.navigationId, it) },
                onPress = { token -> onPress(token, row) },
            ) { focused ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(end = 10.dp)) {
                        Copy(
                            row.title, theme, MetricRole.BODY,
                            if (focused) ColorRole.FOCUS else ColorRole.TEXT, weight = 700,
                        )
                    }
                    Copy(
                        stringResource(R.string.help_resources_read_item_hint), theme, MetricRole.CAPTION,
                        if (focused) ColorRole.FOCUS else ColorRole.ACCENT, weight = 700, maxLines = 1,
                    )
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Copy(row.provider, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, maxLines = 1)
                    HelpResourceMetaPill(theme, helpResourceKindLabel(row.kind), ColorRole.ACCENT)
                    HelpResourceMetaPill(
                        theme, row.skillLevel.replaceFirstChar { it.uppercase() }, ColorRole.MUTED,
                    )
                }
                Copy(row.description, theme, MetricRole.CAPTION, ColorRole.TEXT)
                Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.MUTED).copy(alpha = 0.22f)))
                HelpResourceTagsAndVerified(theme, row)
            }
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
    val handhelds = catalog.devices
        .filter { it.group == "testbed" || it.group == "more" }
        .sortedBy { it.title.lowercase() }
    val phonesAndTvs = catalog.devices
        .filter { it.group == "phone-tv" }
        .sortedBy { it.title.lowercase() }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalConfiguration.current.fontScale.coerceAtLeast(1f)
        val columns = if (maxWidth / fontScale >= 480.dp) 2 else 1
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                R.string.help_resources_testbed to handhelds,
                R.string.help_resources_phone_tv to phonesAndTvs,
            ).forEach { (title, groupDevices) ->
                if (groupDevices.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Copy(stringResource(title), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
                        groupDevices.chunked(columns).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                pair.forEach { device ->
                                    HelpResourceSelectableCard(
                                        theme = theme,
                                        occurrence = frame,
                                        focusRequester = focusers.getValue(device.navigationId),
                                        modifier = Modifier.weight(1f)
                                            .onGloballyPositioned { anchors.row(device.navigationId, it) },
                                        onPress = { onPress(it, device) },
                                    ) { focused ->
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(Modifier.weight(1f).padding(end = 8.dp)) {
                                                Copy(
                                                    device.title, theme, MetricRole.BODY,
                                                    if (focused) ColorRole.FOCUS else ColorRole.TEXT, weight = 700,
                                                )
                                            }
                                            Copy(
                                                stringResource(R.string.help_resources_open_item_hint), theme,
                                                MetricRole.CAPTION, if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                                                weight = 700, maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                if (columns == 2 && pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Framed overview card showing clearly which resource the user is reading before the action deck. */
@Composable
internal fun HelpResourceOverviewCard(theme: Theme, resource: HelpResource) {
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.PANEL)
    val shape = RoundedCornerShape(12.dp)
    val cardModifier = if (polished) {
        Modifier.fillMaxWidth().clip(shape)
            .goldDialogFrame(shape, theme.ink(ColorRole.INSET).copy(alpha = 0.88f), borderWidth = 1.6.dp)
            .padding(14.dp)
    } else {
        Modifier.fillMaxWidth().clip(shape)
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), shape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.35f), shape)
            .padding(14.dp)
    }
    Column(cardModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Copy(resource.provider, theme, MetricRole.BODY, ColorRole.FOCUS, weight = 700)
            HelpResourceMetaPill(theme, helpResourceKindLabel(resource.kind), ColorRole.ACCENT)
            HelpResourceMetaPill(theme, resource.skillLevel.replaceFirstChar { it.uppercase() }, ColorRole.FOCUS)
            HelpResourceMetaPill(
                theme,
                stringResource(
                    when (resource.source) {
                        HelpSourceKind.OFFICIAL -> R.string.help_resources_official
                        HelpSourceKind.INDEPENDENT -> R.string.help_resources_independent
                        HelpSourceKind.COMMUNITY -> R.string.help_resources_community_source
                    },
                ),
                ColorRole.MUTED,
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)))
        Copy(resource.description, theme, MetricRole.BODY, ColorRole.TEXT)
        if (resource.userNote.isNotBlank()) {
            val noteShape = RoundedCornerShape(8.dp)
            Box(
                Modifier.fillMaxWidth()
                    .background(theme.ink(ColorRole.ACCENT).copy(alpha = 0.12f), noteShape)
                    .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.38f), noteShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Copy(resource.userNote, theme, MetricRole.CAPTION, ColorRole.TEXT)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.MUTED).copy(alpha = 0.22f)))
        HelpResourceTagsAndVerified(theme, resource)
    }
}

/** Primary launch & YouTube cast buttons grouped inside the Actions card for the open resource. */
@Composable
internal fun HelpResourceActionButtons(
    theme: Theme,
    resource: HelpResource,
    frame: HelpResourceFrame,
    onPress: (Any, Boolean) -> Unit,
) {
    val isYouTube = resource.kind == HelpResourceKind.VIDEO && HelpResourceUrls.youtubeVideo(resource.url) != null
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OwnedAction(stringResource(R.string.help_resources_open), theme, frame, primary = true) { onPress(it, false) }
        if (isYouTube) {
            OwnedAction(stringResource(R.string.help_resources_cast), theme, frame) { onPress(it, true) }
        }
    }
    if (isYouTube) {
        Copy(stringResource(R.string.help_resources_cast_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

@Composable
private fun helpResourceKindLabel(kind: HelpResourceKind): String = stringResource(
    when (kind) {
        HelpResourceKind.GUIDE -> R.string.help_resources_guide
        HelpResourceKind.VIDEO -> R.string.help_resources_video
        HelpResourceKind.DOCUMENTATION -> R.string.help_resources_documentation
        HelpResourceKind.COMMUNITY -> R.string.help_resources_community
        HelpResourceKind.PDF -> R.string.help_resources_pdf
    },
)

@Composable
private fun HelpResourceTagsAndVerified(theme: Theme, resource: HelpResource) {
    val tags = (resource.deviceTags + resource.systemTags)
        .filter { it.isNotBlank() }
        .joinToString(" · ") { it.replace('-', ' ') }
    if (tags.isNotBlank()) {
        Copy(tags, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.88f)
    }
    HelpResourceReviewed(theme, resource)
}

@Composable
internal fun HelpResourceReviewed(theme: Theme, resource: HelpResource) {
    val locales = LocalConfiguration.current.locales
    val fallback = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    val locale = if (locales.isEmpty) fallback else locales[0]
    val host = remember(resource.url) { runCatching { java.net.URI(resource.url).host }.getOrNull().orEmpty() }
    resource.lastVerified?.let { checked ->
        Copy(stringResource(R.string.help_resources_verified,
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(checked),
            host), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
    }
}
