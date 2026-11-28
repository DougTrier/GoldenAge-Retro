/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * A read-only, random-access view of one picked file. Nothing reached through it is written, mapped, extracted or run.
 * A read that fails throws [IOException]; the inspection then reports the file unreadable.
 */
internal interface PackageBytes {
    /** The file's length as observed when it was opened. */
    val size: Long

    /** Reads up to [length] (> 0) bytes at [position] into [into] from [offset]: the count read, or -1 at the end. */
    fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int
}

/** One central-directory entry, checked against its local header and the archive's layout. */
internal class ZipRecord(
    val name: String,
    val directory: Boolean,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val dataStart: Long,
)

/**
 * The zip container of a driver package, read from its central directory without extracting anything
 * (IMPLEMENTATION-BASELINE-557; IMP-04.01, INV-61). Strict on purpose: a driver package is native code another app will
 * load, and every place two zip readers can disagree is refused rather than resolved, because the emulator that later
 * extracts the package may resolve it differently (failure research: Android "Master Key" duplicate entries, CVE-2013-4787;
 * Fifield's overlapping-file zip bombs and CPython CVE-2024-0450; "My ZIP isn't your ZIP", USENIX Security 2025, and uv
 * CVE-2025-54368; PPSSPP's zip-slip fix in its driver installer, 8f5e984).
 *
 * Accepted: one end record ending exactly at the end of the file, no ZIP64, one disk, no encryption, stored or deflated
 * entries, every byte before the central directory belonging to exactly one entry in order (no gap, overlap, prefix or
 * dangling local entry), local headers that agree with the directory, plain relative names (see [safeName]), no links,
 * and no two names that one file system could treat as the same. Bounds are proposed until measured on a device.
 */
internal object DriverPackageZip {
    const val MAX_ENTRIES = 128
    const val MAX_DIRECTORY_BYTES = 512 * 1024
    /** The largest file inside a package, uncompressed: the ceiling a RetroArch core is held to (RetroArchCoreContract). */
    const val MAX_ENTRY_BYTES = 192L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
    /** Above [RATIO_FLOOR] bytes, an entry may expand at most this many times: deflate's own limit is about 1032. */
    const val MAX_RATIO = 100L
    const val RATIO_FLOOR = 1024L * 1024
    const val MAX_NAME_BYTES = 255
    private const val MAX_DEPTH = 8
    private const val BUFFER = 64 * 1024

    private const val END = 0x06054b50L
    private const val CENTRAL = 0x02014b50L
    private const val LOCAL = 0x04034b50L
    private const val DESCRIPTOR = 0x08074b50L
    private const val ZIP64_LOCATOR = 0x07064b50L
    private const val END_BYTES = 22
    private const val CENTRAL_BYTES = 46
    private const val LOCAL_BYTES = 30
    private const val MAX_COMMENT = 0xFFFF
    private const val STORED = 0
    private const val DEFLATED = 8
    private const val FLAG_ENCRYPTED = 0x0001
    private const val FLAG_DESCRIPTOR = 0x0008
    private const val FLAG_STRONG_ENCRYPTION = 0x0040
    private const val FLAG_UTF8 = 0x0800
    private const val FLAG_MASKED_HEADERS = 0x2000
    private const val EXTRA_ZIP64 = 0x0001
    private const val EXTRA_UNICODE_PATH = 0x7075
    private const val UNIX_HOST = 3
    private const val FILE_TYPE_MASK = 0xF000L
    private const val SYMLINK_TYPE = 0xA000L

    /** Signatures that never belong in an archive comment: a comment carrying them is a second archive in hiding. */
    private val RECORD_SIGNATURES = listOf(LOCAL, CENTRAL, END, DESCRIPTOR, ZIP64_LOCATOR, 0x06064b50L)

    sealed interface Listing {
        data class Entries(val entries: List<ZipRecord>) : Listing
        data class Refused(val reason: DriverPackageRefusal, val detail: String? = null) : Listing
    }

    /** Every entry of [bytes], or the first rule the archive breaks. Reads only headers and the directory. */
    fun entries(bytes: PackageBytes, ensureActive: () -> Unit): Listing {
        val size = bytes.size
        if (size < END_BYTES) return Listing.Refused(DriverPackageRefusal.NotZip)
        val tailLength = minOf(size, (END_BYTES + MAX_COMMENT).toLong()).toInt()
        val tailStart = size - tailLength
        val tail = bytes.exactly(tailStart, tailLength) ?: return Listing.Refused(DriverPackageRefusal.Unreadable)
        // Every end-record signature in the tail; exactly one may end the file with its own comment length.
        val signatures = (tailLength - END_BYTES downTo 0).filter { u32(tail, it) == END }
        val ending = signatures.filter { u16(tail, it + 20) == tailLength - it - END_BYTES }
        when {
            ending.size > 1 -> return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "two end records")
            ending.isEmpty() && signatures.isNotEmpty() -> return Listing.Refused(DriverPackageRefusal.HiddenData, "data after the end record")
            ending.isEmpty() -> return Listing.Refused(DriverPackageRefusal.NotZip)
        }
        val at = ending.single()
        val end = tailStart + at
        val comment = tail.copyOfRange(at + END_BYTES, tailLength)
        if (RECORD_SIGNATURES.any { contains(comment, it) }) {
            return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "zip records in the comment")
        }
        if (at >= 20 && u32(tail, at - 20) == ZIP64_LOCATOR) return Listing.Refused(DriverPackageRefusal.UnsupportedZip, "ZIP64")
        val disk = u16(tail, at + 4)
        val directoryDisk = u16(tail, at + 6)
        val onDisk = u16(tail, at + 8)
        val total = u16(tail, at + 10)
        val directorySize = u32(tail, at + 12)
        val directoryOffset = u32(tail, at + 16)
        if (total == 0xFFFF || onDisk == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) {
            return Listing.Refused(DriverPackageRefusal.UnsupportedZip, "ZIP64")
        }
        if (disk != 0 || directoryDisk != 0 || onDisk != total) return Listing.Refused(DriverPackageRefusal.UnsupportedZip, "several disks")
        // Counted before anything is allocated for them.
        if (total > MAX_ENTRIES) return Listing.Refused(DriverPackageRefusal.TooManyEntries)
        if (directorySize > MAX_DIRECTORY_BYTES) return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "directory too large")
        // The directory ends exactly where the end record starts: nothing hides between them and offsets are absolute.
        if (directoryOffset + directorySize != end) return Listing.Refused(DriverPackageRefusal.HiddenData, "directory does not end at the end record")
        val directory = bytes.exactly(directoryOffset, directorySize.toInt())
            ?: return Listing.Refused(DriverPackageRefusal.Unreadable)
        val listed = ArrayList<Central>(total)
        val seen = HashSet<String>()
        var declaredTotal = 0L
        var position = 0
        repeat(total) {
            ensureActive()
            val read = readCentral(directory, position)
            val entry = when (read) {
                is CentralRead.Refused -> return Listing.Refused(read.reason, read.detail)
                is CentralRead.Ok -> read.entry
            }
            position = read.next
            if (!seen.add(collisionKey(entry.name))) return Listing.Refused(DriverPackageRefusal.DuplicateEntry, shown(entry.name))
            declaredTotal += entry.size
            if (declaredTotal > MAX_TOTAL_BYTES) return Listing.Refused(DriverPackageRefusal.EntryTooLarge, "archive total")
            listed += entry
        }
        if (position != directory.size) return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "directory longer than its entries")
        return layout(bytes, listed, directoryOffset, ensureActive)
    }

    /** What one directory record says, before its local header is read. */
    private class Central(val name: String, val nameBytes: ByteArray, val flags: Int, val method: Int, val crc: Long,
        val compressedSize: Long, val size: Long, val localOffset: Long)

    private sealed interface CentralRead {
        class Ok(val entry: Central, val next: Int) : CentralRead
        class Refused(val reason: DriverPackageRefusal, val detail: String? = null) : CentralRead
    }

    private fun readCentral(directory: ByteArray, at: Int): CentralRead {
        fun refuse(reason: DriverPackageRefusal, detail: String? = null) = CentralRead.Refused(reason, detail)
        if (at + CENTRAL_BYTES > directory.size || u32(directory, at) != CENTRAL) {
            return refuse(DriverPackageRefusal.MalformedDirectory, "bad directory record")
        }
        val madeBy = u16(directory, at + 4)
        val flags = u16(directory, at + 8)
        val method = u16(directory, at + 10)
        val crc = u32(directory, at + 16)
        val compressedSize = u32(directory, at + 20)
        val size = u32(directory, at + 24)
        val nameLength = u16(directory, at + 28)
        val extraLength = u16(directory, at + 30)
        val commentLength = u16(directory, at + 32)
        val startDisk = u16(directory, at + 34)
        val external = u32(directory, at + 38)
        val localOffset = u32(directory, at + 42)
        val next = at + CENTRAL_BYTES + nameLength + extraLength + commentLength
        if (next > directory.size) return refuse(DriverPackageRefusal.MalformedDirectory, "record runs past the directory")
        val nameBytes = directory.copyOfRange(at + CENTRAL_BYTES, at + CENTRAL_BYTES + nameLength)
        val name = decodeName(nameBytes, flags) ?: return refuse(DriverPackageRefusal.UnsafeEntryName, shown(nameBytes))
        if (!safeName(name, allowDirectory = true)) return refuse(DriverPackageRefusal.UnsafeEntryName, shown(name))
        if (flags and (FLAG_ENCRYPTED or FLAG_STRONG_ENCRYPTION or FLAG_MASKED_HEADERS) != 0) {
            return refuse(DriverPackageRefusal.UnsupportedZip, "encrypted ${shown(name)}")
        }
        if (method != STORED && method != DEFLATED) return refuse(DriverPackageRefusal.UnsupportedZip, "method $method")
        if (compressedSize == 0xFFFFFFFFL || size == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL || startDisk == 0xFFFF) {
            return refuse(DriverPackageRefusal.UnsupportedZip, "ZIP64")
        }
        if (startDisk != 0) return refuse(DriverPackageRefusal.UnsupportedZip, "several disks")
        extraRefusal(directory, at + CENTRAL_BYTES + nameLength, extraLength)?.let { return refuse(it.first, it.second) }
        if ((madeBy ushr 8) == UNIX_HOST && ((external ushr 16) and FILE_TYPE_MASK) == SYMLINK_TYPE) {
            return refuse(DriverPackageRefusal.LinkEntry, shown(name))
        }
        if (name.endsWith('/') && (size != 0L || crc != 0L)) return refuse(DriverPackageRefusal.MalformedDirectory, "folder with content")
        if (method == STORED && compressedSize != size) return refuse(DriverPackageRefusal.CorruptEntry, shown(name))
        if (size > MAX_ENTRY_BYTES || (size > RATIO_FLOOR && size > compressedSize * MAX_RATIO)) {
            return refuse(DriverPackageRefusal.EntryTooLarge, shown(name))
        }
        return CentralRead.Ok(Central(name, nameBytes, flags, method, crc, compressedSize, size, localOffset), next)
    }

    /** ZIP64 and Info-ZIP Unicode-path fields are refused: each gives a second size or name a reader may prefer. */
    private fun extraRefusal(data: ByteArray, start: Int, length: Int): Pair<DriverPackageRefusal, String>? {
        var at = start
        val end = start + length
        while (at < end) {
            if (at + 4 > end) return DriverPackageRefusal.MalformedDirectory to "extra field"
            val id = u16(data, at)
            val fieldLength = u16(data, at + 2)
            if (at + 4 + fieldLength > end) return DriverPackageRefusal.MalformedDirectory to "extra field"
            if (id == EXTRA_ZIP64) return DriverPackageRefusal.UnsupportedZip to "ZIP64"
            if (id == EXTRA_UNICODE_PATH) return DriverPackageRefusal.UnsupportedZip to "second name"
            at += 4 + fieldLength
        }
        return null
    }

    /**
     * Each entry in file order must start exactly where the previous one ended, from byte 0 to the directory, with a local
     * header naming and sizing it as the directory does: no prefix, gap, overlap or dangling local entry anywhere.
     */
    private fun layout(bytes: PackageBytes, central: List<Central>, directoryOffset: Long, ensureActive: () -> Unit): Listing {
        var expected = 0L
        val records = ArrayList<ZipRecord>(central.size)
        for (entry in central.sortedBy { it.localOffset }) {
            ensureActive()
            if (entry.localOffset != expected) return Listing.Refused(DriverPackageRefusal.HiddenData, shown(entry.name))
            if (entry.localOffset + LOCAL_BYTES > directoryOffset) return Listing.Refused(DriverPackageRefusal.MalformedDirectory, shown(entry.name))
            val local = bytes.exactly(entry.localOffset, LOCAL_BYTES) ?: return Listing.Refused(DriverPackageRefusal.Unreadable)
            val nameLength = u16(local, 26)
            val extraLength = u16(local, 28)
            val headerEnd = entry.localOffset + LOCAL_BYTES + nameLength + extraLength
            if (u32(local, 0) != LOCAL || headerEnd > directoryOffset) {
                return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "bad local header ${shown(entry.name)}")
            }
            val variable = bytes.exactly(entry.localOffset + LOCAL_BYTES, nameLength + extraLength)
                ?: return Listing.Refused(DriverPackageRefusal.Unreadable)
            val flags = u16(local, 6)
            val checkedFlags = FLAG_DESCRIPTOR or FLAG_UTF8 or FLAG_ENCRYPTED or
                FLAG_STRONG_ENCRYPTION or FLAG_MASKED_HEADERS
            val agrees = variable.copyOfRange(0, nameLength).contentEquals(entry.nameBytes) &&
                u16(local, 8) == entry.method && (flags and checkedFlags) == (entry.flags and checkedFlags) &&
                sizesAgree(local, entry)
            if (!agrees) return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "local header differs ${shown(entry.name)}")
            extraRefusal(variable, nameLength, extraLength)?.let { return Listing.Refused(it.first, it.second) }
            val dataEnd = headerEnd + entry.compressedSize
            if (dataEnd > directoryOffset) return Listing.Refused(DriverPackageRefusal.HiddenData, shown(entry.name))
            val descriptor = if (entry.flags and FLAG_DESCRIPTOR != 0) {
                descriptorLength(bytes, dataEnd, directoryOffset, entry)
                    ?: return Listing.Refused(DriverPackageRefusal.MalformedDirectory, "data descriptor ${shown(entry.name)}")
            } else 0
            expected = dataEnd + descriptor
            records += ZipRecord(entry.name, entry.name.endsWith('/'), entry.method, entry.crc, entry.compressedSize,
                entry.size, headerEnd)
        }
        if (expected != directoryOffset) return Listing.Refused(DriverPackageRefusal.HiddenData, "data before the directory")
        return Listing.Entries(records.sortedBy { it.dataStart })
    }

    /** Without a data descriptor the local sizes and CRC are the directory's; with one they are the directory's or zero. */
    private fun sizesAgree(local: ByteArray, entry: Central): Boolean {
        val crc = u32(local, 14)
        val compressed = u32(local, 18)
        val size = u32(local, 22)
        val same = crc == entry.crc && compressed == entry.compressedSize && size == entry.size
        if (entry.flags and FLAG_DESCRIPTOR == 0) return same
        return same || (crc == 0L && compressed == 0L && size == 0L)
    }

    /** The length of the data descriptor at [at] (16 with its signature, 12 without) when it repeats the directory's values. */
    private fun descriptorLength(bytes: PackageBytes, at: Long, limit: Long, entry: Central): Int? {
        val room = minOf(16L, limit - at).toInt()
        if (room < 12) return null
        val descriptor = bytes.exactly(at, room) ?: return null
        fun matches(from: Int) = u32(descriptor, from) == entry.crc && u32(descriptor, from + 4) == entry.compressedSize &&
            u32(descriptor, from + 8) == entry.size
        return when {
            room == 16 && u32(descriptor, 0) == DESCRIPTOR && matches(4) -> 16
            matches(0) -> 12
            else -> null
        }
    }

    sealed interface Contents {
        /** The entry's CRC-32 and size are as declared; [kept] is its first bytes, as many as were asked for. */
        class Verified(val kept: ByteArray) : Contents
        data class Refused(val reason: DriverPackageRefusal) : Contents
    }

    /**
     * Reads [entry]'s data once through a fixed buffer, keeping only its first [keep] bytes in memory, and checks its CRC-32
     * and size. Inflation never produces more than the declared size: one byte more is corruption, so a lying size
     * cannot expand past the bounds already checked. Nothing is written anywhere.
     */
    fun contents(bytes: PackageBytes, entry: ZipRecord, keep: Int, ensureActive: () -> Unit): Contents {
        val corrupt = Contents.Refused(DriverPackageRefusal.CorruptEntry)
        val kept = ByteArray(minOf(keep.toLong(), entry.size).toInt())
        var keptLength = 0
        val crc = CRC32()
        var produced = 0L
        val output = ByteArray(BUFFER)
        fun accept(count: Int) {
            crc.update(output, 0, count)
            if (keptLength < kept.size) {
                val copied = minOf(count, kept.size - keptLength)
                System.arraycopy(output, 0, kept, keptLength, copied)
                keptLength += copied
            }
            produced += count
        }
        var position = entry.dataStart
        var left = entry.compressedSize
        if (entry.method == STORED) {
            while (left > 0) {
                ensureActive()
                val count = bytes.read(position, output, 0, minOf(BUFFER.toLong(), left).toInt())
                if (count <= 0) return corrupt
                accept(count)
                position += count
                left -= count
            }
        } else {
            val inflater = Inflater(true)
            try {
                val input = ByteArray(BUFFER)
                var padded = false
                while (!inflater.finished()) {
                    ensureActive()
                    if (inflater.needsInput()) {
                        if (left > 0) {
                            val count = bytes.read(position, input, 0, minOf(BUFFER.toLong(), left).toInt())
                            if (count <= 0) return corrupt
                            inflater.setInput(input, 0, count)
                            position += count
                            left -= count
                        } else if (!padded) {
                            // Raw inflation may want one byte past the data, as java.util.zip.ZipFile supplies.
                            inflater.setInput(ByteArray(1), 0, 1)
                            padded = true
                        } else return corrupt
                    }
                    val count = try { inflater.inflate(output) } catch (_: DataFormatException) { return corrupt }
                    if (inflater.needsDictionary() || produced + count > entry.size) return corrupt
                    if (count == 0 && !inflater.finished() && !inflater.needsInput()) return corrupt
                    accept(count)
                }
                if (left != 0L || inflater.remaining > (if (padded) 1 else 0)) return corrupt
            } finally {
                inflater.end()
            }
        }
        if (produced != entry.size || crc.value != entry.crc) return corrupt
        return Contents.Verified(kept)
    }

    /**
     * A plain relative path: 1–[MAX_NAME_BYTES] UTF-8 bytes, at most [MAX_DEPTH] parts separated by single slashes, each
     * part free of `.`/`..`, backslashes, drive or stream colons, characters Windows and FAT refuse, controls and invisible
     * format characters, not ending in a dot or space, and not a reserved device name (CON, NUL, COM1…). A folder entry
     * may end in one slash when [allowDirectory].
     */
    fun safeName(name: String, allowDirectory: Boolean): Boolean {
        if (name.isEmpty() || name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return false
        val path = if (allowDirectory && name.endsWith('/')) name.dropLast(1) else name
        val parts = path.split('/')
        if (parts.size > MAX_DEPTH) return false
        return parts.all { part ->
            part.isNotEmpty() && part != "." && part != ".." && !part.endsWith('.') && !part.endsWith(' ') &&
                part.none { it in FORBIDDEN || it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } &&
                !reservedDevice(part)
        }
    }

    private const val FORBIDDEN = "\\:*?\"<>|"
    private val DEVICES = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$") +
        (0..9).flatMap { listOf("COM$it", "LPT$it") } + listOf("¹", "²", "³").flatMap { listOf("COM$it", "LPT$it") }

    private fun reservedDevice(part: String): Boolean = part.substringBefore('.').trimEnd().uppercase(Locale.ROOT) in DEVICES

    /** Names one file system may treat as the same: case, Unicode composition, and a file beside a folder of its name. */
    private fun collisionKey(name: String): String =
        Normalizer.normalize(name.removeSuffix("/"), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    /** UTF-8 when the entry says so, strictly; otherwise printable ASCII only, so no two readers decode it differently. */
    private fun decodeName(bytes: ByteArray, flags: Int): String? {
        if (flags and FLAG_UTF8 == 0) {
            return if (bytes.all { it in 0x20..0x7E }) String(bytes, Charsets.US_ASCII) else null
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** An archive's own text, made safe to carry in a refusal: no controls or format characters, at most 96 characters. */
    fun shown(text: String): String = text.map { if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) '?' else it }
        .joinToString("").take(96)

    private fun shown(bytes: ByteArray): String = shown(String(bytes, Charsets.ISO_8859_1))

    private fun contains(data: ByteArray, signature: Long): Boolean = (0..data.size - 4).any { u32(data, it) == signature }

    fun u16(data: ByteArray, at: Int): Int = (data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8)

    fun u32(data: ByteArray, at: Int): Long = (u16(data, at).toLong()) or (u16(data, at + 2).toLong() shl 16)

    /** Exactly [length] bytes at [position], or null when the file ends first. */
    private fun PackageBytes.exactly(position: Long, length: Int): ByteArray? {
        val out = ByteArray(length)
        var filled = 0
        while (filled < length) {
            val count = read(position + filled, out, filled, length - filled)
            if (count <= 0) return null
            filled += count
        }
        return out
    }
}
