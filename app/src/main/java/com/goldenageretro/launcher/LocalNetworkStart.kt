/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Android 17's local network access, asked before a page that accepts connections opens: File Transfer's receiving
 * (INV-667) and Share Goldenage's nearby page (INV-666). On Android 17, for an app targeting it, "Accepting an incoming
 * TCP connection" needs it; earlier versions have no such permission.
 */
internal fun localNetworkAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < ANDROID_17 ||
    context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/**
 * A press that opens such a page: [start] runs at once when access is held, or after Android's prompt is allowed;
 * refused, [onRefused] says so and nothing starts. The several-permission contract names the permission in its answer,
 * so a prompt Android took away unanswered (no names at all) is no answer: nothing starts and nothing is said, and the
 * next press asks again (as the BBS does, baseline 535). A start waiting on the prompt is dropped if the screen is
 * rebuilt meanwhile.
 */
@Composable
internal fun rememberLocalNetworkStart(onRefused: () -> Unit): (start: () -> Unit) -> Unit {
    val pending = remember { arrayOfNulls<() -> Unit>(1) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        val start = pending[0]
        pending[0] = null
        when (answers[LOCAL_NETWORK]) {
            true -> start?.invoke()
            false -> onRefused()
            null -> Unit
        }
    }
    val app = LocalContext.current.applicationContext
    return remember(ask, app) {
        { start: () -> Unit ->
            if (localNetworkAllowed(app)) start()
            else {
                pending[0] = start
                ask.launch(arrayOf(LOCAL_NETWORK))
            }
        }
    }
}

internal const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
private const val ANDROID_17 = 37
