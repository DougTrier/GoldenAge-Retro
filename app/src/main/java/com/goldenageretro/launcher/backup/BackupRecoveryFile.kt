/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import com.goldenageretro.persistence.KeptAtomicFile

/** ZIP owns its compressor; the caller retains its output descriptor for sync/commit or provider close. */
internal class BorrowedBackupOutput(private val output: OutputStream) : OutputStream() {
    override fun write(value: Int) = output.write(value)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = output.write(bytes, offset, length)
    override fun flush() = output.flush()
    override fun close() = flush()
}

/** Caller owns restore admission; no selected mutation may precede this exact pre-change archive acknowledgment. */
internal object BackupRecoveryFile {
    /** Capture must borrow [OutputStream]; refusal keeps the prior base, cancellation propagates after cleanup. */
    suspend fun write(file: File, capture: suspend (OutputStream) -> Unit): Boolean {
        val target = KeptAtomicFile(file)
        val stream = try { target.startWrite() } catch (_: IOException) { return false }
        var finished = false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val output = DigestOutputStream(stream, digest)
            capture(output)
            coroutineContext.ensureActive()
            output.flush()
            // AtomicFile logs a sync failure; require an actual throwing descriptor sync before its commit.
            stream.fd.sync()
            val expectedSize = stream.channel.position()
            val expectedHash = digest.digest()
            target.finishWrite(stream)
            finished = true
            verifyPublished(target, expectedSize, expectedHash)
            true
        } catch (cancelled: CancellationException) {
            if (!finished) target.failWrite(stream)
            throw cancelled
        } catch (_: Exception) {
            if (!finished) target.failWrite(stream)
            false
        }
    }

    /** Bounded streaming comparison also detects a silently refused rename returning an older archive. */
    private suspend fun verifyPublished(target: AtomicFile, expectedSize: Long, expectedHash: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var total = 0L
        target.openRead().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > expectedSize - total) throw IOException("Recovery archive length changed")
                total += count
                digest.update(buffer, 0, count)
            }
        }
        if (total != expectedSize || !MessageDigest.isEqual(expectedHash, digest.digest()))
            throw IOException("Recovery archive publication was not acknowledged")
    }
}
