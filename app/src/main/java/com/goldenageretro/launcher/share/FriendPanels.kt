/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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

/** Offering this copy on the SYSOP's own BBS file areas, for a friend who already has Goldenage (baseline 1071). */
@Composable
internal fun FriendOfferPanel(theme: Theme, facts: AppPackageFacts) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var areas by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var said by rememberSaveable { mutableStateOf<Int?>(null) }
    var offering by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { areas = withContext(Dispatchers.IO) { runCatching { FriendRoute.areas(app) }.getOrDefault(emptyList()) } }
    Panel(theme) {
        Copy(stringResource(R.string.share1071_offer_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
        Copy(stringResource(R.string.share1071_offer_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        val known = areas
        when {
            known == null -> Copy(stringResource(R.string.share1062_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
            known.isEmpty() -> Copy(stringResource(R.string.share1071_no_area), theme)
            else -> known.forEach { (id, name) ->
                Action(stringResource(R.string.share1071_offer_in, name), theme) {
                    if (offering) return@Action
                    offering = true
                    said = null
                    scope.launch {
                        val refused = withContext(Dispatchers.IO) {
                            runCatching { FriendRoute.offer(app, id, AppPackage.uri(app, facts)) }.getOrElse { "UNREADABLE" }
                        }
                        said = when (refused) {
                            null -> R.string.share1071_offered
                            "ALREADY_SHARED" -> R.string.share1071_already
                            "FULL" -> R.string.share1071_full
                            else -> R.string.share1071_not_offered
                        }
                        offering = false
                    }
                }
            }
        }
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    }
}
