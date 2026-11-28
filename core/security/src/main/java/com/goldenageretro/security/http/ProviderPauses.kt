/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The hosts that asked Goldenage to slow down, kept across restarts (baseline 519; INV-28, INV-434). After a 429, 430 or
 * 503 from a host nothing more is sent to it until the wait it asked for has passed: its Retry-After, [DEFAULT_SECONDS]
 * when it gave none, never more than [RetryAfter.MAX_SECONDS] ahead. A later throttle can only lengthen a pause; no
 * answer, from that host or another, shortens it.
 *
 * Each host's pause is one small file in [directory], named by the SHA-256 of the host and written to a temporary file,
 * synced and renamed into place, so a power cut leaves the previous record whole. A record that cannot be written still
 * holds in memory for this process; one that cannot be read is a [DEFAULT_SECONDS] pause from when it was written, so a
 * damaged file delays a host briefly and never blocks it for good. Use [shared] so every client in the process sees the
 * same pauses.
 */
class ProviderPauses(private val directory: File, private val wallClock: () -> Long = System::currentTimeMillis) {
    private val held = HashMap<String, Long>()

    /** The wall-clock time [host] may be asked again, or null when it may be asked now. */
    @Synchronized
    fun pausedUntil(host: String): Long? {
        val now = wallClock()
        val until = maxOf(held[host] ?: 0L, stored(host) ?: 0L)
        // Only a clock moved backwards puts a record further ahead than the ceiling; it is read as the ceiling.
        return minOf(until, now + MAX_MILLIS).takeIf { it > now }
    }

    /** [host] answered with a throttle and [advice] (null: none it could give); returns when it may be asked again. */
    @Synchronized
    fun record(host: String, advice: RetryAfter?): Long {
        val asked = wallClock() + (advice?.seconds ?: DEFAULT_SECONDS) * MILLIS
        val until = maxOf(asked, pausedUntil(host) ?: 0L)
        held[host] = until
        write(host, until)
        return until
    }

    private fun file(host: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(host.toByteArray(Charsets.UTF_8))
        val name = StringBuilder(PREFIX)
        for (byte in digest) {
            val value = byte.toInt() and BYTE_MASK
            name.append(HEX[value ushr NIBBLE]).append(HEX[value and NIBBLE_MASK])
        }
        return File(directory, name.toString())
    }

    private fun stored(host: String): Long? {
        val record = file(host)
        if (!record.isFile) return null
        val text = try {
            if (record.length() > MAX_RECORD_BYTES) null else record.readText(Charsets.UTF_8).trim()
        } catch (_: IOException) {
            null
        }
        return text?.toLongOrNull() ?: (record.lastModified() + DEFAULT_SECONDS * MILLIS)
    }

    private fun write(host: String, until: Long): Boolean = try {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("no pause directory")
        val target = file(host)
        val temporary = File(directory, target.name + ".tmp")
        FileOutputStream(temporary).use { out ->
            out.write(until.toString().toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** The pause rules and the process-wide instances. */
    companion object {
        /** The pause after a throttle that gave no readable Retry-After (GitHub's documented minimum; baseline 519). */
        const val DEFAULT_SECONDS = 60L
        private const val MILLIS = 1_000L
        private const val MAX_MILLIS = RetryAfter.MAX_SECONDS * MILLIS
        private const val MAX_RECORD_BYTES = 32L
        private const val PREFIX = "pause-"
        private const val HEX = "0123456789abcdef"
        private const val BYTE_MASK = 0xff
        private const val NIBBLE = 4
        private const val NIBBLE_MASK = 0x0f
        private val instances = HashMap<String, ProviderPauses>()

        /** The one instance for [directory] in this process. */
        fun shared(directory: File): ProviderPauses = synchronized(instances) {
            instances.getOrPut(directory.absolutePath) { ProviderPauses(directory) }
        }
    }
}
