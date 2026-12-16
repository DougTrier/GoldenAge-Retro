/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import android.content.Context
import android.net.Uri
import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException

/**
 * Decodes one audio file to interleaved stereo 16-bit PCM: MP3, FLAC, AAC/M4A, Ogg Vorbis and Opus through
 * the platform's own MediaExtractor and MediaCodec (as far as the device's codecs allow), and plain PCM WAV
 * read directly, because not every device's extractor can seek a WAV to an exact frame.
 *
 * The source is only ever read. Frames are addressed absolutely, so a chunk decoded twice lands on the same
 * frame indices. Not thread-safe; one decoder belongs to one thread.
 */
interface PcmDecoder : Closeable {
    val mime: String
    /** The decoder's real output rate, which is what the PCM cursor counts in. */
    val sampleRate: Int
    /** Channels in the file; the output is always stereo (mono is doubled, surround keeps front left/right). */
    val sourceChannels: Int
    /** The file's stated length in frames, or -1. For compressed files the true end is only known on reaching it. */
    val durationFrames: Long

    /** Positions the decoder at or before [frame]; decoding resumes from there. */
    fun seekTo(frame: Long)

    /** The absolute frame the next [read] will return, or -1 at the end of the stream. */
    fun position(): Long

    /** The frame just past the last one decoded since the latest seek, or [fallback] when nothing was. */
    fun reachedFrame(fallback: Long): Long

    /** Copies up to [maxFrames] stereo frames into [out] at [offsetFrames]. Returns the count, or -1 at the end. */
    fun read(out: ShortArray, offsetFrames: Int, maxFrames: Int): Int

    /** Discards decoded frames up to [frame]. Returns false when the stream ends first. */
    fun skipTo(frame: Long): Boolean

    companion object {
        /** Opens a document the user picked. Throws [IOException] for an unreadable, unsupported or corrupt file. */
        fun open(context: Context, uri: Uri): PcmDecoder {
            val wav = try {
                context.contentResolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                    val stream = FileInputStream(descriptor.fileDescriptor)
                    WavPcmDecoder.openOrNull(stream.channel, 0L, -1L, descriptor) ?: run { descriptor.close(); null }
                }
            } catch (_: IOException) {
                null  // Not a seekable local document; the platform extractor reports what is wrong with it, if anything.
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            return wav ?: CodecPcmDecoder.open { it.setDataSource(context, uri, null) }
        }

        /** Opens a region of an open file, such as an asset. The descriptor stays the caller's to close. */
        fun open(descriptor: FileDescriptor, offset: Long, length: Long): PcmDecoder =
            WavPcmDecoder.openOrNull(FileInputStream(descriptor).channel, offset, length, null)
                ?: CodecPcmDecoder.open { it.setDataSource(descriptor, offset, length) }

        fun open(path: String): PcmDecoder {
            val stream = try { FileInputStream(path) } catch (error: IOException) { throw IOException("The audio file could not be opened", error) }
            val wav = WavPcmDecoder.openOrNull(stream.channel, 0L, -1L, stream)
            if (wav != null) return wav
            stream.close()
            return CodecPcmDecoder.open { it.setDataSource(path) }
        }
    }
}
