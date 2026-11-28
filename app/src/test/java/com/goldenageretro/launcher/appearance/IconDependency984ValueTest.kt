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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure value/selection boundaries; no installed package, file or device owner is touched. */
class IconDependency984ValueTest {
    private val pack = IconDependency984("org.goldenage.icons")
    private val key = IconDependency984.KEY

    @Test fun explicitOwnExternalAndLegacyRemainDistinct984() {
        assertNull(Look.EMPTY.iconDependency)
        assertEquals(IconDependency984(null), Look.EMPTY.copy(iconDependency = IconDependency984(null)).iconDependency)
        assertEquals(pack, Look.EMPTY.copy(iconDependency = pack).iconDependency)
        assertFalse(Look.EMPTY == Look.EMPTY.copy(iconDependency = IconDependency984(null)))
    }

    @Test fun malformedDependenciesRefuseInsteadOfBecomingPaths984() {
        val bad = listOf("../private", "content://icons", "file:///icons", "org.icons/Activity", " org.icons",
            "org.icons ", "org..icons", "org.Ω", "org.icons\nextra", "single", "org." + "x".repeat(257))
        for (value in bad) assertTrue(value, runCatching { IconDependency984(value) }.isFailure)

    }

    @Test fun nonIconSelectionRetainsBaseAndDoesNotCarrySourceDependency984() {
        val base = Look(mapOf("font.body" to "serif:400"), emptyMap(), iconDependency = pack)
        val source = Look(mapOf("metric.cornerDp" to "4"), emptyMap(),
            iconDependency = IconDependency984("org.another.icons"))
        val scope = LookScope955(setOf("metric.cornerDp"))
        assertNull(LookParts955.select(source, scope).iconDependency)
        val merged = LookParts955.merge(base, source, scope, emptySet())
        assertEquals(pack, merged.look.iconDependency)
        assertEquals("serif:400", merged.look.overrides["font.body"])
        assertEquals("4", merged.look.overrides["metric.cornerDp"])
    }

    @Test fun explicitIconDefaultChangesOnlyTheChosenComponent984() {
        val base = Look(mapOf("metric.cornerDp" to "4"), emptyMap(), iconDependency = pack)
        val selected = LookParts955.merge(base, Look.EMPTY, LookScope955(setOf(key)), emptySet())
        assertTrue(selected.refused.isEmpty())
        assertEquals(IconDependency984(null), selected.look.iconDependency)
        assertEquals(base.overrides, selected.look.overrides)
        assertEquals("", LookParts955.value(selected.look, key))
        assertNull(LookParts955.value(Look.EMPTY, key))
    }

    @Test fun refusedDependencyRetainsDesiredWhileIndependentValuesMerge984() {
        val base = Look.EMPTY.copy(iconDependency = pack)
        val incoming = Look(mapOf("metric.cornerDp" to "4"), emptyMap(), iconDependency = IconDependency984(null))
        val merged = LookParts955.merge(base, incoming, LookScope955(setOf(key, "metric.cornerDp")), setOf(key))
        assertEquals(setOf(key), merged.refused)
        assertEquals(pack, merged.look.iconDependency)
        assertEquals("4", merged.look.overrides["metric.cornerDp"])
    }

    @Test fun localPackDoesNotBorrowThePaletteCreatorsAttribution984() {
        val source = LookCredits897("Palette creator", "Palette licence")
        val before = Look(mapOf("metric.cornerDp" to "4"), emptyMap(), source)
        val next = LookParts955.localEdit(before, before.copy(iconDependency = pack), key)
        assertNotNull(next)
        assertEquals(source, next?.sourceCredits)
        assertEquals(source, next?.elementCredits?.get("metric.cornerDp"))
        assertEquals(LookCredits897("", ""), next?.elementCredits?.get(key))
        assertNull(LookParts955.select(checkNotNull(next), LookScope955(setOf(key))).sourceCredits
            ?.takeUnless { it.author.isBlank() && it.credits.isEmpty() })
    }

    @Test fun unboundProtectedNotesSurviveASeparateIconSelection984() {
        val protected = LookCredits897("Earlier creator", "Earlier protected notes")
        val base = checkNotNull(LookParts955.localEdit(Look.EMPTY.copy(sourceCredits = protected),
            Look.EMPTY.copy(sourceCredits = protected, iconDependency = pack), key))
        val merged = LookParts955.merge(base, Look.EMPTY.copy(iconDependency = IconDependency984(null)),
            LookScope955(setOf(key)), emptySet())
        assertEquals(protected, merged.look.sourceCredits)
    }

    @Test fun newComponentCannotDiscardAnAlreadyFullAttributionMap984() {
        val overrides = (0 until 128).associate { "future$it" to "kept" }
        val base = Look(overrides, emptyMap(), LookCredits897("Retained", "Notes"))
        assertNull(LookParts955.localEdit(base, base.copy(iconDependency = pack), key))
        assertEquals(128, base.overrides.size)
        assertNull(base.iconDependency)
    }
}
