/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

internal enum class ImageStatusTone1015 { Saved, History, Pending, Blocked, Empty }

/** A completed receipt is historical; only the matching verified job outcome acknowledges fresh success. */
internal fun imageStatusTone1015(view: ImageStatus1013): ImageStatusTone1015 {
    val snapshot = view.snapshot
    val record = (snapshot.read as? ImageJournalLoaded1007)?.record
    val fenced = snapshot.read == ImageJournalBlocked1007 || snapshot.discardFence || snapshot.recovery?.fenced == true
    return when {
        fenced -> ImageStatusTone1015.Blocked
        imageRequestRefused1015(view.outcome) -> ImageStatusTone1015.Blocked
        record?.phase == ImageJournalPhase1007.Completed ->
            if (view.outcome is ImageSaved1008) ImageStatusTone1015.Saved else ImageStatusTone1015.History
        record != null -> ImageStatusTone1015.Pending
        else -> ImageStatusTone1015.Empty
    }
}

private fun imageRequestRefused1015(outcome: ImagePublication1008?): Boolean =
    outcome is ImagePending1008 || outcome == ImageFailed1008 || outcome == ImageBusy1008
