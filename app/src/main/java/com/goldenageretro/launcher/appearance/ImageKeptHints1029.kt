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

internal fun imageArchiveKeptHint1029(context: Context, entry: ImageArchiveEntry1016): ImageArchiveEntry1016 {
    val location = when (entry.kind) {
        ImageArchiveKind1016.Receipt -> ImageKeptLocation1029(null, entry.name)
        ImageArchiveKind1016.Namespace -> ImageKeptLocation1029(entry.name, "active.json.recovery")
        ImageArchiveKind1016.Discarded -> return entry
    }
    return entry.copy(kept1029 = location.takeIf { imageKeptHint1029(context, it) })
}

internal fun imageNestedKeptHint1029(context: Context, namespace: String, group: String,
    kind: ImageArchiveKind1016): ImageKeptLocation1029? = if (kind != ImageArchiveKind1016.Receipt) null else
    ImageKeptLocation1029(namespace, group).takeIf { imageKeptHint1029(context, it) }
