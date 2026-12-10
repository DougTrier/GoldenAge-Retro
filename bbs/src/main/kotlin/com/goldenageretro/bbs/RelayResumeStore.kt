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

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Directory-only recovery data. Storage-worker use only; never a live authorization or a public file. */
internal class RelayResumeStore private constructor(
    private val folder: DirectoryFolder, private val journal: File, private val key: String,
    val partial: InboxFolder.Partial, private val file: File, private val expected: ByteArray,
    private val size: Long, private val expires: Long, private val clock: () -> Long,
    private val lockFile: RandomAccessFile, private val lock: FileLock, val offset: Long,
    private val digest: MessageDigest,
) {
    val output = FileOutputStream(file, true)
    private var written = offset
    private var durable = offset
    private var released = false

    fun wrote(bytes: ByteArray, length: Int) {
        check(!released && length in 0..bytes.size && written + length <= size)
        digest.update(bytes, 0, length); written += length
        if (written - durable >= CHECKPOINT) checkpoint()
    }
    private fun checkpoint() {
        check(!released && clock() in (expires - FileInbox.STALE_MS)..expires)
        output.flush(); output.fd.sync()
        val prefix = (digest.clone() as MessageDigest).digest()
        val stage = File(journal.parentFile, journal.name + ".new")
        check(!Files.isSymbolicLink(stage.toPath()))
        FileOutputStream(stage).use { raw ->
            val data = DataOutputStream(raw)
            data.writeInt(MAGIC); data.writeUTF(key); data.writeUTF(partial.name)
            data.writeLong(size); data.write(expected); data.writeLong(written); data.write(prefix); data.writeLong(expires)
            data.flush(); raw.fd.sync()
        }
        Files.move(stage.toPath(), journal.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        try {
            journal.parentFile?.toPath()?.let { parent ->
                java.nio.channels.FileChannel.open(parent, java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            }
        } catch (_: java.io.IOException) {
            // Best-effort directory sync on filesystems that disallow directory channels.
        } catch (_: UnsupportedOperationException) {
            // Best-effort directory sync on virtual filesystems.
        }
        durable = written
    }
    /** The closed checkpoint may survive; it cannot be written again until a new approved owner revalidates it. */
    fun pause(): Boolean = try {
        if (released) false else { checkpoint(); output.close(); release(); true }
    } catch (_: Exception) { false }
    fun discard() { journal.delete(); File(journal.parentFile, journal.name + ".new").delete(); release() }
    fun published() { discard() }
    private fun release() {
        if (released) return
        released = true
        try { lock.release() } finally { lockFile.close() }
    }

    companion object {
        private const val MAGIC = 0x42525331
        private const val BUFFER = 64 * 1024
        private const val CHECKPOINT = 1024 * 1024L
        private const val PREFIX = ".bbs-resume-"
        private const val MAX_RECORDS = 8
        private const val MAX_RETAINED = 8L * 1024 * 1024 * 1024
        private data class Record(val key: String, val partial: String, val size: Long, val sha: ByteArray,
            val offset: Long, val prefix: ByteArray, val expires: Long)
        private fun read(file: File): Record {
            check(file.length() in 1..1024 && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            return DataInputStream(file.inputStream()).use { input ->
                check(input.readInt() == MAGIC)
                fun ascii(length: Int): String {
                    check(input.readUnsignedShort() == length)
                    val bytes = ByteArray(length).also(input::readFully)
                    check(bytes.all { it.toInt() in 0..127 })
                    return String(bytes, Charsets.US_ASCII)
                }
                val key = ascii(64); val partial = ascii(FileInbox.PART_PREFIX.length + 16); val size = input.readLong()
                val sha = ByteArray(32).also(input::readFully); val offset = input.readLong()
                val prefix = ByteArray(32).also(input::readFully); val expires = input.readLong()
                check(file.name == PREFIX + key && key.matches(Regex("[0-9a-f]{64}")) && FileInbox.isPartial(partial) && size in 0..MAX_RETAINED &&
                    offset in 0..size && expires in FileInbox.STALE_MS..(Long.MAX_VALUE - FileInbox.STALE_MS) && input.read() == -1)
                Record(key, partial, size, sha, offset, prefix, expires)
            }
        }
        fun open(folder: DirectoryFolder, scope: String, name: String, size: Long, sha: ByteArray,
            clock: () -> Long): RelayResumeStore? {
            check(sha.size == 32 && size in 0..MAX_RETAINED)
            val root = folder.resumeRoot() ?: return null
            val key = SessionProtocol.hex(MessageDigest.getInstance("SHA-256").digest(
                (root.path + "\u0000" + scope + "\u0000" + name + "\u0000" + size + "\u0000" + SessionProtocol.hex(sha)).toByteArray()))
            val journal = File(root, "$PREFIX$key")
            val lf = File(root, ".bbs-resume.lock")
            if (Files.isSymbolicLink(lf.toPath()) || Files.isSymbolicLink(journal.toPath())) return null
            val lockFile = RandomAccessFile(lf, "rw")
            val lock = try { lockFile.channel.tryLock(1 + key.take(12).toLong(16), 1, false) } catch (_: Exception) { null }
            if (lock == null) { lockFile.close(); return null }
            var adopted = false
            var opened: RelayResumeStore? = null
            var created: File? = null
            var admission: FileLock? = null
            try {
                val now = clock()
                check(now in 0..(Long.MAX_VALUE - FileInbox.STALE_MS))
                var record = if (journal.exists()) read(journal) else null
                if (record != null) {
                    check(record.key == key && record.size == size && MessageDigest.isEqual(record.sha, sha))
                    check(now >= record.expires - FileInbox.STALE_MS)
                    if (now > record.expires) {
                        val expired = File(root, record.partial)
                        check(expired.canonicalFile.parentFile == root && !Files.isSymbolicLink(expired.toPath()))
                        Files.deleteIfExists(expired.toPath()); check(journal.delete()); record = null
                    }
                }
                // A record whose partial is gone (published, then stopped before the record was removed) is spent:
                // removed, and the file received afresh rather than refused for good (the inventory sweep after
                // Codex's seventeenth re-audit).
                val spent = record?.let { File(root, it.partial) }
                if (spent != null && !Files.exists(spent.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    check(journal.delete()); record = null
                }
                if (record == null) {
                    admission = try { lockFile.channel.tryLock(0, 1, false) } catch (_: Exception) { null }
                    if (admission == null) return null
                    val journals = root.listFiles { f -> f.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) } ?: return null
                    check(journals.size <= MAX_RECORDS)
                    for (old in journals) {
                        val expired = read(old)
                        if (now <= expired.expires) continue
                        val held = try { lockFile.channel.tryLock(1 + expired.key.take(12).toLong(16), 1, false) } catch (_: Exception) { null }
                        if (held != null) held.use {
                            val part = File(root, expired.partial)
                            check(part.canonicalFile.parentFile == root && !Files.isSymbolicLink(part.toPath()))
                            Files.deleteIfExists(part.toPath()); check(old.delete())
                        }
                    }
                    val current = journals.filter { it.exists() }
                    check(current.size < MAX_RECORDS)
                    val reserved = current.sumOf { read(it).size }; check(reserved <= MAX_RETAINED - size)
                }
                val nonce = record?.partial ?: (FileInbox.PART_PREFIX + java.security.SecureRandom().let { random ->
                    SessionProtocol.hex(ByteArray(8).also(random::nextBytes)) })
                val file = File(root, nonce)
                check(file.canonicalFile.parentFile == root && !Files.isSymbolicLink(file.toPath()))
                val offset = record?.offset ?: 0L
                val digest = MessageDigest.getInstance("SHA-256")
                if (record == null) { check(file.createNewFile()); created = file } else {
                    check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() >= offset)
                    var remaining = offset
                    file.inputStream().use { input ->
                        val buffer = ByteArray(BUFFER)
                        while (remaining > 0) {
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            check(n > 0); digest.update(buffer, 0, n); remaining -= n
                        }
                    }
                    check(MessageDigest.isEqual((digest.clone() as MessageDigest).digest(), record.prefix))
                    RandomAccessFile(file, "rw").use { it.setLength(offset); it.fd.sync() }
                }
                val free = folder.freeBytes(); check(free < 0 || free >= size - offset + FileInbox.SPACE_MARGIN)
                val partial = folder.resumePartial(nonce) ?: return null
                val store = RelayResumeStore(folder, journal, key, partial, file, sha.copyOf(), size,
                    record?.expires ?: (now + FileInbox.STALE_MS), clock, lockFile, lock, offset, digest)
                opened = store
                store.checkpoint(); adopted = true; return store
            } finally {
                admission?.release()
                if (!adopted) {
                    if (opened != null) {
                        try { opened.output.close() } catch (_: Exception) { }
                        opened.discard()
                    }
                    else { lock.release(); lockFile.close() }
                    created?.delete()
                }
            }
        }
    }
}
