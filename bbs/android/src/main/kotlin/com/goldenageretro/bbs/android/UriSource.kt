/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import com.goldenageretro.bbs.FileAreas
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * A shared file read where it is, through Android's content resolver: the SYSOP's own file, never copied (baseline 88;
 * INV-304). Its size is measured at most once a second, because the host checks every shared file is still there on each
 * pass. Anything that goes wrong (the file gone, the permission lost, the card out) reads as unavailable, never as a
 * crash.
 */
class UriSource(private val resolver: ContentResolver, private val uri: Uri) : FileAreas.Source {
    @Volatile private var measured = -1L
    @Volatile private var measuredAt = Long.MIN_VALUE / 2

    override val size: Long get() {
        val now = SystemClock.elapsedRealtime()
        if (now - measuredAt >= SIZE_TTL_MS) { measured = measure(); measuredAt = now }
        return measured
    }

    /** Picked relay uploads recheck provider metadata off the actor; the shared-file TTL remains unchanged. */
    fun freshSize(): Long = measure()

    private fun measure(): Long = try {
        resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
            afd.length.takeIf { it >= 0 } ?: afd.parcelFileDescriptor.statSize
        } ?: -1
    } catch (_: Exception) {
        -1
    }

    override fun read(offset: Long, into: ByteArray, length: Int): Int = try {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch -> ch.read(ByteBuffer.wrap(into, 0, length), offset).let { if (it <= 0) -1 else it } }
        } ?: -1
    } catch (_: Exception) {
        -1
    }

    private companion object {
        const val SIZE_TTL_MS = 1_000L
    }
}
