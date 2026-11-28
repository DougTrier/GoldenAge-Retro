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
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Appearance metadata must roll back with a refused write, not just its separate core store. */
@RunWith(AndroidJUnit4::class)
class AppearanceWrite892Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var saved: File
    private var created = false
    private val canary = byteArrayOf(8, 9, 2, 19, 26)

    @Before fun proofFixture() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("appearance892-mode"))
        root = File(context.cacheDir, "appearance892-${UUID.randomUUID()}")
        check(root.mkdir())
        created = true
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        Os.chmod(root.path, 448) // 0700, this newly created fixture only.
        File(root, "canary").writeBytes(canary)
        saved = File(root, "appearance.json")
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertEquals(emptyList<NamedLook>(), Appearance.names())
        assertFalse(Appearance.canUndo())
        assertTrue(Appearance.commit(Look(emptyMap(), emptyMap(),
            LookCredits897("Synthetic artist897", "Retained source897"))))
    }

    @After fun restoreProofState() {
        try {
            if (created) {
                assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                Os.chmod(root.path, 448)
                assertArrayEquals(canary, File(root, "canary").readBytes())
                assertEquals(LookCredits897("Synthetic artist897", "Retained source897"),
                    Appearance.shown.value.sourceCredits)
            }
            Appearance.load(context)
        } finally {
            if (created) check(root.deleteRecursively())
        }
    }

    private fun deniedWrite(action: () -> Boolean): Boolean {
        assertEquals(448, Os.lstat(root.path).st_mode and 511)
        Os.chmod(root.path, 320) // 0500; existing bytes remain readable, new publication is denied.
        return try {
            var denied = false
            try {
                val probe = Os.open(File(root, "denied-probe").path,
                    OsConstants.O_CREAT or OsConstants.O_WRONLY or OsConstants.O_EXCL, 384)
                Os.close(probe)
            } catch (failure: ErrnoException) {
                assertEquals("the fixture must produce real EACCES", OsConstants.EACCES, failure.errno)
                denied = true
            }
            assertTrue("write-denial prerequisite", denied)
            action()
        } finally {
            Os.chmod(root.path, 448)
            assertEquals(448, Os.lstat(root.path).st_mode and 511)
        }
    }

    @Test fun aFailedNameAtCapacityNeitherAppearsNorEvictsAKeptName() {
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        repeat(20) { assertTrue(Appearance.name("Kept-$it")) }
        val names = Appearance.names()
        val bytes = saved.readBytes()
        // A new 21st name is refused before any write (the pre-audit sweep before Codex's fifteenth re-audit), so
        // the denied write at capacity names one already kept again.
        assertFalse(deniedWrite { Appearance.name("Kept-3") })
        assertArrayEquals("the durable file remains exact", bytes, saved.readBytes())
        assertEquals("failed naming cannot publish or evict a reusable look", names, Appearance.names())
    }

    @Test fun aFailedReplacementPreservesThePreviouslyNamedRevision() {
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        assertTrue(Appearance.name("My look"))
        val names = Appearance.names()
        assertTrue(Appearance.set("metric.cornerDp", "7"))
        val bytes = saved.readBytes()
        assertFalse(deniedWrite { Appearance.name("My look") })
        assertArrayEquals(bytes, saved.readBytes())
        assertEquals("a failed replacement keeps the acknowledged named revision", names, Appearance.names())
    }

    @Test fun aFailedEditAtTheUndoLimitPreservesEveryAcknowledgedUndo() {
        val previous = mutableListOf<Look>()
        repeat(30) {
            previous += Appearance.shown.value
            assertTrue(Appearance.set("metric.cornerDp", (it + 1).toString()))
        }
        val current = Appearance.shown.value
        val bytes = saved.readBytes()
        assertFalse(deniedWrite { Appearance.set("metric.cornerDp", "31") })
        assertEquals(current, Appearance.shown.value)
        assertArrayEquals(bytes, saved.readBytes())
        previous.asReversed().forEachIndexed { index, look ->
            assertTrue("acknowledged Undo $index must survive the failed edit", Appearance.undo())
            assertEquals(look, Appearance.shown.value)
        }
        assertFalse(Appearance.canUndo())
    }

    @Test fun successfulNamesRemainIndependentThroughEditUseAndReload() {
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        assertTrue(Appearance.name("Small"))
        assertTrue(Appearance.set("metric.cornerDp", "7"))
        assertTrue(Appearance.name("Large"))
        val names = Appearance.names()
        assertTrue(Appearance.use(names.single { it.name == "Small" }))
        assertEquals("5", Appearance.shown.value.overrides["metric.cornerDp"])
        Appearance.load(saved)
        assertEquals(names, Appearance.names())
        assertEquals("5", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("7", Appearance.names().single { it.name == "Large" }.look.overrides["metric.cornerDp"])
    }
}
