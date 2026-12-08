/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure JVM unit tests for [BrandTreatment] parsing, range validation, neon initials, and round-trips. */
class BrandTreatmentTest {
    @Test fun validateAcceptsValidBrandKeysAndRejectsInvalidRanges() {
        val grad = BrandTreatment.validate("brand.gradient", "0,0,1,1;#FF00AA@0,#00FFEE@1") as Gradient
        assertEquals(0f, grad.startX, 0.0001f)
        assertEquals(1f, grad.endY, 0.0001f)
        assertEquals(2, grad.stops.size)
        assertEquals(0xFFFF00AAL, grad.stops[0].color)
        assertEquals(0xFF00FFEEL, grad.stops[1].color)

        // Zero-length vector, decreasing stop offsets, or wrong endpoints are rejected.
        assertNull(BrandTreatment.validate("brand.gradient", "0.5,0.5,0.5,0.5;#000000@0,#FFFFFF@1"))
        assertNull(BrandTreatment.validate("brand.gradient", "0,0,1,0;#000000@0,#888888@0.7,#FFFFFF@0.5,#FFFFFF@1"))
        assertNull(BrandTreatment.validate("brand.gradient", "0,0,1,0;#000000@0.1,#FFFFFF@1"))
        assertNull(BrandTreatment.validate("brand.gradient", "0,0,1,0;#000000@0"))

        assertEquals(0xFF112233L, BrandTreatment.validate("brand.shadow", "#112233"))
        assertNull(BrandTreatment.validate("brand.shadow", "#12345"))
        assertEquals(listOf(-2.5f, 4f), BrandTreatment.validate("brand.shadowOffset", "-2.5, 4"))
        assertNull(BrandTreatment.validate("brand.shadowOffset", "9, 0"))
        assertEquals(3.5f, BrandTreatment.validate("brand.stroke", "3.5"))
        assertNull(BrandTreatment.validate("brand.stroke", "-0.1"))
        assertEquals(32f, BrandTreatment.validate("brand.designSize", "32"))
        assertNull(BrandTreatment.validate("brand.designSize", "4"))
        assertEquals("", BrandTreatment.validate("brand.swash", ""))
        assertEquals("M0 0 L10 10", BrandTreatment.validate("brand.swash", "M0 0 L10 10"))
        assertNull(BrandTreatment.validate("brand.swash", "L0 0"))
        assertEquals(true, BrandTreatment.validate("brand.initials", "neon"))
        assertEquals(false, BrandTreatment.validate("brand.initials", "solid"))
        assertNull(BrandTreatment.validate("brand.initials", "invalid"))
        assertEquals(0.75f, BrandTreatment.validate("brand.solidScale", "0.75"))
        assertNull(BrandTreatment.validate("brand.solidScale", "0.25"))
        assertNull(BrandTreatment.validate("brand.unknown", "1"))
    }

    @Test fun initialsMatchesWordStartsAndInternalCapitalsOnlyWhenNeonInitialsEnabled() {
        val values = mapOf(
            "brand.gradient" to checkNotNull(BrandTreatment.validate("brand.gradient", "0,0,0,1;#000000@0,#FFFFFF@1")),
            "brand.shadow" to 0xFF000000L,
            "brand.shadowOffset" to listOf(1f, 2f),
            "brand.shadowStroke" to 1f,
            "brand.stroke" to 1f,
            "brand.wordSpacing" to 4f,
            "brand.designSize" to 36f,
            "brand.swash" to "M0 0 L12 0",
            "brand.swashStroke" to 2f,
            "brand.initials" to true,
            "brand.solidScale" to 0.8f,
        )
        val neon = BrandTreatment.build(values)
        assertEquals(listOf(0, 6, 10), neon.initials("GoldenAge Retro"))

        // Round-trip via values() -> build() preserves all fields.
        val rebuilt = BrandTreatment.build(neon.values())
        assertEquals(neon, rebuilt)
        assertNotNull(rebuilt.gradient)

        val solid = neon.copy(neonInitials = false)
        assertEquals(emptyList<Int>(), solid.initials("GoldenAge Retro"))
    }
}
