/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.goldenageretro.persistence.DescriptorMembers
import java.io.FileOutputStream
import java.nio.ByteBuffer

/** Existing new-pending media creation and forced append, without publication or history authority. */
internal class TransferMedia1200(private val resolver: ContentResolver) {
    fun append(pfd: ParcelFileDescriptor, offset: Long, bytes: ByteArray, length: Int) {
        FileOutputStream(pfd.fileDescriptor).channel.use { channel ->
            channel.position(offset)
            val buffer = ByteBuffer.wrap(bytes, 0, length)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(false)
        }
    }

    fun create(path: String, size: Long): Uri? {
        val folder = path.substringBeforeLast('/', "")
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, path.substringAfterLast('/'))
            // Keep game descriptors in this receiving directory across platform playlist classification rules.
            if (DescriptorMembers.handles(path)) put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Received" + if (folder.isEmpty()) "" else "/$folder")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull()
            ?: return null
        val materialized = size != 0L || runCatching {
            resolver.openFileDescriptor(uri, "rw")?.use { it.fileDescriptor.sync(); true } == true
        }.getOrDefault(false)
        return if (materialized) uri else {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

}
