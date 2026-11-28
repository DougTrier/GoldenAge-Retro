/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Syntax is untrusted relationship evidence, never a document identity or a platform assignment. */
internal data class DescriptorSyntax(
    val format: DescriptorSyntaxFormat,
    val locators: List<String>,
    val tracks: List<DescriptorSyntaxTrack> = emptyList(),
)

internal enum class DescriptorSyntaxFormat { Playlist, Cue, Gdi }

/** A track refers to an ordered FILE/member slot, not a fabricated provider document. */
internal data class DescriptorSyntaxTrack(val memberOrdinal: Int, val number: Int, val mode: String, val frames: Long)

internal sealed interface DescriptorSyntaxReadResult {
    data class Parsed(val syntax: DescriptorSyntax) : DescriptorSyntaxReadResult
    data object UnsupportedFormat : DescriptorSyntaxReadResult
    data object InvalidStructure : DescriptorSyntaxReadResult
    data object ReferenceIneligible : DescriptorSyntaxReadResult
    data object LimitReached : DescriptorSyntaxReadResult
}

/** Single grammar implementation for both reference discovery and the final frozen-evidence reader. */
internal object DescriptorSyntaxReader {
    fun read(displayName: String?, bytes: ByteArray): DescriptorSyntaxReadResult {
        if (bytes.size > MAX_BYTES) return DescriptorSyntaxReadResult.LimitReached
        val format = when (displayName?.substringAfterLast('.', "")?.lowercase()) {
            "m3u", "m3u8" -> DescriptorSyntaxFormat.Playlist
            "cue" -> DescriptorSyntaxFormat.Cue
            "gdi" -> DescriptorSyntaxFormat.Gdi
            else -> return DescriptorSyntaxReadResult.UnsupportedFormat
        }
        val text = try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) { return DescriptorSyntaxReadResult.InvalidStructure }
        val lines = text.lines().map { it.removeSuffix("\r") }
        if (lines.any { it.length > MAX_LINE_CHARS }) return DescriptorSyntaxReadResult.LimitReached
        return when (format) {
            DescriptorSyntaxFormat.Playlist -> playlist(lines)
            DescriptorSyntaxFormat.Cue -> cue(lines)
            DescriptorSyntaxFormat.Gdi -> gdi(lines)
        }
    }

    private fun playlist(lines: List<String>): DescriptorSyntaxReadResult {
        val locators = lines.filterNot { it.isBlank() || it.startsWith('#') }
        if (locators.isEmpty()) return DescriptorSyntaxReadResult.InvalidStructure
        validateLocators(locators)?.let { return it }
        return DescriptorSyntaxReadResult.Parsed(DescriptorSyntax(DescriptorSyntaxFormat.Playlist, locators))
    }

    private fun cue(lines: List<String>): DescriptorSyntaxReadResult {
        val locators = ArrayList<String>()
        val tracks = ArrayList<DescriptorSyntaxTrack>()
        var pending: CueTrack? = null
        var fileHasTrack = false

        fun finishTrack(): DescriptorSyntaxReadResult? {
            val track = pending ?: return null
            val frames = track.frames ?: return DescriptorSyntaxReadResult.InvalidStructure
            tracks += DescriptorSyntaxTrack(locators.lastIndex, track.number, track.mode, frames)
            fileHasTrack = true
            pending = null
            return null
        }

        for (sourceLine in lines) {
            // Indentation is syntax only; quoted locators and original-byte evidence stay unchanged.
            val line = sourceLine.trim(' ', '\t')
            if (line.isBlank()) continue
            when {
                line.startsWith("FILE ") -> {
                    finishTrack()?.let { return it }
                    if (locators.isNotEmpty() && !fileHasTrack) return DescriptorSyntaxReadResult.InvalidStructure
                    val locator = CUE_FILE.matchEntire(line)?.groupValues?.get(1)
                        ?: return DescriptorSyntaxReadResult.InvalidStructure
                    if (locators.size == MAX_MEMBERS) return DescriptorSyntaxReadResult.LimitReached
                    if (descriptorReferenceSegments(locator) == null || locator in locators) {
                        return DescriptorSyntaxReadResult.ReferenceIneligible
                    }
                    locators += locator
                    fileHasTrack = false
                }
                line.startsWith("TRACK ") -> {
                    finishTrack()?.let { return it }
                    if (locators.isEmpty()) return DescriptorSyntaxReadResult.InvalidStructure
                    val fields = CUE_TRACK.matchEntire(line)?.groupValues
                        ?: return DescriptorSyntaxReadResult.InvalidStructure
                    val number = fields[1].toIntOrNull()?.takeIf { it in 1..99 }
                        ?: return DescriptorSyntaxReadResult.InvalidStructure
                    val mode = fields[2].takeIf { it in CUE_MODES } ?: return DescriptorSyntaxReadResult.InvalidStructure
                    if (tracks.size == MAX_TRACKS) return DescriptorSyntaxReadResult.LimitReached
                    if (tracks.lastOrNull()?.number?.let { it >= number } == true) return DescriptorSyntaxReadResult.InvalidStructure
                    pending = CueTrack(number, mode, null)
                }
                line.startsWith("INDEX ") -> {
                    val track = pending ?: return DescriptorSyntaxReadResult.InvalidStructure
                    val fields = CUE_INDEX.matchEntire(line)?.groupValues ?: return DescriptorSyntaxReadResult.InvalidStructure
                    val index = fields[1].toInt()
                    val at = cueTime(fields[2], fields[3], fields[4]) ?: return DescriptorSyntaxReadResult.InvalidStructure
                    // Index numbers rise within a track. INDEX 00 (a pregap) may only precede INDEX 01; INDEX 02 and later
                    // may only follow it. The track's start is its INDEX 01, as before (INV-790).
                    if (index <= track.lastIndex || (index > 1 && track.frames == null)) return DescriptorSyntaxReadResult.InvalidStructure
                    pending = if (index == 1) track.copy(frames = at, lastIndex = 1) else track.copy(lastIndex = index)
                }
                // Standard commands every multi-track sheet uses are syntax only: checked, bounded by the line limit, and
                // ignored. CDTEXTFILE names a file that is never read or treated as a member (INV-790).
                CUE_TRACK_ONLY.any { it.matches(line) } -> if (pending == null) return DescriptorSyntaxReadResult.InvalidStructure
                CUE_GAP.matchEntire(line)?.let { cueTime(it.groupValues[1], it.groupValues[2], it.groupValues[3]) } != null ->
                    if (pending == null) return DescriptorSyntaxReadResult.InvalidStructure
                CUE_ANYWHERE.any { it.matches(line) } -> Unit
                else -> return DescriptorSyntaxReadResult.UnsupportedFormat
            }
        }
        finishTrack()?.let { return it }
        if (locators.isEmpty() || tracks.isEmpty() || !fileHasTrack) return DescriptorSyntaxReadResult.InvalidStructure
        return DescriptorSyntaxReadResult.Parsed(DescriptorSyntax(DescriptorSyntaxFormat.Cue, locators.toList(), tracks.toList()))
    }

    private fun gdi(lines: List<String>): DescriptorSyntaxReadResult {
        val source = lines.dropLastWhile { it.isEmpty() }
        if (source.isEmpty() || source.any { it.isBlank() }) return DescriptorSyntaxReadResult.InvalidStructure
        val count = source.first().takeIf { GDI_COUNT.matches(it) }?.toIntOrNull()?.takeIf { it in 3..MAX_MEMBERS }
            ?: return DescriptorSyntaxReadResult.InvalidStructure
        if (source.size != count + 1) return DescriptorSyntaxReadResult.InvalidStructure
        val locators = ArrayList<String>(count)
        val tracks = ArrayList<DescriptorSyntaxTrack>(count)
        var previousLba = -1L
        for (index in 1..count) {
            val fields = source[index].trim().split(GDI_DELIMITER)
            if (fields.size != 6) return DescriptorSyntaxReadResult.InvalidStructure
            val number = fields[0].toIntOrNull()
            val lba = fields[1].toLongOrNull()
            val type = fields[2]
            val sector = fields[3]
            if (number != index || lba == null || lba < 0L || lba <= previousLba || type !in setOf("0", "4") ||
                sector !in (if (type == "0") setOf("2352") else setOf("2048", "2352")) || fields[5] != "0" ||
                (index == 1 && lba != 0L) || (index == 3 && lba != 45_000L)) {
                return DescriptorSyntaxReadResult.InvalidStructure
            }
            val locator = fields[4]
            if (descriptorReferenceSegments(locator) == null || locator in locators) return DescriptorSyntaxReadResult.ReferenceIneligible
            locators += locator
            tracks += DescriptorSyntaxTrack(index - 1, index, "GDI-$type-$sector", lba)
            previousLba = lba
        }
        if (!tracks.last().mode.startsWith("GDI-4-")) return DescriptorSyntaxReadResult.InvalidStructure
        return DescriptorSyntaxReadResult.Parsed(DescriptorSyntax(DescriptorSyntaxFormat.Gdi, locators.toList(), tracks.toList()))
    }

    private fun validateLocators(locators: List<String>): DescriptorSyntaxReadResult? = when {
        locators.size > MAX_MEMBERS -> DescriptorSyntaxReadResult.LimitReached
        locators.distinct().size != locators.size || locators.any { descriptorReferenceSegments(it) == null } ->
            DescriptorSyntaxReadResult.ReferenceIneligible
        else -> null
    }

    private data class CueTrack(val number: Int, val mode: String, val frames: Long?, val lastIndex: Int = -1)

    /** mm:ss:ff as frames, within the bounds INDEX always had; null when out of range. */
    private fun cueTime(minutes: String, seconds: String, frames: String): Long? {
        val m = minutes.toLongOrNull()?.takeIf { it <= 9_999L } ?: return null
        val s = seconds.toLongOrNull()?.takeIf { it < 60L } ?: return null
        val f = frames.toLongOrNull()?.takeIf { it < 75L } ?: return null
        return (m * 60L + s) * 75L + f
    }
    private const val MAX_BYTES = 1_048_576
    private const val MAX_LINE_CHARS = 8_192
    private const val MAX_MEMBERS = 64
    private const val MAX_TRACKS = 4_096
    private val CUE_FILE = Regex("FILE \"([^\"]+)\" BINARY")
    // One or two digits: "TRACK 1" as some rippers write it (one of Doug's PC Engine CD sets, 2026-11-04) reads as
    // "TRACK 01". libcue takes any run of digits with no range check; here the number stays 1..99 and rising (INV-806).
    private val CUE_TRACK = Regex("TRACK ([0-9]{1,2}) ([A-Z0-9/]+)")
    private val CUE_INDEX = Regex("INDEX ([0-9]{1,2}) ([0-9]{2,4}):([0-9]{2}):([0-9]{2})")
    private val CUE_GAP = Regex("(?:PREGAP|POSTGAP) ([0-9]{2,4}):([0-9]{2}):([0-9]{2})")
    private val CUE_TRACK_ONLY = listOf(Regex("FLAGS( (DCP|4CH|PRE|SCMS))+"), Regex("ISRC [A-Z0-9]{12}"))
    private val CUE_TEXT = "(\"[^\"]*\"|[^\"\\s][^\"]*)"
    private val CUE_ANYWHERE = listOf(Regex("REM( .*)?"), Regex("CATALOG [0-9]{13}"),
        Regex("(TITLE|PERFORMER|SONGWRITER|CDTEXTFILE) $CUE_TEXT"))
    private val CUE_MODES = setOf("AUDIO", "MODE1/2048", "MODE1/2352", "MODE2/2336", "MODE2/2352", "CDI/2336", "CDI/2352")
    private val GDI_COUNT = Regex("[0-9]{1,2}")
    private val GDI_DELIMITER = Regex("[ \\t]+")
}

/** Strict local subset: no drive/URI scheme, traversal, empty segment or more than eight segments. */
internal fun descriptorReferenceSegments(locator: String): List<String>? {
    if (locator.isBlank() || locator.length > 8_192 || locator.contains('\\') || locator.contains('\u0000') ||
        Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(locator)) return null
    val segments = locator.split('/')
    return segments.takeIf { it.size <= 8 && it.all { segment -> segment.isNotBlank() && segment != "." && segment != ".." } }
}
