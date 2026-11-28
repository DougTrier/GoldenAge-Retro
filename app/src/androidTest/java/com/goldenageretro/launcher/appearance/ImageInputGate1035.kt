/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.View

/** Admit real input only to the focused proof window while no keyguard is showing. */
internal fun requireImageInput1035(view: View, locked: Boolean) {
    check(view.context.packageName == "com.goldenageretro.launcher.proof" && view.isAttachedToWindow &&
        view.hasWindowFocus() && view.display?.displayId == 0 && !locked) {
        "prerequisite: proof input requires its current display0 window; keyguard=" + locked
    }
}
