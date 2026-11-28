/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Baseline 1046 (stress): the scan reads every file in a person's folders, damaged ones included. The ROM header readers
 * and the sheet/playlist reader answer any bytes, any declared length, with a result; they never throw, and a sheet's
 * members are never a path out of its folder.
 */
class ScannerInputFuzz1046Test {
    private val readers: List<Pair<String, (ByteArray, Long) -> Any>> = listOf(
        "GameBoy" to { b, n -> GameBoyHeaderReader.read(b, n) },
        "Gba" to { b, n -> GbaHeaderReader.read(b, n) },
        "Nes" to { b, n -> NesHeaderReader.read(b, n) },
        "Snes" to { b, n -> SnesHeaderReader.read(b, n) },
    )

    @Test fun headerReadersAnswerAnyBytesAndLengthNeverThrow() {
        val lengths = longArrayOf(-1, 0, 1, 16, 0x150, 0x8000, Long.MAX_VALUE, Long.MIN_VALUE)
        for (seed in 0L until 4_000L) {
            val random = Random(seed)
            val prefix = random.nextBytes(random.nextInt(0, if (seed % 7 == 0L) 70_000 else 0x300))
            val total = if (random.nextBoolean()) lengths[random.nextInt(lengths.size)] else prefix.size.toLong()
            for ((name, read) in readers) {
                try { read(prefix, total) } catch (error: Throwable) {
                    fail("seed $seed: $name threw ${error.javaClass.simpleName} for ${prefix.size} bytes, length $total")
                }
            }
        }
    }

    private fun safe(members: List<List<String>>, seed: Long, text: String) {
        assertTrue("seed $seed: at most 64 members", members.size <= 64)
        assertEquals("seed $seed: each member once", members.size, members.map { it.joinToString("/") }.toSet().size)
        for (segments in members) {
            assertTrue("seed $seed: a member has a name", segments.isNotEmpty())
            // The reader's grammar: no drive ("C:"), no scheme ("x://"), no traversal or empty segment.
            assertTrue("seed $seed: no drive in '${segments.first()}'", !Regex("^[A-Za-z]:").containsMatchIn(segments.first()))
            assertTrue("seed $seed: no scheme in $segments", !segments.joinToString("/").contains("://"))
            for (segment in segments) {
                assertTrue("seed $seed: '$segment' from '${text.take(80)}' stays in its folder",
                    segment.isNotEmpty() && segment != "." && segment != ".." && '/' !in segment && '\\' !in segment &&
                        segment.none { it.code < 32 })
            }
        }
    }

    @Test fun sheetsAndPlaylistsAreReadSafelyOrRefusedNeverThrown() {
        val names = listOf("Game.cue", "Game.gdi", "Game.m3u", "Game.m3u8", "GAME.CUE")
        val pieces = listOf("FILE \"", "\" BINARY\r\n", "  TRACK 01 MODE2/2352\n", "    INDEX 01 00:00:00\n", "../", "..\\",
            "C:\\", "/abs/", "file://", "http://x/", "Disc 1.chd\n", "\u0000", "\uFEFF", "\"", "\r", "\n", "%2e%2e/", "1 0 4 2352 ",
            "Track01.bin 0\n", "#EXTM3U\n", "a".repeat(300))
        for (seed in 0L until 6_000L) {
            val random = Random(seed)
            val text = buildString { repeat(random.nextInt(0, 40)) { append(pieces.random(random)) } }
            val bytes = if (seed % 5 == 0L) random.nextBytes(random.nextInt(0, 4_000)) else text.toByteArray()
            val name = names.random(random)
            val members = try { DescriptorMembers.of(name, bytes) } catch (error: Throwable) {
                fail("seed $seed: $name threw ${error.javaClass.simpleName}"); null
            } ?: continue
            safe(members, seed, text)
        }
    }

    @Test fun traversalInASheetIsNeverAMember() {
        for (line in listOf("FILE \"../../Android/data/x.bin\" BINARY", "FILE \"C:\\games\\x.bin\" BINARY",
            "FILE \"/sdcard/x.bin\" BINARY", "FILE \"file:///x.bin\" BINARY", "FILE \"a/../../x.bin\" BINARY")) {
            val members = DescriptorMembers.of("Game.cue", "$line\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00\n".toByteArray())
            if (members != null) safe(members, -1, line)
        }
    }
}
