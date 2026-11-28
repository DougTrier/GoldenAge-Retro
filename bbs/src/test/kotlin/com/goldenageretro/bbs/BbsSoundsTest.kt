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

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-213 (IMPLEMENTATION-BASELINE-72): each sound is what the telephone network defined, checked by listening to it
 * the way a decoder would — a Goertzel filter per frequency — rather than by reading the code back.
 */
class BbsSoundsTest {
    private val rate = BbsSounds.RATE

    /** Relative power of [hz] in samples [from] until [to]. */
    private fun power(s: ShortArray, hz: Double, from: Int, to: Int): Double {
        val k = 2 * cos(2 * PI * hz / rate)
        var a = 0.0
        var b = 0.0
        for (i in from until to) { val c = s[i] / 32768.0 + k * a - b; b = a; a = c }
        return (a * a + b * b - k * a * b) / (to - from).toDouble() / (to - from)
    }

    private fun ms(ms: Int) = ms * rate / 1000

    private fun rms(s: ShortArray, from: Int, to: Int) = sqrt((from until to).sumOf { (s[it] / 32768.0).let { v -> v * v } } / (to - from))

    /** The strongest of [candidates] in the window, and how much stronger it is than the next. */
    private fun strongest(s: ShortArray, candidates: DoubleArray, from: Int, to: Int): Pair<Int, Double> {
        val p = candidates.map { power(s, it, from, to) }
        val order = p.indices.sortedByDescending { p[it] }
        return order[0] to p[order[0]] / p[order[1]]
    }

    @Test fun keypadTonesDecodeBackToTheirDigits() {
        val digits = "5551234#"
        val s = BbsSounds.dtmf(digits)
        val step = ms(BbsSounds.DTMF_TONE_MS + BbsSounds.DTMF_GAP_MS)
        val heard = digits.indices.map { d ->
            val from = d * step + ms(10)
            val to = d * step + ms(BbsSounds.DTMF_TONE_MS - 10)
            val (row, rowMargin) = strongest(s, BbsSounds.DTMF_ROWS, from, to)
            val (col, colMargin) = strongest(s, BbsSounds.DTMF_COLUMNS, from, to)
            assertTrue("digit $d is clearly one row and one column: $rowMargin, $colMargin", rowMargin > 20 && colMargin > 20)
            BbsSounds.DTMF_KEYS[row * 4 + col]
        }.joinToString("")
        assertEquals(digits, heard)
        assertTrue("silent between digits", rms(s, ms(BbsSounds.DTMF_TONE_MS + 10), ms(BbsSounds.DTMF_TONE_MS + 50)) < 1e-4)
    }

    @Test fun busyIsFourEightyAndSixTwentyHalfASecondOnHalfOff() {
        val s = BbsSounds.busy(2)
        assertEquals(ms(2_000), s.size)
        for (cycle in 0 until 2) {
            val on = cycle * ms(1_000)
            val onPower = power(s, BbsSounds.BUSY_LOW, on + ms(50), on + ms(450))
            assertTrue("480 Hz while on", onPower > 100 * power(s, BbsSounds.RINGBACK_LOW, on + ms(50), on + ms(450)))
            assertTrue("620 Hz while on", power(s, BbsSounds.BUSY_HIGH, on + ms(50), on + ms(450)) > 100 * power(s, 350.0, on + ms(50), on + ms(450)))
            assertTrue("silent while off", rms(s, on + ms(510), on + ms(990)) < 1e-4)
        }
    }

    @Test fun ringbackIsFourFortyAndFourEightyTwoOnFourOff() {
        val s = BbsSounds.ringback()
        assertEquals(ms(6_000), s.size)
        assertTrue(power(s, 440.0, ms(100), ms(1_900)) > 100 * power(s, 620.0, ms(100), ms(1_900)))
        assertTrue(power(s, 480.0, ms(100), ms(1_900)) > 100 * power(s, 350.0, ms(100), ms(1_900)))
        assertTrue(rms(s, ms(2_010), ms(5_990)) < 1e-4)
        val dial = BbsSounds.dial(1_000)
        assertTrue(power(dial, 350.0, ms(100), ms(900)) > 100 * power(dial, 480.0, ms(100), ms(900)))
    }

    @Test fun theHandshakeOpensWithTheV8AnswerToneAndItsPhaseReversals() {
        val s = BbsSounds.handshake()
        val (tone, margin) = strongest(s, doubleArrayOf(2_100.0, 1_800.0, 1_650.0, 980.0, 440.0), ms(100), ms(400))
        assertEquals("2100 Hz first", 0, tone)
        assertTrue(margin > 100)
        // A phase reversal: the tone just after 450 ms is the negative of the tone continued from just before it.
        fun correlation(at: Int): Double {
            val n = ms(2)
            var sum = 0.0
            for (i in 0 until n) {
                val t = (at + i).toDouble() / rate
                sum += s[at + i] * sin(2 * PI * BbsSounds.ANSAM_HZ * t)
            }
            return sum
        }
        val before = correlation(ms(440))
        val after = correlation(ms(460))
        assertTrue("reversed at 450 ms: $before then $after", before * after < 0)
        assertTrue("not reversed within a segment", correlation(ms(300)) * correlation(ms(400)) > 0)
        // 15 Hz amplitude modulation: the envelope swings about ±20%.
        val envelope = (0 until 20).map { rms(s, ms(1_000) + it * ms(3), ms(1_000) + it * ms(3) + ms(3)) }
        val swing = envelope.max() / envelope.min()
        assertTrue("the envelope moves by about 1.2/0.8: $swing", swing in 1.3..1.7)
        assertEquals("answer, pause, chirps, pause, hiss: 5.71 s", ms(2_700 + 150 + 1_260 + 100 + 1_500), s.size)
    }

    @Test fun everySoundStaysAtMinusTwelveDbAndStartsAndEndsWithoutAClick() {
        val limit = (BbsSounds.PEAK * Short.MAX_VALUE).toInt()
        for ((name, s) in listOf("dial" to BbsSounds.dial(500), "dtmf" to BbsSounds.dtmf("0"), "ringback" to BbsSounds.ringback(),
            "busy" to BbsSounds.busy(1), "handshake" to BbsSounds.handshake())) {
            assertTrue("$name peaks at -12 dBFS", s.all { abs(it.toInt()) <= limit })
            assertTrue("$name starts from silence", abs(s.first().toInt()) < 50 && abs(s[1].toInt()) < 200)
            assertTrue("$name ends in silence", abs(s.last().toInt()) < 50)
        }
    }

    @Test fun theSameSoundIsTheSameEveryTime() {
        assertArrayEquals(BbsSounds.handshake(7), BbsSounds.handshake(7))
        assertArrayEquals(BbsSounds.dtmf("123"), BbsSounds.dtmf("123"))
        assertTrue("unknown keys are skipped", BbsSounds.dtmf("x").isEmpty())
    }
}
