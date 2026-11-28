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
import android.graphics.ImageDecoder
import android.system.ErrnoException
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer

private data class ImageAdmission1006(val name: String, val element: String, val hash: String,
    val attribution: LookCredits897, val mode: ImageMode1006)

/** Never changes appearance, originals or shared storage. UI must use IO dispatch and an occurrence owner. */
internal fun prepareImage1006(context: Context, input: ImageInput1006): ImagePreparation1006 = try {
    val admitted = admitImage1006(input)
    val bytes = AppearancePictures.original(context, admitted.hash)
        ?: throw ImageRefusal1006(ImageProblem1006.MissingOriginal)
    stageImage1006(context, admitted, bytes)
} catch (error: ImageRefusal1006) { ImageRefused1006(error.problem) }
  catch (_: IOException) { ImageRefused1006(ImageProblem1006.Storage) }
  catch (_: SecurityException) { ImageRefused1006(ImageProblem1006.Storage) }
  catch (_: ErrnoException) { ImageRefused1006(ImageProblem1006.Storage) }

private fun admitImage1006(input: ImageInput1006): ImageAdmission1006 {
    val scope = imageScope1006(input.selection)
    val look = input.look.copy(overrides = input.look.overrides.toMap(), backdrops = input.look.backdrops.toMap(),
        elementCredits = input.look.elementCredits.toMap())
    val hash = scope?.let { look.backdrops[it] }
    val element = scope?.let(LookParts955::picture)
    val attribution = imageAttribution1006(input, look, element)
    val problem = when {
        scope == null -> ImageProblem1006.Selection
        hash == null -> ImageProblem1006.MissingOriginal
        attribution == null -> ImageProblem1006.Credits
        !LookReferences902.portable(input.name, attribution) -> ImageProblem1006.PrivateReference
        else -> null
    }
    if (problem != null) throw ImageRefusal1006(problem)
    return ImageAdmission1006(input.name.take(IMAGE_NAME_LIMIT1006), checkNotNull(element), checkNotNull(hash),
        checkNotNull(attribution), input.mode)
}

private fun imageAttribution1006(input: ImageInput1006, look: Look, element: String?): LookCredits897? {
    if (element == null) return null
    return try { LookCredits897.forExport(LookParts955.attribution(look, setOf(element)), input.author, input.notes) }
        catch (_: IllegalArgumentException) { null }
}

private fun stageImage1006(context: Context, admitted: ImageAdmission1006, bytes: ByteArray): ImageReady1006 {
    val description = imageDescription1006(bytes)
    val extension = if (admitted.mode == ImageMode1006.Original) imageExtension1006(description.mime) else "png"
    val bitmap = decodeImage1006(bytes)
    var files: ImagePreviewFiles1006? = null
    var complete = false
    try {
        val owned = ImagePreviewFiles1006.create(context).also { files = it }
        val name = admitted.name.replace(Regex("[^A-Za-z0-9 ._-]"), "_").trim('.', ' ').ifEmpty { "Picture" }
        val base = name + "-" + owned.token
        val source = ImageSource1006(admitted.element, admitted.hash, description)
        val outputDescription = if (admitted.mode == ImageMode1006.Original) description
            else ImageDescription1006("image/png", bitmap.width, bitmap.height)
        val payload = if (admitted.mode == ImageMode1006.Original) owned.writeImage(bytes) else owned.writePng(bitmap)
        val output = ImageOutput1006(admitted.mode, outputDescription,
            owned.blob(payload, base + "." + extension, outputDescription.mime))
        val metadata = imageCredits1006(admitted, source, output).toString().toByteArray(Charsets.UTF_8)
        val credits = owned.blob(owned.writeCredits(metadata), base + ".credits.json", "application/json")
        complete = true
        return ImageReady1006(ImagePrepared1006(owned, source, output, credits, admitted.attribution))
    } finally {
        bitmap.recycle()
        if (!complete) files?.discard()
    }
}

private fun imageCredits1006(admitted: ImageAdmission1006, source: ImageSource1006,
    output: ImageOutput1006): JSONObject = JSONObject().put("imageCreditsVersion", 1)
    .put("artifactType", "goldenage-image-credits")
    .put("name", admitted.name).put("element", source.element).put("mode", output.mode.name)
    .put("mimeType", output.description.mime)
    .put("width", output.description.width).put("height", output.description.height)
    .put("imageSha256", output.blob.sha256).put("sourceSha256", source.hash)
    .put("attribution", admitted.attribution.toJson())

internal fun decodeImage1006(bytes: ByteArray): android.graphics.Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            require(imageDimensions1006(info.size.width, info.size.height))
            val scale = minOf(1f, IMAGE_COPY_SIDE1006.toFloat() / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
        }
    } catch (_: IOException) { throw ImageRefusal1006(ImageProblem1006.InvalidImage) }
      catch (_: IllegalArgumentException) { throw ImageRefusal1006(ImageProblem1006.InvalidImage) }

private const val IMAGE_NAME_LIMIT1006 = 48
