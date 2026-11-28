/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPickerRouteTest {
    @Test fun realHandlerAndKnownPlaceholdersAreCapabilityBased() {
        assertTrue(functionalFolderPicker("any.brand.Picker", false, true, true, true))
        assertFalse(functionalFolderPicker("com.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub", false, true, true, true))
        assertFalse(functionalFolderPicker("any.brand.Placeholder", true, true, true, true))
        assertFalse(functionalFolderPicker("any.brand.Picker", false, false, true, true))
        assertFalse(functionalFolderPicker("any.brand.Picker", false, true, false, true))
    }
    @Test fun workingPickerLaunchesExactlyOnce() {
        var launches = 0
        assertEquals(FolderPickerRoute.System, chooseFolderPicker({ "picker" }) { launches++ })
        assertEquals(1, launches)
    }
    @Test fun unavailablePickerNeverLaunches() {
        var launches = 0
        assertEquals(FolderPickerRoute.Unavailable, chooseFolderPicker<String>({ null }) { launches++ })
        assertEquals(0, launches)
    }
    @Test fun resolverFailureOpensInternalRouteWithoutLaunching() {
        var launches = 0
        assertEquals(FolderPickerRoute.Unavailable, chooseFolderPicker<String>({ throw SecurityException() }) { launches++ })
        assertEquals(0, launches)
    }
    @Test fun disappearingPickerSafelyFallsBackWithoutRetry() {
        var launches = 0
        assertEquals(FolderPickerRoute.LaunchFailed, chooseFolderPicker({ "picker" }) { launches++; throw IllegalStateException() })
        assertEquals(1, launches)
    }
    @Test fun systemRouteDoesNotTreatLaterCancellationAsUnavailable() {
        // Activity results are handled separately: the choice boundary owns neither registration nor a cancelled retry.
        assertEquals(FolderPickerRoute.System, chooseFolderPicker({ "picker" }) { })
    }
}
