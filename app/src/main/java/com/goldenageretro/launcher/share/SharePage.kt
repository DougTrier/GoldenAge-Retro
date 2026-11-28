/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Share Goldenage, in Settings, Share with another device (IMP-32.17, baseline 1062; Doug, October 29: "The ability to install
 * our app on another android device from our device ... This way the app survives if the internet is offline").
 *
 * Android's share menu (Quick Share, Files, a messaging app) is handed the installed file itself through
 * [AppPackageProvider]; Save a copy puts it in Download/Goldenage, for a USB cable or an SD card, since stock
 * Android refuses app files over Bluetooth (Guardian Project #2084). The other device installs it itself, after
 * Android asks; nothing is installed for it. The file's SHA-256 and its signing fingerprint are shown so the two devices
 * can be compared.
 */
@Composable
internal fun SharePage(theme: Theme) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf<AppPackageFacts?>(null) }
    var read by remember { mutableStateOf(false) }
    // Kept across a rebuild (a rotation), as every page's shown state is (INV-659).
    var fileHash by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var hashing by remember { mutableStateOf(false) }
    var said by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        facts = withContext(Dispatchers.IO) { AppPackage.facts(app) }
        read = true
    }
    var saving by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Panel(theme) {
            Copy(stringResource(R.string.share1062_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
            Copy(stringResource(R.string.share1062_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            val shown = facts
            when {
                !read -> Copy(stringResource(R.string.share1062_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                shown == null -> Copy(stringResource(R.string.share1062_unreadable), theme, color = ColorRole.ACCENT)
                shown.split -> Copy(stringResource(R.string.share1062_split), theme, color = ColorRole.ACCENT)
                else -> {
                    Copy(stringResource(R.string.share1062_this_copy, shown.versionName,
                        Formatter.formatShortFileSize(app, shown.bytes)), theme)
                    val sendLabel = stringResource(R.string.share1062_send)
                    Action(sendLabel, theme, primary = true) {
                        val send = Intent(Intent.ACTION_SEND).setType(AppPackage.MIME)
                            .putExtra(Intent.EXTRA_STREAM, AppPackage.uri(app, shown))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        said = null
                        runCatching {
                            // Goldenage's own receiver for shared files (File Transfer) is left out: it is this app.
                            val own = android.content.ComponentName(app, "com.goldenageretro.launcher.transfer.ShareReceiveActivity")
                            context.startActivity(Intent.createChooser(send, sendLabel)
                                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(own))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure { said = R.string.share1062_no_share }
                    }
                    Action(stringResource(R.string.share1062_save), theme) {
                        if (saving) return@Action
                        saving = true
                        said = null
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) { AppPackage.saveCopy(app, shown) }
                            said = if (saved != null) R.string.share1062_saved else R.string.share1062_not_saved
                            saving = false
                        }
                    }
                    said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
                }
            }
        }
        // The nearby page: a browser on the same Wi-Fi downloads it (baseline 1063).
        if (facts?.split == false) NearbyPanel(theme)
        // A friend who already has Goldenage: offered on this BBS, installed through the updater's checks (baseline 1071).
        facts?.takeUnless { it.split }?.let { FriendOfferPanel(theme, it) }
        com.goldenageretro.launcher.update.FriendUpdatePanel(theme)
        Panel(theme) {
            Copy(stringResource(R.string.share1062_other_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
            Copy(stringResource(R.string.share1062_other_line), theme)
            Copy(stringResource(R.string.share1062_bluetooth), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        facts?.takeUnless { it.split }?.let { shown ->
            Panel(theme) {
                Copy(stringResource(R.string.share1062_check_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(R.string.share1062_check_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                shown.signers.firstOrNull()?.let {
                    Copy(stringResource(R.string.share1062_signer, AppPackage.grouped(it)), theme, MetricRole.CAPTION)
                }
                val hash = fileHash
                if (hash != null) Copy(stringResource(R.string.share1062_file_hash, AppPackage.grouped(hash)), theme, MetricRole.CAPTION)
                else Action(stringResource(if (hashing) R.string.share1062_hashing else R.string.share1062_show_hash), theme) {
                    if (hashing) return@Action
                    hashing = true
                    scope.launch {
                        fileHash = withContext(Dispatchers.IO) { runCatching { AppPackage.sha256(shown.file) }.getOrNull() }
                        hashing = false
                    }
                }
            }
        }
    }
}
