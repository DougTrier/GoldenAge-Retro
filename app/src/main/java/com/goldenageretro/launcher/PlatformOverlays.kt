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
import android.net.Uri
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.art.CoverRefusal
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.theme.ThemeResolver
import java.io.IOException

/**
 * A platform's cover overlay (IMP-32.09): a picture on the device made a managed picture of the look and named by
 * `overlay.<platform>`, so a shared look and a backup carry it (INV-695). The picture meets the overlay rules first:
 * bounded, decoded and kept as a PNG with its transparency, refused when nothing in it is see-through (INV-694).
 */
internal object PlatformOverlays {
    /** Makes the picture at [uri] [platform]'s overlay, or takes the overlay away when [uri] is null; null when kept. */
    fun set(context: Context, platform: String, uri: Uri?): CoverRefusal? {
        if (uri == null) return if (Appearance.set(ThemeResolver.overlayKey(platform), null)) null else CoverRefusal.NotSaved
        val bytes = try { context.contentResolver.openInputStream(uri)?.use { GameEdits.bounded(it) ?: return CoverRefusal.TooLarge } }
            catch (_: IOException) { null } catch (_: SecurityException) { null } ?: return CoverRefusal.Unreadable
        return set(context, platform, bytes)
    }

    /** [set] for bytes already read. */
    fun set(context: Context, platform: String, bytes: ByteArray): CoverRefusal? {
        val png = when (val made = GameEdits.coverBytes(bytes, overlay = true)) {
            is GameEdits.CoverMade.Refused -> return made.refusal
            is GameEdits.CoverMade.Ready -> made.bytes
        }
        val hash = AppearancePictures.store(context, png).first ?: return CoverRefusal.NoRoom
        return if (Appearance.set(ThemeResolver.overlayKey(platform), hash)) null else CoverRefusal.NotSaved
    }
}
