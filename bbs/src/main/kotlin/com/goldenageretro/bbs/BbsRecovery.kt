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

package com.goldenageretro.bbs

import java.io.File
import java.io.FileInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.DirectoryIteratorException
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

/**
 * Pending unreadable state copies and their independent acknowledgment (INV-369; baseline105).
 * Preserved originals are the occurrence evidence. Only a bounded, checksummed watermark is written;
 * loading or acknowledging never writes a recovered BBS state or removes the damaged copies.
 */
internal class BbsRecovery(
    private val dir: File,
    private val write: (String, ByteArray) -> Unit,
    private val syncFolder: (File) -> Unit,
) {
    data class Pending(val through: Long, val count: Int, val audio: Int = 0, val boards: Int = 0) {
        val any: Boolean get() = count > 0 || audio > 0 || boards > 0
    }
    private data class Record(val sequence: Long, val through: Long)
    private data class Scan(val newest: Long, val pending: Pending, val newestEvidence: Long)

    fun pending(): Pending {
        val receipt = record()
        // A prior process may have renamed this receipt before its directory flush failed.
        val pending = scan(receipt.through).pending
        if (receipt.sequence > 0 || pending.any) syncFolder(dir)
        return pending
    }

    /** New damage cannot acquire an old occurrence, even after clock rollback or acknowledgment. */
    fun nextStamp(): Long {
        val newest = maxOf(System.currentTimeMillis(), record().through, scan(0).newestEvidence)
        if (newest == Long.MAX_VALUE) throw IOException("BBS recovery occurrence exhausted")
        return newest + 1
    }

    @Synchronized fun acknowledge(shown: Pending): Boolean {
        val before = record()
        val current = scan(before.through)
        return when {
            current.newest > shown.through || !shown.any -> false
            // A prior attempt may have renamed its record before the folder flush failed. Retry that flush.
            before.through >= shown.through -> { syncFolder(dir); true }
            current.pending != shown -> false
            else -> { writeAcknowledgment(before, shown.through); true }
        }
    }

    private fun writeAcknowledgment(before: Record, through: Long) {
        if (before.sequence == Long.MAX_VALUE) throw IOException("BBS recovery sequence exhausted")
        val next = Record(before.sequence + 1, through)
        val target = File(dir, SLOTS[(next.sequence % 2).toInt()])
        if (target.isFile && read(target) == null) {
            val aside = File(dir, "unreadable-ack-${UUID.randomUUID()}-${target.name}")
            Files.move(target.toPath(), aside.toPath())
            syncFolder(dir)
        }
        write(target.name, encode(next))
    }

    /** Enumeration retains no list and never reads preserved payloads or follows their links. */
    private fun scan(acknowledged: Long): Scan {
        var newest = 0L
        var through = 0L
        var count = 0
        var audio = 0
        var boards = 0
        var newestEvidence = 0L
        try {
            Files.newDirectoryStream(dir.toPath()).use { entries ->
                for (entry in entries) {
                    val payload = BbsPayloadRecovery.entry(entry)
                    val preserved = preservedStamp(entry)
                    newestEvidence = maxOf(newestEvidence, preserved ?: payload?.stamp ?: 0)
                    val stamp = preserved ?: payload?.takeIf { it.damaged }?.stamp ?: continue
                    newest = maxOf(newest, stamp)
                    val pending = stamp > acknowledged
                    audio = nextCount(audio, pending && payload?.kind == "a")
                    boards = nextCount(boards, pending && payload?.kind == "b")
                    count = nextCount(count, pending && payload == null)
                    through = maxOf(through, if (pending) stamp else 0)
                }
            }
        } catch (e: DirectoryIteratorException) { throw e.cause ?: IOException("BBS recovery enumeration failed", e) }
        return Scan(newest, Pending(through, count, audio, boards), newestEvidence)
    }

    private fun preservedStamp(entry: Path): Long? {
        val stamp = ASIDE.matchEntire(entry.fileName.toString())?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val regular = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile
        return if (regular) stamp else null
    }

    private fun nextCount(count: Int, included: Boolean): Int {
        if (!included) return count
        if (count == Int.MAX_VALUE) throw IOException("BBS recovery count exhausted")
        return count + 1
    }

    private fun record(): Record = SLOTS.mapNotNull { read(File(dir, it)) }
        .maxByOrNull { it.sequence } ?: Record(0, -1)

    /** Fixed input allocation and an EOF check reject oversized or trailing input before any decoding. */
    private fun read(file: File): Record? {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) return null
        val bytes = try {
            DataInputStream(FileInputStream(file)).use { input ->
                val fixed = ByteArray(SIZE)
                input.readFully(fixed)
                if (input.read() == -1) fixed else null
            }
        } catch (_: IOException) { null }
        return bytes?.let(::decode)
    }

    private fun decode(bytes: ByteArray): Record? {
        val fields = ByteBuffer.wrap(bytes)
        if (fields.long != MAGIC || fields.int != VERSION) return null
        val sequence = fields.long
        val through = fields.long
        val checksum = bytes.copyOfRange(BODY, SIZE)
        return if (sequence >= 1 && through >= 0 && MessageDigest.isEqual(hash(bytes.copyOfRange(0, BODY)), checksum)) {
            Record(sequence, through)
        } else null
    }

    private fun encode(record: Record): ByteArray {
        val body = ByteBuffer.allocate(BODY).putLong(MAGIC).putInt(VERSION)
            .putLong(record.sequence).putLong(record.through).array()
        return body + hash(body)
    }

    private fun hash(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private companion object {
        const val MAGIC = 0x474142425341434bL // GABBSACK
        const val VERSION = 1
        const val BODY = 28
        const val SIZE = 60
        val SLOTS = listOf("recovery-a", "recovery-b")
        val ASIDE = Regex("unreadable-([0-9]{1,19})-state-[ab]")
    }
}
