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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.security.MessageDigest

/** Private recreatable staging only; this directory is never a durable publication receipt. */
internal class ImagePreviewFiles1006 private constructor(private val parent: File, val root: File, val token: String) {
    private fun checked() {
        val named = root.name == "image-export-" + token && token.matches(Regex("[0-9a-f]{32}"))
        val directory = Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) &&
            root.canonicalFile.parentFile == parent.canonicalFile && Os.lstat(root.path).st_uid == Process.myUid()
        if (!named || !directory) throw IOException("Image staging unavailable")
    }

    fun writeImage(bytes: ByteArray) = write1006("payload", IMAGE_BYTES1006) { it.write(bytes) }
    fun writePng(bitmap: Bitmap) = write1006("payload", IMAGE_BYTES1006) {
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, IMAGE_PNG_QUALITY1006, it))
            throw IOException("Image encoding refused")
    }
    fun writeCredits(bytes: ByteArray) = write1006("credits.json", IMAGE_CREDITS_BYTES1006) { it.write(bytes) }

    private fun write1006(slot: String, limit: Int, write: (OutputStream) -> Unit): ImageSnapshot1006 {
        checked()
        val file = File(root, slot)
        val descriptor = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0x180)
        try {
            FileOutputStream(descriptor).use { output ->
                val bounded = ImageBoundedOutput1006(output, limit)
                write(bounded)
                val stat = Os.fstat(descriptor)
                if (stat.st_size != bounded.count || bounded.count == 0L) throw IOException("Image staging incomplete")
                return ImageSnapshot1006(file, bounded.count, bounded.hash(), stat.st_dev, stat.st_ino)
            }
        } finally { if (descriptor.valid()) Os.close(descriptor) }
    }

    fun blob(snapshot: ImageSnapshot1006, name: String, mime: String): ImageBlob1006 {
        checked()
        if (snapshot.file.parentFile != root) throw IOException("Image staging changed")
        return ImageBlob1006(snapshot, name, mime)
    }

    fun discard() {
        if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) return
        checked()
        for (slot in listOf("payload", "credits.json")) {
            val file = File(root, slot)
            if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS) && !file.delete())
                throw IOException("Image staging retained")
        }
        if (!root.delete()) throw IOException("Image staging retained")
    }

    companion object {
        fun create(context: Context): ImagePreviewFiles1006 {
            val parent = context.cacheDir
            if (!Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS)) throw IOException("Image cache unavailable")
            val token = UUID.randomUUID().toString().replace("-", "")
            val root = File(parent, "image-export-" + token)
            if (!root.mkdir()) throw IOException("Image cache unavailable")
            return ImagePreviewFiles1006(parent, root, token).also { it.checked() }
        }
    }
}

internal class ImageBoundedOutput1006(private val target: OutputStream, private val limit: Int) : OutputStream() {
    var count = 0L
        private set
    private val digest = MessageDigest.getInstance("SHA-256")
    fun hash(): String = imageHex1006(digest.digest())
    override fun write(value: Int) {
        checkSize1006(1)
        target.write(value)
        digest.update(value.toByte())
    }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkSize1006(length)
        target.write(bytes, offset, length)
        digest.update(bytes, offset, length)
    }
    private fun checkSize1006(length: Int) {
        count += length
        if (count > limit) throw IOException("Image output limit exceeded")
    }
}

private const val IMAGE_PNG_QUALITY1006 = 100
