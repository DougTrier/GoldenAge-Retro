/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import org.junit.Assert.*
import org.junit.Test

// T-case coverage (baseline 649): T43 (INV-43), T83 (INV-83).
class ThemeTest {
    private companion object {
        val BRAND = mapOf(
            "brand.gradient" to "0,0,1,1;#000000@0,#FFFFFF@1", "brand.shadow" to "#000000", "brand.shadowOffset" to "0,0",
            "brand.shadowStroke" to "0", "brand.stroke" to "0", "brand.wordSpacing" to "0", "brand.designSize" to "16",
            "brand.swash" to "", "brand.swashStroke" to "0", "brand.initials" to "solid", "brand.solidScale" to "1",
        )
    }

    private val resolver = ThemeResolver.bundled()
    private val base = resolver.resolve(emptyMap()).theme

    /** Concept R001 (baseline 50): rows sit on the inset colour, so text on it must stay readable like on any surface. */
    @Test fun anInsetColourThatMakesTextUnreadableFallsBackToTheDefault() {
        assertEquals(0xff0b1a30, base.color(ColorRole.INSET))
        val result = resolver.resolve(mapOf("color.inset" to "#BCCFE3"))
        assertTrue("color.inset" in result.rejectedKeys)
        assertEquals(base.color(ColorRole.INSET), result.theme.color(ColorRole.INSET))
        // A readable inset is accepted, and an unset one inherits the default.
        assertEquals(0xff000000, resolver.resolve(mapOf("color.inset" to "#000000")).theme.color(ColorRole.INSET))
        assertEquals(26f, base.metric(MetricRole.HEAD)); assertEquals(15f, base.metric(MetricRole.CAPTION)); assertEquals(40f, base.metric(MetricRole.COMPACT))
    }

    @Test fun partialThemeKeepsEveryUnspecifiedRole() {
        val result = resolver.resolve(mapOf("metric.titleSp" to "40"))
        assertTrue(result.rejectedKeys.isEmpty())
        assertEquals(40f, result.theme.metric(MetricRole.TITLE))
        ColorRole.entries.forEach { assertEquals(base.color(it), result.theme.color(it)) }
        MetricRole.entries.filter { it != MetricRole.TITLE }.forEach { assertEquals(base.metric(it), result.theme.metric(it)) }
    }

    @Test fun unreadablePaletteFallsBackWithoutDiscardingValidSizing() {
        val result = resolver.resolve(mapOf("color.text" to "#10233D", "metric.titleSp" to "40"))
        assertEquals(setOf("color.text"), result.rejectedKeys)
        assertEquals(base.color(ColorRole.TEXT), result.theme.color(ColorRole.TEXT))
        assertEquals(40f, result.theme.metric(MetricRole.TITLE))
    }

    @Test fun transparentColorsAndNonFiniteSizesCannotHideControls() {
        val result = resolver.resolve(mapOf("color.focus" to "#00000000", "metric.actionDp" to "0", "metric.bodySp" to "NaN"))
        assertEquals(3, result.rejectedKeys.size)
        assertTrue(result.theme.metric(MetricRole.ACTION) >= 48)
        assertEquals(base.color(ColorRole.FOCUS), result.theme.color(ColorRole.FOCUS))
        assertEquals(base.metric(MetricRole.BODY), result.theme.metric(MetricRole.BODY))
    }

    @Test fun unknownBehaviorFieldsAreNeverInterpretedAsThemeCommands() {
        val result = resolver.resolve(mapOf("launch.command" to "play", "network.receive" to "true"))
        assertEquals(setOf("launch.command", "network.receive"), result.rejectedKeys)
    }

    @Test fun oversizedThemeIsRejectedAsAWhole() {
        val result = resolver.resolve((0..64).associate { "unknown.$it" to "value" })
        assertEquals(setOf("package-size"), result.rejectedKeys)
    }

    @Test fun subsequentMutationOfOverridesCannotChangeResolvedTheme() {
        val values = mutableMapOf("metric.titleSp" to "40")
        val first = resolver.resolve(values).theme
        values["metric.titleSp"] = "55"
        assertEquals(40f, first.metric(MetricRole.TITLE))
        assertEquals(55f, resolver.resolve(values).theme.metric(MetricRole.TITLE))
    }

    /**
     * The bundled default is the floor every other level inherits from, so a role declared in an
     * enum but absent from default.properties would make Theme.color/metric/typography throw at
     * render time. These cases name that decay explicitly instead of relying on the resolver
     * field above failing every test with an unrelated message.
     *
     * The fixture is itself a complete, readable default that is accepted whole, so each refusal
     * below is caused by the one change its case makes (baseline 526: an unreadable fixture without
     * the image role let the unknown-role case pass with the role-set check removed).
     */
    private fun defaultProperties(): MutableMap<String, String> {
        val values = linkedMapOf("schema" to "1")
        val dark = setOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.INSET, ColorRole.TERMINAL, ColorRole.CABINET,
            ColorRole.REEL_TEXT, ColorRole.PAYLINE, ColorRole.LEVER, ColorRole.NIGHT)
        ColorRole.entries.forEach { values["color.${it.key}"] = if (it in dark) "#101010" else "#F0F0F0" }
        MetricRole.entries.forEach { values["metric.${it.key}"] = it.permitted.start.toString() }
        TypeRole.entries.forEach { values["font.${it.key}"] = "sans:400" }
        ImageRole.entries.forEach { values["image.${it.key}"] = it.permitted.first() }
        values.putAll(BRAND)
        return values
    }

    private fun readDefault(values: Map<String, String>) = ThemeResolver.readDefault(
        values.entries.joinToString(System.lineSeparator()) { "${it.key}=${it.value}" }.byteInputStream())

    @Test fun everyDeclaredRoleHasABundledDefault() {
        for (role in ColorRole.entries) assertNotNull("color.${role.key}", base.color(role))
        for (role in MetricRole.entries) assertTrue("metric.${role.key}", base.metric(role).isFinite())
        for (role in TypeRole.entries) assertNotNull("font.${role.key}", base.typography(role))
    }

    @Test fun theTestDefaultIsCompleteReadableAndAccepted() {
        val theme = readDefault(defaultProperties())
        assertEquals(0xffF0F0F0, theme.color(ColorRole.TEXT))
        ImageRole.entries.forEach { assertEquals(it.permitted.first(), theme.image(it)) }
    }

    @Test fun aDefaultMissingASingleRoleIsRefused() {
        for (key in defaultProperties().keys.filterNot { it == "schema" }) {
            val values = defaultProperties().also { it.remove(key) }
            assertThrows("dropping $key must be refused",
                IllegalArgumentException::class.java) { readDefault(values) }
        }
    }

    @Test fun aDefaultWithAnUnknownRoleIsRefused() {
        val values = defaultProperties().also { it["color.invented"] = "#101010" }
        assertThrows(IllegalArgumentException::class.java) { readDefault(values) }
    }

    @Test fun defaultsCannotBeIncompleteOrTooLarge() {
        for (text in listOf("schema=1", "x".repeat(8193))) {
            assertThrows(IllegalArgumentException::class.java) { ThemeResolver.readDefault(text.byteInputStream()) }
        }
    }

    @Test fun changingAPartialThemeNeverMutatesBundledDefaults() {
        resolver.resolve(mapOf("metric.titleSp" to "48"))
        assertEquals(base.metric(MetricRole.TITLE), resolver.resolve(emptyMap()).theme.metric(MetricRole.TITLE))
    }

    @Test fun typographyUsesTheSameInheritanceAndValidationPath() {
        val result = resolver.resolve(mapOf("font.brand" to "sans:800", "font.body" to "script:100"))
        assertEquals(Typography(Typeface.SANS, 800), result.theme.typography(TypeRole.BRAND))
        assertEquals(base.typography(TypeRole.BODY), result.theme.typography(TypeRole.BODY))
        assertEquals(base.typography(TypeRole.TITLE), result.theme.typography(TypeRole.TITLE))
        assertEquals(setOf("font.body"), result.rejectedKeys)
    }

    @Test fun theBundledThemeUsesTheApprovedFonts() {
        assertEquals(Typography(Typeface.SELAWIK, 400), base.typography(TypeRole.BODY))
        assertEquals(Typography(Typeface.SELAWIK, 700), base.typography(TypeRole.TITLE))
        assertEquals(Typography(Typeface.MONOTON, 400), base.typography(TypeRole.BRAND))
        assertEquals(Typography(Typeface.MONOTON, 400), resolver.resolve(mapOf("font.body" to "monoton:400")).theme.typography(TypeRole.BODY))
    }

    /** Baseline 77: the BBS terminal colours from the approved drawings, fixed-width, and both texts readable on black. */
    @Test fun theBundledTerminalIsTheApprovedBbsLookAndMustStayReadable() {
        val base = resolver.resolve(emptyMap()).theme
        assertEquals(0xff000000L, base.color(ColorRole.TERMINAL))
        assertEquals(0xffEEF4FFL, base.color(ColorRole.TERMINAL_TEXT))
        assertEquals(0xff41FF6AL, base.color(ColorRole.TERMINAL_GREEN))
        assertEquals(Typography(Typeface.VT323, 400), base.typography(TypeRole.TERMINAL))
        val dim = resolver.resolve(mapOf("color.terminalGreen" to "#0A2A10"))
        assertTrue("green text too dark to read on the screen is refused", "color.terminalGreen" in dim.rejectedKeys)
        assertEquals(0xff41FF6AL, dim.theme.color(ColorRole.TERMINAL_GREEN))
    }

    /** Baseline 656 (INV-559): the record dot is red by default and must stay visible on the background. */
    @Test fun theRecordDotIsRedAndMustStayVisible() {
        val base = resolver.resolve(emptyMap()).theme
        assertEquals(0xffE53935L, base.color(ColorRole.RECORD))
        val dim = resolver.resolve(mapOf("color.record" to "#140A10"))
        assertTrue("a dot too dark to see on the background is refused", "color.record" in dim.rejectedKeys)
        assertEquals(0xffE53935L, dim.theme.color(ColorRole.RECORD))
    }

    /** Baseline 677: the slot machine's cabinet colours are bundled, and reel text that cannot be read is refused. */
    @Test fun theCabinetIsBundledAndItsReelsMustStayReadable() {
        val base = resolver.resolve(emptyMap()).theme
        assertEquals(0xff5C0D0DL, base.color(ColorRole.CABINET))
        assertEquals(0xffFBF5E6L, base.color(ColorRole.REEL))
        assertEquals(0xff7A1010L, base.color(ColorRole.REEL_TEXT))
        val faint = resolver.resolve(mapOf("color.reelText" to "#E8E0D0"))
        assertTrue("reel text too pale to read on the reel is refused", "color.reelText" in faint.rejectedKeys)
        assertEquals(0xff7A1010L, faint.theme.color(ColorRole.REEL_TEXT))
        val gold = resolver.resolve(mapOf("color.trim" to "#6A1A1A"))
        assertTrue("marquee trim lost in the cabinet red is refused", "color.trim" in gold.rejectedKeys)
    }

    @Test fun theBundledBrandTitleIsTheApprovedTreatment() {
        val brand = base.brand
        assertEquals(Gradient(0f, 0f, .25f, 1f, listOf(
            GradientStop(0f, 0xffBD8335), GradientStop(.25f, 0xffFFF0BB), GradientStop(.43f, 0xffFFDC80),
            GradientStop(.55f, 0xffBD7D2D), GradientStop(.75f, 0xffFFEBAC), GradientStop(1f, 0xffB57729))), brand.gradient)
        assertEquals(0xff311B09, brand.shadow)
        assertEquals(1f, brand.shadowOffsetX); assertEquals(1.5f, brand.shadowOffsetY)
        assertEquals(1.2f, brand.shadowStroke); assertEquals(1.2f, brand.stroke); assertEquals(.9f, brand.solidScale)
        assertEquals(15.4f, brand.wordSpacing); assertEquals(31.9f, brand.designSize)
        assertEquals("M12 13q45 5 92 0m-12 1q116 6 270-3", brand.swash); assertEquals(1.1f, brand.swashStroke)
        assertEquals(listOf(0, 10), brand.initials("Goldenage Retro"))
        assertEquals("a capital inside a word is striped too", listOf(0, 6, 10), brand.initials("GoldenAge Retro"))
    }

    @Test fun eachBrandKeyOverridesAloneAndTheRestInherit() {
        val result = resolver.resolve(mapOf("brand.stroke" to "1.5", "brand.initials" to "solid"))
        assertTrue(result.rejectedKeys.isEmpty())
        assertEquals(1.5f, result.theme.brand.stroke)
        assertEquals(emptyList<Int>(), result.theme.brand.initials("Goldenage Retro"))
        assertEquals(base.brand.copy(stroke = 1.5f, neonInitials = false), result.theme.brand)
    }

    @Test fun invalidBrandValuesAreRejectedAndKeepTheDefault() {
        val bad = mapOf(
            "brand.gradient" to "0,0,0.25,1;#BD8335@0.5,#B57729@0.2",
            "brand.shadow" to "gold",
            "brand.shadowOffset" to "1",
            "brand.stroke" to "NaN",
            "brand.wordSpacing" to "-3",
            "brand.designSize" to "0",
            "brand.swash" to "M0 0 url(#x)",
            "brand.initials" to "sparkle",
            "brand.solidScale" to "1.5",
        )
        for ((key, value) in bad) {
            val result = resolver.resolve(mapOf(key to value))
            assertEquals(key, setOf(key), result.rejectedKeys)
            assertEquals(key, base.brand, result.theme.brand)
        }
        listOf("0,0,0,0;#000000@0,#FFFFFF@1", "0,0,1,1;#000000@0", "0,0,1,1;#000000@0,#FFFFFF@0.9", "0,0,2,1;#000000@0,#FFFFFF@1")
            .forEach { assertEquals(it, setOf("brand.gradient"), resolver.resolve(mapOf("brand.gradient" to it)).rejectedKeys) }
    }

    @Test fun aSwashIsPathDataOnly() {
        assertTrue(resolver.resolve(mapOf("brand.swash" to "")).rejectedKeys.isEmpty())
        assertTrue(resolver.resolve(mapOf("brand.swash" to "M0 0L10 10z")).rejectedKeys.isEmpty())
        for (value in listOf("<script>", "M0 0 e1", "0 0L1 1", "M0 0;L1 1", "M" + "1 ".repeat(60))) {
            assertEquals(value, setOf("brand.swash"), resolver.resolve(mapOf("brand.swash" to value)).rejectedKeys)
        }
    }

    @Test fun oversizedFieldsCannotCreateUnboundedValidationWork() {
        val result = resolver.resolve(mapOf("color.text" to "x".repeat(129)))
        assertEquals(setOf("package-size"), result.rejectedKeys)
    }

    @Test fun acceptedCountsDistinguishWholeRefusalsFromAKeyNamedLikeTheMarker() {
        val valid = mapOf("metric.cornerDp" to "9")
        val cases = listOf(
            (valid + (1..64).associate { "future.$it" to "value" }) to 0,
            (valid + mapOf("k".repeat(65) to "value")) to 0,
            (valid + mapOf("future" to "v".repeat(129))) to 0,
            (valid + (1..63).associate { "future.$it" to "value" }) to 1,
            (valid + mapOf("k".repeat(64) to "v".repeat(128))) to 1,
            (valid + mapOf("future" to "value")) to 1,
            (valid + mapOf("package-size" to "value")) to 1,
            (valid + mapOf("image.backdrop" to "none")) to 2,
            emptyMap<String, String>() to 0,
            mapOf("color.accent" to "#FFFFFF", "color.text" to "#10233D", "metric.titleSp" to "40") to 1,
        )
        for ((overrides, expected) in cases) assertEquals(expected, resolver.acceptedPropertyCount(overrides))
    }

    /** The documented limits are inclusive: 64 overrides, 64-character keys and 128-character values are read. */
    @Test fun theSizeLimitsAreInclusive() {
        assertEquals(64, resolver.resolve((1..64).associate { "unknown.$it" to "value" }).rejectedKeys.size)
        val longKey = "k".repeat(64)
        assertEquals(setOf(longKey), resolver.resolve(mapOf(longKey to "value")).rejectedKeys)
        assertEquals(setOf("package-size"), resolver.resolve(mapOf("k".repeat(65) to "value")).rejectedKeys)
        assertEquals(setOf("color.text"), resolver.resolve(mapOf("color.text" to "x".repeat(128))).rejectedKeys)
    }

    /** The documented palette rule: an unreadable result discards every colour override, even one valid alone. */
    @Test fun anUnreadablePaletteDiscardsEveryColourOverride() {
        assertTrue(resolver.resolve(mapOf("color.accent" to "#FFFFFF")).rejectedKeys.isEmpty())
        val result = resolver.resolve(mapOf("color.accent" to "#FFFFFF", "color.text" to "#10233D", "metric.titleSp" to "40"))
        assertEquals(setOf("color.accent", "color.text"), result.rejectedKeys)
        assertEquals(base.color(ColorRole.ACCENT), result.theme.color(ColorRole.ACCENT))
        assertEquals(40f, result.theme.metric(MetricRole.TITLE))
    }

    /** The constructor's documented error: defaults that fail the readability rules are refused, never used. */
    @Test fun aResolverRefusesUnreadableDefaults() {
        val unreadable = Theme(
            ColorRole.entries.associateWith { base.color(if (it == ColorRole.TEXT) ColorRole.BACKGROUND else it) },
            MetricRole.entries.associateWith { base.metric(it) }, TypeRole.entries.associateWith { base.typography(it) },
            base.brand, ImageRole.entries.associateWith { base.image(it) })
        assertThrows(IllegalArgumentException::class.java) { ThemeResolver(unreadable) }
        assertTrue(ThemeResolver(base).resolve(emptyMap()).rejectedKeys.isEmpty())
    }

    /** Baseline 55: the approved C27 backdrop is the bundled default; a theme may choose none, never an unknown picture. */
    @Test fun theBackdropIsTheBundledArcadeDimmedAsApprovedAndOnlyKnownPicturesAreAccepted() {
        val resolver = ThemeResolver.bundled()
        val theme = resolver.resolve(emptyMap()).theme
        assertEquals("arcade", theme.image(ImageRole.BACKDROP))
        assertEquals(0.62f, theme.metric(MetricRole.BACKDROP_SHADE))
        assertEquals(0.78f, theme.metric(MetricRole.GLASS))
        assertEquals("none", resolver.resolve(mapOf("image.backdrop" to "none")).theme.image(ImageRole.BACKDROP))
        val unknown = resolver.resolve(mapOf("image.backdrop" to "https://example.com/x.png"))
        assertEquals("arcade", unknown.theme.image(ImageRole.BACKDROP))
        assertTrue("image.backdrop" in unknown.rejectedKeys)
        val tooLight = resolver.resolve(mapOf("metric.backdropShade" to "0.2"))
        assertEquals("the dimming floor keeps text readable", 0.62f, tooLight.theme.metric(MetricRole.BACKDROP_SHADE))
        assertTrue("metric.backdropShade" in tooLight.rejectedKeys)
    }
}
