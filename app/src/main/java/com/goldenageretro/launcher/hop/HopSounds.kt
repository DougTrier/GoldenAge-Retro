/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.vinyl.VinylEngine
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** The deck's mechanical sounds. Each one is a slot in the engine's effects mixer. */
internal enum class HopSound(val gain: Double) {
    NEEDLE_DROP(0.9),
    NEEDLE_LIFT(0.6),
    CUE_LEVER(0.7),
    SWITCH(0.6),
    MOTOR_START(0.55),
    RUNOUT(0.5),
    ARM_REST(0.7),
    CD_LID_UNLATCH(0.62),
    CD_LID_CLOSE(0.68),
    CD_DISC_SEAT(0.60),
    CD_OPTICAL_SEEK(0.45),
    CD_SPIN_UP(0.42),
    TAPE_DOOR_LATCH(0.66),
    TAPE_PLAY_CLUNK(0.72),
    TAPE_STOP_RELEASE(0.68),
    TAPE_WIND_CLICK(0.54),
}

/**
 * The mechanical sounds, made from arithmetic: thumps are decaying sines, clicks are short filtered noise.
 *
 * They are original to this app and nothing is recorded or bundled. They play through the vinyl engine's own
 * effects mixer, after the record, so a needle drop is never pitched by the platter and never ducks the music.
 */
internal object HopSounds {
    const val SAMPLE_RATE = 48_000

    /** Loads every sound into [engine]. A slot loads once for an engine's lifetime. */
    fun load(engine: VinylEngine) {
        for (sound in HopSound.entries) engine.loadSfx(sound.ordinal, render(sound), 1, SAMPLE_RATE)
    }

    fun play(engine: VinylEngine, sound: HopSound) {
        engine.triggerSfx(sound.ordinal, sound.gain)
    }

    /** One sound as mono 16-bit PCM. The same input always gives the same samples. */
    fun render(sound: HopSound): ShortArray = when (sound) {
        HopSound.NEEDLE_DROP -> mix(0.42, thump(0.0, 82.0, 0.07, 0.9), click(0.004, 0.012, 3_200.0, 0.55, seed = 11),
            crackle(0.03, 0.36, 0.22, seed = 12))
        HopSound.NEEDLE_LIFT -> mix(0.16, click(0.0, 0.01, 2_400.0, 0.5, seed = 21), thump(0.006, 140.0, 0.03, 0.35))
        HopSound.CUE_LEVER -> mix(0.2, click(0.0, 0.006, 4_200.0, 0.8, seed = 31), thump(0.002, 210.0, 0.02, 0.5),
            click(0.075, 0.008, 2_600.0, 0.45, seed = 32))
        HopSound.SWITCH -> mix(0.09, click(0.0, 0.004, 5_200.0, 0.9, seed = 41), thump(0.001, 320.0, 0.012, 0.45))
        HopSound.MOTOR_START -> mix(0.5, thump(0.0, 58.0, 0.11, 0.7), hum(0.02, 0.46, 100.0, 0.16),
            click(0.0, 0.006, 1_800.0, 0.4, seed = 51))
        HopSound.RUNOUT -> mix(0.2, thump(0.0, 96.0, 0.035, 0.55), click(0.001, 0.008, 2_900.0, 0.5, seed = 61),
            crackle(0.02, 0.16, 0.12, seed = 62))
        HopSound.ARM_REST -> mix(0.24, thump(0.0, 120.0, 0.04, 0.7), click(0.0, 0.007, 3_400.0, 0.6, seed = 71),
            click(0.11, 0.006, 3_000.0, 0.3, seed = 72))
        // Tactile ASMR 1992 portable CD player mechanical foley — crisp micro-springs, 3-ball spindle snap, zero vinyl crackle (`HOP-CD-SFX-001`).
        HopSound.CD_LID_UNLATCH -> mix(
            0.18,
            // Crisp ABS latch button tick -> damped hollow shell pop -> soft spring-loaded hinge sigh
            click(0.0, 0.0038, 6_400.0, 0.88, seed = 81),
            thump(0.004, 340.0, 0.016, 0.42),
            click(0.022, 0.014, 2_900.0, 0.36, seed = 82),
            thump(0.036, 480.0, 0.018, 0.22),
            click(0.058, 0.020, 1_850.0, 0.20, seed = 181),
        )
        HopSound.CD_LID_CLOSE -> mix(
            0.15,
            // Soft hollow polycarbonate cover settle -> crisp positive dual-click latch catch
            thump(0.0, 175.0, 0.022, 0.58),
            thump(0.003, 440.0, 0.012, 0.32),
            click(0.018, 0.0042, 6_800.0, 0.92, seed = 83),
            click(0.032, 0.0055, 3_600.0, 0.44, seed = 183),
        )
        HopSound.CD_DISC_SEAT -> mix(
            0.18,
            // Iconic ASMR 3-ball CD spindle snap: light crystal rim contact -> crisp 3-ball chrome bearing CLICK-SNAP -> soft tray settle
            click(0.0, 0.0028, 7_600.0, 0.44, seed = 84),
            thump(0.002, 2_650.0, 0.007, 0.22),
            click(0.026, 0.0034, 6_200.0, 0.96, seed = 184),
            thump(0.028, 560.0, 0.011, 0.56),
            click(0.041, 0.0028, 4_800.0, 0.48, seed = 284),
            thump(0.044, 240.0, 0.018, 0.34),
        )
        HopSound.CD_OPTICAL_SEEK -> mix(
            0.056,
            // Pure, crisp short 1992 portable CD player confirmation beep (1760 Hz, 46 ms, zero trailing click)
            Layer(0.0, 0.046) { t ->
                val env = sin(PI * (t / 0.046).coerceIn(0.0, 1.0))
                0.34 * env * (sin(2 * PI * 1_760.0 * t) + 0.10 * sin(2 * PI * 3_520.0 * t))
            },
        )
        HopSound.CD_SPIN_UP -> mix(
            0.66,
            // INV-HOP-CD-007: Triggered cleanly after HopCdMachine's cancelable 180ms post-latch breathing silence!
            // 1. Subtle optical pickup sled homing micro-step (`0.00s..0.085s`)
            click(0.0, 0.0030, 4_400.0, 0.28, seed = 86),
            Layer(0.008, 0.072) { t ->
                val env = sin(PI * (t / 0.072).coerceIn(0.0, 1.0)) * 0.14
                env * (sin(2 * PI * 420.0 * t) + 0.45 * sin(2 * PI * 840.0 * t))
            },
            click(0.082, 0.0026, 5_100.0, 0.25, seed = 286),
            // 2. Quiet brushless spindle motor spin-up ramp (`0.065s..0.605s`, exponential pitch sweep 125 -> 485 Hz)
            Layer(0.065, 0.54) { t ->
                val p = (t / 0.54).coerceIn(0.0, 1.0)
                val f = 125.0 + 360.0 * (1.0 - exp(-2.8 * p))
                val env = sin(PI * p) * 0.22
                env * (sin(2 * PI * f * t) + 0.30 * sin(2 * PI * f * 2.0 * t) + 0.12 * sin(2 * PI * f * 3.0 * t))
            },
            // 3. Characteristic subtle laser focus lens micro-ticks & optical TOC seek (`0.27s, 0.39s, 0.47s`)
            click(0.270, 0.0028, 3_800.0, 0.28, seed = 186),
            click(0.390, 0.0026, 4_300.0, 0.26, seed = 187),
            Layer(0.460, 0.055) { t ->
                val env = sin(PI * (t / 0.055).coerceIn(0.0, 1.0)) * 0.13
                env * (sin(2 * PI * 540.0 * t) + 0.35 * sin(2 * PI * 1_080.0 * t))
            },
            click(0.518, 0.0025, 4_600.0, 0.24, seed = 287),
        )
        // Tactile ASMR 1980s portable cassette Walkman foley (`HOP-TAPE-SFX-001`, slots 12..15 within kSfxSlots=16).
        HopSound.TAPE_DOOR_LATCH -> mix(
            0.17,
            // Acrylic cassette door catch -> hollow well resonance thump -> crisp spring detent click
            click(0.0, 0.0042, 4_800.0, 0.68, seed = 91),
            thump(0.008, 195.0, 0.024, 0.64),
            thump(0.010, 510.0, 0.014, 0.30),
            click(0.034, 0.0048, 5_900.0, 0.78, seed = 191),
        )
        HopSound.TAPE_PLAY_CLUNK -> mix(
            0.22,
            // Heavy tactile piano-key press -> spring-loaded head-carriage & pinch-roller CLUNK -> metallic cam lock + gentle capstan hum
            click(0.0, 0.004, 4_100.0, 0.62, seed = 92),
            thump(0.016, 132.0, 0.032, 0.84),
            thump(0.018, 360.0, 0.016, 0.44),
            click(0.028, 0.0055, 5_600.0, 0.74, seed = 93),
            hum(0.055, 0.14, 185.0, 0.12),
        )
        HopSound.TAPE_STOP_RELEASE -> mix(
            0.17,
            // Snappy spring-ejected piano-key pop-up: metallic trip -> upward spring recoil bounce
            click(0.0, 0.004, 6_100.0, 0.86, seed = 94),
            thump(0.005, 240.0, 0.020, 0.56),
            click(0.024, 0.005, 3_500.0, 0.52, seed = 95),
            thump(0.026, 610.0, 0.012, 0.28),
        )
        HopSound.TAPE_WIND_CLICK -> mix(
            0.19,
            // Crisp cassette spindle engagement / gear-mesh lever click (doubles cleanly for 3D tape drop onto hubs!)
            click(0.0, 0.004, 4_900.0, 0.78, seed = 96),
            thump(0.005, 310.0, 0.016, 0.46),
            click(0.022, 0.005, 2_800.0, 0.42, seed = 196),
            hum(0.030, 0.12, 290.0, 0.18),
        )
    }

    private class Layer(val start: Double, val length: Double, val sample: (Double) -> Double)

    /** A struck body: a sine that dies away. */
    private fun thump(start: Double, hertz: Double, decay: Double, level: Double) = Layer(start, decay * 6) { t ->
        level * sin(2 * PI * hertz * t) * exp(-t / decay)
    }

    /** Parts touching: noise through a one-pole low-pass, gone in a few milliseconds. */
    private fun click(start: Double, decay: Double, cutoff: Double, level: Double, seed: Int): Layer {
        val noise = Noise(seed)
        val blend = 1 - exp(-2 * PI * cutoff / SAMPLE_RATE)
        var held = 0.0
        return Layer(start, decay * 7) { t ->
            held += (noise.next() - held) * blend
            level * held * exp(-t / decay) * 2.2
        }
    }

    /** Dust in the groove: sparse sharp ticks over a quiet hiss. */
    private fun crackle(start: Double, length: Double, level: Double, seed: Int): Layer {
        val noise = Noise(seed)
        var tick = 0.0
        return Layer(start, length) { t ->
            val white = noise.next()
            if (noise.next() > 0.9965) tick = white
            tick *= 0.72
            val fade = if (t < 0.01) t / 0.01 else exp(-(t - 0.01) / (length / 3))
            level * (tick * 2.4 + white * 0.12) * fade
        }
    }

    /** The motor taking up the belt: mains hum that swells and settles. */
    private fun hum(start: Double, length: Double, hertz: Double, level: Double) = Layer(start, length) { t ->
        val swell = sin(PI * (t / length).coerceIn(0.0, 1.0))
        level * swell * (sin(2 * PI * hertz * t) + 0.4 * sin(2 * PI * hertz * 2 * t))
    }

    private fun mix(seconds: Double, vararg layers: Layer): ShortArray {
        val out = DoubleArray((seconds * SAMPLE_RATE).toInt())
        for (layer in layers) {
            val first = (layer.start * SAMPLE_RATE).toInt()
            val count = (layer.length * SAMPLE_RATE).toInt()
            for (i in 0 until count) {
                val at = first + i
                if (at >= out.size) break
                out[at] += layer.sample(i.toDouble() / SAMPLE_RATE)
            }
        }
        // The last five milliseconds always fade, so no sound can end on a step.
        val tail = SAMPLE_RATE / 200
        for (i in 0 until minOf(tail, out.size)) out[out.size - 1 - i] *= i.toDouble() / tail
        return ShortArray(out.size) { (out[it].coerceIn(-1.0, 1.0) * PEAK).toInt().toShort() }
    }

    /** A small fixed generator, so every build renders the same samples. Values are -1..1. */
    private class Noise(seed: Int) {
        private var state = seed * 2_654_435_761L + 1
        fun next(): Double {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            return ((state ushr 33).toInt() / 1_073_741_824.0) - 1.0
        }
    }

    private const val PEAK = 30_000.0
}
