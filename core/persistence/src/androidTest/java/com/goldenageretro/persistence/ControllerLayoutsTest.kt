/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A controller's learned Y button (INV-179, Doug's "Ask once"): kept durably, per controller, until it is learned again. */
@RunWith(AndroidJUnit4::class)
class ControllerLayoutsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aLearnedYButtonIsKeptPerControllerAndSurvivesReopening() = runBlocking {
        val name = "persistence-test-controllers-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val odin = ControllerLayouts.digest("odin-descriptor"); val pad = ControllerLayouts.digest("other-descriptor")
            ControllerLayouts.forTesting(store).learn(odin, KeyEvent.KEYCODE_BUTTON_X)
            ControllerLayouts.forTesting(store).learn(pad, KeyEvent.KEYCODE_BUTTON_Y)
            store.close(); store = DurableStore.open(context, name)
            val layouts = ControllerLayouts.forTesting(store)
            assertEquals(mapOf(odin to KeyEvent.KEYCODE_BUTTON_X, pad to KeyEvent.KEYCODE_BUTTON_Y), layouts.all())
            layouts.learn(odin, KeyEvent.KEYCODE_BUTTON_Y)
            assertEquals("learning again replaces the answer", KeyEvent.KEYCODE_BUTTON_Y, layouts.all()[odin])
            layouts.forgetAll()
            assertTrue(layouts.all().isEmpty())
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun theDescriptorItselfIsNeverStored() {
        val digest = ControllerLayouts.digest("odin-descriptor")
        assertEquals(64, digest.length)
        assertTrue(!digest.contains("odin"))
    }
}
