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
import org.junit.Assert.assertTrue
import org.junit.Test

// T-case coverage (baseline 649): T126 (INV-126).
/** docs/baselines/IMPLEMENTATION-BASELINE-16.md §7. */
class DeviceCatalogTest {
    private fun fields(model: String? = "OdinLite_M2", device: String? = "odinlite_6877_fhd_v1", board: String? = "odinlite_6877_fhd_v1",
        abis: List<String>? = listOf("arm64-v8a", "armeabi-v7a", "armeabi"), fingerprint: String? = "odin/fp") = DeviceFields(
        Observed.text(model), Observed.text(device), Observed.text(board),
        abis?.let { Observed.Known(it) } ?: Observed.Unknown(UnknownReason.ReadFailed), Observed.text(fingerprint),
        Observed.Unknown(UnknownReason.ApiUnavailable))

    private fun parsed(text: String) = (DeviceCatalog.parse(text) as CatalogParse.Parsed).profiles
    private val all get() = parsed(BundledCatalog.TEXT)
    // The Odin's measured record, the fixture the matcher cases below were written against.
    private val bundled get() = all.filter { it.id == "odin-lite-m2" }

    private fun catalog(vararg records: String) = "catalog gra-devices 1\n" + records.joinToString("")
    private fun record(id: String, vararg lines: String) =
        "record $id\n" + lines.joinToString("") { "$it\n" } + "source user-reported\ndate 2026-09-24\nend\n"

    // --- Parser ------------------------------------------------------------------------------------

    @Test
    fun `the bundled baseline is valid and holds only measured devices, the Odin among them`() {
        assertEquals(listOf("ayn-thor", "odin-lite-m2", "retroid-pocket-5"), all.map { it.id }.sorted())
        assertTrue(all.all { it.source == ProfileSource.UserReported })
        val profile = bundled.single()
        assertEquals("odin-lite-m2", profile.id); assertEquals(ProfileSource.UserReported, profile.source)
        assertEquals("odinlite_6877_fhd_v1", profile.board)
    }

    @Test
    fun `malformed catalogs are rejected whole`() {
        val bad = listOf(
            "" to "header", "catalog gra-devices 2\n" to "header",
            catalog("record Bad_Id\nmodel X\nsource user-reported\ndate 2026-09-24\nend\n") to "id",
            catalog(record("a", "model X"), record("a", "model Y")) to "duplicate id",
            catalog(record("a", "model X"), record("b", "model X")) to "shared key",
            catalog(record("a", "board only")) to "no identifying field",
            catalog(record("a", "model X", "colour red")) to "unknown field",
            catalog(record("a", "model X", "model X")) to "duplicate model",
            catalog(record("a", "model X", "board b", "board c")) to "duplicate single",
            catalog("record a\nmodel X\nsource user-reported\ndate 2026-09-24\n") to "unclosed",
            catalog("record a\nmodel X\nsource rumour\ndate 2026-09-24\nend\n") to "source",
            catalog("record a\nmodel X\nsource user-reported\ndate yesterday\nend\n") to "date",
            catalog("record a\nmodel  X\nsource user-reported\ndate 2026-09-24\nend\n") to "whitespace",
            catalog(record("a", "model " + "x".repeat(DeviceCatalog.MAX_FIELD_BYTES))) to "field bound",
            catalog(record("a", "model X", *(0..DeviceCatalog.MAX_VARIANTS).map { "variant v$it Label" }.toTypedArray())) to "variant bound",
        )
        for ((text, label) in bad) assertTrue(label, DeviceCatalog.parse(text) is CatalogParse.Rejected)
    }

    @Test
    fun `a catalog can never claim a tested configuration`() {
        val text = catalog("record a\nmodel X\nboard b\nsource tested-configuration\ndate 2026-09-24\nend\n")
        assertTrue(DeviceCatalog.parse(text) is CatalogParse.Rejected)
    }

    @Test
    fun `the parse budget stops a slow parse`() {
        var now = 0L
        val text = catalog(*(1..3).map { record("r$it", "model M$it") }.toTypedArray())
        assertTrue(DeviceCatalog.parse(text) { now.also { now += 3_000 } } is CatalogParse.Rejected)
    }

    // --- Matching ------------------------------------------------------------------------------------

    @Test
    fun `the real Odin matches its record at reported confidence`() {
        val match = DeviceMatcher.match(fields(), bundled) as ProfileMatch.Matched
        assertEquals("odin-lite-m2", match.profile.id); assertEquals(ProfileConfidence.Reported, match.confidence)
    }

    @Test
    fun `the platform property this app never reads would have contradicted the device`() {
        // The record as first drafted used ro.board.platform; the app reads Build.BOARD.
        val drafted = parsed(catalog(record("odin", "model OdinLite_M2", "board mt6877")))
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(), drafted))
    }

    @Test
    fun `an identifying field alone never matches`() {
        val identifyingOnly = parsed(catalog(record("odin", "model OdinLite_M2")))
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(), identifyingOnly))
    }

    @Test
    fun `one contradiction rules a profile out, and unknown fields neither help nor hurt`() {
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(board = "other"), bundled))
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(abis = listOf("x86_64")), bundled))
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(device = "different"), bundled))
        // Board unknown: the ABI list still corroborates, and nothing contradicts.
        assertTrue(DeviceMatcher.match(fields(board = null), bundled) is ProfileMatch.Matched)
        // Both corroborating fields unknown: identification alone is not enough.
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(board = null, abis = null), bundled))
    }

    @Test
    fun `an unknown model is generic, never matched on a similar name`() {
        assertEquals(ProfileMatch.Generic, DeviceMatcher.match(fields(model = "OdinLite_M3", device = "odinlite_m3"), bundled))
    }

    @Test
    fun `two fitting profiles are ambiguous, and variants are offered, never guessed`() {
        val two = parsed(catalog(record("a", "model M", "board b"), record("c", "device d", "board b")))
        val match = DeviceMatcher.match(fields(model = "M", device = "d", board = "b", abis = null), two)
        assertEquals(listOf("a", "c"), (match as ProfileMatch.Ambiguous).candidates.map { it.id })
        val variants = parsed(catalog(record("duo", "model Duo", "board b", "variant a Layout A", "variant b Layout B")))
        val matched = DeviceMatcher.match(fields(model = "Duo", device = null, board = "b", abis = null), variants) as ProfileMatch.Matched
        assertEquals(listOf("a", "b"), matched.variantCandidates.map { it.id })
    }

    @Test
    fun `only a local qualification record for this exact build and app version earns tested`() {
        val record = QualificationRecord("odin-lite-m2", "odin/fp", "1.0")
        assertEquals(ProfileConfidence.Tested, (DeviceMatcher.match(fields(), bundled, listOf(record), "1.0") as ProfileMatch.Matched).confidence)
        assertEquals(ProfileConfidence.Reported, (DeviceMatcher.match(fields(), bundled, listOf(record), "1.1") as ProfileMatch.Matched).confidence)
        assertEquals(ProfileConfidence.Reported, (DeviceMatcher.match(fields(fingerprint = "odin/other"), bundled, listOf(record), "1.0") as ProfileMatch.Matched).confidence)
    }

    // --- Desired versus effective ------------------------------------------------------------------------

    private val suggesting = parsed(catalog(record("odin", "model OdinLite_M2", "board odinlite_6877_fhd_v1", "suggest density compact")))

    @Test
    fun `a reported profile only offers, a tested one applies, and the user always wins`() {
        val reported = DeviceMatcher.match(fields(), suggesting)
        assertEquals(EffectiveSetting("normal", SettingOrigin.Generic, "compact", null), DeviceSettings.resolve("density", null, "normal", reported, null))
        val tested = DeviceMatcher.match(fields(), suggesting, listOf(QualificationRecord("odin", "odin/fp", "1.0")), "1.0")
        assertEquals(EffectiveSetting("compact", SettingOrigin.Profile, null, null), DeviceSettings.resolve("density", null, "normal", tested, null))
        assertEquals(EffectiveSetting("large", SettingOrigin.User, "compact", null), DeviceSettings.resolve("density", "large", "normal", tested, null))
        assertEquals(EffectiveSetting("normal", SettingOrigin.Generic, null, null), DeviceSettings.resolve("density", null, "normal", ProfileMatch.Generic, null))
    }

    @Test
    fun `a missing capability lowers the effective value and keeps the desired one`() {
        val lost = DeviceSettings.resolve("second-screen", "on", "off", ProfileMatch.Generic, "second display not present")
        assertEquals(EffectiveSetting("off", SettingOrigin.Generic, null, "second display not present"), lost)
        // The desired value was an input, never rewritten: when the capability returns it takes effect again.
        assertEquals(EffectiveSetting("on", SettingOrigin.User, null, null), DeviceSettings.resolve("second-screen", "on", "off", ProfileMatch.Generic, null))
    }

    /** INV-832: the Thor's record names its measured top screen; a second top-screen line rejects the catalog. */
    @Test
    fun `the top screen is read once and only the Thor names one`() {
        assertEquals("Built-in Screen", all.single { it.id == "ayn-thor" }.topScreen)
        assertEquals(listOf(null, null), all.filter { it.id != "ayn-thor" }.map { it.topScreen })
        assertEquals("A B", parsed(catalog(record("x", "model X", "top-screen A B"))).single().topScreen)
        assertTrue(DeviceCatalog.parse(catalog(record("x", "model X", "top-screen A", "top-screen B"))) is CatalogParse.Rejected)
    }
}
