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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline 1075: Library views are look values, per platform with a default (INV-690); scanlines are a bounded look
 * value, off by default (INV-692); every built-in look resolves with no key refused and carries only theme-data keys
 * (INV-693).
 */
class LibraryViewsLooks1075Test {
    private val resolver = ThemeResolver.bundled()

    @Test fun aPlatformTakesItsOwnViewElseTheDefaultElseTheList() {
        val base = resolver.resolve(emptyMap()).theme
        assertEquals(LibraryView.LIST, base.view("gamecube"))
        assertEquals(LibraryView.LIST, base.view(null))
        val theme = resolver.resolve(mapOf("view.default" to "grid", "view.gamecube" to "carousel")).theme
        assertEquals(LibraryView.CAROUSEL, theme.view("gamecube"))
        assertEquals(LibraryView.GRID, theme.view("nintendo-3ds"))
        assertEquals(LibraryView.GRID, theme.view(null))
        assertTrue(theme.ownsView("gamecube"))
        assertFalse(theme.ownsView("nintendo-3ds"))
        assertEquals("view.gamecube", ThemeResolver.viewKey("gamecube"))
        assertEquals("view.default", ThemeResolver.viewKey(null))
    }

    @Test fun aMalformedViewIsRefusedAloneAndTheirNumberIsBounded() {
        val result = resolver.resolve(mapOf("view.gamecube" to "wall", "view.Bad Name" to "grid", "view.nes" to "grid",
            "color.text" to "#FFFFFF"))
        assertEquals(setOf("view.gamecube", "view.Bad Name"), result.rejectedKeys)
        assertEquals(LibraryView.GRID, result.theme.view("nes"))
        assertEquals("Other values still apply", 0xffffffffL, result.theme.color(ColorRole.TEXT))
        // Views have their own budget: a full set of views never crowds out the role values.
        val many = (1..200).associate { "view.platform-$it" to "grid" } + ("color.text" to "#FFFFFF")
        val full = resolver.resolve(many)
        assertTrue(full.rejectedKeys.isEmpty())
        assertEquals(0xffffffffL, full.theme.color(ColorRole.TEXT))
        val over = resolver.resolve((1..201).associate { "view.platform-$it" to "grid" })
        assertEquals(setOf("package-size"), over.rejectedKeys)
        assertEquals(201, (1..201).count { ThemeResolver.isViewKey("view.platform-$it") })
        assertEquals(setOf("view.default", "view.gamecube"), ThemeResolver.viewKeys(listOf("gamecube", "Not Valid")))
    }

    @Test fun scanlinesAreOffByDefaultAndBounded() {
        assertEquals(0f, resolver.resolve(emptyMap()).theme.metric(MetricRole.SCANLINES))
        assertEquals(0.3f, resolver.resolve(mapOf("metric.scanlines" to "0.3")).theme.metric(MetricRole.SCANLINES))
        val strong = resolver.resolve(mapOf("metric.scanlines" to "0.9"))
        assertEquals(setOf("metric.scanlines"), strong.rejectedKeys)
        assertEquals(0f, strong.theme.metric(MetricRole.SCANLINES))
    }

    @Test fun everyBuiltInLookResolvesWholeAndCarriesOnlyThemeData() {
        val looks = BuiltInLooks.all()
        assertEquals(BuiltInLooks.IDS, looks.map { it.id })
        for (look in looks) {
            val result = resolver.resolve(look.overrides)
            assertEquals("${look.id}: refused ${result.rejectedKeys}", emptySet<String>(), result.rejectedKeys)
            assertTrue(look.name.isNotBlank())
        }
        assertTrue("one built-in look has scanlines",
            looks.any { resolver.resolve(it.overrides).theme.metric(MetricRole.SCANLINES) > 0f })
        assertEquals(setOf(LibraryView.LIST, LibraryView.GRID, LibraryView.CAROUSEL),
            looks.map { resolver.resolve(it.overrides).theme.view(null) }.toSet())
    }
}
