/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Disc images told apart by what is inside them, not their suffix (IMP-32.19; INV-783 to INV-785; Doug, 2026-11-04:
 * "This is to ambigous. How will someone know what to choose ... can we match on more then file extension alone?").
 *
 * A `.chd` (MAME's compressed disc, version 5) says in its own metadata whether it holds a CD, a GD-ROM or a DVD, and
 * its first data sectors carry the console's own mark: `SEGA SEGASATURN`, `SEGADISCSYSTEM`, 3DO's Opera volume, Sony's
 * licence and `SYSTEM.CNF` (`BOOT2` for PlayStation 2, `BOOT` for PlayStation), `CD-I`. An `.iso` carries the same
 * marks, or GameCube's, Wii's or Xbox's. Only the file's first [REQUIRED_PREFIX_BYTES] are read, once.
 *
 * Every number taken from the file is checked against the bytes actually read before it is used (libchdr #118: a hunk
 * length from the file overran its buffer); metadata text is parsed by hand with fixed bounds (libchdr #165); nothing
 * is sized from the file's own counts (libchdr #190). A disc whose mark is not found gives no evidence (the person still
 * chooses, among the suffix's systems); a narrowing is reported only when certain: a GD-ROM is Dreamcast or NAOMI, a DVD
 * PlayStation 2 or PSP, a Sony disc without `SYSTEM.CNF` PlayStation or PlayStation 2.
 */
internal object DiscImageReader {
    const val READER_ID = "disc-image"
    /**
     * 2: a file that is not a CHD gives no evidence rather than a stored refusal (INV-789); 1's rows are read again.
     * 3: a CD whose data follows audio is read at its data track (PC Engine CD, INV-804); 2's rows are read again.
     */
    const val READER_VERSION = "3"
    /** The header, metadata and first hunks of a CHD; an ISO's volume descriptors, root and `SYSTEM.CNF`; Xbox's header. */
    const val REQUIRED_PREFIX_BYTES = 96 * 1024

    private const val CHD_HEADER = 124
    private const val FRAME = 2448
    private const val SECTOR_RAW = 2352
    private const val SECTOR = 2048
    private const val MAX_METADATA = 64
    private const val MAX_METADATA_TEXT = 256
    private const val MAX_SECTORS = 40

    fun readChd(prefix: ByteArray, totalLength: Long): ValidatedEvidence {
        if (prefix.size < CHD_HEADER || totalLength < CHD_HEADER) return invalid()
        if (String(prefix, 0, 8, Charsets.ISO_8859_1) != "MComprHD") return invalid()
        if (u32(prefix, 8) != CHD_HEADER.toLong() || u32(prefix, 12) != 5L) return deferred()
        val codecs = (0 until 4).map { String(prefix, 16 + it * 4, 4, Charsets.ISO_8859_1) }
        val metaOffset = u64(prefix, 48)
        val hunkBytes = u32(prefix, 56)
        val unitBytes = u32(prefix, 60)
        if (hunkBytes !in 1..LzmaRaw.MAX_OUTPUT.toLong() || unitBytes !in 1..hunkBytes || hunkBytes % unitBytes != 0L) return invalid()
        if ((104 until 124).any { prefix[it].toInt() != 0 }) return deferred() // A child of another CHD: its data is elsewhere.
        val meta = metadata(prefix, metaOffset) ?: return deferred()
        val platforms = when {
            meta.gd -> setOf("dreamcast", "naomi")
            meta.dvd -> dvd(prefix, meta.dataStart, codecs, hunkBytes.toInt())
            meta.firstTrackData -> {
                val sectors = cdSectors(prefix, meta.dataStart, codecs, hunkBytes.toInt(), meta.firstTrackMode2)
                sectors?.let(::marks)
            }
            else -> null
        } ?: return deferred()
        return validated(platforms)
    }

    /**
     * The first user-data sectors of a CD image's first data track, from a CHD or an ISO prefix, or null (INV-800).
     * The same bounded reading as [readChd] and [readIso]; nothing else is trusted.
     */
    internal fun firstSectors(prefix: ByteArray, totalLength: Long): List<ByteArray>? {
        if (prefix.size >= CHD_HEADER && String(prefix, 0, 8, Charsets.ISO_8859_1) == "MComprHD") {
            if (totalLength < CHD_HEADER || u32(prefix, 8) != CHD_HEADER.toLong() || u32(prefix, 12) != 5L) return null
            val codecs = (0 until 4).map { String(prefix, 16 + it * 4, 4, Charsets.ISO_8859_1) }
            val hunkBytes = u32(prefix, 56)
            val unitBytes = u32(prefix, 60)
            if (hunkBytes !in 1..LzmaRaw.MAX_OUTPUT.toLong() || unitBytes !in 1..hunkBytes || hunkBytes % unitBytes != 0L) return null
            if ((104 until 124).any { prefix[it].toInt() != 0 }) return null
            val meta = metadata(prefix, u64(prefix, 48)) ?: return null
            if (meta.gd || meta.dvd || !meta.firstTrackData) return null
            return cdSectors(prefix, meta.dataStart, codecs, hunkBytes.toInt(), meta.firstTrackMode2)
        }
        val count = minOf(MAX_SECTORS, prefix.size / SECTOR)
        return if (count == 0) null else (0 until count).map { prefix.copyOfRange(it * SECTOR, (it + 1) * SECTOR) }
    }

    /** A cue sheet's game (IMP-32.19, INV-791): read through its first data track's file, a reader of its own. */
    const val CUE_READER_ID = "disc-image-cue"
    /** 2: a data track after audio in the same file is read where it starts (PC Engine CD, INV-804). */
    const val CUE_READER_VERSION = "2"
    /** A sheet is read whole up to this; a longer one gives no evidence. */
    const val CUE_SHEET_BYTES = 64 * 1024

    /**
     * The track a sheet's system can be read from: its first data track, when that track is the first in its file and
     * starts at the file's first byte (INDEX 01 00:00:00). A disc whose data comes after audio (PC Engine CD) or a
     * pregap gives none, so nothing is read past the prefix.
     */
    fun firstDataTrack(syntax: DescriptorSyntax): DescriptorSyntaxTrack? = dataTrack(syntax)?.takeIf { it.second == 0L }?.first

    /**
     * The sheet's first data track and the byte in its file where it starts (INV-804): 0 when it begins its own file;
     * after audio in the same file (a single-file PC Engine CD) its INDEX 01 times the raw sector, when every track
     * before it in that file and the track itself have 2352-byte sectors and it starts within [MAX_TRACK_OFFSET].
     */
    fun dataTrack(syntax: DescriptorSyntax): Pair<DescriptorSyntaxTrack, Long>? {
        if (syntax.format != DescriptorSyntaxFormat.Cue) return null
        val track = syntax.tracks.firstOrNull { it.mode != "AUDIO" } ?: return null
        val sameFile = syntax.tracks.filter { it.memberOrdinal == track.memberOrdinal }
        if (track == sameFile.first() && track.frames == 0L) return track to 0L
        val before = sameFile.takeWhile { it != track }
        if (track.mode !in RAW_MODES || before.any { it.mode != "AUDIO" && it.mode !in RAW_MODES }) return null
        val offset = track.frames * SECTOR_RAW
        return (track to offset).takeIf { track.frames > 0 && offset <= MAX_TRACK_OFFSET }
    }

    /** How far into a file a data track is read: past a PC Engine CD's opening audio, never a whole disc (INV-804). */
    const val MAX_TRACK_OFFSET = 64L * 1024 * 1024
    private val RAW_MODES = setOf("MODE1/2352", "MODE2/2352", "CDI/2352")

    /** A data track's first sectors from the start of its file, by the sheet's mode; no mark, no evidence. */
    fun readTrack(prefix: ByteArray, mode: String): ValidatedEvidence {
        val (size, user) = TRACK_LAYOUT[mode] ?: return cueDeferred()
        val count = minOf(MAX_SECTORS, prefix.size / size)
        if (count == 0) return cueDeferred()
        val sectors = (0 until count).map { val base = it * size + user; prefix.copyOfRange(base, base + SECTOR) }
        return marks(sectors)?.let { ValidatedEvidence(CUE_READER_ID, CUE_READER_VERSION, it.sorted(), ValidatedEvidence.Status.Validated) }
            ?: cueDeferred()
    }

    fun cueDeferred() = ValidatedEvidence(CUE_READER_ID, CUE_READER_VERSION, emptyList(), ValidatedEvidence.Status.Deferred)

    /** Sector size and where its 2048 user bytes begin: raw sectors carry sync and header (and a MODE2 subheader). */
    private val TRACK_LAYOUT = mapOf("MODE1/2048" to (2048 to 0), "MODE1/2352" to (2352 to 16), "MODE2/2352" to (2352 to 24),
        "MODE2/2336" to (2336 to 8), "CDI/2352" to (2352 to 24), "CDI/2336" to (2336 to 8))

    fun readIso(prefix: ByteArray, totalLength: Long): ValidatedEvidence {
        if (prefix.size < 0x20 || totalLength < 0x20) return deferred()
        if (u32be(prefix, 0x1C) == 0xC2339F3DL) return validated(setOf("gamecube"))
        if (u32be(prefix, 0x18) == 0x5D1C9EA3L) return validated(setOf("wii"))
        if (prefix.size >= 0x10000 + 20 && String(prefix, 0x10000, 20, Charsets.ISO_8859_1) == "MICROSOFT*XBOX*MEDIA") {
            return validated(setOf("xbox"))
        }
        val sectors = (0 until minOf(MAX_SECTORS, prefix.size / SECTOR)).map { prefix.copyOfRange(it * SECTOR, (it + 1) * SECTOR) }
        return marks(sectors)?.let(::validated) ?: deferred()
    }

    /** The platforms a disc's first user-data sectors name, or null when they name none. */
    private fun marks(sectors: List<ByteArray>): Set<String>? {
        val s0 = sectors.firstOrNull() ?: return null
        fun starts(sector: ByteArray, text: String) = sector.size >= text.length &&
            String(sector, 0, text.length, Charsets.ISO_8859_1) == text
        if (starts(s0, "SEGA SEGASATURN ")) return setOf("saturn")
        if (pcEngineCd(sectors.getOrNull(1))) return setOf("pc-engine-cd")
        if (starts(s0, "SEGADISCSYSTEM") || starts(s0, "SEGABOOTDISC")) return setOf("sega-cd")
        if (s0.size >= 7 && s0[0].toInt() == 1 && (1..5).all { s0[it].toInt() == 0x5A } && s0[6].toInt() == 1) return setOf("3do")
        val pvd = sectors.getOrNull(16)
        if (pvd != null && starts(pvd, "\u0001CD-I ")) return setOf("cd-i")
        val isoPvd = pvd?.takeIf { starts(it, "\u0001CD001") }
        val system = isoPvd?.let { String(it, 8, 32, Charsets.ISO_8859_1).trim { it <= ' ' } }.orEmpty()
        if (system == "PSP GAME") return setOf("psp")
        val licensed = sectors.getOrNull(4)?.let { String(it, Charsets.ISO_8859_1).contains("Sony Computer Entertainment") } == true
        if (system != "PLAYSTATION" && !licensed) return null
        return when (systemCnf(sectors, isoPvd)) {
            Boot.Two -> setOf("playstation-2")
            Boot.One -> setOf("playstation")
            null -> setOf("playstation", "playstation-2")
        }
    }

    /**
     * A PC Engine CD's boot sector: the data track's sector 1 holds "PC Engine CD-ROM SYSTEM" at byte 32, as
     * RetroAchievements' game identification reads it (INV-804).
     */
    private fun pcEngineCd(sector: ByteArray?): Boolean =
        sector != null && sector.size >= 32 + PCE_MARK.length && String(sector, 32, PCE_MARK.length, Charsets.ISO_8859_1) == PCE_MARK
    private const val PCE_MARK = "PC Engine CD-ROM SYSTEM"

    private enum class Boot { One, Two }

    /** `SYSTEM.CNF` from the root directory the volume descriptor names, when both lie in [sectors]. */
    private fun systemCnf(sectors: List<ByteArray>, pvd: ByteArray?): Boot? {
        pvd ?: return null
        val rootExtent = u32le(pvd, 156 + 2).toInt()
        val rootSize = u32le(pvd, 156 + 10).toInt()
        if (rootExtent !in 17 until sectors.size || rootSize !in 34..SECTOR * 4) return null
        val root = sectors[rootExtent]
        var at = 0
        while (at + 33 < root.size) {
            val length = root[at].toInt() and 0xFF
            if (length == 0) break
            if (at + length > root.size || length < 34) return null
            val nameLength = root[at + 32].toInt() and 0xFF
            if (33 + nameLength > length) return null
            val name = String(root, at + 33, nameLength, Charsets.ISO_8859_1).substringBefore(';')
            if (name == "SYSTEM.CNF") {
                val extent = u32le(root, at + 2).toInt()
                val file = sectors.getOrNull(extent) ?: return null
                val text = String(file, Charsets.ISO_8859_1)
                return if (text.contains("BOOT2")) Boot.Two else if (text.contains("BOOT")) Boot.One else null
            }
            at += length
        }
        return null
    }

    private class Meta(val gd: Boolean, val dvd: Boolean, val firstTrackData: Boolean, val firstTrackMode2: Boolean,
        val dataStart: Int, val tracks: List<ChdTrack> = emptyList())

    /** One CD track of a CHD, from its `CHT2` text: number, type, frames and pregap. */
    internal data class ChdTrack(val number: Int, val type: String, val frames: Long, val pregap: Long)

    /**
     * What to read next from a CHD CD whose first track is audio and whose data comes later (PC Engine CD, INV-804):
     * the hunk map at [mapOffset], then the hunks holding the data track's sector 1 at each of [sectorFrames].
     */
    internal class ChdTrackPlan(val mapOffset: Long, val hunkCount: Int, val hunkBytes: Long, val unitBytes: Long,
        val codecs: List<String>, val sectorFrames: List<Long>, val mode2: Boolean)

    /** One hunk to read: its index, where it lies in the file and how long it is, and its codec (null when stored raw). */
    internal data class ChdHunkRead(val index: Int, val offset: Long, val length: Int, val codec: String?)

    /** The largest hunk map read; a larger one gives no evidence. A 700 MB CD's map is a few tens of KiB. */
    const val MAX_MAP_BYTES = 256 * 1024
    private const val CD_TRACK_PADDING = 4L

    /**
     * The plan for a CHD CD whose first track is audio, or null. Tracks are stored padded to a multiple of
     * [CD_TRACK_PADDING] frames (libchdr's cdrom.h); whether a pregap is stored before INDEX 01 is not recorded in a way
     * this reader trusts, so sector 1 is looked for both with and without it, and only the console's own mark decides.
     */
    internal fun chdTrackPlan(prefix: ByteArray, totalLength: Long): ChdTrackPlan? {
        if (prefix.size < CHD_HEADER || totalLength < CHD_HEADER) return null
        if (String(prefix, 0, 8, Charsets.ISO_8859_1) != "MComprHD" || u32(prefix, 8) != CHD_HEADER.toLong() || u32(prefix, 12) != 5L) return null
        val codecs = (0 until 4).map { String(prefix, 16 + it * 4, 4, Charsets.ISO_8859_1) }
        if (codecs[0].all { it == '\u0000' }) return null // An uncompressed map: not written by chdman for CDs.
        val logical = u64(prefix, 32)
        val mapOffset = u64(prefix, 40)
        val hunkBytes = u32(prefix, 56)
        val unitBytes = u32(prefix, 60)
        if (hunkBytes !in 1..LzmaRaw.MAX_OUTPUT.toLong() || unitBytes !in 1..hunkBytes || hunkBytes % unitBytes != 0L) return null
        if (hunkBytes % FRAME != 0L || logical <= 0 || mapOffset < CHD_HEADER || mapOffset >= totalLength) return null
        if ((104 until 124).any { prefix[it].toInt() != 0 }) return null
        val meta = metadata(prefix, u64(prefix, 48)) ?: return null
        if (meta.gd || meta.dvd || meta.tracks.isEmpty() || meta.tracks.first().type != "AUDIO") return null
        val dataIndex = meta.tracks.indexOfFirst { it.type != "AUDIO" }.takeIf { it > 0 } ?: return null
        val data = meta.tracks[dataIndex]
        val start = meta.tracks.take(dataIndex).sumOf { (it.frames + CD_TRACK_PADDING - 1) / CD_TRACK_PADDING * CD_TRACK_PADDING }
        val hunkCount = (logical + hunkBytes - 1) / hunkBytes
        if (hunkCount > Int.MAX_VALUE) return null
        val total = hunkCount * (hunkBytes / FRAME)
        val frames = listOf(start + 1, start + data.pregap + 1).distinct().filter { it in 0 until total }
        if (frames.isEmpty()) return null
        return ChdTrackPlan(mapOffset, hunkCount.toInt(), hunkBytes, unitBytes, codecs, frames, data.type.startsWith("MODE2"))
    }

    /** The hunks [plan] needs, from its decoded [map]; null when the map is unusable or a hunk lies in a parent CHD. */
    internal fun chdTrackHunks(plan: ChdTrackPlan, map: ByteArray, totalLength: Long): List<ChdHunkRead>? {
        val entries = ChdMap.decode(map, plan.hunkCount, plan.hunkBytes, plan.unitBytes) ?: return null
        val perHunk = plan.hunkBytes / FRAME
        return plan.sectorFrames.map { (it / perHunk).toInt() }.distinct().map { index ->
            var entry = entries[index]
            var depth = 0
            // A hunk the same as an earlier one names it; follow at most a few links.
            while (entry.type == ChdMap.TYPE_SELF) {
                if (++depth > 4 || entry.offset !in 0 until entries.size) return null
                entry = entries[entry.offset.toInt()]
            }
            val codec = when (entry.type) {
                in 0..3 -> plan.codecs[entry.type]
                ChdMap.TYPE_NONE -> null
                else -> return null
            }
            val length = if (codec == null) plan.hunkBytes else entry.length
            if (length <= 0 || length > plan.hunkBytes || entry.offset < CHD_HEADER || entry.offset + length > totalLength) return null
            ChdHunkRead(index, entry.offset, length.toInt(), codec)
        }
    }

    /** The disc's system from the hunks [plan] named, read as [hunks] (by hunk index); no mark, no evidence. */
    internal fun readChdTrack(plan: ChdTrackPlan, reads: List<ChdHunkRead>, hunks: Map<Int, ByteArray>): ValidatedEvidence {
        val perHunk = (plan.hunkBytes / FRAME).toInt()
        val userOffset = if (plan.mode2) 24 else 16
        for (frame in plan.sectorFrames) {
            val index = (frame / perHunk).toInt()
            val read = reads.firstOrNull { it.index == index } ?: continue
            val bytes = hunks[index] ?: continue
            val within = (frame % perHunk).toInt()
            val sector = when (read.codec) {
                null -> if (bytes.size >= (within + 1) * FRAME) bytes.copyOfRange(within * FRAME, within * FRAME + SECTOR_RAW) else null
                else -> cdHunk(bytes, 0, perHunk, read.codec)?.first?.let { it.copyOfRange(within * SECTOR_RAW, (within + 1) * SECTOR_RAW) }
            } ?: continue
            val user = sector.copyOfRange(userOffset, userOffset + SECTOR)
            if (pcEngineCd(user)) return validated(setOf("pc-engine-cd"))
        }
        return deferred()
    }

    /**
     * The metadata chain, read only within [prefix]: whether the image is a GD-ROM, a DVD or a CD, and its first track's
     * mode; the hunks begin where the furthest metadata entry ends (MAME writes header, metadata, then hunks).
     */
    private fun metadata(prefix: ByteArray, first: Long): Meta? {
        var offset = first
        var count = 0
        var gd = false; var dvd = false; var cd = false
        var firstType: String? = null
        val tracks = ArrayList<ChdTrack>()
        var end = CHD_HEADER
        while (offset != 0L) {
            if (++count > MAX_METADATA || offset < CHD_HEADER || offset + 16 > prefix.size) return null
            val at = offset.toInt()
            val tag = String(prefix, at, 4, Charsets.ISO_8859_1)
            val length = (u32(prefix, at + 4) and 0xFFFFFF).toInt()
            val next = u64(prefix, at + 8)
            if (length > MAX_METADATA_TEXT * 4 || at + 16 + length > prefix.size) return null
            end = maxOf(end, at + 16 + length)
            when (tag) {
                "CHGD", "CHGT" -> gd = true
                "DVD " -> dvd = true
                "CHT2", "CHTR" -> {
                    cd = true
                    val text = String(prefix, at + 16, minOf(length, MAX_METADATA_TEXT), Charsets.ISO_8859_1)
                    if (field(text, "TRACK") == "1") firstType = field(text, "TYPE")
                    val number = field(text, "TRACK")?.toIntOrNull()
                    val frames = field(text, "FRAMES")?.toLongOrNull()
                    val type = field(text, "TYPE")
                    if (number != null && frames != null && type != null && frames >= 0 && tracks.size < MAX_METADATA) {
                        tracks += ChdTrack(number, type, frames, field(text, "PREGAP")?.toLongOrNull() ?: 0L)
                    }
                }
            }
            offset = next
        }
        if (!gd && !dvd && !cd) return null
        val type = firstType
        return Meta(gd, dvd, type != null && type != "AUDIO", type?.startsWith("MODE2") == true, end, tracks.sortedBy { it.number })
    }

    /** One `KEY:VALUE` word from CHD track text, bounded to 16 characters. */
    private fun field(text: String, key: String): String? {
        val start = text.indexOf("$key:").takeIf { it >= 0 } ?: return null
        val value = text.substring(start + key.length + 1).takeWhile { it != ' ' && it != '\u0000' }
        return value.takeIf { it.length in 1..16 }
    }

    /**
     * The user data of a CD image's first sectors, decoded hunk by hunk from [start] while they lie in [prefix]: MAME's
     * CD codecs (`cdlz`: LZMA, `cdzl`: deflate) put an ECC bitmap and the base length before the sectors, then the
     * subcode, deflated. A hunk that is none of these ends the walk.
     */
    private fun cdSectors(prefix: ByteArray, start: Int, codecs: List<String>, hunkBytes: Int, mode2: Boolean): List<ByteArray>? {
        if (hunkBytes % FRAME != 0) return null
        val frames = hunkBytes / FRAME
        val userOffset = if (mode2) 24 else 16
        val sectors = ArrayList<ByteArray>()
        var at = start
        while (sectors.size < MAX_SECTORS && at < prefix.size) {
            val hunk = codecs.asSequence().mapNotNull { cdHunk(prefix, at, frames, it) }.firstOrNull() ?: break
            val (data, used) = hunk
            for (f in 0 until frames) {
                val base = f * SECTOR_RAW + userOffset
                sectors += data.copyOfRange(base, base + SECTOR)
            }
            at += used
        }
        return sectors.takeIf { it.isNotEmpty() }
    }

    /** One CD hunk at [at] by [codec]: its frames' sector data and the bytes it took, or null. */
    private fun cdHunk(prefix: ByteArray, at: Int, frames: Int, codec: String): Pair<ByteArray, Int>? {
        val lengthBytes = if (frames * FRAME < 65536) 2 else 3
        val header = (frames + 7) / 8 + lengthBytes
        if (at + header > prefix.size) return null
        var baseLength = 0
        for (i in 0 until lengthBytes) baseLength = (baseLength shl 8) or (prefix[at + header - lengthBytes + i].toInt() and 0xFF)
        val baseStart = at + header
        if (baseLength <= 0 || baseStart + baseLength > prefix.size) return null
        val size = frames * SECTOR_RAW
        val data = when (codec) {
            "cdlz" -> LzmaRaw.decode(prefix, baseStart, baseStart + baseLength, size)?.first
            "cdzl" -> inflate(prefix, baseStart, baseLength, size)?.first
            else -> null
        } ?: return null
        val subcode = inflate(prefix, baseStart + baseLength, prefix.size - (baseStart + baseLength), frames * 96) ?: return null
        return data to (header + baseLength + subcode.second)
    }

    /** A DVD image's first hunk, decoded, when it holds sector 16 (the volume descriptor). */
    private fun dvd(prefix: ByteArray, start: Int, codecs: List<String>, hunkBytes: Int): Set<String> {
        if (hunkBytes >= 17 * SECTOR) {
            val data = codecs.asSequence().mapNotNull { codec ->
                when (codec) {
                    "lzma" -> LzmaRaw.decode(prefix, start, prefix.size, hunkBytes)?.first
                    "zlib" -> inflate(prefix, start, prefix.size - start, hunkBytes)?.first
                    else -> null
                }
            }.firstOrNull()
            if (data != null) {
                val pvd = data.copyOfRange(16 * SECTOR, 17 * SECTOR)
                val system = String(pvd, 8, 32, Charsets.ISO_8859_1).trim { it <= ' ' }
                if (String(pvd, 1, 5, Charsets.ISO_8859_1) == "CD001") {
                    if (system == "PSP GAME") return setOf("psp")
                    if (system == "PLAYSTATION") return setOf("playstation-2")
                }
            }
        }
        return setOf("playstation-2", "psp")
    }

    /** Exactly [size] bytes inflated from raw deflate data at [start], and the input bytes it took; null otherwise. */
    private fun inflate(input: ByteArray, start: Int, length: Int, size: Int): Pair<ByteArray, Int>? {
        if (length <= 0 || start < 0 || start + length > input.size) return null
        val inflater = Inflater(true)
        return try {
            inflater.setInput(input, start, length)
            val out = ByteArray(size)
            var written = 0
            while (written < size) {
                val n = inflater.inflate(out, written, size - written)
                if (n == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break
                written += n
            }
            if (written != size) null else out to (length - inflater.remaining)
        } catch (_: DataFormatException) { null } finally { inflater.end() }
    }

    private fun validated(platforms: Set<String>) =
        ValidatedEvidence(READER_ID, READER_VERSION, platforms.sorted(), ValidatedEvidence.Status.Validated)
    private fun deferred() = ValidatedEvidence(READER_ID, READER_VERSION, emptyList(), ValidatedEvidence.Status.Deferred)
    // Not a CHD this reader can read: no evidence (Deferred is never stored), so the folder and the suffix decide as they
    // did before the reader (INV-785). A stored InvalidStructure refused a psx folder's .chd its folder's system (INV-789).
    private fun invalid() = ValidatedEvidence(READER_ID, READER_VERSION, emptyList(), ValidatedEvidence.Status.Deferred)

    private fun u32(b: ByteArray, at: Int): Long = u32be(b, at)
    private fun u32be(b: ByteArray, at: Int): Long =
        if (at < 0 || at + 4 > b.size) -1 else (0 until 4).fold(0L) { v, i -> (v shl 8) or (b[at + i].toLong() and 0xFF) }
    private fun u64(b: ByteArray, at: Int): Long =
        if (at + 8 > b.size) -1 else (0 until 8).fold(0L) { v, i -> (v shl 8) or (b[at + i].toLong() and 0xFF) }
    private fun u32le(b: ByteArray, at: Int): Long =
        if (at < 0 || at + 4 > b.size) -1 else (3 downTo 0).fold(0L) { v, i -> (v shl 8) or (b[at + i].toLong() and 0xFF) }
}
