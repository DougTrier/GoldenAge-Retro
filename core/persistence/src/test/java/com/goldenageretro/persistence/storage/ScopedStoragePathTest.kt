/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lexical path admission only. These are model tests: they never stand in for remote symlink/referral behavior,
 * runtime containment or a qualified NAS filesystem.
 */
class ScopedStoragePathTest {
    private fun refused(reason: StoragePathAdmission.Reason, index: Int) = StoragePathAdmission.Refused(reason, index)

    private fun admitted(segments: List<String>): ScopedStoragePath {
        val result = ScopedStoragePath.admit(segments)
        assertTrue("expected admission, got $result", result is StoragePathAdmission.Admitted)
        return (result as StoragePathAdmission.Admitted).path
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test fun acceptedNamesKeepEveryOriginalByte() {
        val names = listOf("Roms", " Leading space", "Café (Rev 1) %2e%2e", "ゲーム", "disc.1.cue", "😀")
        val path = admitted(names)
        assertEquals("accepted segments are stored unchanged", names, path.segments)
        names.forEachIndexed { index, name ->
            assertArrayEquals("segment $index keeps its exact UTF-8 bytes", name.toByteArray(Charsets.UTF_8),
                path.utf8Segments()[index])
        }
        assertEquals("the same bytes admitted from the wire are the same path", StoragePathAdmission.Admitted(path),
            ScopedStoragePath.admitUtf8(names.map { it.toByteArray(Charsets.UTF_8) }))
    }

    @Test fun dotSegmentsAreRefusedAsTraversalAtEveryPosition() {
        assertEquals("`..` at index 0 is refused as traversal", refused(StoragePathAdmission.Reason.DotSegment, 0),
            ScopedStoragePath.admit(listOf("..", "roms")))
        assertEquals("`..` in the middle is refused as traversal", refused(StoragePathAdmission.Reason.DotSegment, 1),
            ScopedStoragePath.admit(listOf("roms", "..", "bios")))
        assertEquals("`.` at the end is refused", refused(StoragePathAdmission.Reason.DotSegment, 2),
            ScopedStoragePath.admit(listOf("roms", "snes", ".")))
        assertEquals("the first failing segment is reported", refused(StoragePathAdmission.Reason.DotSegment, 1),
            ScopedStoragePath.admit(listOf("ok", "..", "a/b")))
    }

    @Test fun absolutePathsAndEmptySegmentsAreRefused() {
        assertEquals("a leading empty segment is an absolute path", refused(StoragePathAdmission.Reason.Absolute, 0),
            ScopedStoragePath.admit(listOf("", "roms")))
        assertEquals("an inner empty segment is refused", refused(StoragePathAdmission.Reason.EmptySegment, 1),
            ScopedStoragePath.admit(listOf("roms", "", "game.sfc")))
        assertEquals("a trailing empty segment is refused", refused(StoragePathAdmission.Reason.EmptySegment, 1),
            ScopedStoragePath.admit(listOf("roms", "")))
        assertEquals("no segments is not a copy path", refused(StoragePathAdmission.Reason.NoSegments, -1),
            ScopedStoragePath.admit(emptyList()))
    }

    @Test fun controlCharactersAreRefused() {
        listOf("a\u0000b", "tab\there", "del\u007F", "next\u0085line", "c1\u009F").forEach { name ->
            assertEquals("control character in ${name.length}-unit name", refused(
                StoragePathAdmission.Reason.ControlCharacter, 1), ScopedStoragePath.admit(listOf("roms", name)))
        }
    }

    @Test fun separatorsAndColonsAreRefused() {
        assertEquals("slash", refused(StoragePathAdmission.Reason.Separator, 0), ScopedStoragePath.admit(listOf("a/b")))
        assertEquals("backslash", refused(StoragePathAdmission.Reason.Separator, 0),
            ScopedStoragePath.admit(listOf("a\\b")))
        assertEquals("drive prefix", refused(StoragePathAdmission.Reason.Colon, 0),
            ScopedStoragePath.admit(listOf("C:")))
        assertEquals("alternate data stream", refused(StoragePathAdmission.Reason.Colon, 1),
            ScopedStoragePath.admit(listOf("roms", "game.sfc:stream")))
    }

    @Test fun trailingDotAndSpaceAliasesAreRefused() {
        listOf("game.", "game ", "game. ", "...").forEach { name ->
            assertEquals("trailing alias of `$name`", refused(StoragePathAdmission.Reason.TrailingAlias, 0),
                ScopedStoragePath.admit(listOf(name)))
        }
        assertEquals("inner dots and spaces are ordinary", listOf("game.cue", "a b", " lead"),
            admitted(listOf("game.cue", "a b", " lead")).segments)
    }

    @Test fun decomposedNamesAreRefusedNotNormalized() {
        assertEquals("decomposed name is refused, not normalized", refused(StoragePathAdmission.Reason.NotNfc, 0),
            ScopedStoragePath.admit(listOf("Café")))
        assertEquals("decomposed Hangul is refused", refused(StoragePathAdmission.Reason.NotNfc, 0),
            ScopedStoragePath.admit(listOf("가")))
        assertEquals("the composed form is accepted unchanged", listOf("Café"),
            admitted(listOf("Café")).segments)
    }

    @Test fun loneSurrogatesAreRefused() {
        listOf("a\uD800", "\uDC00b", "\uD800\uD800").forEach { name ->
            assertEquals("ill-formed UTF-16", refused(StoragePathAdmission.Reason.IllFormedUtf16, 0),
                ScopedStoragePath.admit(listOf(name)))
        }
    }

    @Test fun wireUtf8IsDecodedStrictlyAndKeptExactly() {
        assertEquals("overlong slash is refused as ill-formed", refused(StoragePathAdmission.Reason.IllFormedUtf8, 1),
            ScopedStoragePath.admitUtf8(listOf(bytes(0x61), bytes(0xC0, 0xAF))))
        assertEquals("encoded surrogate is refused", refused(StoragePathAdmission.Reason.IllFormedUtf8, 0),
            ScopedStoragePath.admitUtf8(listOf(bytes(0xED, 0xA0, 0x80))))
        assertEquals("truncated sequence is refused", refused(StoragePathAdmission.Reason.IllFormedUtf8, 0),
            ScopedStoragePath.admitUtf8(listOf(bytes(0xE3, 0x81))))
        assertEquals("lone continuation byte is refused", refused(StoragePathAdmission.Reason.IllFormedUtf8, 0),
            ScopedStoragePath.admitUtf8(listOf(bytes(0x80))))
        assertEquals("invalid byte is refused", refused(StoragePathAdmission.Reason.IllFormedUtf8, 0),
            ScopedStoragePath.admitUtf8(listOf(bytes(0x61, 0xFF))))
        assertEquals("well-formed `..` still meets the traversal rule",
            refused(StoragePathAdmission.Reason.DotSegment, 0), ScopedStoragePath.admitUtf8(listOf(bytes(0x2E, 0x2E))))
        val accented = bytes(0x43, 0x61, 0x66, 0xC3, 0xA9)
        val result = ScopedStoragePath.admitUtf8(listOf(accented))
        assertTrue("valid multibyte UTF-8 is admitted", result is StoragePathAdmission.Admitted)
        assertArrayEquals("its bytes are kept", accented,
            (result as StoragePathAdmission.Admitted).path.utf8Segments().single())
    }

    @Test fun segmentByteBoundIsExact() {
        assertEquals(255, admitted(listOf("a".repeat(255))).utf8Length)
        assertEquals("256 ASCII bytes", refused(StoragePathAdmission.Reason.SegmentTooLong, 0),
            ScopedStoragePath.admit(listOf("a".repeat(256))))
        assertEquals(255, admitted(listOf("é".repeat(127) + "a")).utf8Length)
        assertEquals("128 two-byte characters", refused(StoragePathAdmission.Reason.SegmentTooLong, 0),
            ScopedStoragePath.admit(listOf("é".repeat(128))))
        assertEquals(255, admitted(listOf("ゲ".repeat(85))).utf8Length)
        assertEquals("85 three-byte characters plus one", refused(StoragePathAdmission.Reason.SegmentTooLong, 1),
            ScopedStoragePath.admit(listOf("roms", "ゲ".repeat(85) + "a")))
        assertEquals("256 wire bytes", refused(StoragePathAdmission.Reason.SegmentTooLong, 0),
            ScopedStoragePath.admitUtf8(listOf(ByteArray(256) { 0x61 })))
        assertEquals("an oversized segment is reported before a later control character",
            refused(StoragePathAdmission.Reason.SegmentTooLong, 0),
            ScopedStoragePath.admit(listOf("\u0000" + "a".repeat(255))))
    }

    @Test fun segmentCountBoundIsExact() {
        assertEquals(64, admitted(List(64) { "s" }).segments.size)
        assertEquals("65 segments", refused(StoragePathAdmission.Reason.TooManySegments, -1),
            ScopedStoragePath.admit(List(65) { "s" }))
        assertEquals("65 wire segments", refused(StoragePathAdmission.Reason.TooManySegments, -1),
            ScopedStoragePath.admitUtf8(List(65) { bytes(0x73) }))
        assertEquals("no wire segments", refused(StoragePathAdmission.Reason.NoSegments, -1),
            ScopedStoragePath.admitUtf8(emptyList()))
    }

    @Test fun totalPathBoundCountsSeparatorsAndIsExact() {
        val base = List(15) { "a".repeat(255) } + "b".repeat(254)
        assertEquals("4096 bytes including separators", 4096, admitted(base + "c").utf8Length)
        assertEquals("4097 bytes", refused(StoragePathAdmission.Reason.PathTooLong, -1),
            ScopedStoragePath.admit(base + "cc"))
    }

    @Test fun returnedBytesAreCopies() {
        val path = admitted(listOf("game.sfc"))
        path.utf8Segments().single()[0] = 0x2E
        assertArrayEquals("caller changes never reach the path", "game.sfc".toByteArray(Charsets.UTF_8),
            path.utf8Segments().single())
        assertFalse("names stay out of text", path.toString().contains("game"))
    }

    @Test fun comparisonKeysFollowOnlyTheSuppliedPolicy() {
        val upper = admitted(listOf("Roms", "Mario.SFC"))
        val lower = admitted(listOf("roms", "mario.sfc"))
        assertFalse("exact names differ", upper.comparisonKey(StorageNameComparison.Exact) ==
            lower.comparisonKey(StorageNameComparison.Exact))
        assertEquals("case-insensitive keys collide", upper.comparisonKey(StorageNameComparison.CaseInsensitive),
            lower.comparisonKey(StorageNameComparison.CaseInsensitive))
        assertEquals("the over-approximation folds sharp s", admitted(listOf("Straße"))
            .comparisonKey(StorageNameComparison.CaseInsensitive),
            admitted(listOf("STRASSE")).comparisonKey(StorageNameComparison.CaseInsensitive))
        assertNull("unqualified has no key", upper.comparisonKey(StorageNameComparison.Unqualified))
        assertEquals("the stored path itself is never folded", listOf("Roms", "Mario.SFC"), upper.segments)
    }

    @Test fun orderIsUnsignedBytesThenLength() {
        val accented = admitted(listOf("é"))
        val plain = admitted(listOf("z"))
        assertTrue("UTF-8 lead bytes sort after ASCII", plain < accented)
        assertTrue("a prefix sorts first", admitted(listOf("a")) < admitted(listOf("a", "b")))
        assertEquals("equal paths compare equal", 0, admitted(listOf("a", "b")).compareTo(admitted(listOf("a", "b"))))
    }
}
