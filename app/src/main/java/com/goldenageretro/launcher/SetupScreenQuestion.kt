/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.theme.Theme

/** Only the initial wizard visit may offer an unsaved pair. A resume must retain the exact wizard step. */
internal fun ShellRouterState.offerSetupScreens(unsavedPair: Boolean, freshSetup: Boolean): Boolean =
    page == Page.SETTINGS && section == "device-setup" && !offeredSetupScreens && unsavedPair && freshSetup

/** Resolve exactly once, before a wizard can save its first checkpoint, even if no second screen is found. */
internal fun ShellRouterState.decideSetupScreens(resolved: Boolean, unsavedPair: Boolean, fresh: Boolean) {
    if (page != Page.SETTINGS || section != "device-setup" || offeredSetupScreens) return
    if (fresh && !resolved) return
    if (offerSetupScreens(unsavedPair, fresh)) openFromDeviceSetup("arrange")
    else offeredSetupScreens = true
}

@Composable
internal fun checkingSetupScreens(theme: Theme, router: ShellRouterState): Boolean {
    if (router.offeredSetupScreens) return false
    val context = LocalContext.current
    val fresh = remember(router, context) {
        val store = DeviceSetupStore(context)
        store.pendingResumeCheckpoint() == null && store.onboardingStatus() == null
    }
    return setupScreenGate(theme, router, fresh)
}

@Composable
internal fun setupScreenGate(theme: Theme, router: ShellRouterState, fresh: Boolean): Boolean {
    if (router.offeredSetupScreens) return false
    val surface = LocalCompanionSurface.current
    val resolved = surface?.resolved != false
    LaunchedEffect(router, surface, fresh) {
        val eligible = surface?.needsArrangement == true && surface.display?.isValid == true
        router.decideSetupScreens(resolved, eligible, fresh)
    }
    if (fresh && !resolved) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Action(stringResource(R.string.setup_screen_skip), theme, primary = true) {
                    router.decideSetupScreens(resolved = true, unsavedPair = false, fresh)
                }
            }
        }
    }
    return true
}

/** The normal settings page retains separate game and library choices and the existing acknowledgement owner. */
@Composable
internal fun SetupScreenQuestion(theme: Theme, router: ShellRouterState) {
    val activity = LocalActivity.current as? MainActivity
    val fromSetup = router.returnToDeviceSetup
    val finish: ((Arrangement?, CompanionEntry?) -> Unit)? = if (!fromSetup) null else { saved, host ->
        if (router.page == Page.SETTINGS && router.section == "arrange" && router.returnToDeviceSetup) {
            router.handleSettingsSectionBack()
            // A hosted question already returns focus to Main. Use that one return for any approved move.
            if (host != null) host.setupReturn = saved
            else if (saved != null) activity?.applySetupScreens(saved)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Panel(theme) { ScreenSetupPanel(theme, onSetupContinue = finish) }
    }
}
