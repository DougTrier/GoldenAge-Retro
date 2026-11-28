/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.launcher.update.FriendUpdate
import com.goldenageretro.launcher.update.FriendUpdateState
import com.goldenageretro.launcher.update.UpdateFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * INV-680 to INV-682 (baseline 1071), on a disposable emulator with real files and the real BBS state:
 * - Update from a friend copies the chosen file privately, reads it with Android, and admits nothing that is not newer
 *   and signed like this copy: this copy's own installed file is refused as not newer, a file that is not an app as not
 *   an app, and either refused copy is removed.
 * - Offering this copy in a BBS file area offers it once, by reference, at the installed file's size; offering it
 *   again says it is already there.
 */
@RunWith(AndroidJUnit4::class)
class Friend1071Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val area = "Friend1071 " + SystemClock.elapsedRealtime()

    @After fun clean() {
        FriendUpdate.reset(app)
        AndroidBbs.view(app).areas.filter { it.name == area }.forEach { AndroidBbs.removeArea(app, it.id) }
    }

    private fun settle(): FriendUpdateState {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val now = FriendUpdate.state.value
            if (now !is FriendUpdateState.Checking && now !is FriendUpdateState.Idle) return now
            Thread.sleep(100)
        }
        return FriendUpdate.state.value
    }

    private fun staged(): List<String> = FriendUpdate.directory(app).listFiles()?.map { it.name }.orEmpty()

    @Test fun thisCopysOwnFileIsReadWholeAndRefusedAsNotNewer() {
        val facts = AppPackage.facts(app)!!
        FriendUpdate.reset(app)
        FriendUpdate.choose(app, AppPackage.uri(app, facts))
        val result = settle()
        assertEquals(FriendUpdateState.Failed(UpdateFailure.NOT_NEWER), result)
        val gone = SystemClock.elapsedRealtime() + 5_000
        while (staged().isNotEmpty() && SystemClock.elapsedRealtime() < gone) Thread.sleep(100)
        assertEquals("the refused copy is removed", emptyList<String>(), staged())
    }

    @Test fun aFileThatIsNotAnAppIsRefused() {
        val junk = File(app.cacheDir, "friend1071.apk").apply { writeBytes(ByteArray(200_000) { (it * 7).toByte() }) }
        try {
            FriendUpdate.reset(app)
            FriendUpdate.choose(app, Uri.fromFile(junk))
            assertEquals(FriendUpdateState.Failed(UpdateFailure.NOT_AN_APP), settle())
            val gone = SystemClock.elapsedRealtime() + 5_000
            while (staged().isNotEmpty() && SystemClock.elapsedRealtime() < gone) Thread.sleep(100)
            assertEquals(emptyList<String>(), staged())
        } finally { junk.delete() }
    }

    @Test fun thisCopyIsOfferedInAFileAreaOnceByReference() {
        val facts = AppPackage.facts(app)!!
        AndroidBbs.createArea(app, area, false)
        val id = FriendRoute.areas(app).firstOrNull { it.second == area }?.first
        assertNotNull("the area is listed", id)
        assertNull("offered", FriendRoute.offer(app, id!!, AppPackage.uri(app, facts)))
        val shared = AndroidBbs.view(app).shared[id].orEmpty()
        assertEquals(1, shared.size)
        assertEquals(AppPackage.fileName(facts.versionName), shared.single().name)
        assertEquals(facts.bytes, shared.single().size)
        assertTrue("available to friends", shared.single().available)
        assertEquals("ALREADY_SHARED", FriendRoute.offer(app, id, AppPackage.uri(app, facts)))
        assertEquals(1, AndroidBbs.view(app).shared[id].orEmpty().size)
    }
}
