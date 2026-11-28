/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.StoragePathAdmission.Reason
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Collections
import java.util.Locale

/**
 * How one source compares names, supplied by that source's qualified contract. It is never inferred from a NAS
 * brand or a probe. [Unqualified] has no comparison key, so collisions cannot be ruled out and its copies are
 * never eligible (INV-102).
 */
enum class StorageNameComparison { Exact, CaseInsensitive, Unqualified }

/** Lexical admission of one scoped path; [Refused] names the first failing rule and segment (-1 for the path). */
sealed interface StoragePathAdmission {
    /** Every rule passed; [path] holds the caller's segments unchanged. */
    data class Admitted(val path: ScopedStoragePath) : StoragePathAdmission

    /** The first failing [reason]; [segmentIndex] is the failing segment, or -1 for a whole-path rule. */
    data class Refused(val reason: Reason, val segmentIndex: Int) : StoragePathAdmission

    /** Each rule stays distinct; none is repaired by trimming, decoding or normalizing the caller's name. */
    enum class Reason {
        NoSegments, TooManySegments, PathTooLong, SegmentTooLong, IllFormedUtf16, IllFormedUtf8, Absolute,
        EmptySegment, DotSegment, ControlCharacter, Separator, Colon, TrailingAlias, NotNfc,
    }
}

/**
 * Original ordered name segments below one configured source root, never a concatenated URL or executable path.
 * Every accepted segment is kept exactly: no percent decoding, trimming, resolution or case/normalization change.
 *
 * SECURITY: this is a lexical model only (INV-01/05/102). The caller must still refuse referrals, symlinks and
 * reparse transitions and verify runtime containment; nothing here detects them or qualifies a NAS filesystem.
 */
class ScopedStoragePath private constructor(segments: List<String>) : Comparable<ScopedStoragePath> {
    /** The accepted segments, unchanged and unmodifiable. */
    val segments: List<String> = Collections.unmodifiableList(segments.toList())
    private val utf8: List<ByteArray> = this.segments.map { it.toByteArray(Charsets.UTF_8) }

    /** Fresh copies of the exact UTF-8 bytes of each segment. */
    fun utf8Segments(): List<ByteArray> = utf8.map { it.copyOf() }

    /** UTF-8 bytes of the segments plus one separator byte between neighbours. */
    val utf8Length: Int = utf8.sumOf { it.size } + this.segments.size - 1

    /**
     * Collision key under one source's comparison, or null when [StorageNameComparison.Unqualified]. The case-folded
     * key uses full root-locale case mapping and deliberately over-approximates (for example `ß` and `SS` collide):
     * it prefers refusing a pair a server keeps apart. It is not a qualification of any server's own case table.
     */
    fun comparisonKey(names: StorageNameComparison): List<String>? = when (names) {
        StorageNameComparison.Exact -> segments
        StorageNameComparison.CaseInsensitive -> segments.map {
            Normalizer.normalize(it.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)
        }
        StorageNameComparison.Unqualified -> null
    }

    /** Stable order: segment by segment over unsigned UTF-8 bytes, then the shorter path first. Never input order. */
    override fun compareTo(other: ScopedStoragePath): Int {
        val common = minOf(utf8.size, other.utf8.size)
        val differing = (0 until common).firstOrNull { compareUnsigned(utf8[it], other.utf8[it]) != 0 }
        return if (differing == null) {
            utf8.size.compareTo(other.utf8.size)
        } else {
            compareUnsigned(utf8[differing], other.utf8[differing])
        }
    }

    override fun equals(other: Any?): Boolean = other is ScopedStoragePath && segments == other.segments

    override fun hashCode(): Int = segments.hashCode()

    /** SECURITY: private names stay out of logs and exception text; only the shape is shown. */
    override fun toString(): String = "ScopedStoragePath(${segments.size} segments, $utf8Length bytes)"

    /** Reviewed admission bounds (limits, not benchmarks) and the only ways to create a path. */
    companion object {
        const val MAX_SEGMENTS = 64
        const val MAX_SEGMENT_UTF8_BYTES = 255
        const val MAX_PATH_UTF8_BYTES = 4096

        /** Admits caller strings exactly as given, or names the first rule they break. */
        fun admit(segments: List<String>): StoragePathAdmission {
            val owned = if (segments.size > MAX_SEGMENTS) emptyList() else segments.toList()
            val refusal = countRefusal(segments.size)
                ?: owned.indices.firstNotNullOfOrNull { index -> segmentRefusal(owned[index], index) }
                ?: pathLengthRefusal(owned)
            return refusal ?: StoragePathAdmission.Admitted(ScopedStoragePath(owned))
        }

        /**
         * Admits wire UTF-8 bytes. Each array is copied (at most one byte past the segment bound, so work stays
         * bounded) before a strict decode that refuses malformed, overlong and encoded-surrogate input instead of
         * substituting a replacement character; the decoded text must re-encode to the identical bytes.
         */
        fun admitUtf8(segments: List<ByteArray>): StoragePathAdmission {
            val owned = if (segments.size > MAX_SEGMENTS) emptyList() else {
                segments.map { it.copyOf(minOf(it.size, MAX_SEGMENT_UTF8_BYTES + 1)) }
            }
            val decoded = owned.map { decodeStrict(it) }
            val refusal = countRefusal(segments.size) ?: owned.indices.firstNotNullOfOrNull { index ->
                when {
                    owned[index].size > MAX_SEGMENT_UTF8_BYTES -> refused(Reason.SegmentTooLong, index)
                    decoded[index] == null -> refused(Reason.IllFormedUtf8, index)
                    else -> null
                }
            }
            return refusal ?: admit(decoded.filterNotNull())
        }

        private fun refused(reason: Reason, index: Int) = StoragePathAdmission.Refused(reason, index)

        private fun countRefusal(count: Int): StoragePathAdmission.Refused? = when {
            count == 0 -> refused(Reason.NoSegments, -1)
            count > MAX_SEGMENTS -> refused(Reason.TooManySegments, -1)
            else -> null
        }

        /**
         * First failing rule in the contract's fixed order: encoding shape, then name rules, then canonical form.
         * The UTF-16 length check comes first so every later scan is bounded.
         */
        private fun segmentRefusal(segment: String, index: Int): StoragePathAdmission.Refused? =
            (shapeReason(segment) ?: nameReason(segment, index) ?: formReason(segment))?.let { refused(it, index) }

        private fun shapeReason(segment: String): Reason? = when {
            segment.length > MAX_SEGMENT_UTF8_BYTES -> Reason.SegmentTooLong
            !wellFormedUtf16(segment) -> Reason.IllFormedUtf16
            else -> null
        }

        /** SECURITY: traversal, separators, stream/drive colons and aliasing trailing characters (INV-01/102). */
        private fun nameReason(segment: String, index: Int): Reason? = when {
            segment.isEmpty() && index == 0 -> Reason.Absolute
            segment.isEmpty() -> Reason.EmptySegment
            segment == "." || segment == ".." -> Reason.DotSegment
            segment.any { it.isISOControl() } -> Reason.ControlCharacter
            segment.any { it == '/' || it == '\\' } -> Reason.Separator
            ':' in segment -> Reason.Colon
            segment.endsWith('.') || segment.endsWith(' ') -> Reason.TrailingAlias
            else -> null
        }

        private fun formReason(segment: String): Reason? = when {
            !Normalizer.isNormalized(segment, Normalizer.Form.NFC) -> Reason.NotNfc
            segment.toByteArray(Charsets.UTF_8).size > MAX_SEGMENT_UTF8_BYTES -> Reason.SegmentTooLong
            else -> null
        }

        private fun pathLengthRefusal(segments: List<String>): StoragePathAdmission.Refused? {
            val total = segments.sumOf { it.toByteArray(Charsets.UTF_8).size } + segments.size - 1
            return if (total > MAX_PATH_UTF8_BYTES) refused(Reason.PathTooLong, -1) else null
        }

        /** A high surrogate must be followed by a low one; a lone low surrogate is never valid. */
        private fun wellFormedUtf16(text: String): Boolean {
            var index = 0
            var valid = true
            while (valid && index < text.length) {
                val unit = text[index]
                valid = if (unit.isHighSurrogate()) {
                    index + 1 < text.length && text[index + 1].isLowSurrogate()
                } else {
                    !unit.isLowSurrogate()
                }
                index += if (unit.isHighSurrogate()) 2 else 1
            }
            return valid
        }

        /** Coder results, not exceptions, report malformed input; UTF-8 never needs more UTF-16 units than bytes. */
        private fun decodeStrict(bytes: ByteArray): String? {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val input = ByteBuffer.wrap(bytes)
            val output = CharBuffer.allocate(bytes.size)
            val complete = !decoder.decode(input, output, true).isError && !decoder.flush(output).isError &&
                !input.hasRemaining()
            // The statement form keeps Buffer.flip's older non-covariant return out of the expression.
            output.flip()
            val text = if (complete) output.toString() else null
            return text?.takeIf { it.toByteArray(Charsets.UTF_8).contentEquals(bytes) }
        }
    }
}

private const val BYTE_MASK = 0xFF

/** Lexicographic over unsigned bytes, then the shorter array first. */
private fun compareUnsigned(left: ByteArray, right: ByteArray): Int {
    val common = minOf(left.size, right.size)
    val differing = (0 until common).firstOrNull { left[it] != right[it] }
    return if (differing == null) {
        left.size.compareTo(right.size)
    } else {
        (left[differing].toInt() and BYTE_MASK).compareTo(right[differing].toInt() and BYTE_MASK)
    }
}
