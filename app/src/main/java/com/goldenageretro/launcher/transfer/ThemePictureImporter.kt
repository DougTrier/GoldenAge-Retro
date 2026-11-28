/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.PictureRefusal
import com.goldenageretro.launcher.appearance.ThemePictureTargets
import com.goldenageretro.launcher.art.GameEdits
import java.io.IOException
import java.nio.ByteBuffer

internal data class ThemeImportedPicture(val hash: String?, val problem: String?)

/** Validate platform decoding before native managed publication; never changes the active theme or PC source. */
internal object ThemePictureImporter {
    fun store(context: Context, key: String, bytes: ByteArray): ThemeImportedPicture {
        val problem = if (key !in ThemePictureTargets.keys) "refused" else validate(bytes)
        if (problem != null) return ThemeImportedPicture(null, problem)
        return if (key.startsWith("overlay.")) when (val made = GameEdits.coverBytes(bytes, overlay = true)) {
            is GameEdits.CoverMade.Ready -> publishVerified(context, made.bytes)
            is GameEdits.CoverMade.Refused -> ThemeImportedPicture(null, made.refusal.name)
        } else publishVerified(context, bytes)
    }

    private fun publishVerified(context: Context, source: ByteArray): ThemeImportedPicture {
        val (hash, refusal) = AppearancePictures.store(context, source)
        return if (hash != null && AppearancePictures.original(context, hash)?.contentEquals(source) == true)
            ThemeImportedPicture(hash, null) else ThemeImportedPicture(null, refusal?.name ?: "NotSaved")
    }

    private fun validate(bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > AppearancePictures.MAX_FILE) return PictureRefusal.TooLarge.name
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return when {
            bounds.outWidth <= 0 || bounds.outHeight <= 0 -> PictureRefusal.NotAPicture.name
            bounds.outWidth > AppearancePictures.MAX_SIDE || bounds.outHeight > AppearancePictures.MAX_SIDE ||
                bounds.outWidth.toLong() * bounds.outHeight > AppearancePictures.MAX_PIXELS ->
                PictureRefusal.TooManyPixels.name
            else -> decode(bytes)
        }
    }

    private fun decode(bytes: ByteArray): String? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val scale = minOf(1f, VALIDATION_SIDE.toFloat() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
        }.recycle()
        null
    } catch (_: IOException) { PictureRefusal.NotAPicture.name }
      catch (_: IllegalArgumentException) { PictureRefusal.NotAPicture.name }
      catch (_: OutOfMemoryError) { PictureRefusal.TooManyPixels.name }

    private const val VALIDATION_SIDE = 256
}
