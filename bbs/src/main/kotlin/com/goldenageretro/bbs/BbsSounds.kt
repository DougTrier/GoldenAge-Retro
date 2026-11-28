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
import kotlin.math.sin

/**
 * The BBS's sounds, made by this code from the published telephone and modem signals, never from a recording
 * (INV-213; IMPLEMENTATION-BASELINE-72). Doug: "I want the sound when they connect to sound like old dialup
 * connection ... busy signal". Mono 16-bit PCM at [RATE]; every sound peaks at [PEAK] of full scale (about -12 dBFS,
 * so the handshake's noise never startles) and fades in and out over [RAMP_MS] at every edge (no clicks). The same
 * input always gives the same samples (INV-265). Playing them — only on the screen that caused them, never over a
 * game, skippable, one setting — is the app's part.
 */
object BbsSounds {
    const val RATE = 48_000
    const val PEAK = 0.25
    const val RAMP_MS = 10

    /** North American precise tones (the frequencies every phone of the era used). */
    const val DIAL_LOW = 350.0
    const val DIAL_HIGH = 440.0
    const val RINGBACK_LOW = 440.0
    const val RINGBACK_HIGH = 480.0
    const val BUSY_LOW = 480.0
    const val BUSY_HIGH = 620.0
    val DTMF_ROWS = doubleArrayOf(697.0, 770.0, 852.0, 941.0)
    val DTMF_COLUMNS = doubleArrayOf(1209.0, 1336.0, 1477.0, 1633.0)
    const val DTMF_KEYS = "123A456B789C*0#D"
    const val DTMF_TONE_MS = 100
    const val DTMF_GAP_MS = 60
    /** V.8 ANSam: 2100 Hz, phase reversed every 450 ms, amplitude modulated at 15 Hz between 0.8 and 1.2. */
    const val ANSAM_HZ = 2100.0
    const val ANSAM_REVERSAL_MS = 450
    const val ANSAM_AM_HZ = 15.0
    const val ANSAM_MS = 2_700

    /** Dial tone for [ms]. */
    fun dial(ms: Int): ShortArray = pcm(tone(ms, DIAL_LOW, DIAL_HIGH))

    /** Keypad tones for [digits] (0–9, *, #, A–D; anything else is skipped), each 100 ms with a 60 ms gap. */
    fun dtmf(digits: String): ShortArray {
        val parts = ArrayList<DoubleArray>()
        for (c in digits.uppercase()) {
            val key = DTMF_KEYS.indexOf(c)
            if (key < 0) continue
            parts += tone(DTMF_TONE_MS, DTMF_ROWS[key / 4], DTMF_COLUMNS[key % 4])
            parts += silence(DTMF_GAP_MS)
        }
        return pcm(join(parts))
    }

    /** The far phone ringing, as the caller hears it: 2 s on, 4 s off, [cycles] times. */
    fun ringback(cycles: Int = 1): ShortArray =
        pcm(join(List(cycles) { listOf(tone(2_000, RINGBACK_LOW, RINGBACK_HIGH), silence(4_000)) }.flatten()))

    /** Busy: 0.5 s on, 0.5 s off, [cycles] times — the one answer for off, full and blocked alike (INV-142). */
    fun busy(cycles: Int = 4): ShortArray =
        pcm(join(List(cycles) { listOf(tone(500, BUSY_LOW, BUSY_HIGH), silence(500)) }.flatten()))

    /**
     * A dial-up connection, in the order a listener remembers it: the answer tone (ANSam), the two modems' FSK chirps
     * exchanging capabilities (V.21 frequencies, bits from [seed]), then the training hiss: 5.71 s in all.
     */
    fun handshake(seed: Long = 1_996): ShortArray {
        val random = java.util.Random(seed)
        val answer = DoubleArray(ANSAM_MS * RATE / 1000) { i ->
            val t = i.toDouble() / RATE
            val reversals = (i * 1000L / RATE) / ANSAM_REVERSAL_MS
            val phase = if (reversals % 2 == 0L) 0.0 else PI
            (1.0 + 0.2 * sin(2 * PI * ANSAM_AM_HZ * t)) / 1.2 * sin(2 * PI * ANSAM_HZ * t + phase)
        }
        // V.21: caller channel 980/1180 Hz, answer channel 1650/1850 Hz, 300 bits a second, phase kept across bits.
        fun fsk(ms: Int, mark: Double, space: Double): DoubleArray {
            var phase = 0.0
            var freq = mark
            val perBit = RATE / 300
            return DoubleArray(ms * RATE / 1000) { i ->
                if (i % perBit == 0) freq = if (random.nextBoolean()) mark else space
                phase += 2 * PI * freq / RATE
                sin(phase)
            }
        }
        val chirps = join(listOf(fsk(400, 1_180.0, 980.0), silence(80), fsk(400, 1_850.0, 1_650.0), silence(80), fsk(300, 1_180.0, 980.0)))
        // Training: noise low-passed by a one-pole filter so it hisses rather than crackles.
        var last = 0.0
        val hiss = DoubleArray(1_500 * RATE / 1000) {
            last = 0.6 * last + 0.4 * (random.nextDouble() * 2 - 1)
            last * 1.6
        }
        return pcm(join(listOf(ramped(answer), silence(150), ramped(chirps), silence(100), ramped(hiss))))
    }

    private fun tone(ms: Int, low: Double, high: Double): DoubleArray = ramped(DoubleArray(ms * RATE / 1000) { i ->
        val t = i.toDouble() / RATE
        (sin(2 * PI * low * t) + sin(2 * PI * high * t)) / 2
    })

    private fun silence(ms: Int) = DoubleArray(ms * RATE / 1000)

    /** Fades the first and last [RAMP_MS] in and out with a raised cosine, so no edge clicks. */
    private fun ramped(samples: DoubleArray): DoubleArray {
        val n = minOf(RAMP_MS * RATE / 1000, samples.size / 2)
        for (i in 0 until n) {
            val gain = 0.5 - 0.5 * kotlin.math.cos(PI * i / n)
            samples[i] *= gain
            samples[samples.size - 1 - i] *= gain
        }
        return samples
    }

    private fun join(parts: List<DoubleArray>): DoubleArray {
        val out = DoubleArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }

    private fun pcm(samples: DoubleArray): ShortArray =
        ShortArray(samples.size) { (samples[it].coerceIn(-1.0, 1.0) * PEAK * Short.MAX_VALUE).toInt().toShort() }
}
