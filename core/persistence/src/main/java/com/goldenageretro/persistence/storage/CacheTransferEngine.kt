/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CancellationException

private const val HEX_DIGITS = "0123456789abcdef"
private const val NIBBLE_BITS = 4
private const val NIBBLE_MASK = 0x0F
private const val BYTE_MASK = 0xFF
private const val END_OF_STREAM = -1

/**
 * Sequential, bounded copy and verification of one admitted whole set into caller-provided staging outputs.
 *
 * Each member is read only up to its remaining expected bytes into one fixed buffer shared by the whole set (no array
 * proportional to a member, no `available`/`skip`/`mark`/`reset`, no retry), written, and hashed with the platform's
 * built-in SHA-256 (INV-214). Short reads are normal; a read that makes no progress or reports an impossible count is
 * rejected at once. After the expected length a one-byte probe must see EOF, and trailing bytes are never written.
 *
 * Ownership (INV-08/26/90): output closes before input through nested `use` on every path, including cancellation
 * and `Error`; a failed output open still closes the input. The primary throwable keeps its identity and close failures
 * are suppressed onto it. Nothing is caught, so no failure or cancellation ever becomes a successful result.
 */
object CacheTransferEngine {
    /** The one copy buffer's size; fixed, at most 64 KiB, independent of member length. */
    const val BUFFER_BYTES = 65_536

    /**
     * Copies and verifies every member in manifest order. Returns only when every member is verified, flushed and
     * closed and cancellation was not observed afterwards; otherwise throws [CacheTransferRejection], the stream's own
     * exception, the cancellation callback's exception or [CancellationException]. There is no partial result.
     */
    fun transfer(
        manifest: CacheTransferManifest,
        streams: CacheTransferStreams,
        cancellation: CacheTransferCancellation,
    ): CacheTransferVerifiedStaging {
        val run = TransferRun(manifest, streams, cancellation, ByteArray(BUFFER_BYTES))
        val staged = manifest.members.map { run.member(it) }
        run.checkCancelled()
        return CacheTransferVerifiedStaging(
            manifest.operationId, manifest.source, manifest.volume, manifest.contentSetSha256,
            Collections.unmodifiableList(staged), manifest.totalBytes,
        )
    }

    private class TransferRun(
        private val manifest: CacheTransferManifest,
        private val streams: CacheTransferStreams,
        private val cancellation: CacheTransferCancellation,
        private val buffer: ByteArray,
    ) {
        fun checkCancelled() {
            if (cancellation.isCancelled()) throw CancellationException("Cache transfer cancelled")
        }

        /** Opens, copies, verifies and flushes one member; `use` closes output then input on every path. */
        fun member(member: CacheTransferMember): CacheTransferStagedMember {
            checkCancelled()
            return streams.openSource(manifest, member).use { input ->
                streams.openStaging(manifest, member).use { output -> copy(member, input, output) }
            }
        }

        private fun copy(
            member: CacheTransferMember,
            input: InputStream,
            output: OutputStream,
        ): CacheTransferStagedMember {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            while (copied < member.length) {
                checkCancelled()
                val wanted = minOf(member.length - copied, buffer.size.toLong()).toInt()
                val count = input.read(buffer, 0, wanted)
                if (count == END_OF_STREAM) reject(member, CacheTransferRejection.Reason.PrematureEndOfStream)
                if (count < 1 || count > wanted) reject(member, CacheTransferRejection.Reason.InvalidReadCount)
                checkCancelled()
                output.write(buffer, 0, count)
                digest.update(buffer, 0, count)
                copied += count
                checkCancelled()
            }
            checkCancelled()
            verifyEnd(member, input)
            if (hex(digest.digest()) != member.sha256.hex) reject(member, CacheTransferRejection.Reason.DigestMismatch)
            checkCancelled()
            output.flush()
            return CacheTransferStagedMember(member.memberId, copied, member.sha256)
        }

        /** A one-byte probe: EOF is required; a byte is trailing data and is never written. */
        private fun verifyEnd(member: CacheTransferMember, input: InputStream) {
            when (input.read(buffer, 0, 1)) {
                END_OF_STREAM -> Unit
                1 -> reject(member, CacheTransferRejection.Reason.TrailingData)
                else -> reject(member, CacheTransferRejection.Reason.InvalidReadCount)
            }
        }

        private fun reject(member: CacheTransferMember, reason: CacheTransferRejection.Reason): Nothing =
            throw CacheTransferRejection(member.memberId, reason)

        private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            bytes.forEach {
                val value = it.toInt() and BYTE_MASK
                append(HEX_DIGITS[value shr NIBBLE_BITS])
                append(HEX_DIGITS[value and NIBBLE_MASK])
            }
        }
    }
}
