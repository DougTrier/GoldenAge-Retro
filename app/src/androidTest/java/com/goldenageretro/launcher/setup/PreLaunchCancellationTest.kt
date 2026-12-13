/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real host and result handling. No external activity, emulator grant, file or launch. */
@RunWith(AndroidJUnit4::class)
class PreLaunchCancellationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val spec = requireNotNull(EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu"))
    private val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private class Picker(val result: Int, val data: Intent?) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var launches = 0

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.StartActivityForResult)
            check((input as Intent).action == Intent.ACTION_OPEN_DOCUMENT_TREE)
            launches++
            dispatchResult(requestCode, result, data)
        }
    }

    private fun tree(authority: String, flags: Int) =
        Intent().setData(DocumentsContract.buildTreeDocumentUri(authority, "unused")).addFlags(flags)

    @Test fun cancelledPickerCannotResumeEvenIfAndroidReturnsData() {
        assertStopped(Picker(Activity.RESULT_CANCELED, tree(checkNotNull(spec.providerAuthority), readWrite)))
    }

    @Test fun wrongProviderCannotResume() {
        assertStopped(Picker(Activity.RESULT_OK, tree("unrelated.invalid", readWrite)))
    }

    @Test fun missingWritePermissionCannotResume() {
        val readOnly = tree(checkNotNull(spec.providerAuthority), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertStopped(Picker(Activity.RESULT_OK, readOnly))
    }

    @Test fun aSameVersionReinstallCannotUseAPreviousUpdateOffer() {
        val info = PackageInfo().apply {
            packageName = spec.packageName
            versionName = "1.0"
            lastUpdateTime = 10L
            applicationInfo = ApplicationInfo().apply { enabled = true }
        }
        val entry = checkNotNull(EmulatorUpdateCatalog.entryForPackage(spec.packageName))
        val offer = PreLaunchGateDecision.OfferUpdate(entry, "1.0", "2.0", false, GameLauncher.packageIdentity(info))
        assertTrue(offer.matchesInstallation(info))
        assertFalse(offer.copy(installation = null).matchesInstallation(info))
        info.lastUpdateTime++
        assertFalse(offer.matchesInstallation(info))
    }

    private fun installation() = PackageInfo().apply {
        packageName = spec.packageName
        versionName = "1.0"
        firstInstallTime = 10L
        lastUpdateTime = 20L
        applicationInfo = ApplicationInfo().apply { enabled = true }
    }

    private fun mappingOffer(info: PackageInfo) = PreLaunchGateDecision.OfferFirstLaunchMapping(
        spec, EmulatorAutomationRecord(spec.packageName), GameLauncher.packageIdentity(info), info.firstInstallTime,
    )

    @Test fun reviewedControllerOfferRequiresTheOriginalEnabledInstallationEvenAtTheSameVersion() {
        val info = installation()
        val offer = mappingOffer(info)
        assertTrue(offer.matchesInstallation(info))
        info.firstInstallTime++
        assertEquals(offer.installation, GameLauncher.packageIdentity(info))
        assertFalse(offer.matchesInstallation(info))
        info.firstInstallTime = 0L
        assertFalse(mappingOffer(info).matchesInstallation(info))
        info.firstInstallTime = offer.installedAt
        info.applicationInfo?.enabled = false
        assertFalse(offer.matchesInstallation(info))
        info.applicationInfo?.enabled = true
        info.packageName = "changed.invalid"
        assertFalse(offer.matchesInstallation(info))
    }

    @Test fun missingInstallationNeverOpensTheControllerPicker() {
        assertStopped(Picker(Activity.RESULT_CANCELED, null), mappingOffer(installation()).copy(installedAt = 0L), 0)
    }

    private fun assertStopped(
        picker: Picker,
        decision: PreLaunchGateDecision.OfferFirstLaunchMapping = mappingOffer(installation()),
        launches: Int = 1,
    ) {
        val prompt = PendingPreLaunchPrompt(decision, fromDetails = false, ownsSource = { true }) { error("play") }
        val finishes = mutableListOf<Boolean>()
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                PreLaunchAutomationPromptHost(theme, prompt, isCurrent = { true }) { finishes += it }
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.controller_prompt_apply)).performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(launches, picker.launches)
            assertEquals(listOf(false), finishes)
        }
    }
}
