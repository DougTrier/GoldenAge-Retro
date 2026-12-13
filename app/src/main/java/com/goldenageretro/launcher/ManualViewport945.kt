/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Keep Manual chrome and its reader bounded and revealable when enlarged text or the IME leaves little room. */
@Composable
internal fun ManualViewport945(theme: Theme, role: String, page: Any, modifier: Modifier = Modifier,
    spaceAfterHeader: Boolean = true, header: @Composable () -> Unit, content: @Composable () -> Unit) {
    val target = LocalManualFloor.current?.tallest ?: 0
    val floor = maxOf(theme.metric(MetricRole.ACTION).dp, with(LocalDensity.current) { target.toDp() })
    // Empty headers still keep their slots and owners. Their gaps otherwise stack above the typing field.
    val gap = if (spaceAfterHeader) theme.metric(MetricRole.GAP).dp else 0.dp
    ShellViewports(modifier.fillMaxSize(), gap, floor, page,
        wholePageWhenTight = true, header = {
            val report = rememberHeaderUnit(role)
            Box(Modifier.onSizeChanged { report(it.height) }) { header() }
        }, page = content)
}
