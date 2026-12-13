/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.share.AppPackage
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Installing an update a friend sent, only through the updater's own checks ([FriendUpdate], baseline 1071). */
@Composable
internal fun FriendUpdatePanel(theme: Theme) {
    val context = LocalContext.current
    val app = context.applicationContext
    LaunchedEffect(app) { FriendUpdate.opened(app) }
    val state by FriendUpdate.state.collectAsState()
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) FriendUpdate.choose(app, uri)
    }
    val current = state
    if (current is FriendUpdateState.Confirming && current.prompt != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle, context, current) {
            FriendUpdate.showPrompt(lifecycle, current) { context.startActivity(it) }
        }
    }
    var unavailable by remember(current) { mutableStateOf(false) }
    val pick = {
        unavailable = !FriendUpdate.openPicker(current) {
            choose.launch(arrayOf(AppPackage.MIME, "application/octet-stream"))
        }
    }
    Panel(theme) {
        Copy(stringResource(R.string.share1071_update_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
        Copy(stringResource(R.string.share1071_update_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (unavailable) Copy(stringResource(R.string.share1071_picker_unavailable), theme, color = ColorRole.ACCENT)
        when (current) {
            FriendUpdateState.Idle -> Action(stringResource(R.string.share1071_choose), theme) { pick() }
            FriendUpdateState.Checking -> Copy(stringResource(R.string.share1071_checking), theme, MetricRole.CAPTION, ColorRole.MUTED)
            is FriendUpdateState.Ready -> {
                Copy(stringResource(R.string.share1071_ready, current.versionName, current.admitted.versionCode), theme)
                UpdateChoiceAction(current, stringResource(R.string.share1071_install), theme, primary = true) {
                    FriendUpdate.install(app, it)
                }
                UpdateChoiceAction(current, stringResource(R.string.share1071_choose_another), theme) { pick() }
            }
            is FriendUpdateState.Confirming -> Copy(stringResource(R.string.share1071_confirming), theme, color = ColorRole.ACCENT)
            FriendUpdateState.Installed -> Copy(stringResource(R.string.share1071_installed), theme, color = ColorRole.ACCENT)
            is FriendUpdateState.Failed -> {
                Copy(stringResource(R.string.share1071_failed, stringResource(updateFailureReason(current.reason))), theme,
                    color = ColorRole.ACCENT)
                Action(stringResource(R.string.share1071_choose_another), theme) { pick() }
            }
        }
    }
}
