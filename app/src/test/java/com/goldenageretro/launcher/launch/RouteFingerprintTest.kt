/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.persistence.LaunchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral JVM verification of [computeRouteFingerprint], [validCorePath], [storageChangedReason],
 * and [RetroArchVersion].
 */
class RouteFingerprintTest {
    private val hex64 = Regex("[0-9a-f]{64}")

    private fun route(
        id: String = "route-1",
        pkg: String = "org.example.emu",
        activity: String = "org.example.emu.MainActivity",
        systems: Set<String> = setOf("super-nintendo", "nes"),
        handoff: Handoff = Handoff.ViewData(),
    ) = EmulatorRoute(id, pkg, activity, systems, handoff)

    @Test fun fingerprintIsDeterministicSha256AndOrderInvariantAcrossSystems() {
        val first = computeRouteFingerprint(route(systems = setOf("nes", "super-nintendo")), "sig-1", null)
        val second = computeRouteFingerprint(route(systems = setOf("super-nintendo", "nes")), "sig-1", null)
        assertNotNull(first)
        assertTrue(hex64.matches(first!!))
        assertEquals(first, second)
        assertNotEquals(first, computeRouteFingerprint(route(), "sig-2", null))
    }

    @Test fun viewDataFlagsAffectFingerprintExceptClearTaskInvariant() {
        val base = computeRouteFingerprint(route(handoff = Handoff.ViewData()), "sig", null)
        val clearTask = computeRouteFingerprint(route(handoff = Handoff.ViewData(clearTask = true)), "sig", null)
        assertEquals("INV-738: ViewData.clearTask keeps existing remembered fingerprint", base, clearTask)

        val variants = listOf(
            Handoff.ViewData(path = true),
            Handoff.ViewData(path = true, bare = true),
            Handoff.ViewData(action = "org.example.OPEN"),
            Handoff.ViewData(clipData = true),
            Handoff.ViewData(titleDirectory = true),
            Handoff.ViewData(namedDocument = true),
            Handoff.ViewData(requiredExtension = "nsp"),
            Handoff.ViewData(systemExtra = "SYS"),
        ).map { computeRouteFingerprint(route(handoff = it), "sig", null)!! }
        assertEquals(variants.size, variants.toSet().size)
        assertFalse(base in variants)
    }

    @Test fun extraLinkStoreTitleNativeAndRetroArchHandoffsProduceDistinctFingerprints() {
        val extraBase = computeRouteFingerprint(
            route(handoff = Handoff.ExtraLink("act", "ROM")), "sig", null,
        )
        val extraClear = computeRouteFingerprint(
            route(handoff = Handoff.ExtraLink("act", "ROM", clearTask = true)), "sig", null,
        )
        val extraInts = computeRouteFingerprint(
            route(handoff = Handoff.ExtraLink("act", "ROM", integers = mapOf("slot" to 2))), "sig", null,
        )
        val extraPs3 = computeRouteFingerprint(
            route(handoff = Handoff.ExtraLink("act", "ROM", path = true, ps3Directory = true)), "sig", null,
        )
        val store = computeRouteFingerprint(
            route(handoff = Handoff.StoreId("act", "app_id", asInt = true, sourceExtra = "src",
                sources = mapOf("steam" to "steam"), alsoIn = listOf("alt"), booleans = mapOf("fs" to true))),
            "sig", null,
        )
        val title = computeRouteFingerprint(route(handoff = Handoff.TitleId()), "sig", null)
        val scumm = computeRouteFingerprint(route(handoff = Handoff.ScummVmTarget), "sig", null)
        val pandaUnconf = computeRouteFingerprint(route(handoff = Handoff.PandaLibraryTarget), "sig", null)
        val pandaConf = computeRouteFingerprint(route(handoff = Handoff.PandaLibraryTarget), "sig", null, "digest-a")
        val javaUnconf = computeRouteFingerprint(route(handoff = Handoff.ConvertedJavaDirectory), "sig", null)
        val javaConf = computeRouteFingerprint(route(handoff = Handoff.ConvertedJavaDirectory), "sig", null, "digest-b")
        val raRoute = route(pkg = "com.retroarch.aarch64", handoff = Handoff.RetroArchCore("snes9x"))
        assertNull(
            "RetroArch route without verified core cannot fingerprint",
            computeRouteFingerprint(raRoute, "sig", null),
        )
        val raCore = CorePresence.Verified(
            "/data/user/0/com.retroarch.aarch64/cores/snes9x_libretro_android.so",
            "abc123",
        )
        val raFp = computeRouteFingerprint(raRoute, "sig", raCore)

        val all = listOf(
            extraBase, extraClear, extraInts, extraPs3, store, title, scumm,
            pandaUnconf, pandaConf, javaUnconf, javaConf, raFp,
        )
        assertTrue(all.all { it != null && hex64.matches(it) })
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun fingerprintRejectsExcessiveFieldCountOrLength() {
        val tooManySystems = (1..130).map { "sys-$it" }.toSet()
        assertNull(computeRouteFingerprint(route(systems = tooManySystems), "sig", null))
        assertNull(computeRouteFingerprint(route(id = "x".repeat(513)), "sig", null))
        assertNotNull(computeRouteFingerprint(route(id = "x".repeat(512)), "sig", null))
    }

    @Test fun validCorePathEnforcesRetroArchHandoffBoundsAndPackageMatch() {
        val raRoute = route(pkg = "com.retroarch.aarch64", handoff = Handoff.RetroArchCore("snes9x"))
        val good = "/data/user/0/com.retroarch.aarch64/cores/snes9x_libretro_android.so"
        assertTrue(validCorePath(raRoute, good))
        assertFalse(validCorePath(route(handoff = Handoff.ViewData()), good))
        assertFalse(validCorePath(raRoute, ""))
        assertFalse(validCorePath(raRoute, "/" + "a".repeat(512)))
        assertFalse(validCorePath(raRoute, "/data/user/0/com.retroarch/cores/snes9x_libretro_android.so"))
        assertFalse(validCorePath(raRoute, "/data/user/0/com.retroarch.aarch64/cores/fceumm_libretro_android.so"))
        assertFalse(
            validCorePath(
                raRoute,
                "/data/user/0/com.retroarch.aarch64/cores/../cores/snes9x_libretro_android.so",
            ),
        )
    }

    @Test fun storageChangedReasonMapsAllLaunchSourceStates() {
        val away = LaunchSource.FolderAway("content://tree", "doc-1", "Game", "nes")
        val ready = LaunchSource.Ready("content://tree", "doc-1", "Game", "nes")
        assertEquals(
            LaunchOutcome.Reason.NotInLibrary,
            storageChangedReason(LaunchSource.NotInLibrary, isShare = false),
        )
        assertEquals(
            LaunchOutcome.Reason.FolderUnavailable,
            storageChangedReason(LaunchSource.FolderUnavailable, isShare = true),
        )
        assertEquals(LaunchOutcome.Reason.ShareAway, storageChangedReason(away, isShare = true))
        assertEquals(LaunchOutcome.Reason.FolderUnavailable, storageChangedReason(away, isShare = false))
        assertEquals(LaunchOutcome.Reason.Incomplete, storageChangedReason(LaunchSource.Incomplete, isShare = false))
        assertEquals(LaunchOutcome.Reason.Unavailable, storageChangedReason(LaunchSource.Unavailable, isShare = false))
        assertEquals(LaunchOutcome.Reason.Unavailable, storageChangedReason(ready, isShare = false))
    }

    @Test fun retroArchVersionParsesRelaunchAndPlayDocumentThresholdsStrictly() {
        assertFalse(RetroArchVersion.relaunches("1.21.9"))
        assertFalse(RetroArchVersion.relaunches("1.16.0_GIT"))
        assertTrue(RetroArchVersion.relaunches("1.22"))
        assertTrue(RetroArchVersion.relaunches("1.22.2_GIT"))
        assertTrue(RetroArchVersion.relaunches("2.0.0"))
        assertFalse(RetroArchVersion.relaunches("1.22.2_CUSTOM"))
        assertFalse(RetroArchVersion.relaunches("1.22.2\n"))
        assertFalse(RetroArchVersion.relaunches("1.22." + "0".repeat(30)))

        assertFalse(RetroArchVersion.playDocumentLaunch("1.22.2 (2026-10-29)"))
        assertTrue(RetroArchVersion.playDocumentLaunch("1.22.2 (2026-10-30)"))
        assertTrue(RetroArchVersion.playDocumentLaunch("1.23.0 (2027-01-15)"))
        assertFalse(RetroArchVersion.playDocumentLaunch("1.22.2 (2026-02-30)"))
        assertFalse(RetroArchVersion.playDocumentLaunch("1.22.2_GIT"))
        assertFalse(RetroArchVersion.playDocumentLaunch("1.22.2 (2026-10-30) extra padding here"))
    }
}
