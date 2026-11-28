/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal fun imageHistoryObserver1022(owner: ImageOwner1013): LifecycleEventObserver =
    LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) owner.stopHistoryRead1022() }

@Composable
internal fun ImageHistoryLifetime1022(owner: ImageOwner1013) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        val observer = imageHistoryObserver1022(owner)
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}
