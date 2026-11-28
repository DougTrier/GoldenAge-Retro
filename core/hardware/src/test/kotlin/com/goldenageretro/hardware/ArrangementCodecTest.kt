/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/baselines/IMPLEMENTATION-BASELINE-12.md §6: codec round trip, bound and refusal of every malformed form. */
class ArrangementCodecTest {
    private val top = DisplaySignature("Top Panel", true, 60 to 100, setOf(ModeKey(1080, 1920, 60), ModeKey(720, 1280, 60)), "Built-in")
    private val bottom = DisplaySignature(null, null, 55 to 90, null, null)
    private val arrangement = Arrangement(mapOf(Label.Two to top, Label.One to bottom), PhysicalLayout.Vertical(Label.Two, Label.One),
        ContentRoles(Label.Two, Label.One))

    @Test
    fun `round trip preserves every field, including unknowns`() {
        val text = ArrangementCodec.encode(arrangement)
        assertEquals(arrangement, ArrangementCodec.decode(text))
        for (layout in listOf(PhysicalLayout.Single(Label.One), PhysicalLayout.SideBySide(Label.One, Label.Two))) {
            val other = arrangement.withLayout(layout)
            assertEquals(other, ArrangementCodec.decode(ArrangementCodec.encode(other)))
        }
    }

    @Test
    fun `encoding is canonical regardless of map and set order`() {
        val reordered = Arrangement(mapOf(Label.One to bottom, Label.Two to top.copy(modes = top.modes!!.reversed().toSet())),
            arrangement.layout, arrangement.roles)
        assertEquals(ArrangementCodec.encode(arrangement), ArrangementCodec.encode(reordered))
    }

    @Test
    fun `hostile text in names survives as data`() {
        val hostile = arrangement.copy(labels = mapOf(Label.One to bottom, Label.Two to top.copy(name = "~5:x|:;\n\u202E../../")))
        assertEquals(hostile, ArrangementCodec.decode(ArrangementCodec.encode(hostile)))
    }

    @Test
    fun `anything the encoder could not produce is refused`() {
        val good = ArrangementCodec.encode(arrangement)
        val bad = listOf("", "~", good + "~", good.dropLast(1), good.replaceFirst("4:gra1", "4:gra2"),
            good.replaceFirst("1:2", "01:2"), good.replace("4:true", "4:TRUE"), "4:gra11:5",
            // Modes out of canonical order.
            good.replace("3:7204:12802:604:10804:19202:60", "4:10804:19202:603:7204:12802:60"))
        assertTrue("swap anchor present", good.contains("3:7204:12802:604:10804:19202:60"))
        for (text in bad) assertNull(text, ArrangementCodec.decode(text))
    }

    @Test
    fun `the encoded size is bounded`() {
        val long = "x".repeat(ArrangementCodec.MAX_BYTES)
        val big = arrangement.copy(labels = mapOf(Label.One to bottom, Label.Two to top.copy(name = long)))
        assertTrue(runCatching { ArrangementCodec.encode(big) }.isFailure)
        assertNull(ArrangementCodec.decode("x".repeat(ArrangementCodec.MAX_BYTES + 1)))
    }
}
