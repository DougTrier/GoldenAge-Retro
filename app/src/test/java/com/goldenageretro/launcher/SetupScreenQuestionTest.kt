/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupScreenQuestionTest {
    private fun wizard() = ShellRouterState().apply { openSettingsSection("device-setup") }

    private fun recreate(router: ShellRouterState): ShellRouterState {
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(ShellRouterState.Saver) { scope.save(router) }
        return requireNotNull(ShellRouterState.Saver.restore(requireNotNull(saved)))
    }

    @Test fun unresolvedWaitsUntilTheFirstAnswerAndBackSurvivesRecreation() {
        val original = wizard()
        original.decideSetupScreens(resolved = false, unsavedPair = true, fresh = true)
        assertFalse(original.offeredSetupScreens)
        assertEquals("device-setup", original.section)
        original.decideSetupScreens(resolved = true, unsavedPair = true, fresh = true)
        val shown = recreate(original)
        assertEquals("arrange", shown.section)
        assertTrue(shown.returnToDeviceSetup)
        shown.handleSettingsSectionBack()
        val returned = recreate(shown)
        returned.decideSetupScreens(resolved = true, unsavedPair = true, fresh = true)
        assertEquals("device-setup", returned.section)
        assertFalse(returned.returnToDeviceSetup)
    }

    @Test fun savedChoiceSkipAndResumeCannotBeInterruptedByALaterDisplay() {
        val savedOrSkipped = wizard()
        savedOrSkipped.decideSetupScreens(resolved = true, unsavedPair = false, fresh = true)
        val resume = wizard()
        resume.decideSetupScreens(resolved = false, unsavedPair = true, fresh = false)
        for (router in listOf(savedOrSkipped, resume)) {
            assertTrue(router.offeredSetupScreens)
            val restored = recreate(router)
            restored.decideSetupScreens(resolved = true, unsavedPair = true, fresh = true)
            assertEquals("device-setup", restored.section)
        }
    }

    @Test fun aLateAnswerCannotRedirectAnotherPage() {
        val router = wizard()
        router.selectTab(Page.LIBRARY)
        router.decideSetupScreens(resolved = true, unsavedPair = true, fresh = true)
        assertEquals(Page.LIBRARY, router.page)
        assertFalse(router.offeredSetupScreens)
    }

    @Test fun onlyFreshSetupWithAnUnconfiguredPairAsksAndBackContinues() {
        val router = ShellRouterState()
        assertFalse(router.offerSetupScreens(true, true))
        router.openSettingsSection("device-setup")
        assertFalse(router.offerSetupScreens(false, true))
        assertFalse(router.offerSetupScreens(true, false))
        assertTrue(router.offerSetupScreens(true, true))
        router.openFromDeviceSetup("arrange")
        assertTrue(router.returnToDeviceSetup)
        router.handleSettingsSectionBack()
        assertEquals("device-setup", router.section)
        assertFalse(router.offerSetupScreens(true, true))
    }

    @Test fun manualArrangementStillReturnsToSettings() {
        val router = ShellRouterState()
        router.openSettingsSection("arrange")
        assertFalse(router.returnToDeviceSetup)
        router.handleSettingsSectionBack()
        assertEquals("", router.section)
    }
}
