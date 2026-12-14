/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Lower command-deck views for Apps, BBS Modem, Manual, Settings, and Broadcast/Recording tools. */
@Composable
internal fun ColumnScope.AppsLowerDeck(theme: Theme, state: ThorAppsDeckState, bus: ThorDeckBus) {
    val cardShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    DeckHeader(
        theme, stringResource(R.string.deck_apps_badge),
        pluralStringResource(R.plurals.deck_apps_installed, state.totalCount, state.totalCount),
    ) {
        DeckChip(theme, stringResource(R.string.deck_refresh), spriteKey = "deck-apps-refresh") {
            bus.appsSlot.act { it.onRefresh() }
        }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val catScroll = rememberScrollState()
        Row(Modifier.fillMaxWidth().horizontalScroll(catScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.categories.forEach { cat ->
                DeckChip(
                    theme, cat, selected = cat == state.activeCategory,
                    spriteKey = "deck-apps-${cat.lowercase().replace(' ', '-')}",
                ) {
                    bus.appsSlot.act { it.onSelectCategory(cat) }
                }
            }
        }
        if (state.focusedAppName != null) {
            val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.PANEL)
            val selectedCardFrame = if (polished) {
                Modifier.goldDialogFrame(cardShape, theme.ink(ColorRole.INSET).copy(alpha = 0.88f), borderWidth = 1.6.dp)
            } else {
                Modifier.background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), cardShape)
                    .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.7f), cardShape)
            }
            Row(
                Modifier.fillMaxWidth()
                    .then(selectedCardFrame)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Copy(
                        stringResource(R.string.deck_apps_selected), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                        weight = 700, maxLines = 1, scale = 0.80f,
                    )
                    Copy(state.focusedAppName, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
                }
                if (state.onOpenFocused != null) {
                    DeckChip(theme, stringResource(R.string.deck_open_short), accent = true, spriteKey = "deck-apps-open") {
                        bus.appsSlot.act { it.onOpenFocused?.invoke() }
                    }
                }
                if (state.onInfoFocused != null) {
                    DeckChip(theme, stringResource(R.string.deck_app_info), spriteKey = "deck-apps-info") {
                        bus.appsSlot.act { it.onInfoFocused?.invoke() }
                    }
                }
            }
        }
    }
    DeckTile(
        theme, "↓", stringResource(R.string.deck_apps_sources), Modifier.fillMaxWidth(),
        subtitle = stringResource(R.string.deck_apps_sources_sub),
        spriteKey = "deck-apps-sources",
        spritePreserveAspect = true,
    ) {
        bus.appsSlot.act { it.onOpenSources() }
    }
}

@Composable
internal fun ColumnScope.ModemLowerDeck(theme: Theme, state: ThorBbsDeckState, bus: ThorDeckBus) {
    val statusColor = if (state.online) ColorRole.TERMINAL_GREEN else ColorRole.MUTED
    val statusShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    DeckHeader(theme, stringResource(R.string.deck_modem_badge), state.boardName) {
        Copy(
            stringResource(if (state.online) R.string.deck_modem_online else R.string.deck_modem_standby),
            theme, MetricRole.CAPTION, statusColor, weight = 700, maxLines = 1,
        )
    }
    val noNumber = stringResource(R.string.deck_modem_no_number)
    val friendsText = pluralStringResource(R.plurals.deck_modem_friends, state.limit, state.friendsOn, state.limit)
    val missedText = if (state.missed > 0) {
        pluralStringResource(R.plurals.deck_modem_missed, state.missed, state.missed)
    } else null
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val meta = listOfNotNull(state.number ?: noNumber, friendsText, missedText).joinToString(" · ")
        Box(
            Modifier.weight(2f).defaultMinSize(minHeight = 38.dp)
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), statusShape)
                .border(1.dp, theme.ink(statusColor).copy(alpha = 0.5f), statusShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Copy(meta, theme, MetricRole.CAPTION, statusColor, weight = 600, maxLines = 1)
        }
        DeckChip(
            theme,
            stringResource(if (state.online) R.string.deck_modem_turn_off else R.string.deck_modem_turn_on),
            modifier = Modifier.weight(1f),
            accent = !state.online, selected = state.online,
            spriteKey = if (state.online) "modem-turn-off" else "modem-turn-on",
            spriteFillWidth = true,
        ) {
            bus.bbsSlot.act { it.onTogglePower() }
        }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (state.modemPanel != null) 8.dp else 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DeckTile(
                theme, "⌂", stringResource(R.string.deck_modem_home), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_home_sub),
                selected = state.activeSection == "HOME",
                spriteKey = "deck-bbs-home",
            ) { bus.bbsSlot.act { it.onOpenSection("HOME") } }
            DeckTile(
                theme, "⌘", stringResource(R.string.deck_modem_chat), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_chat_sub),
                selected = state.activeSection == "CHAT",
                spriteKey = "deck-bbs-chat",
            ) { bus.bbsSlot.act { it.onOpenSection("CHAT") } }
            DeckTile(
                theme, "▤", stringResource(R.string.deck_modem_files), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_files_sub),
                selected = state.activeSection == "FILES",
                spriteKey = "deck-bbs-files",
            ) { bus.bbsSlot.act { it.onOpenSection("FILES") } }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DeckTile(
                theme, "☎", stringResource(R.string.deck_modem_connect), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_connect_sub),
                selected = state.activeSection == "CONNECT",
                spriteKey = "deck-bbs-connect",
            ) { bus.bbsSlot.act { it.onOpenSection("CONNECT") } }
            DeckTile(
                theme, "≡", stringResource(R.string.deck_modem_boards), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_boards_sub),
                selected = state.activeSection == "BOARDS",
                spriteKey = "deck-bbs-boards",
            ) { bus.bbsSlot.act { it.onOpenSection("BOARDS") } }
            DeckTile(
                theme, "⚙", stringResource(R.string.deck_modem_manage), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_manage_sub),
                selected = state.activeSection == "MANAGE",
                spriteKey = "deck-bbs-manage",
            ) { bus.bbsSlot.act { it.onOpenSection("MANAGE") } }
        }
        state.modemPanel?.invoke(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ColumnScope.ManualLowerDeck(theme: Theme, state: ThorManualDeckState, bus: ThorDeckBus) {
    val subtitle = stringResource(
        if (state.showingResources) R.string.deck_manual_resources_sub else R.string.deck_manual_chapters_sub,
    )
    DeckHeader(theme, stringResource(R.string.deck_manual_badge), subtitle) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val followLabel = stringResource(
                when {
                    !state.followLoaded -> R.string.deck_manual_follow_loading
                    state.followSettings -> R.string.deck_manual_follow_on
                    else -> R.string.deck_manual_follow_off
                },
            )
            val followSprite = when {
                !state.followLoaded -> null
                state.followSettings -> "deck-manual-follow-on"
                else -> "deck-manual-follow-off"
            }
            DeckChip(theme, followLabel, selected = state.followLoaded && state.followSettings, spriteKey = followSprite) {
                if (state.followLoaded) bus.manualSlot.act { it.onToggleFollow() }
            }
            DeckChip(theme, stringResource(R.string.deck_close), spriteKey = "ui-close") {
                bus.manualSlot.act { it.onClose() }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DeckChip(
            theme, stringResource(R.string.deck_manual_guide_tab), selected = !state.showingResources,
            modifier = Modifier.weight(1f), spriteKey = "deck-manual-guide", spriteFillWidth = true,
        ) { bus.manualSlot.act { it.onSelectBook(false) } }
        DeckChip(
            theme, stringResource(R.string.deck_manual_resources_tab), selected = state.showingResources,
            modifier = Modifier.weight(1f), spriteKey = "deck-manual-resources", spriteFillWidth = true,
        ) { bus.manualSlot.act { it.onSelectBook(true) } }
        val splitRes = if (state.settingsPaneOpen) R.string.manual_hide_settings else R.string.manual_split_settings
        DeckChip(
            theme, stringResource(splitRes), selected = state.settingsPaneOpen,
            modifier = Modifier.weight(1f),
            spriteKey = if (state.settingsPaneOpen) "deck-manual-hide-settings" else "deck-manual-split",
            spriteFillWidth = true,
        ) {
            bus.manualSlot.act { it.onToggleSettingsPane() }
        }
    }
    val linkedLabel = state.linkedSettingLabel
    if (!state.showingResources && linkedLabel != null && state.onGoToLinkedSetting != null) {
        DeckChip(
            theme, stringResource(R.string.manual_open_setting_deck, linkedLabel), accent = true,
            modifier = Modifier.fillMaxWidth(),
        ) { bus.manualSlot.act { it.onGoToLinkedSetting?.invoke() } }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (state.showingResources) {
            val allSelected = state.activeResourceCategory == null
            DeckTile(
                theme, "◈", stringResource(R.string.deck_manual_all_resources),
                subtitle = stringResource(R.string.deck_manual_all_resources_sub),
                selected = allSelected, modifier = Modifier.fillMaxWidth(),
                spriteKey = "deck-manual-all-resources",
                spritePreserveAspect = true,
            ) {
                bus.manualSlot.act { it.onSelectResourceCategory(null) }
            }
            state.resourceCategories.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(
                            theme, "◈", entry.label,
                            selected = state.activeResourceCategory == entry.id,
                            modifier = Modifier.weight(1f),
                            spriteKey = "deck-res-${entry.id}",
                        ) {
                            bus.manualSlot.act { it.onSelectResourceCategory(entry.id) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            state.chapters.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(
                            theme, "§", entry.label, selected = state.activeTopicId == entry.id,
                            modifier = Modifier.weight(1f),
                        ) {
                            bus.manualSlot.act { it.onJumpChapter(entry.id) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private data class DeckGroupEntry(val key: String, val icon: String, val label: String)

@Composable
internal fun ColumnScope.SettingsLowerDeck(theme: Theme, state: ThorSettingsDeckState, bus: ThorDeckBus) {
    val telemetry = rememberDeviceTelemetry()
    val footerShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    DeckHeader(
        theme, stringResource(R.string.deck_settings_badge),
        stringResource(R.string.deck_settings_categories),
    ) {
        if (state.activeSection.isNotEmpty()) {
            DeckChip(theme, stringResource(R.string.deck_settings_all_tiles), accent = true,
                spriteKey = "deck-settings-all-tiles") {
                bus.settingsSlot.act { it.onBackToSettings() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.onOpenEmulators != null) {
                    DeckChip(theme, stringResource(R.string.deck_settings_emulators),
                        spriteKey = "deck-settings-emulators") {
                        bus.settingsSlot.act { it.onOpenEmulators?.invoke() }
                    }
                }
                if (state.onOpenUpdates != null) {
                    DeckChip(theme, stringResource(R.string.deck_settings_updates),
                        spriteKey = "deck-settings-updates") {
                        bus.settingsSlot.act { it.onOpenUpdates?.invoke() }
                    }
                }
            }
        }
    }
    val groups = SettingsCategory882.entries.map { cat ->
        DeckGroupEntry(cat.name, settingsCategoryIcon(cat), stringResource(cat.label))
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        groups.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { group ->
                    val isSelected = state.selectedCategory == group.key && state.activeSection.isEmpty()
                    DeckTile(
                        theme, group.icon, group.label, selected = isSelected,
                        modifier = Modifier.weight(1f),
                        spriteKey = "deck-settings-${group.key.lowercase()}",
                    ) {
                        bus.settingsSlot.act { it.onSelectCategory(group.key) }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), footerShape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), footerShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(end = 8.dp)) {
            Copy(telemetry, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2, scale = 0.82f)
        }
        Copy(
            stringResource(R.string.deck_version_tag, BuildConfig.VERSION_NAME), theme, MetricRole.CAPTION,
            ColorRole.ACCENT, weight = 700, maxLines = 1, scale = 0.82f,
        )
    }
}

private fun settingsCategoryIcon(category: SettingsCategory882): String = when (category) {
    SettingsCategory882.LIBRARY -> "▦"
    SettingsCategory882.DEVICE -> "⊞"
    SettingsCategory882.LOOK -> "◈"
    SettingsCategory882.ONLINE -> "☁"
    SettingsCategory882.TOOLS -> "⚙"
    SettingsCategory882.SHARE -> "↗"
    SettingsCategory882.SETUP -> "✦"
    SettingsCategory882.MAINTENANCE -> "▤"
}

@Composable
internal fun ColumnScope.BroadcastLowerDeck(theme: Theme, state: ThorBroadcastDeckState, bus: ThorDeckBus) {
    DeckHeader(
        theme, stringResource(R.string.deck_broadcast_badge),
        stringResource(if (state.recording) R.string.deck_broadcast_recording else R.string.deck_broadcast_idle),
    ) {
        DeckChip(theme, stringResource(R.string.deck_close), spriteKey = "ui-close") {
            bus.broadcastSlot.act { it.onClose() }
        }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.recording) {
                DeckTile(
                    theme, "■", stringResource(R.string.deck_broadcast_stop), Modifier.weight(1f),
                    subtitle = stringResource(R.string.deck_broadcast_stop_sub), accent = true,
                    spriteKey = "ui-stop",
                ) {
                    bus.broadcastSlot.act { it.onStop() }
                }
            } else {
                DeckTile(
                    theme, "●", stringResource(R.string.capture_record), Modifier.weight(1f),
                    subtitle = stringResource(R.string.deck_broadcast_record_sub), accent = true,
                    spriteKey = "ui-rec",
                ) {
                    bus.broadcastSlot.act { it.onRecord() }
                }
                DeckTile(
                    theme, "◉", stringResource(R.string.capture_go_live_short), Modifier.weight(1f),
                    subtitle = stringResource(R.string.deck_broadcast_live_sub),
                    spriteKey = "deck-broadcast-live",
                ) {
                    bus.broadcastSlot.act { it.onGoLive() }
                }
            }
        }
    }
    DeckTile(
        theme, "⚙", stringResource(R.string.deck_broadcast_settings), Modifier.fillMaxWidth(),
        subtitle = stringResource(R.string.deck_broadcast_settings_sub),
        spriteKey = "deck-broadcast-settings",
        spritePreserveAspect = true,
    ) {
        bus.broadcastSlot.act { it.onOpenRecordings() }
    }
}

@Composable
private fun rememberDeviceTelemetry(): String {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var freeBytes by remember(lifecycle) { mutableStateOf<Long?>(null) }
    LaunchedEffect(lifecycle) {
        observeDeckFreeBytes(lifecycle.currentStateFlow, read = {
            withContext(Dispatchers.IO) { StatFs(Environment.getDataDirectory().path).availableBytes }
        }) { freeBytes = it }
    }
    val device = Build.MODEL ?: stringResource(R.string.deck_telemetry_fallback)
    val model = device.takeIf { it.isNotBlank() } ?: stringResource(R.string.deck_telemetry_device)
    val androidLabel = stringResource(R.string.deck_telemetry_android, Build.VERSION.RELEASE)
    val bytes = freeBytes ?: return stringResource(R.string.deck_telemetry_basic, model, androidLabel)
    val size = Formatter.formatFileSize(LocalContext.current, bytes)
    return stringResource(R.string.deck_telemetry_free, model, androidLabel, size)
}

/** The second screen may be visible but paused. Resume replaces the timer and takes a fresh sample immediately. */
internal suspend fun observeDeckFreeBytes(
    states: Flow<Lifecycle.State>,
    read: suspend () -> Long,
    waitForNext: suspend (Long) -> Unit = { delay(it) },
    update: (Long?) -> Unit,
) {
    states.collectLatest { state ->
        if (!state.isAtLeast(Lifecycle.State.STARTED)) {
            update(null)
            return@collectLatest
        }
        while (true) {
            val bytes = try {
                read().takeIf { it >= 0 }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                null
            }
            currentCoroutineContext().ensureActive()
            update(bytes)
            waitForNext(10_000L)
        }
    }
}
