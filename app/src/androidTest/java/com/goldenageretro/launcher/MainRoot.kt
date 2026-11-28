/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot

/**
 * The Compose root under test, leaving out the companion screen's window. With a second screen, Goldenage's companion
 * window is a second root, so onRoot() finds two and fails (the nightly of October 13: 19 failures, "found 2 nodes that
 * satisfy: (isRoot)", the second a 1240 x 1080 window on the emulator's second display). On Android 11 the companion
 * screen is a Presentation on the application's context, with no activity behind it (nightly 10-14, API 30: the same
 * 1240 x 1080 root kept, 65 profile failures), so a root counts only when an activity other than the companion owns it.
 * Where there is one window this is exactly onRoot(); an open dialog is still a second root of the same activity.
 */
internal fun SemanticsNodeInteractionsProvider.onMainRoot(): SemanticsNodeInteraction =
    onNode(isRoot() and SemanticsMatcher("outside the companion screen's window") { node ->
        val view = (node.root as? ViewRootForTest)?.view ?: return@SemanticsMatcher true
        var context = view.context
        while (context is ContextWrapper && context !is Activity) context = context.baseContext
        context is Activity && context !is CompanionActivity
    })
