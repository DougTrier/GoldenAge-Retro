/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.shortcuts.GameStreamHost
import com.goldenageretro.launcher.shortcuts.GameStreamHosts
import com.goldenageretro.launcher.shortcuts.MoonlightStarts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * INV-836: a Sunshine title goes to Moonlight's own ShortcutTrampoline as its maintainers give it (moonlight-android
 * #668): the PC by its unique ID when known, else by name, the title's ID as text, and its name for Moonlight's labels.
 */
@RunWith(AndroidJUnit4::class)
class MoonlightStarts1147Test {
    private val unique = "8b1e6f1c-2a35-4c0e-9f1d-6a7b8c9d0e1f"

    @Test fun theTitleGoesToMoonlightsOwnEntryPointByThePcsUniqueId() {
        val host = GameStreamHost(UUID.randomUUID(), "192.168.1.30",
            "DESKTOP-TEST", ByteArray(1), unique, mapOf(881448767 to "Desktop"))
        val sent = MoonlightStarts.intent("com.limelight", host, 881448767)
        assertEquals("com.limelight/com.limelight.ShortcutTrampoline", sent.component!!.flattenToString())
        assertEquals(Intent.ACTION_MAIN, sent.action)
        assertEquals(unique, sent.getStringExtra("UUID"))
        assertNull("the unique ID, not the name", sent.getStringExtra("Name"))
        assertEquals("881448767", sent.getStringExtra("AppId"))
        assertEquals("Desktop", sent.getStringExtra("AppName"))
        assertTrue(sent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun withoutAUniqueIdThePcIsNamedAndAnUnknownTitleHasNoName() {
        val host = GameStreamHost(UUID.randomUUID(), "192.168.1.30", "DESKTOP-TEST", ByteArray(1))
        val sent = MoonlightStarts.intent("com.limelight.root", host, 5)
        assertEquals("com.limelight.root/com.limelight.ShortcutTrampoline", sent.component!!.flattenToString())
        assertEquals("DESKTOP-TEST", sent.getStringExtra("Name"))
        assertNull(sent.getStringExtra("UUID"))
        assertNull(sent.getStringExtra("AppName"))
        assertEquals("5", sent.getStringExtra("AppId"))
    }

    @Test fun onlyAUuidIsTakenAsTheHostsUniqueId() {
        assertTrue(GameStreamHosts.validUniqueId(unique))
        for (bad in listOf(null, "", "not-a-uuid", "$unique;x", "8b1e6f1c2a354c0e9f1d6a7b8c9d0e1f")) {
            assertFalse("$bad", GameStreamHosts.validUniqueId(bad))
        }
    }
}
