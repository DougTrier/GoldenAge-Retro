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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ProviderTargetsRead
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolves the installed Android package locator for a unified Android [game] card, off-main. */
internal suspend fun resolveAndroidGameLocator(context: Context, game: LibraryGamePreview): AndroidGameLocator? {
    if (GameProviderKind.ANDROID !in game.providerKinds) return null
    val app = context.applicationContext
    return try {
        val page = GameProviders.open(app).targets(game.gameId) as? ProviderTargetsRead.Ready ?: return null
        page.items.mapNotNull { it.target.locator as? AndroidGameLocator }.firstOrNull()
    } catch (_: Exception) {
        null
    }
}

/**
 * Removes an Android app or native port from GoldenAge's visible Library and Native Ports shelf
 * without deleting the app itself (unless already uninstalled by Android).
 */
internal suspend fun removeAndroidGameFromLibrary(
    context: Context,
    game: LibraryGamePreview,
    locator: AndroidGameLocator,
) {
    val app = context.applicationContext
    withContext(Dispatchers.IO) {
        try {
            AndroidGameChoices(app).set(locator.packageName, locator.userSerial, add = false)
        } catch (_: Exception) {
        }
        try {
            val store = NativePortsStore(app)
            val isAuto = NativePortsCatalog.isKnownNativePortPackage(locator.packageName)
            store.unpinOrHide(locator.packageName, isAuto)
        } catch (_: Exception) {
        }
        try {
            LibraryShelf.open(app).hideStamped(game, true)
        } catch (_: Exception) {
        }
        try {
            AndroidGameList.read(app)
        } catch (_: Exception) {
        }
        AndroidGameList.refreshUnified(app)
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
    onRemoved: () -> Unit,
) {
    if (preview || GameProviderKind.ANDROID !in game.providerKinds) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val locator by produceState<AndroidGameLocator?>(null, game.gameId) {
        value = withContext(Dispatchers.IO) { resolveAndroidGameLocator(context, game) }
    }
    val resolved = locator ?: return
    var busy by remember(game.gameId) { mutableStateOf(false) }
    var status by remember(game.gameId) { mutableStateOf("") }
    var pendingUninstallPkg by remember(game.gameId) { mutableStateOf<String?>(null) }
    var checkTick by remember(game.gameId) { mutableIntStateOf(0) }

    ObservePackageChanges { checkTick++ }

    LaunchedEffect(pendingUninstallPkg, checkTick) {
        val pkg = pendingUninstallPkg ?: return@LaunchedEffect
        val stillInstalled = withContext(Dispatchers.IO) { NativePortsCatalog.isPackageInstalled(context, pkg) }
        if (!stillInstalled) {
            pendingUninstallPkg = null
            removeAndroidGameFromLibrary(context, game, resolved)
            onRemoved()
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Action(
                if (busy) "Removing..." else "Remove",
                theme,
                Modifier.weight(1f),
                compact = true,
                action = {
                    if (busy) return@Action
                    busy = true
                    scope.launch {
                        removeAndroidGameFromLibrary(context, game, resolved)
                        busy = false
                        onRemoved()
                    }
                },
            )
            Action(
                "Uninstall",
                theme,
                Modifier.weight(1f),
                compact = true,
                action = {
                    if (busy) return@Action
                    val ok = AppLibrary.uninstallPackage(context, resolved.packageName)
                    if (ok) {
                        pendingUninstallPkg = resolved.packageName
                        status = "Confirm uninstall in Android to remove this app."
                    } else {
                        status = "Android did not offer an uninstall prompt for this app."
                    }
                },
            )
        }
        if (status.isNotEmpty()) {
            Copy(status, theme, MetricRole.CAPTION, ColorRole.ACCENT, scale = 0.82f, maxLines = 2)
        }
    }
}
