/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.BitmapFactory
import java.io.IOException

internal enum class ImageMode1006 { Original, PngCopy }
internal enum class ImageProblem1006 {
    Selection, MissingOriginal, InvalidImage, UnsupportedOriginal, Credits, PrivateReference, Storage
}
internal sealed interface ImagePreparation1006
internal data class ImageReady1006(val prepared: ImagePrepared1006) : ImagePreparation1006
internal data class ImageRefused1006(val problem: ImageProblem1006) : ImagePreparation1006
internal class ImageRefusal1006(val problem: ImageProblem1006) : IOException()

internal data class ImageInput1006(val name: String, val author: String, val notes: String, val look: Look,
    val selection: LookScope955?, val mode: ImageMode1006 = ImageMode1006.Original)
internal data class ImageDescription1006(val mime: String, val width: Int, val height: Int)
internal data class ImageSource1006(val element: String, val hash: String, val description: ImageDescription1006)
internal data class ImageOutput1006(val mode: ImageMode1006, val description: ImageDescription1006,
    val blob: ImageBlob1006)
internal data class ImagePrepared1006(val files: ImagePreviewFiles1006, val source: ImageSource1006,
    val output: ImageOutput1006, val credits: ImageBlob1006, val attribution: LookCredits897) {
    val identity: String get() = files.token
    fun discard() = files.discard()
}

internal const val IMAGE_BYTES1006 = 32 * 1024 * 1024
internal const val IMAGE_COPY_SIDE1006 = 2_048
internal const val IMAGE_CREDITS_BYTES1006 = 16 * 1024

/** Select exactly one image role; a package/colour/category selection is never silently widened. */
internal fun imageScope1006(selection: LookScope955?): ScreenScope? {
    val id = selection?.ids?.singleOrNull() ?: return null
    return ScreenScope.entries.firstOrNull { LookParts955.picture(it) == id }
}

internal fun imageDescription1006(bytes: ByteArray): ImageDescription1006 {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bytes.size > IMAGE_BYTES1006 || !imageDimensions1006(bounds.outWidth, bounds.outHeight))
        throw ImageRefusal1006(ImageProblem1006.InvalidImage)
    return ImageDescription1006(bounds.outMimeType ?: "image/unknown", bounds.outWidth, bounds.outHeight)
}

internal fun imageExtension1006(mime: String): String = when (mime) {
    "image/png" -> "png"
    "image/jpeg" -> "jpg"
    "image/gif" -> "gif"
    "image/webp" -> "webp"
    "image/bmp", "image/x-ms-bmp" -> "bmp"
    "image/heif" -> "heif"
    "image/heic" -> "heic"
    "image/avif" -> "avif"
    "image/x-icon", "image/vnd.microsoft.icon" -> "ico"
    "image/vnd.wap.wbmp" -> "wbmp"
    else -> throw ImageRefusal1006(ImageProblem1006.UnsupportedOriginal)
}

internal fun imageDimensions1006(width: Int, height: Int): Boolean =
    width in 1..IMAGE_SOURCE_SIDE1006 && height in 1..IMAGE_SOURCE_SIDE1006 &&
        width.toLong() * height <= IMAGE_SOURCE_PIXELS1006

private const val IMAGE_SOURCE_SIDE1006 = 8_192
private const val IMAGE_SOURCE_PIXELS1006 = 40_000_000L
