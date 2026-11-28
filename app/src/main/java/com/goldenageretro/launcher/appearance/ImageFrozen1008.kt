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
import android.graphics.Bitmap
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.security.MessageDigest

internal fun imageRecord1008(prepared: ImagePrepared1006): ImageJournalRecord1007 {
    require(prepared.credits.size in 1..IMAGE_CREDITS_BYTES1006.toLong())
    val bytes = ByteArrayOutputStream().also { prepared.credits.copyVerifiedTo(it) }.toByteArray()
    val plan = ImageJournalPlan1007(prepared.identity, UUID.randomUUID().toString().replace("-", ""),
        prepared.source.element, prepared.source.hash, prepared.output.mode,
        artifact1008(prepared.output.blob), artifact1008(prepared.credits),
        Base64.encodeToString(bytes, Base64.NO_WRAP))
    return ImageJournalRecord1007(plan).also { ImageJournalCodec1007.encode(it) }
}

private fun artifact1008(blob: ImageBlob1006) = ImageJournalArtifact1007(blob.name, blob.mime, blob.size, blob.sha256)

/** Confirmed private payloads survive cache loss; never replaces an existing mismatching snapshot. */
internal class ImageFrozen1008(private val context: Context, private val plan: ImageJournalPlan1007) {
    private val parent = File(context.noBackupFilesDir, "image-exports")
    private val directory = File(parent, "snapshot-" + plan.snapshot)

    fun promote(prepared: ImagePrepared1006? = null) {
        checkDirectory1008(parent)
        require(plan.snapshot.matches(Regex("[0-9a-f]{32}")))
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) {
            if (!directory.mkdir()) throw IOException("Image snapshot unavailable")
            sync1001(parent)
        }
        checkDirectory1008(directory)
        ensure1008("payload", plan.image) { output ->
            if (prepared != null) prepared.output.blob.copyVerifiedTo(output) else regenerate1008(output)
        }
        ensure1008("credits.json", plan.credits) { output ->
            output.write(Base64.decode(plan.creditBase64, Base64.NO_WRAP))
        }
        sync1001(directory)
    }

    fun image(): ImageBlob1006 = blob1008("payload", plan.image)
    fun credits(): ImageBlob1006 = blob1008("credits.json", plan.credits)

    fun hasInsertionIntent(artifact: ImageJournalArtifact1007): Boolean {
        val intent = imageInsertion1008(plan, context.packageName, artifact)
        return if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) false
        else {
            checkDirectory1008(parent)
            checkDirectory1008(directory)
            if (Files.notExists(File(directory, intent.slot).toPath(), NOFOLLOW_LINKS)) false
            else {
                blob1008(intent.slot, intent.artifact).copyVerifiedTo(discard1008)
                true
            }
        }
    }

    fun recordInsertionIntent(artifact: ImageJournalArtifact1007) {
        checkDirectory1008(parent)
        checkDirectory1008(directory)
        val intent = imageInsertion1008(plan, context.packageName, artifact)
        ensure1008(intent.slot, intent.artifact) { it.write(intent.bytes) }
        sync1001(directory)
    }

    private fun ensure1008(slot: String, artifact: ImageJournalArtifact1007, body: (OutputStream) -> Unit) {
        val file = File(directory, slot)
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) write1008(file, artifact, body)
        blob1008(slot, artifact).copyVerifiedTo(discard1008)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or
            OsConstants.O_CLOEXEC, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private fun write1008(file: File, artifact: ImageJournalArtifact1007, body: (OutputStream) -> Unit) {
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, PRIVATE_MODE1008)
        try {
            FileOutputStream(fd).use { output ->
                val bounded = ImageBoundedOutput1006(output, artifact.bytes.toInt())
                body(bounded)
                if (bounded.count != artifact.bytes || bounded.hash() != artifact.sha256)
                    throw IOException("Frozen image differs; new review required")
                output.fd.sync()
            }
        } finally { if (fd.valid()) Os.close(fd) }
        sync1001(directory)
    }

    private fun blob1008(slot: String, artifact: ImageJournalArtifact1007): ImageBlob1006 {
        checkDirectory1008(parent)
        checkDirectory1008(directory)
        val file = File(directory, slot)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or
            OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(fd)
            val snapshot = ImageSnapshot1006(file, artifact.bytes, artifact.sha256, stat.st_dev, stat.st_ino)
            return ImageBlob1006(snapshot, artifact.name, artifact.mime)
        } finally { Os.close(fd) }
    }

    private fun regenerate1008(output: OutputStream) {
        val bytes = AppearancePictures.original(context, plan.sourceHash) ?: throw IOException("Original unavailable")
        if (plan.mode == ImageMode1006.Original) output.write(bytes)
        else {
            val bitmap = decodeImage1006(bytes)
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY1008, output))
                    throw IOException("Image encoding refused")
            } finally { bitmap.recycle() }
        }
    }

    private fun checkDirectory1008(file: File) {
        if (!Files.isDirectory(file.toPath(), NOFOLLOW_LINKS) || Os.lstat(file.path).st_uid != Process.myUid())
            throw IOException("Unsafe image snapshot directory")
    }

    companion object {
        private const val PRIVATE_MODE1008 = 0x180
        private const val PNG_QUALITY1008 = 100
        private val discard1008 = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        }
    }
}

internal class ImageInsertion1008(val slot: String, val bytes: ByteArray, val artifact: ImageJournalArtifact1007)

internal fun imageInsertion1008(plan: ImageJournalPlan1007, owner: String,
    artifact: ImageJournalArtifact1007): ImageInsertion1008 {
    require(artifact == plan.image || artifact == plan.credits)
    val slot = if (artifact == plan.image) "insert-image" else "insert-credits"
    val body = listOf("goldenage-image-insert-intent-1", plan.id, owner, artifact.name,
        artifact.mime, artifact.bytes.toString(), artifact.sha256).joinToString("\n").toByteArray(Charsets.UTF_8)
    require(body.size <= INSERT_INTENT_BYTES1008)
    val hash = imageHex1006(MessageDigest.getInstance("SHA-256").digest(body))
    return ImageInsertion1008(slot, body, ImageJournalArtifact1007(slot, "application/octet-stream",
        body.size.toLong(), hash))
}

private const val INSERT_INTENT_BYTES1008 = 512
