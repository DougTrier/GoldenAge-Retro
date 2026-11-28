/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.provider.DocumentsContract
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.holdsFolderAccess
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual launch access boundary; only fresh proof-owned directories, never a grant or external start. */
@RunWith(AndroidJUnit4::class)
class OwnedFolderLaunch789Test {
    private val app789 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var folder789: File

    @Before fun prepareRoot789() {
        assertEquals("com.goldenageretro.launcher.proof", app789.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("history789-mode"))
        val games789 = File(app789.filesDir, "games")
        assertTrue(games789.isDirectory || games789.mkdir())
        folder789 = File(games789, "launch-root789-" + UUID.randomUUID())
        assertTrue(folder789.mkdir())
    }

    private fun tree789(id789: String = "internal:" + folder789.name,
        authority789: String = app789.packageName + ".ownedfolders") =
        DocumentsContract.buildTreeDocumentUri(authority789, id789).toString()

    @After fun removeRoot789() {
        if (!::folder789.isInitialized) return
        assertEquals(File(app789.filesDir, "games").canonicalFile, folder789.parentFile?.canonicalFile)
        for (child789 in folder789.listFiles().orEmpty()) {
            assertTrue("only this fixture's empty child or link789", child789.name in setOf("neighbor789", "linked789"))
            assertTrue(child789.delete())
        }
        assertTrue(folder789.delete())
    }

    @Test fun readableOwnedTreeNeedsNoPersistedExternalGrant() {
        val uri789 = tree789()
        assertFalse(app789.contentResolver.persistedUriPermissions.any { it.uri.toString() == uri789 })
        assertTrue("accepted readable owned tree must remain playable789", holdsFolderAccess(app789, uri789))
    }

    @Test fun missingOwnedTreeIsNotAuthorized() {
        assertFalse(holdsFolderAccess(app789, tree789("internal:" + folder789.name + "-absent789")))
    }

    @Test fun regularFileCannotBecomeAReadableRoot() {
        val child789 = File(folder789, "neighbor789")
        child789.writeText("untouched789")
        assertFalse(holdsFolderAccess(app789, tree789("internal:" + folder789.name + "/" + child789.name)))
        assertEquals("untouched789", child789.readText())
    }

    @Test fun linkedOwnedRootIsNotAuthorized() {
        val neighbor789 = File(folder789, "neighbor789")
        assertTrue(neighbor789.mkdir())
        val linked789 = File(folder789, "linked789")
        Os.symlink(neighbor789.path, linked789.path)
        assertFalse(holdsFolderAccess(app789, tree789("internal:" + folder789.name + "/" + linked789.name)))
        assertTrue(neighbor789.isDirectory)
    }

    @Test fun escapingOwnedRootIsNotAuthorized() {
        assertFalse(holdsFolderAccess(app789, tree789("internal:" + folder789.name + "/..")))
    }

    @Test fun anotherAppIdentityDoesNotInheritOwnedAccess() {
        assertFalse(holdsFolderAccess(app789, tree789(authority789 = "com.goldenageretro.launcher.debug.ownedfolders")))
        assertFalse(holdsFolderAccess(app789, tree789(authority789 = "org.untrusted789.ownedfolders")))
    }
}
