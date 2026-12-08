/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [AndroidBbsRelayEdits] reservation, owner scoping, and offline name-edit draining. */
class AndroidBbsRelayEditsTest {
    @Test fun nullOwnerRefusesEditsAndFreshCoordinatorHasNoPendingSaves() {
        val edits = AndroidBbsRelayEdits(elapsed = { 100L })
        assertTrue(edits.noRelaySaves())
        assertTrue(edits.noNameSaves())
        assertFalse(edits.relaySettingsWaiting(null))
        assertEquals(
            AndroidBbs.RelayEditResult.UNAVAILABLE,
            edits.editRelayPolicy(null, "", BbsState.RelayConsent.KEEP),
        )
        assertNull(edits.editName(null, "Board", "Welcome"))
        assertNull(edits.nameEditForUi(null))
    }

    @Test fun nameEditScopesToOwnerAndDrainsWhenReadyWithoutEngine() {
        val dir = Files.createTempDirectory("bbs-relay-edits-test").toFile()
        val otherDir = Files.createTempDirectory("bbs-relay-edits-other").toFile()
        try {
            val state = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock = { 1000L })
            val otherState = BbsState.open(BbsStateStore(otherDir, syncFolder = {}), clock = { 1000L })
            val edits = AndroidBbsRelayEdits(elapsed = { 250L })

            val pending = checkNotNull(edits.editName(state, "Retro Lounge", "Welcome back"))
            assertFalse(edits.noNameSaves())
            assertNotNull(edits.nameEditForUi(state))
            assertNull("UI view must not leak to another BbsState owner", edits.nameEditForUi(otherState))
            assertEquals(AndroidBbs.NameEditWrite.PENDING, edits.nameEditForUi(state)?.write)

            // Before readyNameEdit, drain does not commit the edit.
            assertTrue(edits.drainNameEdit(engine = null, state = state))
            assertEquals(AndroidBbs.NameEditWrite.PENDING, edits.nameEditForUi(state)?.write)

            // Once marked ready, drain persists against state cleanly.
            edits.readyNameEdit(pending)
            assertTrue(edits.drainNameEdit(engine = null, state = state))
            assertEquals(AndroidBbs.NameEditWrite.SAVED, edits.nameEditForUi(state)?.write)
            assertTrue(edits.noNameSaves())
            assertEquals("Retro Lounge", state.name)
            assertEquals("Welcome back", state.welcome)
        } finally {
            dir.deleteRecursively()
            otherDir.deleteRecursively()
        }
    }
}
