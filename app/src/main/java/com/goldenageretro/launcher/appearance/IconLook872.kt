/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Icon query/writes belong to the entire Appearance page, including while another category is selected. */
internal class IconLook872(val information: @Composable () -> Unit, val content: @Composable () -> Unit)

/**
 * App icons (baseline 651, INV-87): the installed icon packs and the apps' own icons, the choice kept at once. A chosen
 * pack that is no longer installed is named, and every app shows its own icon until another is chosen.
 */
@Composable
internal fun rememberIconPackPanel872(theme: Theme): IconLook872 {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf<List<IconPack>?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var missing by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    val writes = remember { Mutex() }
    val look by Appearance.shown.collectAsState()
    var unreadable by remember { mutableStateOf(false) }
    fun choosePack(packageName: String?) {
        scope.launch {
            writes.withLock {
                failed = !withContext(Dispatchers.IO) { IconPacks.choose(context, packageName) }
                refresh++
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(refresh, look.iconDependency) {
        withContext(Dispatchers.IO) {
            packs = IconPacks.installed(context)
            chosen = IconPacks.chosen(context)
            unreadable = Appearance.iconProblem984(context)
            missing = IconPacks.chosenMissing(context)
        }
    }
    return IconLook872(information = {
        Copy(stringResource(R.string.look_icon_packs_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (unreadable) Copy(stringResource(R.string.look984_icon_unreadable),
            theme, MetricRole.CAPTION, ColorRole.ACCENT)
        if (missing) Copy(stringResource(R.string.look_icon_pack_missing, chosen.orEmpty()),
            theme, MetricRole.CAPTION, ColorRole.ACCENT)
        if (failed) Copy(stringResource(R.string.look_not_saved), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }, content = { AppearancePanel872(theme) {
        val list = packs ?: return@AppearancePanel872
        if (list.isEmpty()) Copy(stringResource(R.string.look_icon_packs_empty),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
        AppearanceButtons872(theme) {
            Action(stringResource(R.string.look_icon_pack_none), theme, compact = true,
                primary = chosen == null && !unreadable) {
                choosePack(null)
            }
            if (list.isNotEmpty()) {
                val labelCounts = list.groupingBy { it.label.lowercase() }.eachCount()
                val options = list.map { pack ->
                    val name = if (pack.label.isBlank()) pack.packageName
                    else if (labelCounts[pack.label.lowercase()] == 1) pack.label
                    else stringResource(R.string.look_icon_pack_identity, pack.label, pack.packageName)
                    LookOption872(pack.packageName, name)
                }
                val label = options.firstOrNull { it.id == chosen }?.label
                    ?: chosen ?: stringResource(R.string.look_icon_pack_none)
                LookDropdown872(theme, label, options, chosen, listOf(list, chosen, refresh, failed)) { packageName ->
                    choosePack(packageName)
                }
            }
        }
    }
})
}
