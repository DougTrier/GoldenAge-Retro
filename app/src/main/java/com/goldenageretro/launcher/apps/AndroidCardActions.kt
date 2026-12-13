/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ProviderTargetsRead
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolves the installed Android package locator for a unified Android [game] card, off-main. */
internal suspend fun resolveAndroidGameLocator(context: Context, game: LibraryGamePreview): AndroidGameLocator? {
    if (GameProviderKind.ANDROID !in game.providerKinds) return null
    val app = context.applicationContext
    return try {
        val serial = LibraryAppChoice.currentSerial(app) ?: return null
        val page = GameProviders.open(app).targets(game.gameId) as? ProviderTargetsRead.Ready ?: return null
        page.items.mapNotNull { it.target.locator as? AndroidGameLocator }.firstOrNull { it.userSerial == serial }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/**
 * Clean inline Remove / Uninstall row shown inside Game Details for Android games and Native Ports
 * so users can remove a broken port from GoldenAge or trigger Android's uninstall confirmation directly.
 */
@Composable
internal fun AndroidCardManageStrip(
    theme: Theme,
    game: LibraryGamePreview,
    preview: Boolean,
    viewOccurrence: Any,
    admitted: (Any) -> Boolean,
    onRemoved: () -> Unit,
) {
    if (preview || GameProviderKind.ANDROID !in game.providerKinds) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val locator by key(game.gameId) {
        produceState<AndroidGameLocator?>(null) {
            value = withContext(Dispatchers.IO) { resolveAndroidGameLocator(context, game) }
        }
    }
    val resolved = locator ?: return
    var busy by remember(game.gameId) { mutableStateOf(false) }
    var status by remember(game.gameId) { mutableStateOf("") }
    var pendingUninstallPkg by rememberSaveable(game.gameId) { mutableStateOf<String?>(null) }
    var checkTick by remember(game.gameId) { mutableIntStateOf(0) }

    ObservePackageChanges { checkTick++ }

    fun remove() {
        if (busy) return
        busy = true
        scope.launch {
            val saved = LibraryAppChoice.REMOVE.save(context, resolved.packageName, resolved.userSerial)
            busy = false
            if (saved) onRemoved() else status = context.getString(R.string.apps_library_not_saved)
        }
    }

    LaunchedEffect(pendingUninstallPkg, checkTick) {
        val pkg = pendingUninstallPkg ?: return@LaunchedEffect
        if (pkg != resolved.packageName) return@LaunchedEffect
        val stillInstalled = withContext(Dispatchers.IO) { NativePortsCatalog.isPackageInstalled(context, pkg) }
        if (!stillInstalled) {
            pendingUninstallPkg = null
            remove()
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val sideBySide = maxWidth >= 220.dp
            @Composable fun RemoveAction(modifier: Modifier) {
                OwnedAction(
                    stringResource(if (busy) R.string.action_removing else R.string.action_remove),
                    theme,
                    viewOccurrence,
                    modifier,
                    compact = true,
                    fill = true,
                ) { owner ->
                    if (!admitted(owner) || busy) return@OwnedAction
                    remove()
                }
            }
            @Composable fun UninstallAction(modifier: Modifier) {
                OwnedAction(
                    stringResource(R.string.action_uninstall),
                    theme,
                    viewOccurrence,
                    modifier,
                    compact = true,
                    fill = true,
                ) { owner ->
                    if (!admitted(owner) || busy) return@OwnedAction
                    val ok = NativePortsCatalog.uninstallNativePort(context, resolved.packageName)
                    if (ok) {
                        pendingUninstallPkg = resolved.packageName
                        status = context.getString(R.string.android_uninstall_confirm)
                    } else {
                        status = context.getString(R.string.android_uninstall_unavailable)
                    }
                }
            }
            if (sideBySide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RemoveAction(Modifier.weight(1f))
                    UninstallAction(Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RemoveAction(Modifier.fillMaxWidth())
                    UninstallAction(Modifier.fillMaxWidth())
                }
            }
        }
        if (status.isNotEmpty()) {
            Copy(status, theme, MetricRole.CAPTION, ColorRole.ACCENT, scale = 0.82f, maxLines = 2)
        }
    }
}
