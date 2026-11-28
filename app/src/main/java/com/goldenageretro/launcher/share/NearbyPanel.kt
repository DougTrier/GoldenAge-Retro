/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.Manifest
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.rememberLocalNetworkStart
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The nearby page's panel on Share Goldenage (IMP-32.17, baseline 1063): Start asks Android for local network access
 * first where Android 17 requires it (INV-328, INV-666), then shows the QR code, address and code while the page is open.
 */
@Composable
internal fun NearbyPanel(theme: Theme) {
    val context = LocalContext.current
    val app = context.applicationContext
    val state by NearbyShare.now.collectAsState()
    var refused by rememberSaveable { mutableStateOf(false) }
    val withNetwork = rememberLocalNetworkStart { refused = true }
    var nearbyRefused by rememberSaveable { mutableStateOf(false) }
    // Android 13+: a local-only hotspot needs nearby Wi-Fi devices access, declared never for location (baseline 1070).
    val askNearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) withNetwork { NearbyShare.startHotspot(app) } else nearbyRefused = true
    }
    Panel(theme) {
        Copy(stringResource(R.string.share1063_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
        Copy(stringResource(R.string.share1063_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        when (val now = state) {
            is Nearby.Open -> {
                // This device made the hotspot: the other device joins it first (baseline 1070).
                now.join?.let { join ->
                    Copy(stringResource(R.string.share1070_join_step), theme)
                    QrImage(join.qr, QR_SIZE.dp, stringResource(R.string.share1070_join_qr), Modifier.padding(vertical = 8.dp))
                    Copy(stringResource(R.string.share1070_join_words, join.ssid, join.passphrase), theme)
                    Copy(stringResource(R.string.share1070_page_step), theme)
                }
                Copy(stringResource(R.string.share1063_scan), theme)
                // On a short screen (the Thor's top screen) the code opened below the fold: it is brought into view.
                val shown = remember { BringIntoViewRequester() }
                LaunchedEffect(now.link) { shown.bringIntoView() }
                Column(Modifier.bringIntoViewRequester(shown),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                    QrImage(now.link, QR_SIZE.dp, stringResource(R.string.share1063_qr), Modifier.padding(vertical = 8.dp))
                    Copy(stringResource(R.string.share1063_address, now.address), theme)
                    Copy(stringResource(R.string.share1063_code, now.code), theme, MetricRole.HEAD)
                }
                // LocalSend: AP isolation, common on guest networks, keeps devices apart.
                Copy(stringResource(R.string.share1063_apart), theme, MetricRole.CAPTION, ColorRole.MUTED)
                if (now.downloads > 0) Copy(stringResource(R.string.share1063_downloads, now.downloads), theme, MetricRole.CAPTION)
                // "Installed" only on proof: the new copy reported the very file sent (INV-675).
                if (now.installed > 0) Copy(pluralStringResource(R.plurals.share1069_installed, now.installed, now.installed),
                    theme, MetricRole.CAPTION, ColorRole.ACCENT)
                if (now.different > 0) Copy(pluralStringResource(R.plurals.share1069_different, now.different, now.different),
                    theme, MetricRole.CAPTION, ColorRole.ACCENT)
                if (now.downloads > 0 && now.installed == 0) Copy(stringResource(R.string.share1069_not_yet), theme,
                    MetricRole.CAPTION, ColorRole.MUTED)
                Action(stringResource(R.string.share1063_stop), theme, primary = true) { NearbyShare.stop(app) }
            }
            Nearby.Starting -> Copy(stringResource(R.string.share1063_starting), theme, MetricRole.CAPTION, ColorRole.MUTED)
            else -> {
                val said = when {
                    refused -> R.string.share1063_network_refused
                    nearbyRefused -> R.string.share1070_nearby_refused
                    now is Nearby.HotspotFailed -> when (now.reason) {
                        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> R.string.share1070_incompatible
                        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> R.string.share1070_disallowed
                        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> R.string.share1070_no_channel
                        LocalHotspot.ERROR_NOT_ALLOWED -> R.string.share1070_nearby_refused
                        else -> R.string.share1070_failed
                    }
                    now == Nearby.NoNetwork -> R.string.share1063_no_network
                    now == Nearby.Failed -> R.string.share1063_failed
                    now == Nearby.TimedOut -> R.string.share1063_timed_out
                    now == Nearby.Locked -> R.string.share1063_locked
                    else -> null
                }
                said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
                Action(stringResource(R.string.share1063_start), theme) {
                    refused = false; nearbyRefused = false
                    withNetwork { NearbyShare.start(app) }
                }
                // No Wi-Fi: Android 13+ makes a local-only hotspot; earlier Android needs location access for one, which
                // Goldenage never asks for, so there the person turns on Android's own hotspot (baseline 1070).
                if (now == Nearby.NoNetwork || now is Nearby.HotspotFailed) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Copy(stringResource(R.string.share1070_make_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        Action(stringResource(R.string.share1070_make), theme) {
                            refused = false; nearbyRefused = false
                            if (context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED)
                                withNetwork { NearbyShare.startHotspot(app) }
                            else askNearby.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
                        }
                    } else Copy(stringResource(R.string.share1070_own_hotspot), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
        }
        Copy(stringResource(R.string.share1063_risk), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

private const val QR_SIZE = 220
