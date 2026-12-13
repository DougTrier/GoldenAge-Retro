/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.rememberLocalNetworkStart
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Opened by the nearby page's last step on the device that just installed Goldenage (IMP-32.17, baseline 1069). It
 * names the sharing device's address and sends nothing until the person presses Tell it (INV-674); then it reports the
 * SHA-256 of this copy's own installed file (ShareReport) and says what the other device answered.
 */
internal class ShareReportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data?.takeIf { it.isHierarchical }
        val target = ShareReport.parse(data?.scheme, data?.host, data?.getQueryParameter("to"), data?.getQueryParameter("s"))
        val base = ThemeResolver.bundled().resolve(emptyMap()).theme
        setContent {
            val look by Appearance.shown.collectAsState()
            val theme = remember(look) { Appearance.theme(base, look) }
            ReportScreen(theme, target, ownSha256 = {
                AppPackage.facts(applicationContext)?.let { runCatching { AppPackage.sha256(it.file) }.getOrNull() }
            }, close = ::finish)
        }
    }
}

/**
 * Where the report stands, kept across a screen turn. A turn while Sending sends once more; the sharing device keeps one
 * report per session, so it is still counted once (INV-675).
 */
private enum class Step { Ask, Sending, Confirmed, Different, NoAnswer, Refused, NetworkRefused }

@Composable
private fun ReportScreen(theme: Theme, target: ReportTarget?, ownSha256: () -> String?, close: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(Step.Ask) }
    val withNetwork = rememberLocalNetworkStart { step = Step.NetworkRefused }
    if (step == Step.Sending && target != null) LaunchedEffect(target) {
        step = withContext(Dispatchers.IO) {
            val sha = ownSha256()
            if (sha == null) Step.Refused else when (ShareReport.send(target, sha)) {
                ReportResult.Confirmed -> Step.Confirmed
                ReportResult.Different -> Step.Different
                ReportResult.NoAnswer -> Step.NoAnswer
                ReportResult.Refused -> Step.Refused
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color(theme.color(ColorRole.BACKGROUND))).padding(16.dp),
        contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Copy(stringResource(R.string.share1069_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                if (target == null) {
                    Copy(stringResource(R.string.share1069_bad_link), theme)
                    Action(stringResource(R.string.share1069_close), theme, primary = true, action = close)
                    return@Panel
                }
                when (step) {
                    Step.Ask -> {
                        Copy(stringResource(R.string.share1069_ask, "${target.host}:${target.port}"), theme)
                        Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                            Action(stringResource(R.string.share1069_tell), theme, primary = true) {
                                withNetwork { step = Step.Sending }
                            }
                            Action(stringResource(R.string.share1069_not_now), theme, action = close)
                        }
                    }
                    Step.Sending -> Copy(stringResource(R.string.share1069_sending), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    else -> {
                        val said = when (step) {
                            Step.Confirmed -> R.string.share1069_confirmed
                            Step.Different -> R.string.share1069_different
                            Step.NoAnswer -> R.string.share1069_no_answer
                            Step.NetworkRefused -> R.string.share1069_network_refused
                            else -> R.string.share1069_refused
                        }
                        Copy(stringResource(said), theme)
                        Action(stringResource(R.string.share1069_close), theme, primary = true, action = close)
                    }
                }
            }
        }
    }
}
