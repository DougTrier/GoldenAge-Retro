/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import com.goldenageretro.persistence.KeptAtomicFile

/** A verified durable prefix, not permission to overwrite or publish the target URI (CAP-05). */
internal data class CaptureCheckpoint(
    val target: String,
    val formats: List<MediaFormat>,
    val bytes: Long,
    val samples: Long,
    val firstVideoUs: Long,
    val lastVideoUs: Long,
)

/**
 * Encoded media survives a lost muxer through a data-before-receipt commit. The caller owns the exclusive
 * no-backup directory and serializes writer/recovery use. Encoded media and targets are never deleted here.
 */
internal class CaptureJournal(
    private val directory: File,
    private val target: String,
    formats: List<MediaFormat>,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : Closeable {
    private val formats = CaptureJournalFormat.snapshot(formats)
    private val data: FileOutputStream
    private val output: DataOutputStream
    private val chunk = ByteArray(COPY_BYTES)
    private val lastTime = LongArray(formats.size) { -1 }
    private var bytes = 0L
    private var samples = 0L
    private var firstVideoUs = -1L
    private var lastVideoUs = -1L
    private var committedBytes = 0L
    private var committedAt = now()
    private var failed = false
    private var closed = false
    private var emptySealRevoked = false

    init {
        require(target.length in 1..MAX_TARGET && formats.size in 1..2)
        require(formats[0].getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC)
        require(formats.size == 1 || formats[1].getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
        check(directory.mkdir()) { "capture journal already exists or cannot be created" }
        data = FileOutputStream(File(directory, DATA))
        output = DataOutputStream(data)
        var initialized = false
        try {
            commit()
            syncDirectory(checkNotNull(directory.parentFile))
            initialized = true
        } finally {
            if (!initialized) {
                failed = true
                output.close()
            }
        }
    }

    /** One complete codec sample; the codec retains ownership of its buffer. No all-frame queue. */
    fun append(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        check(!failed && !closed)
        validateSample(track, buffer, info)
        val flags = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
        val header = ByteBuffer.allocate(RECORD_FIELDS).putInt(track).putInt(info.size)
            .putLong(info.presentationTimeUs).putInt(flags).array()
        val payload = buffer.duplicate().apply { position(info.offset); limit(info.offset + info.size) }
        val crc = CRC32().apply { update(header); update(payload.duplicate()) }.value.toInt()
        var appended = false
        try {
            if (!emptySealRevoked) {
                CaptureEmpty.beforeSample(checkNotNull(directory.parentFile), target)
                emptySealRevoked = true
            }
            output.write(header)
            output.writeInt(crc)
            while (payload.hasRemaining()) {
                val size = minOf(payload.remaining(), chunk.size)
                payload.get(chunk, 0, size)
                output.write(chunk, 0, size)
            }
            recordedSample(track, info)
            appended = true
        } finally {
            if (!appended) failed = true
        }
    }

    private fun validateSample(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        require(track in formats.indices && info.size in 1..MAX_SAMPLE)
        require(info.offset >= 0 && info.offset.toLong() + info.size <= buffer.limit())
        require(info.presentationTimeUs >= 0 && info.presentationTimeUs >= lastTime[track])
        val flags = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
        if (track == 0 && firstVideoUs < 0) require(flags != 0) { "first video sample must be a key frame" }
    }

    private fun recordedSample(track: Int, info: MediaCodec.BufferInfo) {
        bytes += RECORD_BYTES + info.size.toLong()
        samples++
        lastTime[track] = info.presentationTimeUs
        val firstVideo = track == 0 && firstVideoUs < 0
        if (track == 0) {
            if (firstVideo) firstVideoUs = info.presentationTimeUs
            lastVideoUs = info.presentationTimeUs
        }
        if (firstVideo || bytes - committedBytes >= COMMIT_BYTES || now() - committedAt >= COMMIT_MS) commit()
    }

    /** A failed sync never advances this writer's durable receipt. */
    fun commit() {
        check(!failed && !closed)
        var committed = false
        try {
            output.flush()
            data.fd.sync()
            val checkpoint = CaptureCheckpoint(target, formats, bytes, samples, firstVideoUs, lastVideoUs)
            writeCheckpoint(directory, checkpoint)
            committedBytes = bytes
            committedAt = now()
            committed = true
        } finally {
            if (!committed) failed = true
        }
    }

    /** Closing is deliberately not a commit: interruption tests and failures must not fabricate durability. */
    override fun close() {
        if (!closed) {
            closed = true
            output.close()
        }
    }

    companion object {
        private const val MAGIC = 0x47434a31
        private const val DATA = "samples"
        private const val RECEIPT = "committed"
        private const val MAX_RECEIPT = 128 * 1024
        private const val MAX_TARGET = 2048
        internal const val MAX_SAMPLE = 8 * 1024 * 1024
        private const val COPY_BYTES = 64 * 1024
        private const val RECORD_FIELDS = 20
        private const val RECORD_BYTES = RECORD_FIELDS + Int.SIZE_BYTES
        private const val COMMIT_BYTES = 4 * 1024 * 1024
        private const val COMMIT_MS = 2000L

        private fun syncDirectory(directory: File) {
            val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
            try {
                check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
                Os.fsync(fd)
            } finally { Os.close(fd) }
        }

        private fun writeCheckpoint(directory: File, checkpoint: CaptureCheckpoint) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(MAGIC)
                output.writeUTF(checkpoint.target)
                output.writeInt(checkpoint.formats.size)
                checkpoint.formats.forEach { CaptureJournalFormat.write(output, it) }
                output.writeLong(checkpoint.bytes)
                output.writeLong(checkpoint.samples)
                output.writeLong(checkpoint.firstVideoUs)
                output.writeLong(checkpoint.lastVideoUs)
            }
            val payload = bytes.toByteArray()
            require(payload.size <= MAX_RECEIPT - Int.SIZE_BYTES)
            val file = KeptAtomicFile(File(directory, RECEIPT))
            val stream = file.startWrite()
            var committed = false
            try {
                stream.write(payload)
                DataOutputStream(stream).writeInt(CRC32().apply { update(payload) }.value.toInt())
                stream.fd.sync()
                file.finishWrite(stream)
                syncDirectory(directory)
                val expected = ByteArrayOutputStream().also { bytes ->
                    bytes.write(payload)
                    DataOutputStream(bytes).writeInt(CRC32().apply { update(payload) }.value.toInt())
                }.toByteArray()
                check(readReceipt(directory).contentEquals(expected)) { "capture receipt acknowledgment" }
                committed = true
            } finally {
                if (!committed) file.failWrite(stream)
            }
        }

        private fun readReceipt(directory: File): ByteArray =
            KeptAtomicFile(File(directory, RECEIPT)).openRead().use { input ->
                val collected = ByteArrayOutputStream()
                val chunk = ByteArray(COPY_BYTES)
                while (true) {
                    val size = input.read(chunk)
                    if (size < 0) break
                    require(collected.size() + size <= MAX_RECEIPT)
                    collected.write(chunk, 0, size)
                }
                collected.toByteArray()
            }

        /** Checked metadata reads are bounded before allocation; an incomplete suffix is not inspected or published. */
        fun inspect(directory: File): CaptureCheckpoint {
            val bytes = readReceipt(directory)
            require(bytes.size >= Int.SIZE_BYTES)
            val length = bytes.size - Int.SIZE_BYTES
            require(CRC32().apply { update(bytes, 0, length) }.value.toInt() ==
                ByteBuffer.wrap(bytes, length, Int.SIZE_BYTES).int) { "capture receipt checksum" }
            return DataInputStream(ByteArrayInputStream(bytes, 0, length)).use { input ->
                require(input.readInt() == MAGIC)
                val target = input.readUTF().also { require(it.length in 1..MAX_TARGET) }
                val count = input.readInt().also { require(it in 1..2) }
                val formats = List(count) { CaptureJournalFormat.read(input) }
                require(formats[0].getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC)
                require(count == 1 || formats[1].getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
                val checkpoint = CaptureCheckpoint(target, formats, input.readLong(), input.readLong(),
                    input.readLong(), input.readLong())
                require(input.read() == -1)
                require(checkpoint.bytes >= 0 && checkpoint.samples in 0..checkpoint.bytes / RECORD_BYTES)
                val data = File(directory, DATA)
                require(OsConstants.S_ISREG(Os.lstat(data.path).st_mode))
                require(checkpoint.bytes <= data.length())
                require((checkpoint.firstVideoUs == -1L && checkpoint.lastVideoUs == -1L) ||
                    (checkpoint.firstVideoUs >= 0 && checkpoint.lastVideoUs >= checkpoint.firstVideoUs))
                checkpoint
            }
        }

        private data class Packet(val track: Int, val size: Int, val pts: Long, val flags: Int)

        private fun readPacket(
            input: DataInputStream,
            remaining: Long,
            lastTime: LongArray,
            packet: ByteArray,
        ): Packet {
            require(remaining >= RECORD_BYTES)
            val header = ByteArray(RECORD_FIELDS)
            input.readFully(header)
            val fields = ByteBuffer.wrap(header)
            val result = Packet(fields.int, fields.int, fields.long, fields.int)
            val crc = input.readInt()
            require(result.track in lastTime.indices && result.size in 1..MAX_SAMPLE)
            require(result.size.toLong() <= remaining - RECORD_BYTES)
            require(result.pts >= 0 && result.pts >= lastTime[result.track])
            require(result.flags in 0..MediaCodec.BUFFER_FLAG_KEY_FRAME)
            input.readFully(packet, 0, result.size)
            require(CRC32().apply { update(header); update(packet, 0, result.size) }.value.toInt() == crc) {
                "capture packet checksum"
            }
            return result
        }

        /** Replays only the committed prefix; consumers synchronously use each verified, borrowed packet buffer. */
        fun replay(directory: File, consumer: (Int, ByteBuffer, MediaCodec.BufferInfo) -> Unit): CaptureCheckpoint {
            val checkpoint = inspect(directory)
            val lastTime = LongArray(checkpoint.formats.size) { -1 }
            val packet = ByteArray(MAX_SAMPLE)
            var consumed = 0L
            var samples = 0L
            var firstVideo = -1L
            var lastVideo = -1L
            DataInputStream(FileInputStream(File(directory, DATA))).use { input ->
                while (consumed < checkpoint.bytes) {
                    val entry = readPacket(input, checkpoint.bytes - consumed, lastTime, packet)
                    if (entry.track == 0 && firstVideo < 0) require(entry.flags == MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    consumer(entry.track, ByteBuffer.wrap(packet, 0, entry.size), MediaCodec.BufferInfo().apply {
                        set(0, entry.size, entry.pts, entry.flags)
                    })
                    consumed += RECORD_BYTES + entry.size.toLong()
                    samples++
                    lastTime[entry.track] = entry.pts
                    if (entry.track == 0) {
                        if (firstVideo < 0) firstVideo = entry.pts
                        lastVideo = entry.pts
                    }
                }
            }
            require(samples == checkpoint.samples && firstVideo == checkpoint.firstVideoUs &&
                lastVideo == checkpoint.lastVideoUs)
            return checkpoint
        }
    }
}
