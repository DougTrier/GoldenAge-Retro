/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.controlsAvailableForEdition
import com.goldenageretro.launcher.setup.installedProfileTargets
import com.goldenageretro.launcher.setup.PreLaunchGateDecision
import com.goldenageretro.launcher.setup.evaluatePreLaunchForRoute
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only installed package and setup checks. No device profile is applied and no game is dispatched. */
@RunWith(AndroidJUnit4::class)
class InstalledControllerCoverageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val packages = context.packageManager
    private val profiles = EmulatorMappingProfiles
    private val direct = mapOf(
        "com.retroarch.aarch64" to "com.retroarch.aarch64.documents",
        "com.retroarch.ra32" to "com.retroarch.ra32.documents",
        "org.dolphinemu.dolphinemu" to "org.dolphinemu.dolphinemu.user",
        "info.cemu.cemu" to "info.cemu.cemu.provider",
    )
    private val editions = mapOf(
        "com.retroarch.aarch64" to "retroarch",
        "com.retroarch.ra32" to "retroarch32",
        "org.dolphinemu.dolphinemu" to "dolphin",
        "info.cemu.cemu" to "cemu",
        "org.ppsspp.ppsspp" to "ppsspp",
        "org.ppsspp.ppssppgold" to "ppssppgold",
        "org.ppsspp.ppsspplegacy" to "ppsspplegacy",
        "com.flycast.emulator" to "flycast",
    )

    private fun initialUri(intent: Intent): Uri? =
        IntentCompat.getParcelableExtra(intent, DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java)

    @Test fun pickerHintsOnlyNameReviewedProviderDocumentsAndNeverAnAndroidUserPath() {
        for (spec in profiles.ALL_SPECS) {
            val request = profiles.buildDirectJumpSafIntent(spec)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.action)
            val hint = initialUri(request)
            if (spec.id == "dolphin" || spec.id == "cemu") {
                assertEquals(DocumentsContract.buildDocumentUri(checkNotNull(spec.providerAuthority), "root"), hint)
                assertEquals("root", DocumentsContract.getDocumentId(checkNotNull(hint)))
            } else {
                assertNull(spec.id, hint)
            }
            val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            assertEquals(required, request.flags and required)
        }
    }

    @Test fun controllerHintUsesTheSameEditionsCoreDataParentWithoutExtraGrants() {
        val user = RetroArchCoreAccessContract.userOf(Process.myUid())
        for (spec in profiles.ALL_SPECS.filter(ControllerDestinations::retroArch)) {
            val pkg = spec.packageName
            val authority = checkNotNull(spec.providerAuthority)
            val plain = profiles.buildDirectJumpSafIntent(spec)
            val roots = listOf("/data/user/$user/$pkg", "/mnt/expand/volume/user/$user/$pkg") +
                if (user == 0) listOf("/data/data/$pkg") else emptyList()
            for (root in roots) {
                val cores = DocumentsContract.buildDocumentUri(authority, "$root/cores")
                val hint = RetroArchCoreAccessRequest(pkg, spec.label, authority, root, "a".repeat(64), cores)
                val result = profiles.buildDirectJumpSafIntent(spec, hint)
                assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, result.action)
                assertEquals(plain.flags, result.flags)
                assertEquals(DocumentsContract.buildDocumentUri(authority, root), initialUri(result))
                assertFalse(cores == initialUri(result))
                assertNull(result.data)
                assertNull(result.clipData)
            }
        }
    }

    @Test fun missingStaleCrossEditionOrCrossUserMetadataFallsBackToTheOrdinaryPicker() {
        val arm = checkNotNull(profiles.specForPackage("com.retroarch.aarch64"))
        val legacy = checkNotNull(profiles.specForPackage("com.retroarch.ra32"))
        val user = RetroArchCoreAccessContract.userOf(Process.myUid())
        val authority = checkNotNull(arm.providerAuthority)
        val home = "/data/user/$user/${arm.packageName}"
        fun request(root: String) = RetroArchCoreAccessRequest(arm.packageName, arm.label, authority, root,
            "a".repeat(64), DocumentsContract.buildDocumentUri(authority, "$root/cores"))
        val correct = request(home)
        val plain = profiles.buildDirectJumpSafIntent(arm)
        for (hint in listOf(null, correct.copy(packageName = legacy.packageName),
            correct.copy(authority = checkNotNull(legacy.providerAuthority)),
            correct.copy(initialUri = DocumentsContract.buildDocumentUri(authority, "$home/autoconfig")),
            correct.copy(installationFingerprint = ""), request("$home/cores"),
            request("/data/user/${user + 1}/${arm.packageName}"), request("/data/user/$user/${legacy.packageName}"),
        )) {
            val result = profiles.buildDirectJumpSafIntent(arm, hint)
            assertEquals(plain.action, result.action)
            assertEquals(plain.flags, result.flags)
            assertNull(initialUri(result))
        }
        assertNull(initialUri(profiles.buildDirectJumpSafIntent(legacy, correct)))
    }

    @Test fun installedRetroArchControllerHintsAreRestrictedToVerifiedProviderMetadata() = runBlocking {
        for (spec in profiles.ALL_SPECS.filter(ControllerDestinations::retroArch)) {
            val prepared = prepareControllerPickerHint(context, spec)
            val hint = initialUri(profiles.buildDirectJumpSafIntent(spec, prepared))
            if (prepared == null) {
                assertNull(hint)
            } else {
                val app = checkNotNull(installed(spec.packageName)?.applicationInfo)
                assertEquals(spec.providerAuthority, hint?.authority)
                assertEquals(app.dataDir, DocumentsContract.getDocumentId(checkNotNull(hint)))
                assertFalse(prepared.initialUri == hint)
            }
            report("controllerPicker=${spec.id} verifiedCoreDataHint=${hint != null}")
        }
    }

    @Test fun firstPlayUsesLiveInstallationAndPadOnlyForSupportedProviderSystems() {
        val store = DeviceSetupStore(context)
        val pads = AndroidControllerProbe.detectRealControllers()
        for (spec in profiles.ALL_SPECS) {
            val pkg = spec.packageName
            val info = installed(pkg) ?: continue
            val identity = GameLauncher.packageIdentity(info) ?: continue
            val system = when (spec.id) {
                "dolphin" -> "gamecube"
                "cemu" -> "wiiu"
                "flycast" -> "dreamcast"
                "retroarch", "retroarch32" -> "snes"
                else -> "psp"
            }
            assertEquals(pkg, PreLaunchGateDecision.ProceedImmediately,
                evaluatePreLaunchForRoute(context, system, pkg, "$identity-changed"))
            val before = store.recordFor(pkg)
            val answer = evaluatePreLaunchForRoute(context, system, pkg, identity)
            val offered = answer as? PreLaunchGateDecision.OfferFirstLaunchMapping
            val exported = direct[pkg]?.let { hasOwnedProvider(pkg, it) } == true
            val picker = profiles.canRequestControllerTree(spec, info.versionName)
            if (!picker) {
                assertFalse(spec in installedProfileTargets(context))
                if (store.savedSafTreeUri(pkg) == null) {
                    assertFalse(controlsAvailableForEdition(context, store, spec, info.versionName.orEmpty()))
                }
            }
            val supported = info.applicationInfo?.enabled == true && exported && picker &&
                ControllerPad.canUse(spec, pads.firstOrNull(), pads)
            if (!supported || before.controlsPending || before.mappingStatus == EmulatorMappingStatus.DONT_ASK_AGAIN) {
                assertNull(pkg, offered)
            } else if (before.mappingStatus == EmulatorMappingStatus.NEVER_PROMPTED) {
                assertNotNull(pkg, offered)
            }
            if (offered != null) {
                assertEquals(pkg, spec, offered.spec)
                assertEquals(pkg, identity, offered.installation)
            }
            if (spec.id == "dolphin") {
                assertFalse(pkg, evaluatePreLaunchForRoute(context, "wii", pkg, identity)
                    is PreLaunchGateDecision.OfferFirstLaunchMapping)
            }
            assertEquals(pkg, before, store.recordFor(pkg))
            report("firstPlay=${spec.id} system=$system status=${before.mappingStatus} offered=${offered != null}")
        }
    }

    @Test fun everySetupEditionHasGuidanceWithoutClaimingAnUntestedVersion() {
        for (target in profiles.ALL_SPECS) {
            val pkg = target.packageName
            val guide = requireNotNull(ControlsGuidance.guide(context, pkg)) { pkg }
            assertTrue(pkg, guide.system.isNotBlank())
            assertTrue(pkg, ControlsGuidance.version(guide, null) is GuideVersion.NotChecked)
            assertTrue(pkg, ControlsGuidance.version(guide, "unverified") is GuideVersion.NotChecked)
            if (profiles.isPpsspp(target.id)) assertTrue(pkg, guide.system.contains("Memory Stick"))
        }
        assertNull(ControlsGuidance.guide(context, "com.flycast.emulator.unverified"))
    }

    @Test fun multiSystemGuidesSeparateNativeInstructionsFromGoldenAgeSetup() {
        val dolphin = "org.dolphinemu.dolphinemu"
        val official = requireNotNull(ControlsGuidance.guide(context, dolphin))
        assertTrue(official.system.contains("Wii Input"))
        assertFalse(official.system.contains("GoldenAge"))
        assertTrue(official.setupNote.contains("GameCube controller 1"))
        assertNotNull(profiles.specForPlatform(dolphin, "gamecube"))
        assertNull(profiles.specForPlatform(dolphin, "wii"))

        val handheld = "org.dolphinemu.handheld"
        val native = requireNotNull(ControlsGuidance.guide(context, handheld))
        assertEquals("Dolphin for Handheld", native.name)
        assertTrue(native.system.isNotBlank() && !native.system.contains("GoldenAge"))
        assertTrue(native.setupNote.isEmpty())
        assertNull(profiles.specForPlatform(handheld, "gamecube"))

        val flycast = "com.flycast.emulator"
        val guide = requireNotNull(ControlsGuidance.guide(context, flycast))
        assertTrue(guide.system.contains("NAOMI") && guide.system.contains("Atomiswave"))
        assertFalse(guide.system.contains("data folder"))
        assertTrue(guide.setupNote.contains("Dreamcast"))
        assertNotNull(profiles.specForPlatform(flycast, "dreamcast"))
        assertNull(profiles.specForPlatform(flycast, "naomi"))
        assertNull(profiles.specForPlatform(flycast, "atomiswave"))
    }

    @Test fun installedEditionsAndLiveBindingsAreScopedToTheirOwnPackage() {
        val pads = AndroidControllerProbe.detectRealControllers()
        report("controllers=${pads.size} eligibility=package-and-transport grants=unchecked")
        pads.forEachIndexed { index, pad ->
            report("pad=$index number=${pad.controllerNumber} axes=${pad.motionAxes.sorted()} " +
                "keys=${pad.supportedKeys.sorted()} hat=${pad.hasHatAxes} " +
                "triggerAxes=${pad.leftTriggerAxis},${pad.rightTriggerAxis}")
            assertEquals(pad.motionAxes, pad.motionAxisSources.keys)
        }

        assertEquals(editions.size, profiles.ALL_SPECS.size)
        assertEquals(editions, profiles.ALL_SPECS.associate { it.packageName to it.id })
        assertEquals(direct.keys, profiles.TIER_1_SPECS.map { it.packageName }.toSet())
        assertEquals(editions.keys - direct.keys, profiles.TIER_2_SPECS.map { it.packageName }.toSet())
        val present = mutableListOf<String>()
        for (spec in profiles.ALL_SPECS) {
            val pkg = spec.packageName
            assertEquals(pkg, spec, profiles.specForPackage(pkg))
            assertEquals(pkg, direct[pkg], spec.providerAuthority)
            assertTrue(pkg, ControllerDestinations.isKnown(spec))
            val other = direct.values.first { it != spec.providerAuthority }
            val mixed = spec.copy(providerAuthority = other)
            assertFalse(pkg, ControllerDestinations.isKnown(mixed))
            val info = installed(pkg)
            val enabled = info?.applicationInfo?.enabled == true
            val expected = direct[pkg]
            val matching = expected != null && hasOwnedProvider(pkg, expected)
            assertEquals(pkg, matching, profiles.hasExportedDocumentsProvider(context, spec))
            if (matching) assertNotNull(pkg, info)
            if (expected != null) {
                assertFalse(pkg, profiles.hasExportedDocumentsProvider(context, mixed))
            }
            val picker = profiles.canRequestControllerTree(spec, info?.versionName)
            val eligible = enabled && (expected == null || matching) && picker
            val version = info?.versionName?.take(64)?.replace(Regex("[^a-zA-Z0-9._+-]"), "_") ?: "-"
            report("package=$pkg id=${spec.id} installed=${info != null} version=$version enabled=$enabled " +
                "route=${if (expected == null) "folder" else "provider"} " +
                "expected=${expected ?: "-"} exportedMatch=$matching versionAllowsTree=$picker eligible=$eligible")
            if (info == null) continue
            present += pkg
            pads.forEachIndexed { index, pad ->
                val supported = ControllerPad.canUse(spec, pad, pads)
                if (index > 0 && !profiles.isPpsspp(spec.id)) assertFalse(pkg, supported)
                if (supported) {
                    val target = ControllerDestinations.forWrite(spec, "", pad, pads)
                    assertTrue(pkg, ControllerDestinations.isKnown(target))
                    assertEquals(pkg, target.packageName)
                    assertEquals(expected, target.providerAuthority)
                }
                reportBindings(spec, index, pad, eligible && supported)
            }
        }
        report("PPSSPP=${present.filter { it.startsWith("org.ppsspp.") }} " +
            "RA32=${present.filter { it == "com.retroarch.ra32" }}")
        assertNull(profiles.specForPackage("org.azahar_emu.azahar"))
    }

    // The integer flags overload supports every Android version in the device matrix.
    @Suppress("DEPRECATION")
    private fun installed(pkg: String): PackageInfo? = try {
        packages.getPackageInfo(pkg, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    // Query only metadata for this package. The integer overload also covers Android 11 and 12.
    @Suppress("DEPRECATION")
    private fun hasOwnedProvider(pkg: String, authority: String): Boolean {
        val intent = Intent(DocumentsContract.PROVIDER_INTERFACE).setPackage(pkg)
        return packages.queryIntentContentProviders(intent, 0).any { result ->
            val provider = result.providerInfo ?: return@any false
            provider.packageName == pkg && provider.authority == authority && provider.exported
        }
    }

    private fun reportBindings(spec: EmulatorMappingSpec, index: Int, pad: DetectedController, eligible: Boolean) {
        for (layout in ControllerFaceLayout.entries) {
            val prefix = "profile=${spec.id} pad=$index layout=$layout"
            val file = try {
                profiles.generateProfile(spec, pad, layout, isSecondary = false)
            } catch (_: IllegalArgumentException) {
                if (spec.id == "cemu") assertFalse("$prefix incomplete GamePad was offered", eligible)
                report("$prefix generated=false usableTarget=false")
                continue
            }
            assertTrue(prefix, file.isNotBlank())
            val bindings = when (spec.id) {
                "dolphin" -> {
                    assertTrue(prefix, file.lineSequence().any {
                        it.startsWith("Device = Android/${pad.controllerNumber.coerceAtLeast(0)}/")
                    })
                    val axes = numbers(file, """(?:Axis|Gamepad|Dpad) (\d{1,3})[+-]\x60$""")
                    "androidAxes=$axes"
                }
                "retroarch", "retroarch32" -> {
                    assertTrue(prefix, "input_driver" in file)
                    val axes = numbers(file, """^input_\w+_axis\s*=\s*"?[+-]?(\d{1,3})"?$""")
                    "retroPadAxes=$axes hat=${"h0up" in file}"
                }
                "cemu" -> {
                    assertTrue(prefix, "<api>Android</api>" in file)
                    val entries = Regex("""<mapping>(\d{1,2})</mapping>\s*<button>(\d{1,5})</button>""")
                        .findAll(file).associate { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
                    assertTrue(prefix, entries.isNotEmpty())
                    val motion = entries.filterKeys { it == 7 || it == 8 || it >= 11 }
                    "vpadSlots=${entries.size} triggerDpadStick=$motion"
                }
                "flycast" -> {
                    assertTrue(prefix, "[digital]" in file)
                    val axes = numbers(file, """^bind\d+\s*=\s*(\d{1,3})[+-]:""")
                    "androidAxes=$axes"
                }
                else -> {
                    assertTrue(prefix, profiles.isPpsspp(spec.id) && "[ControlMapping]" in file)
                    val axes = numbers(file, """10-(4\d{3})""").map { (it - 4000) / 2 }.distinct()
                    "androidAxes=$axes"
                }
            }
            val scope = if (profiles.isPpsspp(spec.id)) "player-one" else "primary-pad"
            report("$prefix generated=true usableTarget=$eligible $bindings binding=$scope")
        }
    }

    /** Never report free text from profile content, controller names, UUIDs or descriptors. */
    private fun numbers(file: String, pattern: String): List<Int> =
        Regex(pattern, RegexOption.MULTILINE).findAll(file)
            .map { it.groupValues[1].toInt() }.distinct().sorted().toList()

    private fun report(line: String) {
        Log.i("ControllerCoverage", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "ControllerCoverage $line\n") })
    }
}
