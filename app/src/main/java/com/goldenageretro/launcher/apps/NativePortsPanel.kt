/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CARD_LINE
import com.goldenageretro.launcher.CARD_TITLE
import com.goldenageretro.launcher.CardButton
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.NARROW_CARD
import com.goldenageretro.launcher.ReleaseTitle
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberAnimatedColor
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Standalone discovery modal entrypoint kept for shell-level routing. */
@Composable
internal fun NativePortsPanel(theme: Theme, onClose: () -> Unit) {
    GetNativePortsDialog(theme = theme, onDismiss = onClose)
}

/**
 * Inline right-side card shelf rendered inside [com.goldenageretro.launcher.LibraryBrowser] when the
 * user selects Native Ports in the left sidebar — matching the exact card layout, glass surface,
 * and controller rhythm of Android and console platforms.
 */
@Composable
internal fun NativePortsInlinePane(
    theme: Theme,
    narrow: Boolean,
    gap: Dp,
    searchQuery: String,
    onCountChanged: (Long) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { NativePortsStore(context) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var installedPorts by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var status by remember { mutableStateOf("") }
    var showGetPorts by remember { mutableStateOf(false) }
    var showAddApps by remember { mutableStateOf(false) }
    var managingPort by remember { mutableStateOf<InstalledNativePort?>(null) }

    ObservePackageChanges {
        refreshTick++
        scope.launch(Dispatchers.IO) {
            try {
                AndroidGameList.read(context)
                AndroidGameList.refreshUnified(context)
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(refreshTick) {
        val loaded = withContext(Dispatchers.IO) { NativePortsCatalog.listInstalledPorts(context, store) }
        installedPorts = loaded
        onCountChanged(loaded.size.toLong())
        val active = managingPort
        if (active != null && loaded.none { it.packageName == active.packageName }) {
            managingPort = null
        }
    }

    val filteredPorts = remember(installedPorts, searchQuery) {
        val list = installedPorts ?: return@remember null
        val q = searchQuery.trim()
        if (q.isEmpty()) list else list.filter {
            it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        NativePortsShelfBar(
            theme = theme,
            count = installedPorts?.size,
            status = status,
            onGetPorts = { status = ""; showGetPorts = true },
            onAddApps = { status = ""; showAddApps = true },
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val cardHeight = if (narrow) NARROW_CARD else maxHeight
            val cols = when {
                narrow -> 1
                maxWidth >= 680.dp -> 3
                else -> 2
            }
            when {
                filteredPorts == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Copy("Scanning installed native ports...", theme, MetricRole.CAPTION, ColorRole.MUTED)
                    }
                }
                installedPorts.orEmpty().isEmpty() -> {
                    NativePortsEmptyCard(
                        theme = theme,
                        onGetPorts = { showGetPorts = true },
                        onAddApps = { showAddApps = true },
                    )
                }
                filteredPorts.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Copy("No native ports match \"$searchQuery\".", theme, MetricRole.CAPTION, ColorRole.MUTED)
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        itemsIndexed(filteredPorts, key = { _, p -> p.packageName }) { index, port ->
                            NativePortShelfCard(
                                theme = theme,
                                port = port,
                                ordinal = index.toLong() + 1L,
                                modifier = Modifier.height(cardHeight),
                                onPlay = {
                                    if (!NativePortsCatalog.launchNativePort(context, port)) {
                                        status = "Could not launch ${port.label}."
                                    }
                                },
                                onManage = { managingPort = port },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showGetPorts) {
        GetNativePortsDialog(theme = theme, onDismiss = { showGetPorts = false; refreshTick++ })
    }
    if (showAddApps) {
        AddNativePortAppsDialog(
            theme = theme,
            store = store,
            onChanged = { msg -> status = msg; refreshTick++ },
            onDismiss = { showAddApps = false; refreshTick++ },
        )
    }
    managingPort?.let { port ->
        ManageNativePortDialog(
            theme = theme,
            port = port,
            onPlay = {
                managingPort = null
                if (!NativePortsCatalog.launchNativePort(context, port)) {
                    status = "Could not launch ${port.label}."
                }
            },
            onAppInfo = {
                managingPort = null
                val ok = NativePortsCatalog.openAppInfo(context, port.packageName)
                status = if (ok) "Opened App Info for ${port.label}." else "Could not open App Info."
            },
            onRemove = {
                managingPort = null
                store.unpinOrHide(port.packageName, port.autoDetected)
                scope.launch(Dispatchers.IO) {
                    NativePortsCatalog.syncPortToUnifiedLibrary(context, port.packageName, include = false)
                }
                status = "Removed ${port.label} from GoldenAge (app stays installed)."
                refreshTick++
            },
            onUninstall = {
                managingPort = null
                val ok = NativePortsCatalog.uninstallNativePort(context, port.packageName)
                status = if (ok) "Confirm uninstall for ${port.label} in Android."
                else "Android did not offer an uninstall prompt for ${port.label}."
            },
            onDismiss = { managingPort = null },
        )
    }
}

@Composable
private fun NativePortsShelfBar(
    theme: Theme,
    count: Int?,
    status: String,
    onGetPorts: () -> Unit,
    onAddApps: () -> Unit,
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
                Copy("Native Ports", theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
                if (count != null) {
                    ManualGlassBadge(theme, "$count INSTALLED", accent = count > 0)
                }
            }
            if (status.isNotEmpty()) {
                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.80f, maxLines = 1)
            }
        }
        Action("Get Native Ports", theme, primary = true, compact = true, action = onGetPorts)
        Action("+ Add App", theme, compact = true, action = onAddApps)
    }
}

@Composable
private fun NativePortsEmptyCard(
    theme: Theme,
    onGetPorts: () -> Unit,
    onAddApps: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Copy("No Native Ports Installed Yet", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, centred = true)
            Copy(
                "Tap Get Native Ports above to browse vetted sources, or + Add App to pin one you already installed.",
                theme, MetricRole.CAPTION, ColorRole.MUTED, centred = true, maxLines = 2,
            )
        }
    }
}

/**
 * Full-size game card styled identically to [com.goldenageretro.launcher.ShelfCard] so Native Ports
 * feel completely native inside the main Library viewport.
 */
@Composable
private fun NativePortShelfCard(
    theme: Theme,
    port: InstalledNativePort,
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
            NativePortIcon(port.packageName, sizeDp = 76)
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                ManualGlassBadge(theme, if (port.autoDetected) "NATIVE PORT" else "PINNED", accent = false)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                ReleaseTitle(theme, port.label, ordinal, weight = 700, maxLines = 1, scale = CARD_TITLE)
                val meta = buildString {
                    append(if (port.autoDetected) "Native Port" else "Pinned Port")
                    port.versionName?.let { append(" · v").append(it.removePrefix("v")) }
                }
                Copy(meta, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
            }
            CardButton(
                theme, "⋯", ThemeElement.FAVORITE_BUTTON, "Manage", Modifier,
                description = "Manage ${port.label}", onClick = onManage,
            )
            CardButton(
                theme, "▶", ThemeElement.PLAY_BUTTON, "Play", Modifier,
                description = "Play ${port.label}", onClick = onPlay,
            )
        }
    }
}
