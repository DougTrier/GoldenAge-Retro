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
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CARD_LINE
import com.goldenageretro.launcher.CARD_TITLE
import com.goldenageretro.launcher.CardButton
import com.goldenageretro.launcher.CompanionLaunches
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.NARROW_CARD
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.ReleaseTitle
import com.goldenageretro.launcher.apps.NativePortIcon
import com.goldenageretro.launcher.apps.NativePortsCatalog
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberAnimatedColor
import com.goldenageretro.launcher.tight
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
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
        override val key: String = "shortcut:${shortcut.packageName}:${shortcut.shortcutId}"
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
        GameShortcuts.kept(context).sortedBy { it.label.lowercase() }.forEach { shortcut ->
            result.add(PcSteamCardItem.Shortcut(shortcut))
        }
        val installedLaunchers = resolveInstalledLaunchers(context)
        result.addAll(installedLaunchers)
        return result
    }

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
                pm.getPackageInfo(spec.packageName, 0).versionName?.trim()?.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
            PcSteamCardItem.LauncherApp(
                packageName = spec.packageName,
                label = label.take(48),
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
    searchQuery: String,
    onCountChanged: (Long) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<PcSteamCardItem>?>(null) }
    var status by remember { mutableStateOf("") }
    var showSetup by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf<PcSteamCardItem?>(null) }

    ObservePackageChanges { refreshTick++ }

    LaunchedEffect(refreshTick) {
        val loaded = withContext(Dispatchers.IO) { PcSteamCatalog.listItems(context) }
        items = loaded
        onCountChanged(loaded.size.toLong())
        val active = managing
        if (active != null && loaded.none { it.key == active.key }) managing = null
    }

    val filtered = remember(items, searchQuery) {
        val list = items ?: return@remember null
        val q = searchQuery.trim()
        if (q.isEmpty()) list else list.filter {
            it.title.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true)
        }
    }

    fun playItem(item: PcSteamCardItem) {
        when (item) {
            is PcSteamCardItem.SunshineGame -> {
                val locator = MoonlightGameLocator(item.host.libraryId, MoonlightApplication.VerifiedId(item.appId))
                status = when (MoonlightStarts.start(context, locator)) {
                    MoonlightStart.Sent -> ""
                    MoonlightStart.NoMoonlight -> "Install Moonlight to stream ${item.appName}."
                    MoonlightStart.NoHost -> "${item.host.name} is no longer paired."
                    MoonlightStart.Refused -> "Android refused to launch Moonlight for ${item.appName}."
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
                status = if (PcSteamCatalog.launchApp(context, item)) "" else "Could not open ${item.label}."
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        PcSteamShelfBar(
            theme = theme,
            count = items?.size,
            status = status,
            onSetup = { status = ""; showSetup = true },
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val cardHeight = if (narrow) NARROW_CARD else maxHeight
            val cols = when {
                narrow -> 1
                maxWidth >= 680.dp -> 3
                else -> 2
            }
            when {
                filtered == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Copy("Scanning PC & streaming apps...", theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                items.orEmpty().isEmpty() -> Box(
                    Modifier.fillMaxSize()
                        .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Copy("No PC or Streaming Apps Yet", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, centred = true)
                        Copy(
                            "Install GameNative, Moonlight, Steam Link, or Xbox — or tap Pair PC & Shortcuts above to link Sunshine.",
                            theme, MetricRole.CAPTION, ColorRole.MUTED, centred = true, maxLines = 2,
                        )
                    }
                }
                filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Copy("No PC & Steam items match \"$searchQuery\".", theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    itemsIndexed(filtered, key = { _, item -> item.key }) { index, item ->
                        PcSteamShelfCard(
                            theme = theme,
                            item = item,
                            ordinal = index.toLong() + 1L,
                            modifier = Modifier.height(cardHeight),
                            onPlay = { playItem(item) },
                            onManage = { managing = item },
                        )
                    }
                }
            }
        }
    }

    if (showSetup) {
        GameShortcutsPanel(theme = theme, onClose = { showSetup = false; refreshTick++ })
    }
    managing?.let { item ->
        ManagePcSteamDialog(
            theme = theme,
            item = item,
            onPlay = { managing = null; playItem(item) },
            onSetup = { managing = null; showSetup = true },
            onAppInfo = { pkg ->
                managing = null
                val ok = NativePortsCatalog.openAppInfo(context, pkg)
                status = if (ok) "Opened App Info for ${item.title}." else "Could not open App Info."
            },
            onRemoveShortcut = { shortcut ->
                managing = null
                scope.launch {
                    withContext(Dispatchers.IO) { GameShortcuts.remove(context, shortcut) }
                    status = "Removed ${shortcut.label} shortcut."
                    refreshTick++
                }
            },
            onUninstall = { pkg ->
                managing = null
                val ok = NativePortsCatalog.uninstallNativePort(context, pkg)
                status = if (ok) "Confirm uninstall for ${item.title} in Android."
                else "Android did not offer an uninstall prompt for ${item.title}."
            },
            onDismiss = { managing = null },
        )
    }
}

@Composable
private fun PcSteamShelfBar(
    theme: Theme,
    count: Int?,
    status: String,
    onSetup: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.shortcuts_title), theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
                if (count != null) ManualGlassBadge(theme, "$count READY", accent = count > 0)
            }
            if (status.isNotEmpty()) {
                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.80f, maxLines = 1)
            }
        }
        Action("Pair PC & Shortcuts", theme, primary = true, compact = true, action = onSetup)
    }
}

@Composable
private fun PcSteamShelfCard(
    theme: Theme,
    item: PcSteamCardItem,
    ordinal: Long,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
    onManage: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val style = theme.element(ThemeElement.GAME_CARD)
    fun set(p: ElementProperty) = theme.elementValue(ThemeElement.GAME_CARD, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round)
        else RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val cardFill = if (set(ElementProperty.FILL)) {
        style.fill?.let { Color(theme.surfaceFill(it)) } ?: theme.glass()
    } else theme.glass()
    val restEdge = if (set(ElementProperty.BORDER)) {
        Color(style.border ?: theme.color(ColorRole.SURFACE))
    } else theme.ink(ColorRole.SURFACE).copy(alpha = 0.35f)
    val borderWidth = if (focused) (theme.metric(MetricRole.OUTLINE) + 1).dp else theme.metric(MetricRole.OUTLINE).dp
    val edgeState = rememberAnimatedColor(if (focused) theme.ink(ColorRole.FOCUS) else restEdge)
    val surfaceState = rememberAnimatedColor(
        if (focused) cardFill.copy(alpha = (cardFill.alpha + 0.08f).coerceAtMost(1f)) else cardFill,
    )

    Column(
        modifier
            .fillMaxWidth()
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = borderWidth.toPx())
                onDrawWithContent {
                    drawOutline(outline, color = surfaceState.value)
                    drawContent()
                    drawOutline(outline, color = edgeState.value, style = stroke)
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(role = Role.Button, onLongClick = onManage, onClick = onManage)
            .onPreviewKeyEvent {
                if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyUp) onManage()
                true
            }
            .padding(theme.tight() / 1.5f),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            item.iconPackage?.let { NativePortIcon(it, sizeDp = 76) }
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                ManualGlassBadge(theme, item.badge, accent = item is PcSteamCardItem.SunshineGame)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                ReleaseTitle(theme, item.title, ordinal, weight = 700, maxLines = 1, scale = CARD_TITLE)
                Copy(item.subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
            }
            CardButton(
                theme, "⋯", ThemeElement.FAVORITE_BUTTON, "Manage", Modifier,
                description = "Manage ${item.title}", onClick = onManage,
            )
            CardButton(
                theme, "▶", ThemeElement.PLAY_BUTTON, "Play", Modifier,
                description = "Play ${item.title}", onClick = onPlay,
            )
        }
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
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 520.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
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
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("▶ Play", theme, Modifier.weight(1f), primary = true, compact = true, action = onPlay)
                        Action("Pair PC & Shortcuts", theme, Modifier.weight(1f), compact = true, action = onSetup)
                    }
                    when (item) {
                        is PcSteamCardItem.LauncherApp -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Action("App Info", theme, Modifier.weight(1f), compact = true, action = { onAppInfo(item.packageName) })
                                Action("Uninstall App", theme, Modifier.weight(1f), compact = true, action = { onUninstall(item.packageName) })
                            }
                        }
                        is PcSteamCardItem.Shortcut -> {
                            Action("Remove Shortcut", theme, Modifier.fillMaxWidth(), compact = true, action = { onRemoveShortcut(item.shortcut) })
                        }
                        is PcSteamCardItem.SunshineGame -> Unit
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
                }
            }
        }
    }
}
