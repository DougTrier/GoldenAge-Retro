/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** A new preference in the newly installed proof package, never an existing normal-app preference. */
internal class ImageMainFixture1037 : AutoCloseable {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    val scene = ImagePublicScene1030(normalMain = true)
    private val file = File(real.filesDir, "appearance.json")
    private val siblings = listOf("appearance.json.bak", "appearance.json.new").map { File(real.filesDir, it) }
    private val bytes: ByteArray
    private val identity: Pair<Long, Long>

    init {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        check(!file.exists() && siblings.none { it.exists() }) { "prerequisite: fresh proof appearance required" }
        assertEquals(ImageJournalMissing1007, scene.journal.read())
        Appearance.load(real)
        assertTrue(Appearance.commit(scene.privateScene.look))
        bytes = file.readBytes()
        val stat = Os.lstat(file.path)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
        identity = stat.st_dev to stat.st_ino
    }

    fun assertUnchanged() {
        val stat = Os.lstat(file.path)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
        assertEquals(identity, stat.st_dev to stat.st_ino)
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(siblings.none { it.exists() })
        assertArrayEquals(scene.privateScene.source,
            AppearancePictures.original(scene.context,
                checkNotNull(scene.privateScene.look.backdrops[ScreenScope.BOTH])))
    }

    fun idle(): Boolean = real.cacheDir.listFiles()?.none { it.name.startsWith("image-export-") } == true &&
        ImagePublicationLane1008.run(scene.journal) { ImageInspected1015 } == ImageInspected1015

    override fun close() {
        assertUnchanged()
        check(idle()) { "Retain proof owner with unfinished preparation" }
        assertEquals(ImageJournalMissing1007, scene.journal.read())
        scene.release()
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(file.delete())
        assertTrue(!file.exists() && siblings.none { it.exists() })
        Appearance.load(real)
    }
}
