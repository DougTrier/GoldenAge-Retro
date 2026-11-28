/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.goldenageretro.security.http.BodyRole
import java.io.File

/** Only media bytes cross this descriptor; temporary names and request URLs are never returned. */
internal object ScreenScraperMediaTransfer {
    fun write(output: Parcel, bytes: ByteArray, cache: File) {
        check(bytes.size in 1..BodyRole.Media.successCap)
        val file = File.createTempFile("ss-media-", ".tmp", cache)
        try {
            file.outputStream().use { it.write(bytes) }
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                check(file.delete()); output.writeInt(bytes.size); descriptor.writeToParcel(output, 0)
            }
        } finally { file.delete() }
    }
    fun read(input: Parcel): ByteArray {
        val size = input.readInt()
        // Own the descriptor before validating its advertised size, so a rejected size cannot leak it.
        return ParcelFileDescriptor.AutoCloseInputStream(
            ParcelFileDescriptor.CREATOR.createFromParcel(input)
        ).use { stream ->
            check(size in 1..BodyRole.Media.successCap)
            val bytes = ByteArray(size)
            var offset = 0
            while (offset < size) { val count = stream.read(bytes, offset, size - offset); check(count > 0);
                offset += count }
            check(stream.read() == -1); bytes
        }
    }
}
