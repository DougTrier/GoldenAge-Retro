/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Baseline 1052 (INV-633 to INV-636): per-element theming, "Match all", labels, and readability per element. */
class ElementThemeTest {
    private val resolver = ThemeResolver.bundled()
    private val base = resolver.resolve(emptyMap()).theme

    @Test fun repeatedLookupsStayInsideTheThemeThatResolvedThem() {
        val changed = resolver.resolve(mapOf("all.round" to "25", "el.button.round" to "8")).theme
        val original = base.element(ThemeElement.BUTTON)
        val custom = changed.element(ThemeElement.BUTTON)
        assertNotSame(original, custom)
        assertNull(original.round)
        assertEquals(8f, custom.round)
        assertEquals(25f, changed.element(ThemeElement.PANEL).round)
        assertSame(original, base.element(ThemeElement.BUTTON))
        assertSame(custom, changed.element(ThemeElement.BUTTON))
        assertNotSame(original, resolver.resolve(emptyMap()).theme.element(ThemeElement.BUTTON))
    }

    @Test fun cachedContrastCorrectionsCannotBeEditedThroughTheReturnedCollections() {
        val theme = resolver.resolve(
            mapOf("el.playButton.fill" to "#FFFFFF", "el.playButton.content" to "#FFFFF0"),
        ).theme
        val style = theme.element(ThemeElement.PLAY_BUTTON)
        assertThrows(UnsupportedOperationException::class.java) {
            (style.adjusted as MutableSet<ElementProperty>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (style.requested as MutableMap<ElementProperty, String>)[ElementProperty.CONTENT] = "#000000"
        }
        val again = theme.element(ThemeElement.PLAY_BUTTON)
        assertSame(style, again)
        assertEquals(setOf(ElementProperty.CONTENT), again.adjusted)
        assertEquals(mapOf(ElementProperty.CONTENT to "#FFFFF0"), again.requested)
        assertTrue(ThemeColor.contrast(checkNotNull(again.content), checkNotNull(again.fill)) >= 4.5)
    }

    @Test fun concurrentFirstReadersShareEachFullyResolvedStyle() {
        val theme = resolver.resolve(mapOf("el.focusRing.border" to "#000000", "all.round" to "15")).theme
        val workers = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        try {
            val calls = List(8) {
                workers.submit<List<ElementStyle>> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    ThemeElement.entries.map(theme::element)
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            for (call in calls) {
                val actual = call.get(10, TimeUnit.SECONDS)
                for (element in ThemeElement.entries) {
                    assertSame(theme.element(element), actual[element.ordinal])
                    assertEquals(element, actual[element.ordinal].element)
                }
                assertEquals(15f, actual[ThemeElement.PANEL.ordinal].round)
                assertEquals(theme.color(ColorRole.FOCUS), actual[ThemeElement.FOCUS_RING.ordinal].border)
            }
        } finally {
            start.countDown()
            workers.shutdownNow()
        }
    }

    /** INV-633: an element with nothing set draws exactly as the theme's roles do today. */
    @Test fun anUnsetElementUsesTheThemeRoles() {
        val primary = base.element(ThemeElement.PRIMARY_BUTTON)
        assertEquals(base.color(ColorRole.ACCENT), primary.fill)
        assertEquals(base.color(ColorRole.BACKGROUND), primary.content)
        val play = base.element(ThemeElement.PLAY_BUTTON)
        assertNull("the card's buttons keep their faint fill", play.fill)
        assertEquals(base.color(ColorRole.MUTED), play.border)
        assertNull(play.round); assertNull(play.height); assertNull(play.width)
        assertNull("a plain button has no fill", base.element(ThemeElement.BUTTON).fill)
        assertTrue(play.adjusted.isEmpty())
    }

    /** INV-633: the element's own value, then "Match all", then the theme. */
    @Test fun ownValueThenMatchAllThenTheme() {
        val theme = resolver.resolve(mapOf("all.round" to "50", "el.playButton.round" to "10",
            "all.fill" to "#123456", "el.searchField.height" to "60")).theme
        assertEquals(10f, theme.element(ThemeElement.PLAY_BUTTON).round)
        assertEquals("match all reaches the rest", 50f, theme.element(ThemeElement.GAME_CARD).round)
        assertEquals(0xff123456, theme.element(ThemeElement.PANEL).fill)
        assertEquals(60f, theme.element(ThemeElement.SEARCH_FIELD).height)
        assertNull("the overlay has no corners", theme.element(ThemeElement.OVERLAY).round)
    }

    /** INV-634: sliders stay inside each element's range; an out-of-range or malformed value is refused alone. */
    @Test fun valuesOutsideAnElementsRangeAreRefusedAlone() {
        val result = resolver.resolve(mapOf("el.playButton.height" to "10", "el.playButton.width" to "150",
            "el.overlay.opacity" to "0.1", "el.panel.height" to "60", "el.nope.fill" to "#000000", "el.panel.fill" to "red"))
        assertEquals(setOf("el.playButton.height", "el.overlay.opacity", "el.panel.height", "el.nope.fill", "el.panel.fill"),
            result.rejectedKeys)
        assertEquals(150f, result.theme.element(ThemeElement.PLAY_BUTTON).width)
        // "Match all" sizes are kept inside each element's own range.
        val all = resolver.resolve(mapOf("all.height" to "90")).theme
        assertEquals(72f, all.element(ThemeElement.PLATFORM_ROW).height)
        assertEquals(80f, all.element(ThemeElement.SEARCH_FIELD).height)
        assertEquals(90f, all.element(ThemeElement.BUTTON).height)
        assertNull("the card's size follows the Library's layout", all.element(ThemeElement.GAME_CARD).height)
    }

    /** INV-635: an unreadable choice is adjusted for that element only, and both values are shown; nothing else drops. */
    @Test fun anUnreadableElementIsAdjustedAloneAndSaysSo() {
        val theme = resolver.resolve(mapOf("el.playButton.fill" to "#FFFFFF", "el.playButton.content" to "#FFFFF0",
            "el.panel.fill" to "#202020", "color.accent" to "#FFD966")).theme
        val play = theme.element(ThemeElement.PLAY_BUTTON)
        assertEquals(0xffffffffL, play.fill)
        assertTrue(ElementProperty.CONTENT in play.adjusted)
        assertEquals("#FFFFF0", play.requested[ElementProperty.CONTENT])
        assertTrue(ThemeColor.contrast(play.content!!, play.fill!!) >= 4.5)
        assertEquals("other choices stay", 0xff202020, theme.element(ThemeElement.PANEL).fill)
        assertEquals(0xffffd966, theme.color(ColorRole.ACCENT))
        val ring = resolver.resolve(mapOf("el.focusRing.border" to ThemeColor.hex(base.color(ColorRole.BACKGROUND)))).theme
            .element(ThemeElement.FOCUS_RING)
        assertTrue("focus stays visible", ThemeColor.contrast(ring.border!!, base.color(ColorRole.BACKGROUND)) >= 3.0)
        assertTrue(ElementProperty.BORDER in ring.adjusted)
    }

    /** INV-635: the focus colour everywhere follows the focus ring, visible on the background, panels and rows. */
    @Test fun theFocusColourEverywhereFollowsTheRing() {
        val theme = resolver.resolve(mapOf("el.focusRing.border" to "#FF00FF")).theme
        assertEquals(theme.element(ThemeElement.FOCUS_RING).border, theme.color(ColorRole.FOCUS))
        for (role in listOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.INSET)) {
            assertTrue("$role", ThemeColor.contrast(theme.color(ColorRole.FOCUS), theme.color(role)) >= 3.0)
        }
        assertEquals("no ring set: the theme's own", base.color(ColorRole.FOCUS), resolver.resolve(emptyMap()).theme.color(ColorRole.FOCUS))
        val (shade, strength) = resolver.resolve(mapOf("el.overlay.fill" to "#101010", "el.overlay.opacity" to "0.8")).theme.overlay()
        assertEquals(0xff101010, shade); assertEquals(0.8f, strength)
        assertEquals(base.color(ColorRole.BACKGROUND) to base.metric(MetricRole.BACKDROP_SHADE), base.overlay())
    }

    /** INV-636: labels are shown as typed within bounds; the original is the caller's, never replaced in search or voice. */
    @Test fun labelsAreBoundedAndOptional() {
        val result = resolver.resolve(mapOf("label.play" to "Start", "label.tabLibrary" to "Games",
            "label.favorite" to "", "label.search" to "x".repeat(33), "label.nope" to "Hi", "label.tabApps" to "A\u202Eb"))
        assertEquals(setOf("label.favorite", "label.search", "label.nope", "label.tabApps"), result.rejectedKeys)
        assertEquals("Start", result.theme.label(ThemeLabel.PLAY))
        assertEquals("Games", result.theme.label(ThemeLabel.TAB_LIBRARY))
        assertNull(result.theme.label(ThemeLabel.FAVORITE))
    }

    /** INV-633: element settings have their own budget, so a full element theme never refuses the role settings. */
    @Test fun elementSettingsHaveTheirOwnBudget() {
        val elements = ThemeElement.entries.flatMap { e ->
            ElementProperty.entries.filter(e::applies).map { p -> "el.${e.key}.${p.key}" to sample(e, p) }
        }.toMap()
        assertTrue(elements.size <= 256)
        // A full 64-value role budget (63 unknown keys refused alone, and one real) beside every element setting.
        val roles = (1..63).associate { "future.$it" to "value" } + ("metric.titleSp" to "40")
        val result = resolver.resolve(elements + roles)
        assertEquals(40f, result.theme.metric(MetricRole.TITLE))
        assertEquals("only the unknown role keys are refused", (1..63).map { "future.$it" }.toSet(), result.rejectedKeys)
        assertEquals("the element settings applied", 64f, result.theme.element(ThemeElement.PLAY_BUTTON).width)
        assertEquals(setOf("package-size"), resolver.resolve((1..257).associate { "el.x$it.fill" to "#000000" }).rejectedKeys)
        assertTrue(ThemeResolver.propertyKeys().containsAll(elements.keys))
    }

    private fun sample(e: ThemeElement, p: ElementProperty): String = when (p) {
        ElementProperty.FILL -> "#203040"; ElementProperty.CONTENT -> "#F0F0F0"; ElementProperty.BORDER -> "#F0C040"
        else -> e.range(p)!!.start.toString()
    }

    @Test fun hueSaturationBrightnessRoundTrip() {
        for (hex in listOf("#FF0000", "#00FF00", "#0000FF", "#123456", "#FFFFFF", "#000000", "#C08040")) {
            val c = ThemeColor.parse(hex)!!
            val hsv = ThemeColor.toHsv(c)
            assertEquals(hex, ThemeColor.hex(ThemeColor.fromHsv(hsv[0], hsv[1], hsv[2])))
        }
    }
}
