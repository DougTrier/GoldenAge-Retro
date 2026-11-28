/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.media.MediaMuxer
import android.media.MediaMetadataRetriever
import com.goldenageretro.launcher.storage.StorageCare
import java.io.File

/** A finalized, byte-bound output still needs exact-one publication acknowledgment. */
internal data class PreparedCapture(val owner: CaptureMediaOwner, val alreadyPublished: Boolean, val millis: Long)

/** Remux committed encoded packets without re-encoding, changing timestamps or waiting across a VFR gap. */
internal object CaptureRemux {
    private const val RESERVE = 64L * 1024 * 1024

    fun prepare(context: Context, session: File, checkActive: () -> Unit): PreparedCapture {
        val owner = CaptureMediaOwner.read(session)
        val row = owner.inspect(context)
        if (!row.pending) {
            check(CaptureReady.read(session) == CaptureMediaOwner.fingerprint(context, owner.uri, checkActive))
            return PreparedCapture(owner, true, duration(context, owner))
        }
        val journal = File(session, "journal")
        val checkpoint = CaptureJournal.inspect(journal)
        check(checkpoint.target == owner.uri.toString() && checkpoint.firstVideoUs >= 0 && checkpoint.samples > 0)
        val ready = File(session, "ready")
        val finishedMatches = ready.exists() && CaptureReady.read(session) ==
            CaptureMediaOwner.fingerprint(context, owner.uri, checkActive)
        if (!finishedMatches) {
            check(StorageCare.roomFor(context, Math.addExact(checkpoint.bytes, RESERVE))) {
                "recording recovery needs room"
            }
            write(context, owner, journal, checkActive)
            val finished = CaptureMediaOwner.fingerprint(context, owner.uri, checkActive)
            check(finished.bytes > 0)
            finished.save(session)
            check(owner.inspect(context).pending)
        }
        return PreparedCapture(owner, false, duration(context, owner))
    }

    private fun duration(context: Context, owner: CaptureMediaOwner): Long {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, owner.uri)
            return checkNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
                .also { check(it >= 0) }
        } finally { reader.release() }
    }

    private fun write(context: Context, owner: CaptureMediaOwner, journal: File, checkActive: () -> Unit) {
        val checkpoint = CaptureJournal.inspect(journal)
        checkActive()
        check(owner.inspect(context).pending)
        checkNotNull(context.contentResolver.openFileDescriptor(owner.uri, "rwt")).use { descriptor ->
            val muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var finished = false
            try {
                val tracks = checkpoint.formats.map { muxer.addTrack(it) }
                muxer.start()
                CaptureJournal.replay(journal) { track, packet, info ->
                    checkActive()
                    muxer.writeSampleData(tracks[track], packet, info)
                }
                muxer.stop()
                descriptor.fileDescriptor.sync()
                finished = true
            } finally {
                if (finished) muxer.release() else runCatching { muxer.release() }
            }
        }
    }

    /** Retire only after both visibility and finished bytes are independently verified. */
    fun published(context: Context, session: File, prepared: PreparedCapture, checkActive: () -> Unit) {
        check(!prepared.owner.inspect(context).pending)
        check(CaptureReady.read(session) == CaptureMediaOwner.fingerprint(context, prepared.owner.uri, checkActive))
        CaptureRecoveryFiles.retire(context, session)
    }
}
