/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure model boundaries: Android JSON/media/persistence are covered separately by the native fixture. */
class ScopedDefaultAttribution956Test {
    private val original = LookCredits897("Earlier creator", "Earlier licence")
    private val incoming = LookCredits897("Selected creator", "Selected licence")

    @Test fun inheritedPropertyKeepsItsSelectedSourceAttribution() {
        val base = Look(mapOf("metric.cornerDp" to "4", "font.body" to "serif:400"), emptyMap(), original)
        val result = LookParts955.merge(base, Look(emptyMap(), emptyMap(), incoming),
            LookScope955(setOf("metric.cornerDp")), emptySet())
        assertTrue(result.refused.isEmpty())
        assertFalse("a default must not become a hard-coded override", "metric.cornerDp" in result.look.overrides)
        assertEquals("serif:400", result.look.overrides["font.body"])
        assertEquals(original, result.look.elementCredits["font.body"])
        assertEquals("selected default provenance must survive", incoming,
            result.look.elementCredits["metric.cornerDp"])
        val selected = LookParts955.select(result.look, LookScope955(setOf("metric.cornerDp")))
        assertTrue(selected.overrides.isEmpty())
        assertEquals(incoming, selected.sourceCredits)
    }

    @Test fun inheritedPictureKeepsItsSelectedSourceAttribution() {
        val base = Look(mapOf("font.body" to "serif:400"),
            mapOf(ScreenScope.MAIN to "d".repeat(64), ScreenScope.COMPANION to "e".repeat(64)), original)
        val result = LookParts955.merge(base, Look(emptyMap(), emptyMap(), incoming),
            LookScope955(setOf("backdrop.MAIN")), emptySet())
        assertTrue(result.refused.isEmpty())
        assertFalse("MAIN inherits without removing COMPANION", ScreenScope.MAIN in result.look.backdrops)
        assertEquals("e".repeat(64), result.look.backdrops[ScreenScope.COMPANION])
        assertEquals("selected picture-default provenance must survive", incoming,
            result.look.elementCredits["backdrop.MAIN"])
        val selected = LookParts955.select(result.look, LookScope955(setOf("backdrop.MAIN")))
        assertTrue(selected.backdrops.isEmpty())
        assertEquals(incoming, selected.sourceCredits)
    }

    @Test fun anUnrelatedOrdinaryEditRetainsAnEarlierDefaultMarker() {
        val base = Look(mapOf("font.body" to "serif:400"), emptyMap(), incoming,
            mapOf("metric.cornerDp" to incoming, "font.body" to original))
        val result = LookParts955.localEdit(base,
            base.copy(overrides = base.overrides + ("font.body" to "mono:400")), "font.body")
        assertNotNull(result)
        result!!
        assertEquals("mono:400", result.overrides["font.body"])
        assertFalse("metric.cornerDp" in result.overrides)
        assertEquals("unrelated edits must not remove the default's attribution", incoming,
            result.elementCredits["metric.cornerDp"])
        assertEquals(LookCredits897("", ""), result.elementCredits["font.body"])
    }

    @Test fun anExplicitOverrideStillKeepsItsSourceAndUnselectedValues() {
        val base = Look(mapOf("metric.cornerDp" to "4", "font.body" to "serif:400"), emptyMap(), original)
        val result = LookParts955.merge(base, Look(mapOf("metric.cornerDp" to "12"), emptyMap(), incoming),
            LookScope955(setOf("metric.cornerDp")), emptySet())
        assertTrue(result.refused.isEmpty())
        assertEquals("12", result.look.overrides["metric.cornerDp"])
        assertEquals("serif:400", result.look.overrides["font.body"])
        assertEquals(incoming, result.look.elementCredits["metric.cornerDp"])
        assertEquals(original, result.look.elementCredits["font.body"])
        assertEquals("4", base.overrides["metric.cornerDp"])
    }

    @Test fun anUnavailableDefaultPreservesTheExactEarlierLook() {
        val base = Look(mapOf("metric.cornerDp" to "4"), emptyMap(), original)
        val result = LookParts955.merge(base, Look(emptyMap(), emptyMap(), incoming),
            LookScope955(setOf("metric.cornerDp")), setOf("metric.cornerDp"))
        assertEquals(setOf("metric.cornerDp"), result.refused)
        assertEquals(base, result.look)
    }

    @Test fun legacyGlobalCreditsDoNotClaimUnrecordedDefaults961() {
        val base = Look(mapOf("font.body" to "serif:400"), emptyMap(), original)
        assertEquals(setOf("font.body"), LookParts955.allocation(base).keys)
        val selected = LookParts955.select(base, LookScope955(setOf("metric.cornerDp")))
        assertTrue(selected.overrides.isEmpty())
        assertTrue(selected.elementCredits.isEmpty())
        assertEquals(null, selected.sourceCredits)
    }

    @Test fun aDefaultMarkerCannotExceedThePortableComponentLimit961() {
        val values = (0 until LookParts955.MAX_COMPONENTS).associate { "legacy.$it" to "value" }
        val base = Look(values, emptyMap(), original)
        val result = LookParts955.merge(base, Look(emptyMap(), emptyMap(), incoming),
            LookScope955(setOf("metric.cornerDp")), emptySet())
        assertEquals(setOf("metric.cornerDp"), result.refused)
        assertEquals(base, result.look)
    }

    @Test fun aggregationOrderAndDuplicatesRemainStable964() {
        val first = LookCredits897("First", "Earlier licence")
        val last = LookCredits897("Last", "Later licence")
        val look = Look(emptyMap(), emptyMap(), null,
            mapOf("font.body" to first, "metric.cornerDp" to last, "metric.gapDp" to first))
        assertEquals(LookCredits897("Last", "Earlier licence\n\nSource author: First\n\nLater licence"),
            LookParts955.attribution(look,
                linkedSetOf("font.body", "metric.cornerDp", "metric.gapDp")))
        assertEquals(look.elementCredits, LookParts955.allocation(look))
    }

    @Test fun blankAttributionRemainsExplicit964() {
        val blank = LookCredits897("", "")
        val look = Look(emptyMap(), emptyMap(), null, mapOf("metric.cornerDp" to blank))
        assertEquals(blank, LookParts955.attribution(look, setOf("metric.cornerDp")))
        assertEquals(null, LookParts955.attribution(look, emptySet()))
        val result = LookParts955.merge(Look.EMPTY, look,
            LookScope955(setOf("metric.cornerDp")), emptySet())
        assertTrue(result.refused.isEmpty())
        assertEquals(mapOf("metric.cornerDp" to blank), result.look.elementCredits)
        assertEquals(null, result.look.sourceCredits)
    }

    @Test fun overflowRefusesWholeMergeWithoutDroppingSourceText964() {
        val full = LookCredits897("Earlier", "a".repeat(2_000))
        val base = Look(mapOf("font.body" to "serif:400"), emptyMap(), full)
        val result = LookParts955.merge(base, Look.EMPTY.copy(sourceCredits = incoming),
            LookScope955(setOf("metric.cornerDp")), emptySet())
        assertEquals(base, result.look)
        assertEquals(setOf("metric.cornerDp"), result.refused)
        assertEquals(full, result.look.sourceCredits)
        val mixed = base.copy(elementCredits =
            mapOf("font.body" to full, "metric.cornerDp" to incoming))
        var refused = false
        try { LookParts955.select(mixed, LookScope955(setOf("font.body", "metric.cornerDp"))) }
        catch (_: IllegalArgumentException) { refused = true }
        assertTrue(refused)
    }

}
