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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.InputMode
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import android.view.Window
import android.view.KeyEvent
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Controller-owned scoped chooser; navigation never registers roots. Confirm is the only admission. */
@Composable
internal fun StorageFolderSheet(theme: Theme, browser: StorageFolderBrowser, reason: FolderPickerRoute,
    choose: suspend (StorageBrowserFolder) -> Boolean, cancel: () -> Unit, writable: Boolean = false, note: String? = null,
    coreFolder: Boolean = false) {
    var path by remember { mutableStateOf<List<StorageBrowserFolder>>(emptyList()) }
    var rows by remember { mutableStateOf<List<StorageBrowserFolder>>(emptyList()) }
    var offset by remember { mutableStateOf(0) }
    var next by remember { mutableStateOf<Int?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var accessRevision by remember { mutableStateOf(0) }
    val accessLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A settings result is not a grant. The browser re-checks Android's live capability.
        path = emptyList(); offset = 0; accessRevision++
    }
    val current = path.lastOrNull()
    LaunchedEffect(path, offset, accessRevision) {
        loaded = false; failed = false; rows = emptyList(); next = null
        try {
            if (current == null) rows = browser.locations()
            else { val page = browser.children(current, offset); rows = page.folders; next = page.nextOffset }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        loaded = true
    }
    Dialog(onDismissRequest = { if (!committing) cancel() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        StorageDialogInput()
        val input = LocalInputModeManager.current
        val window = LocalWindowInfo.current
        // Touch mode can make clickable controls unfocusable (observed on Flip2). Establish
        // an initial remote target only inside this foreground chooser, after its rows exist.
        LaunchedEffect(path, offset, loaded, window.isWindowFocused) {
            if (loaded && !committing && window.isWindowFocused) {
                input.requestInputMode(InputMode.Keyboard)
                repeat(10) {
                    withFrameNanos { }
                    if (first.requestFocus()) return@LaunchedEffect
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(theme.metric(MetricRole.PADDING).dp)
            .themedSurface(theme)
            .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            val title = when {
                coreFolder -> R.string.core281_folder_title
                writable -> R.string.storage_bbs_title
                else -> R.string.storage_browser_title
            }
            Copy(stringResource(title), theme, size = MetricRole.HEAD)
            if (reason != FolderPickerRoute.App) {
                val reasonText = if (reason == FolderPickerRoute.LaunchFailed) R.string.storage_picker_failed
                    else R.string.storage_picker_unavailable
                Copy(stringResource(reasonText),
                    theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
            }
            Copy(note ?: stringResource(if (writable) R.string.storage_bbs_note else R.string.storage275_access_note), theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
            current?.let { Copy(it.name, theme, weight = 600) }
            Row(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Box(Modifier.focusRequester(first)) {
                    BrowserAction(stringResource(R.string.storage_cancel), theme, enabled = !committing, action = cancel)
                }
                if (current == null && browser.accessRequest() != null) BrowserAction(stringResource(R.string.storage275_allow_access),
                    theme, enabled = loaded && !committing) {
                    val request = browser.accessRequest()
                    if (request != null) try { accessLauncher.launch(request) }
                    catch (_: RuntimeException) { failed = true }
                }
                if (current != null) BrowserAction(stringResource(R.string.storage_up), theme, enabled = !committing) {
                    path = path.dropLast(1); offset = 0
                }
                if (current?.canChoose == true) BrowserAction(stringResource(R.string.storage_choose), theme,
                    enabled = loaded && !failed && !committing) {
                    val selected = current
                    committing = true
                    scope.launch {
                        try { if (!choose(selected)) failed = true }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { failed = true }
                        finally { committing = false }
                    }
                }
                if (offset > 0) BrowserAction(stringResource(R.string.storage_first_page), theme, enabled = !committing) { offset = 0 }
                next?.let { page -> BrowserAction(stringResource(R.string.storage_next_page), theme, enabled = !committing) { offset = page } }
            }
            when {
                committing || !loaded -> Copy(stringResource(R.string.folder_status_loading), theme)
                failed -> Copy(stringResource(R.string.storage_unavailable), theme, color = ColorRole.ACCENT)
                rows.isEmpty() && coreFolder && current == null ->
                    Copy(stringResource(R.string.core281_no_folder), theme, color = ColorRole.MUTED)
                rows.isEmpty() && !coreFolder -> Copy(stringResource(R.string.storage_empty), theme, color = ColorRole.MUTED)
            }
            LazyColumn(Modifier.heightIn(max = (theme.metric(MetricRole.ACTION) * 6).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                items(rows, key = { it.location + "\u0000" + it.document }) { folder ->
                    InsetRow(theme, onClick = if (!committing && path.size < 64) ({ path = path + folder; offset = 0 }) else null) {
                        Copy(folder.name, theme)
                    }
                }
            }
        }
    }
}

/** Same owned-window controller translation/release policy as existing app dialogs (INV-19/321). */
@Composable
internal fun StorageDialogInput() {
    BindSettingsDeckDialog()
    val activity = LocalActivity.current as? MainActivity
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(activity, window) {
        val previous = window?.callback
        val installed = if (activity != null && previous != null) object : Window.Callback by previous {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = activity.dispatchControllerInput(event) {
                if (window.callback === this) previous.dispatchKeyEvent(it) else true
            }
        } else null
        if (window != null && installed != null) window.callback = installed
        onDispose { if (window != null && installed != null && window.callback === installed) window.callback = previous }
    }
}

@Composable
private fun BrowserAction(label: String, theme: Theme, enabled: Boolean, action: () -> Unit) {
    if (enabled) Action(label, theme, action = action)
    else Copy(label, theme, color = ColorRole.MUTED)
}
