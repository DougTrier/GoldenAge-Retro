/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Simulates removing a managed emulator outside the launcher without changing the device's installed apps. */
@RunWith(AndroidJUnit4::class)
class EmulatorsHubInventoryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun removingManagedPackageReleasesBumpersAndReinstallDoesNotReopenDialog() {
        val emulator = InstalledEmulatorSummary(
            "example.removed", "Test player", listOf("NES"), RetroArchCoreStatus.NotRetroArch,
        )
        val repo = object : EmulatorsHubRepository {
            var installed = listOf(emulator)
            override suspend fun scan() = EmulatorsHubSnapshot(installed, emptyList())
            override suspend fun setSystemDefault(platformId: String, routeId: String?) = error("Unexpected write")
        }
        val vm = ui.runOnUiThread {
            val factory = viewModelFactory { initializer { EmulatorsHubViewModel(repo, Dispatchers.Unconfined) } }
            ViewModelProvider(ui.activity, factory)[EmulatorsHubViewModel::class.java]
        }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val title = ui.activity.getString(R.string.emulators_hub_manage_title, emulator.label)
        ui.setContent { EmulatorsHubPage(theme, onOpenBios = {}) }
        ui.onNodeWithText(ui.activity.getString(R.string.emulators_hub_manage)).performClick()
        ui.onNodeWithText(title).assertExists()

        ui.runOnIdle {
            repo.installed = emptyList()
            vm.refresh()
        }
        ui.onNodeWithText(title).assertDoesNotExist()
        pressRightBumperFromInstalledTab(vm)
        ui.runOnIdle {
            assertEquals(EmulatorsHubTab.BY_SYSTEM, vm.state.value.tab)
            repo.installed = listOf(emulator)
            vm.refresh()
        }
        ui.onNodeWithText(title).assertDoesNotExist()
    }

    private fun pressRightBumperFromInstalledTab(vm: EmulatorsHubViewModel) {
        // Dialog disappearance can precede Android handing input focus back to the Activity.
        val activity = ui.activity
        val input = InstrumentationRegistry.getInstrumentation()
        ui.waitUntil(10_000) { ui.runOnIdle { activity.hasWindowFocus() } }
        val wasTouchMode = ui.runOnIdle { activity.window.decorView.isInTouchMode }
        try {
            input.setInTouchMode(false)
            input.waitForIdleSync()
            input.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.waitUntil(10_000) {
                ui.runOnIdle { activity.hasWindowFocus() && !activity.window.decorView.isInTouchMode }
            }
            ui.onNodeWithText(activity.getString(R.string.emulators_hub_tab_installed))
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            assertEquals(EmulatorsHubTab.INSTALLED, vm.state.value.tab)
            input.sendKeyDownUpSync(KeyEvent.KEYCODE_BUTTON_R1)
            ui.waitForIdle()
        } finally {
            input.setInTouchMode(wasTouchMode)
        }
    }
}
