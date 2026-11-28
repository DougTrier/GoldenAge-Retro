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

internal fun imageKeptRun1029(context: Context, work: ImageWork1013): ImagePublication1008 =
    imageGuard1014(ImageFailed1008) {
        if (!ImageKeptOps1029.admits(work) || work.snapshot?.permits(work.operation) != true) ImageFailed1008
        else if (work.operation == ImageOperation1013.DiscardKept)
            ImageKeptRemove1029(context).remove(requireNotNull(work.keptChoice1029))
        else ImageInspected1015
    }
