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
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import java.io.IOException
import java.io.EOFException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Disposable streaming state; only the journal's checksum and offset can authorize restored prefixes. */
internal class TransferFileHashes(private val resolver: ContentResolver) {
    private val current = LinkedHashMap<String, Pair<Long, MessageDigest>>()

    fun take(item: TransferItem, activity: () -> Unit): MessageDigest? {
        val cached = current.remove(item.id)
        return cached?.takeIf { it.first == item.offset }?.second ?: verify(item, activity)
    }

    fun remember(item: TransferItem, digest: MessageDigest) {
        if (item.offset < item.size) {
            current.remove(item.id)
            current[item.id] = item.offset to digest
            if (current.size > MAX_DIGESTS) current.remove(current.keys.first())
        }
    }

    fun verify(item: TransferItem, activity: () -> Unit): MessageDigest? = item.prefixSha256?.let { proof ->
        val digest = if (item.offset == 0L && proof == EMPTY_SHA256) MessageDigest.getInstance("SHA-256")
            else read(item, item.offset, activity)
        digest?.takeIf { candidate ->
            val actual = when {
                item.offset == 0L && proof == EMPTY_SHA256 -> EMPTY_SHA256
                item.offset == item.size -> snapshot(candidate) ?: candidate.digest().hex()
                else -> snapshot(candidate)
            }
            actual == proof
        }
    }

    fun whole(item: TransferItem, activity: () -> Unit): String? = read(item, item.size, activity)?.digest()?.hex()

    /** What a whole file reads as (Codex release re-audit 18, finding 18-05). */
    sealed interface Whole {
        /** Read whole, at the length sent: its SHA-256. */
        data class Hash(val sha256: String) : Whole

        /** Read, and not the length that was sent: changed bytes. */
        data object Changed : Whole

        /** Not readable now: nothing is known about its bytes. */
        data object Unreadable : Whole
    }

    /** [whole], telling a file of another length (changed) from one that cannot be read now (18-05). */
    fun wholeChecked(item: TransferItem, activity: () -> Unit): Whole {
        val uri = item.uri ?: return Whole.Unreadable
        return try {
            val descriptor = resolver.openFileDescriptor(uri.toUri(), "r") ?: return Whole.Unreadable
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val length = descriptor.statSize
                if (length >= 0 && length != item.size) return Whole.Changed
                val digest = try {
                    readPrefix(input, item.size, true, activity)
                } catch (_: InterruptedIOException) {
                    return Whole.Unreadable
                } catch (_: EOFException) {
                    return Whole.Changed
                }
                digest?.digest()?.hex()?.let { Whole.Hash(it) } ?: Whole.Changed
            }
        } catch (_: IOException) {
            Whole.Unreadable
        } catch (_: SecurityException) {
            Whole.Unreadable
        } catch (_: IllegalArgumentException) {
            Whole.Unreadable
        }
    }

    fun snapshot(digest: MessageDigest): String? = try {
        (digest.clone() as MessageDigest).digest().hex()
    } catch (_: CloneNotSupportedException) { null }

    private fun read(item: TransferItem, count: Long, activity: () -> Unit): MessageDigest? {
        var result: MessageDigest? = null
        val uri = item.uri
        if (count !in 0L..item.size || uri == null) return null
        try {
            val descriptor = resolver.openFileDescriptor(uri.toUri(), "r")
            if (descriptor != null) ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val length = descriptor.statSize
                if (length < 0 || length in count..item.size) {
                    result = readPrefix(input, count, count == item.size, activity)
                }
            }
        } catch (_: IOException) { /* Unknown bytes never qualify a prefix. */ }
            catch (_: SecurityException) { /* Preserve inaccessible entries. */ }
            catch (_: IllegalArgumentException) { /* Refuse unsupported provider behavior. */ }
        return result
    }

    private fun readPrefix(input: InputStream, count: Long, complete: Boolean, activity: () -> Unit): MessageDigest? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        var remaining = count
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Transfer stopped")
            val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (n <= 0) throw EOFException("Incomplete transfer prefix")
            digest.update(buffer, 0, n)
            remaining -= n
            activity()
        }
        return if (complete && input.read() != -1) null else digest
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_DIGESTS = 4
        private const val BUFFER_BYTES = 64 * 1024
        private const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
}
