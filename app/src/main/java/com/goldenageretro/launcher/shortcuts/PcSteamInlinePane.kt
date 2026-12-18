/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CompanionLaunches
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InlineShelfError
import com.goldenageretro.launcher.InlineShelfResult
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.NARROW_CARD
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.InlineAppShelfCard
import com.goldenageretro.launcher.apps.InlineDialogFrame
import com.goldenageretro.launcher.apps.NativePortIcon
import com.goldenageretro.launcher.apps.NativePortsCatalog
import com.goldenageretro.launcher.apps.shelfAppLabel
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.ink
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import com.goldenageretro.launcher.libraryListCardColumns
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Known PC translation, game streaming, and cloud launcher apps that belong in PC and Steam. */
internal data class PcLauncherSpec(
    val packageName: String,
    val badge: String,
    val roleLine: String,
)

/** Unified card item rendered inside the inline right-side PC and Steam shelf. */
internal sealed interface PcSteamCardItem {
    val key: String
    val title: String
    val subtitle: String
    val badge: String
    val iconPackage: String?

    data class SunshineGame(
        val host: GameStreamHost,
        val appId: Int,
        val appName: String,
        val moonlightPackage: String?,
    ) : PcSteamCardItem {
        override val key: String = "sunshine:${host.id}:$appId"
        override val title: String = appName
        override val subtitle: String = "Sunshine · ${host.name}"
        override val badge: String = "PC STREAM"
        override val iconPackage: String? = moonlightPackage ?: "com.limelight"
    }

    data class Shortcut(
        val shortcut: GameShortcut,
    ) : PcSteamCardItem {
        override val key: String = "shortcut:${shortcut.userSerial}:${shortcut.packageName}:${shortcut.shortcutId}"
        override val title: String = shortcut.label
        override val subtitle: String = "PC Shortcut"
        override val badge: String = "SHORTCUT"
        override val iconPackage: String = shortcut.packageName
    }

    data class LauncherApp(
        val packageName: String,
        val label: String,
        val component: ComponentName,
        override val badge: String,
        val roleLine: String,
        val versionName: String?,
    ) : PcSteamCardItem {
        override val key: String = "launcher:$packageName"
        override val title: String = label
        override val subtitle: String = buildString {
            append(roleLine)
            versionName?.let { append(" · v").append(it.removePrefix("v")) }
        }
        override val iconPackage: String = packageName
    }
}

/** Local catalog of installed PC/Streaming apps, kept shortcuts, and paired Sunshine PC games. */
internal object PcSteamCatalog {
    private val KNOWN_LAUNCHERS: List<PcLauncherSpec> = listOf(
        PcLauncherSpec("app.gamenative", "PC LAUNCHER", "Steam & PC games"),
        PcLauncherSpec("app.gamenative.gold", "PC LAUNCHER", "Steam & PC games"),
        PcLauncherSpec("com.limelight", "PC STREAMING", "Sunshine / Moonlight"),
        PcLauncherSpec("com.limelight.root", "PC STREAMING", "Sunshine / Moonlight"),
        // Launch the Retroid edition as an app only. Host details go to the verified integration packages.
        PcLauncherSpec("com.limelight.unofficialA", "PC STREAMING", "Moonlight"),
        PcLauncherSpec("com.valvesoftware.steamlink", "PC STREAMING", "Steam Remote Play"),
        PcLauncherSpec("com.microsoft.xboxone.smartglass", "CLOUD & REMOTE", "Xbox Cloud & Remote"),
        PcLauncherSpec("com.winlator", "PC LAUNCHER", "Windows on Android"),
        PcLauncherSpec("com.winlator.cmod", "PC LAUNCHER", "Windows on Android"),
        PcLauncherSpec("com.winlator.vanilla", "PC LAUNCHER", "Windows on Android"),
        PcLauncherSpec("com.winnative.cmod", "PC LAUNCHER", "Windows on Android"),
        PcLauncherSpec("com.nvidia.geforcenow", "CLOUD GAMING", "GeForce NOW"),
        PcLauncherSpec("com.parsec.client", "PC STREAMING", "Parsec Remote PC"),
        PcLauncherSpec("com.chiaki.android", "REMOTE PLAY", "PlayStation Remote"),
        PcLauncherSpec("io.github.streetpea.chiaki4deck", "REMOTE PLAY", "PlayStation Remote"),
        PcLauncherSpec("com.streaming.pxplay", "REMOTE PLAY", "PlayStation Remote"),
    )

    val LAUNCHER_PACKAGES: Set<String> = KNOWN_LAUNCHERS.map { it.packageName }.toSet()

    fun listItems(context: Context): List<PcSteamCardItem> {
        val result = ArrayList<PcSteamCardItem>()
        val moonlightPkg = MoonlightStarts.installed(context)
        GameStreamHosts.all(context).forEach { host ->
            host.apps.entries.sortedBy { it.value.lowercase() }.forEach { (appId, appName) ->
                result.add(PcSteamCardItem.SunshineGame(host, appId, appName, moonlightPkg))
            }
        }
        result.addAll(shortcutCards(GameShortcuts.kept(context)))
        result.addAll(resolveInstalledLaunchers(context))
        return result
    }

    /** Pin identity includes the profile. Collapse duplicate records without changing the stored list. */
    internal fun shortcutCards(kept: List<GameShortcut>): List<PcSteamCardItem.Shortcut> =
        kept.map { PcSteamCardItem.Shortcut(it) }.distinctBy { it.key }.sortedBy { it.title.lowercase() }

    fun launchApp(context: Context, app: PcSteamCardItem.LauncherApp): Boolean {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = CompanionLaunches.gameOptions(context, app.component)
        return try {
            if (opts != null) context.startActivity(intent, opts)
            else context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveInstalledLaunchers(context: Context): List<PcSteamCardItem.LauncherApp> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val byPkg = HashMap<String, android.content.pm.ResolveInfo>()
        for (ri in activities) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg in LAUNCHER_PACKAGES && pkg !in byPkg) byPkg[pkg] = ri
        }
        return KNOWN_LAUNCHERS.mapNotNull { spec ->
            val ri = byPkg[spec.packageName] ?: return@mapNotNull null
            val act = ri.activityInfo ?: return@mapNotNull null
            val label = try {
                ri.loadLabel(pm).toString().trim().ifEmpty { spec.packageName }
            } catch (_: Exception) {
                spec.packageName
            }
            val version = try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(spec.packageName, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(spec.packageName, 0)
                }
                info.versionName?.trim()?.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
            PcSteamCardItem.LauncherApp(
                packageName = spec.packageName,
                label = shelfAppLabel(label),
                component = ComponentName(spec.packageName, act.name),
                badge = spec.badge,
                roleLine = spec.roleLine,
                versionName = version,
            )
        }
    }
}

/**
 * Inline right-side PC and Steam card shelf rendered inside [com.goldenageretro.launcher.LibraryBrowser]
 * when the user selects PC and Steam in the left sidebar — matching Android and Native Ports cards.
 */
@Composable
internal fun PcSteamInlinePane(
    theme: Theme,
    narrow: Boolean,
    gap: Dp,
    results: InlineShelfResult<PcSteamCardItem>,
    railCollapsed: Boolean = false,
    onReload: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val filtered = results.items
    var status by remember { mutableStateOf("") }
    var showSetup by rememberSaveable { mutableStateOf(false) }
    var managingKey by rememberSaveable { mutableStateOf<String?>(null) }
    val managing = remember(managingKey, filtered) {
        managingKey?.let { key -> filtered?.firstOrNull { it.key == key } }
    }

    LaunchedEffect(results) {
        if (filtered != null && managing == null) managingKey = null
    }

    fun playItem(item: PcSteamCardItem) {
        when (item) {
            is PcSteamCardItem.SunshineGame -> {
                val locator = MoonlightGameLocator(item.host.libraryId, MoonlightApplication.VerifiedId(item.appId))
                status = when (MoonlightStarts.start(context, locator)) {
                    MoonlightStart.Sent -> ""
                    MoonlightStart.NoMoonlight -> context.getString(R.string.pc_steam_install_moonlight, item.appName)
                    MoonlightStart.NoHost -> context.getString(R.string.pc_steam_host_unpaired, item.host.name)
                    MoonlightStart.Refused -> context.getString(R.string.pc_steam_moonlight_refused, item.appName)
                }
            }
            is PcSteamCardItem.Shortcut -> {
                status = when (GameShortcuts.start(context, item.shortcut)) {
                    ShortcutStart.Sent -> ""
                    ShortcutStart.NotHome -> context.getString(R.string.shortcuts_not_home)
                    ShortcutStart.Gone -> context.getString(R.string.shortcuts_gone)
                    ShortcutStart.Refused -> context.getString(R.string.shortcuts_refused)
                }
            }
            is PcSteamCardItem.LauncherApp -> {
                status = if (PcSteamCatalog.launchApp(context, item)) ""
                else context.getString(R.string.pc_steam_could_not_open, item.label)
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        PcSteamShelfBar(
            theme = theme,
            count = results.total,
            status = status,
            onSetup = { status = ""; showSetup = true },
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val shortView = maxHeight < 185.dp
            val cardHeight = if (narrow) NARROW_CARD else maxHeight
            val cols = libraryListCardColumns(narrow, maxWidth.value, railCollapsed)
            when {
                results.failed -> InlineShelfError(theme, onReload)
                filtered == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Copy(stringResource(R.string.pc_steam_scanning), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                results.total == 0 -> Box(
                    Modifier.fillMaxSize()
                        .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                        .padding(if (shortView) 8.dp else 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Copy(
                            stringResource(R.string.pc_steam_empty_title),
                            theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, centred = true,
                        )
                        Copy(
                            stringResource(R.string.pc_steam_empty_body),
                            theme, MetricRole.CAPTION, ColorRole.MUTED, centred = true, maxLines = 2,
                        )
                        if (!shortView) Action(
                            stringResource(R.string.action_pair_pc_shortcuts),
                            theme, primary = true, compact = true, action = { showSetup = true },
                        )
                    }
                }
                filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Copy(
                        stringResource(R.string.inline_shelf_no_results, results.query),
                        theme, MetricRole.CAPTION, ColorRole.MUTED,
                    )
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    itemsIndexed(filtered, key = { _, item -> item.key }) { index, item ->
                        InlineAppShelfCard(
                            theme = theme,
                            title = item.title,
                            subtitle = item.subtitle,
                            badge = item.badge,
                            badgeAccent = item is PcSteamCardItem.SunshineGame,
                            iconPackage = item.iconPackage,
                            ordinal = index.toLong() + 1L,
                            modifier = Modifier.height(cardHeight),
                            onPlay = { playItem(item) },
                            onManage = { managingKey = item.key },
                        )
                    }
                }
            }
        }
    }

    if (showSetup) {
        GameShortcutsPanel(theme = theme, onClose = { showSetup = false; onReload() })
    }
    managing?.let { item ->
        ManagePcSteamDialog(
            theme = theme,
            item = item,
            onPlay = { managingKey = null; playItem(item) },
            onSetup = { managingKey = null; showSetup = true },
            onAppInfo = { pkg ->
                managingKey = null
                val ok = NativePortsCatalog.openAppInfo(context, pkg)
                status = if (ok) context.getString(R.string.pc_steam_opened_app_info, item.title)
                else context.getString(R.string.pc_steam_could_not_open_app_info)
            },
            onRemoveShortcut = { shortcut ->
                managingKey = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) { GameShortcuts.remove(context, shortcut) }
                    val failure = shortcutEditFailure(result, R.string.shortcuts_not_removed)
                    status = if (failure == null) context.getString(R.string.shortcuts_removed, shortcut.label)
                    else context.getString(failure)
                    onReload()
                }
            },
            onUninstall = { pkg ->
                managingKey = null
                val ok = NativePortsCatalog.uninstallNativePort(context, pkg)
                status = if (ok) context.getString(R.string.pc_steam_confirm_uninstall, item.title)
                else context.getString(R.string.pc_steam_uninstall_unavailable, item.title)
            },
            onDismiss = { managingKey = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PcSteamShelfBar(
    theme: Theme,
    count: Int?,
    status: String,
    onSetup: () -> Unit,
) {
    FlowRow(
        Modifier
            .fillMaxWidth()
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.shortcuts_title), theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
                if (count != null) ManualGlassBadge(theme, "$count READY", accent = count > 0)
            }
            if (status.isNotEmpty()) {
                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.80f, maxLines = 1)
            }
        }
        Action(stringResource(R.string.action_pair_pc_shortcuts), theme, primary = true, compact = true, action = onSetup)
    }
}

@Composable
private fun ManagePcSteamDialog(
    theme: Theme,
    item: PcSteamCardItem,
    onPlay: () -> Unit,
    onSetup: () -> Unit,
    onAppInfo: (String) -> Unit,
    onRemoveShortcut: (GameShortcut) -> Unit,
    onUninstall: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 540.dp) { initialFocus ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .background(theme.ink(ColorRole.INSET).copy(alpha = 0.90f), shape)
                    .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), shape),
                contentAlignment = Alignment.Center,
            ) {
                item.iconPackage?.let { NativePortIcon(it, sizeDp = 44) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Copy(item.title, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1, scale = 0.84f)
                Copy(item.subtitle, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.84f, maxLines = 1)
                if (item is PcSteamCardItem.LauncherApp) {
                    Copy(item.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.74f, maxLines = 1)
                }
            }
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(
                    "▶ ${stringResource(R.string.action_play_label)}", theme,
                    Modifier.weight(1f).focusRequester(initialFocus), primary = true, compact = true, action = onPlay,
                )
                Action(
                    stringResource(R.string.action_pair_pc_shortcuts), theme,
                    Modifier.weight(1f), compact = true, action = onSetup,
                )
            }
            when (item) {
                is PcSteamCardItem.LauncherApp -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(
                            stringResource(R.string.action_app_info), theme,
                            Modifier.weight(1f), compact = true, action = { onAppInfo(item.packageName) },
                        )
                        Action(
                            stringResource(R.string.action_uninstall_app), theme,
                            Modifier.weight(1f), compact = true, action = { onUninstall(item.packageName) },
                        )
                    }
                }
                is PcSteamCardItem.Shortcut -> {
                    Action(
                        stringResource(R.string.action_remove_shortcut), theme,
                        Modifier.fillMaxWidth(), compact = true, action = { onRemoveShortcut(item.shortcut) },
                    )
                }
                is PcSteamCardItem.SunshineGame -> Unit
            }
        }
    }
}
