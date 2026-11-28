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
import androidx.core.net.toUri
import java.io.IOException
import java.io.InputStream

/** Copy independently verified completed bytes into a new generation without a second network transfer. */
internal class TransferLocalCopy1200(private val resolver: ContentResolver, private val hashes: TransferFileHashes,
    private val files: TransferFolderFiles1200, private val completion: TransferCompletion1200) {
    fun adopt(item: TransferItem, items: Collection<TransferItem>, write: (Long, ByteArray, Int, String) -> String?,
        get: (String) -> TransferItem?, activity: () -> Unit): Pair<TransferItem?, ItemRefusal?> {
        return when {
            !completion.track(item, activity) -> null to
                if (completion.problem == "no_room") ItemRefusal.NoRoom else ItemRefusal.HistoryUnavailable
            !files.checked(item, false) -> null to ItemRefusal.NameConflict
            else -> {
                val source = items.lastOrNull { it.id != item.id && it.state == ItemState.Published &&
                    it.path == item.path && it.size == item.size && it.sourceSha256 == item.sourceSha256 }
                if (source != null) copy(source, item, write, activity)
                get(item.id) to null
            }
        }
    }

    private fun copy(source: TransferItem, target: TransferItem,
        write: (Long, ByteArray, Int, String) -> String?, activity: () -> Unit): Boolean {
        val eligible = source.state == ItemState.Published && source.size == target.size &&
            source.sourceSha256 == target.sourceSha256
        var complete = false
        if (eligible && hashes.whole(source, activity) == target.sourceSha256) {
            try {
                complete = source.uri?.let { resolver.openInputStream(it.toUri()) }?.use { input ->
                    fill(input, target.size, write, activity)
                } == true
            } catch (_: IOException) { /* Partial copies remain subject to ordinary prefix verification. */ }
                catch (_: SecurityException) { /* Never discard the completed source. */ }
                catch (_: IllegalArgumentException) { /* Unsupported provider. */ }
        }
        return complete
    }

    private fun fill(input: InputStream, size: Long, write: (Long, ByteArray, Int, String) -> String?,
        activity: () -> Unit): Boolean {
        val buffer = ByteArray(64 * 1024)
        var offset = 0L
        var problem: String? = null
        var count = input.read(buffer)
        while (count > 0 && problem == null && offset + count <= size) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Transfer stopped")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update(buffer, 0, count)
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            problem = write(offset, buffer, count, hash)
            offset += count
            activity()
            count = input.read(buffer)
        }
        return problem == null && count == -1 && offset == size
    }
}
