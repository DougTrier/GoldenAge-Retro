/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.share.FriendRoute
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sharing a look with friends over the BBS (IMP-32.14, baseline 1079), the offline alternative to an online catalog: the
 * file this export just published, and only that one, is offered by reference in one of the SYSOP's own file areas
 * through [FriendRoute], which the BBS hashes and stops offering if the file changes (INV-699). A friend downloads it
 * and opens it with Import, whose bounded reading, preview and trial are the only way it applies; nothing from the BBS
 * applies a look by itself.
 */
internal object LookBbs1079 {
    /** Offers [published] in [areaId]; the string to say. Blocking: call off the main thread. */
    fun offer(context: Context, areaId: String, published: Uri): Int =
        when (runCatching { FriendRoute.offer(context, areaId, published) }.getOrElse { "UNREADABLE" }) {
            null -> R.string.look1079_offered
            "ALREADY_SHARED" -> R.string.look1079_already
            "FULL" -> R.string.share1071_full
            else -> R.string.share1071_not_offered
        }
}

/** Shown under Export once a look has been exported; lists the BBS file areas to offer it in. */
@Composable
internal fun LookBbsOffer1079(theme: Theme, published: Uri) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var areas by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var said by remember(published) { mutableStateOf<Int?>(null) }
    var offering by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { areas = withContext(Dispatchers.IO) { runCatching { FriendRoute.areas(app) }.getOrDefault(emptyList()) } }
    Copy(stringResource(R.string.look1079_offer_title), theme, MetricRole.BODY, ColorRole.ACCENT)
    Copy(stringResource(R.string.look1079_offer_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
    val known = areas
    when {
        known == null -> Copy(stringResource(R.string.share1062_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
        known.isEmpty() -> Copy(stringResource(R.string.share1071_no_area), theme, MetricRole.CAPTION)
        else -> AppearanceButtons872(theme) {
            known.forEach { (id, name) ->
                Action(stringResource(R.string.share1071_offer_in, name), theme, compact = true) {
                    if (offering) return@Action
                    offering = true
                    said = null
                    scope.launch {
                        said = withContext(Dispatchers.IO) { LookBbs1079.offer(app, id, published) }
                        offering = false
                    }
                }
            }
        }
    }
    said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}
