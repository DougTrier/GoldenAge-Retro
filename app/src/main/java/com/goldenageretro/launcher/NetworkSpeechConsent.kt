/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**417: only explicit device-local approval, never speech; caller supplies Android's no-backup directory. */
internal class NetworkSpeechConsent(private val directory: File) {
    private val file get() = File(directory, FILE)

    /** A missing, oversized, malformed or unreadable receipt never grants network recognition. */
    fun read(): NetworkChoice = synchronized(publication) {
        try {
            val bytes = KeptAtomicFile(file).openRead().use { input ->
                val bounded = ByteArray(64)
                var size = 0
                while (size < bounded.size) {
                    val count = input.read(bounded, size, bounded.size - size)
                    if (count < 0) break
                    size += count
                }
                bounded.copyOf(size)
            }
            if (bytes.contentEquals(APPROVED.toByteArray(Charsets.UTF_8))) NetworkChoice.Accepted
            else NetworkChoice.Unasked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            NetworkChoice.Unasked
        }
    }

    /** Off-main caller only; serialized synced publication and exact readback precede acknowledgment. */
    fun approve(): Boolean = synchronized(publication) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized false
            val atomic = KeptAtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(APPROVED.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                throw error
            }
            read() == NetworkChoice.Accepted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    internal companion object {
        val publication = Any()
        const val FILE = "network-speech-approval-v1"
        const val APPROVED = "network-speech-approved-v1\n"
    }
}
