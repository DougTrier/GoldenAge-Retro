/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** A game file's fingerprints as ScreenScraper matches them: CRC32 (upper-case hex), MD5 and SHA-1 (lower-case hex), size. */
internal data class Fingerprint(val size: Long, val crc32: String, val md5: String, val sha1: String,
    val innerName: String? = null, val producer: FingerprintProducer = RomFingerprint.PRODUCER)

/**
 * Hash-first matching (IMP-09.11; Doug, 2026-09-28): a game is looked up by its file's fingerprints, the file name only as
 * the fallback, because names differ between collections and a checksum does not (Skyscraper #57: exact names failed where
 * checksums did not align). One pass computes all three digests; a zip gives its ROM's fingerprints, streamed through the
 * digests without a temporary file and never past what the entry says it holds or [maxInner] (zip bombs). Arcade sets are
 * matched by set name, never by checksum. [progress] hears the bytes read; [cancelled] stops at once with nothing kept.
 * The user's file is only read (INV-195).
 */
internal object RomFingerprint {
    const val MAX_INNER = 2L * 1024 * 1024 * 1024
    // Bump algorithm for digest/encoding changes, parser for byte-selection or archive semantics.
    val PRODUCER = FingerprintProducer("crc32-md5-sha1", 1, "raw-or-largest-zip-rom", 2)
    private val NOT_ROMS = setOf("txt", "nfo", "diz", "jpg", "jpeg", "png", "pdf", "xml", "dat", "url", "htm", "html")

    /** The filename input that can change raw-versus-archive parsing; ordinary renames do not invalidate hashes. */
    fun zipHint(name: String): Boolean = name.lowercase().endsWith(".zip")

    /** Platforms whose files are arcade sets: matched by the set's name (the file name), never by a checksum. */
    fun byNameOnly(platformId: String): Boolean = platformId in setOf("arcade", "mame", "fbneo", "neogeo", "cps1", "cps2", "cps3", "naomi", "atomiswave")

    /**
     * The fingerprints of [input] (the file [name], [size] bytes), or null if it was cancelled or is not something to
     * fingerprint (a zip with no ROM in it, or one that inflates past its limits).
     */
    fun of(input: InputStream, name: String, size: Long, progress: (Long) -> Unit, cancelled: () -> Boolean,
           maxInner: Long = MAX_INNER): Fingerprint? {
        val buffered = input.buffered(BUFFER)
        buffered.mark(4)
        val magic = ByteArray(4).also { var n = 0; while (n < 4) { val r = buffered.read(it, n, 4 - n); if (r < 0) break; n += r } }
        buffered.reset()
        val zip = zipHint(name) && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() &&
            magic[2].toInt() == 3 && magic[3].toInt() == 4
        return if (zip) inner(buffered, progress, cancelled, maxInner) else digest(buffered, size, null, progress, cancelled, Long.MAX_VALUE)
    }

    /** No-Intro also lists the payload without its 16-byte iNES header. Raw fingerprints and their cache stay separate. */
    fun nesPayload(input: InputStream, size: Long, cancelled: () -> Boolean = { false }): Fingerprint? {
        if (cancelled()) return null
        val source = DataInputStream(input)
        val header = ByteArray(16)
        try { source.readFully(header) } catch (_: EOFException) { return null }
        if (!header.copyOfRange(0, 4).contentEquals(byteArrayOf(0x4E, 0x45, 0x53, 0x1A))) return null
        if (header[6].toInt() and 0x04 != 0) return null // A trainer is additional content.
        val highSize = when (header[7].toInt() and 0x0C) {
            0x00 -> 0
            0x08 -> {
                if (header[14].toInt() and 0x03 != 0) return null // Extra NES 2.0 ROMs.
                header[9].toInt() and 0xFF
            }
            else -> return null
        }
        val highPrg = highSize and 0x0F
        val highChr = highSize shr 4
        if (highPrg == 0x0F || highChr == 0x0F) return null // Only ordinary bank-count encoding.
        val prgBanks = (highPrg shl 8) or (header[4].toInt() and 0xFF)
        val chrBanks = (highChr shl 8) or (header[5].toInt() and 0xFF)
        val payload = prgBanks * 16_384L + chrBanks * 8_192L
        if (prgBanks == 0 || payload + header.size != size) return null
        return digest(source, payload, null, {}, cancelled, payload)
    }

    /** The zip's ROM: its largest entry that is not a text, picture or checksum file. */
    private fun inner(input: InputStream, progress: (Long) -> Unit, cancelled: () -> Boolean, maxInner: Long): Fingerprint? {
        // Two passes over one stream are not possible, so each candidate is digested as it comes and the largest kept.
        var best: Fingerprint? = null
        var read = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                if (cancelled()) return null
                val entry = zip.nextEntry ?: break
                val declared = if (entry.size >= 0) entry.size else maxInner
                if (entry.isDirectory || entry.name.substringAfterLast('.', "").lowercase() in NOT_ROMS) {
                    if (!discard(zip, cancelled, minOf(declared, maxInner))) return null
                    continue
                }
                val found = digest(zip, -1, entry.name.substringAfterLast('/'), { n -> progress(read + n) }, cancelled, minOf(declared, maxInner))
                    ?: return null
                read += found.size
                if (best == null || found.size > best.size) best = found
            }
        }
        return best
    }

    /**
     * Drain ignored entries with size/cancellation checks instead of an implicit getNextEntry drain.
     */
    private fun discard(input: InputStream, cancelled: () -> Boolean, limit: Long): Boolean {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            if (cancelled()) return false
            val n = input.read(buffer)
            if (n < 0) return true
            total += n
            if (total > limit) return false
        }
    }

    /** One pass through all three digests; null when cancelled or longer than [limit] (a lying or exploding zip entry). */
    private fun digest(input: InputStream, size: Long, innerName: String?, progress: (Long) -> Unit, cancelled: () -> Boolean,
                       limit: Long): Fingerprint? {
        val crc = CRC32()
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(BUFFER)
        var total = 0L
        var reported = 0L
        while (true) {
            if (cancelled()) return null
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) return null
            crc.update(buffer, 0, n); md5.update(buffer, 0, n); sha1.update(buffer, 0, n)
            if (total - reported >= REPORT_EVERY) { reported = total; progress(total) }
        }
        if (size >= 0 && total != size) return null // the file changed while it was read
        progress(total)
        return Fingerprint(total, "%08X".format(crc.value), hex(md5.digest()), hex(sha1.digest()), innerName, PRODUCER)
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private const val BUFFER = 256 * 1024
    private const val REPORT_EVERY = 4L * 1024 * 1024
}

/**
 * Fingerprints already computed, so an unchanged file is never read again (Skraper's large-file hash cache): keyed by the
 * file's identity with its size and last-modified time, in Goldenage's own storage. An append-only log — one line per
 * fingerprint, the last line for a key wins — so a batch of a thousand games writes a thousand short lines, not the whole
 * cache each time; compacted when it grows past twice what it holds, at most [MAX] files (the oldest go first). It is only a
 * cache: a damaged line is skipped and a lost cache means files are read again, never a wrong match. Producer versions
 * must match (INV-373); pre-versioned rows are misses. No ROM, user artwork or durable preference is written here.
 */
internal class FingerprintCache(private val file: File, private val producer: FingerprintProducer = RomFingerprint.PRODUCER) {
    private val entries = LinkedHashMap<String, Fingerprint>()
    private var lines = 0L

    init { read() }

    fun get(key: String): Fingerprint? = synchronized(entries) { entries[key] }

    fun put(key: String, value: Fingerprint) = synchronized(entries) {
        require(value.producer == producer) { "Fingerprint producer does not match this cache" }
        require(valid(value)) { "Invalid fingerprint payload" }
        entries.remove(key)
        entries[key] = value
        while (entries.size > MAX) entries.remove(entries.keys.first())
        file.appendText(line(key, value) + "\n")
        if (++lines > 2 * entries.size + 100) compact()
    }

    private fun line(key: String, v: Fingerprint) = producer.stamp(JSONObject().put("key", key)
        .put("size", v.size).put("crc32", v.crc32).put("md5", v.md5).put("sha1", v.sha1)
        .put("inner", v.innerName ?: JSONObject.NULL)).toString()

    private fun read() {
        if (!file.isFile) return
        file.forEachLine { text ->
            lines++ // Physical rows, including obsolete provenance, still count toward compaction.
            try {
                val o = JSONObject(text)
                val key = o.opt("key") as? String ?: return@forEachLine
                val value = decoded(o) ?: return@forEachLine
                entries.remove(key)
                entries[key] = value
                while (entries.size > MAX) entries.remove(entries.keys.first())
            } catch (_: org.json.JSONException) {
                // A torn last line after a crash: skipped.
            }
        }
    }

    private fun decoded(row: JSONObject): Fingerprint? {
        if (!producer.accepts(row) || !row.has("inner")) return null
        val rawSize = row.opt("size")
        if (rawSize !is Int && rawSize !is Long) return null
        val size = (rawSize as Number).toLong()
        val crc = row.opt("crc32") as? String ?: return null
        val md5 = row.opt("md5") as? String ?: return null
        val sha1 = row.opt("sha1") as? String ?: return null
        val inner = row.opt("inner")
        if (inner !== JSONObject.NULL && inner !is String) return null
        return Fingerprint(size, crc, md5, sha1, inner as? String, producer).takeIf(::valid)
    }

    private fun valid(value: Fingerprint): Boolean = value.size >= 0 && value.crc32.matches(CRC)
        && value.md5.matches(MD5) && value.sha1.matches(SHA1)

    /** Writes only what it holds, beside and renamed over. */
    private fun compact() {
        val temp = File(file.path + ".tmp")
        temp.bufferedWriter().use { w -> for ((k, v) in entries) { w.write(line(k, v)); w.newLine() } }
        if (temp.renameTo(file)) lines = entries.size.toLong() else temp.delete()
    }

    companion object {
        const val MAX = 20_000
        private val CRC = Regex("[0-9A-F]{8}")
        private val MD5 = Regex("[0-9a-f]{32}")
        private val SHA1 = Regex("[0-9a-f]{40}")

        /** Bind file metadata and the parser's filename hint; legacy callers retain an explicit unknown hint. */
        fun key(document: String, size: Long, modified: Long, name: String? = null): String =
            "$document|$size|$modified|zip=${name?.let { if (RomFingerprint.zipHint(it)) "1" else "0" } ?: "unknown"}"
    }
}
