/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * INV-854 (the pre-audit sweep before Codex release re-audit 15): a saved appearance file that cannot be read whole is
 * never written over by an ordinary edit, which would replace the saved look, every named look and Undo with the
 * default and one edit; only Reset all, the person's own choice, starts again. Naming never drops the oldest named look
 * and never shortens a name onto another. A test-owned folder; the installed look is loaded back afterwards.
 */
@RunWith(AndroidJUnit4::class)
class AppearanceKeptFileTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "appearance-kept-${UUID.randomUUID()}").apply { check(mkdirs()) }
    private val saved = File(root, "appearance.json")

    @After fun restore() {
        Appearance.load(context)
        root.deleteRecursively()
    }

    @Test fun anUnreadableFileIsNeverWrittenOverUntilResetAll() {
        val good = """"look":{"overrides":{},"backdrops":{}},"history":[]"""
        for (damaged in listOf("{not json",
            """{"schema":1,"revision":0,$good,"named":["bad"]}""",
            // Codex release re-audit 15, finding 15-05: containers of the wrong kind, never read as absent.
            """{"schema":1,"revision":0,$good,"named":{"name":"Kept","look":{"overrides":{"metric.cornerDp":"9"}}}}""",
            """{"schema":1,"revision":0,$good,"named":[{"name":"Kept","revision":0,"look":[]}]}""",
            """{"schema":2,"revision":0,$good,"named":[]}""",
            """{"schema":1,"revision":0,"look":{"overrides":{"metric.cornerDp":9},"backdrops":{}},"named":[]}""",
            """{"schema":1,"revision":0,"look":[],"named":[]}""",
            """{"schema":1,"revision":0,$good,"named":[]} trailing""",
            // Codex release re-audit 16, finding 16-07: motion and sound with a known name of another kind, or a name
            // this version does not know, never turned into text or dropped by the next edit.
            """{"schema":1,"revision":0,$good,"named":[],"motionSound":{"music-on":false,"music-file":true}}""",
            """{"schema":1,"revision":0,$good,"named":[],"motionSound":{"music-on":false,"future-choice":true}}""",
            """{"schema":1,"revision":0,$good,"named":[],"motionSound":{"music-on":"no"}}""")) {
            saved.writeText(damaged)
            Appearance.load(saved)
            assertTrue(Appearance.unreadable())
            assertFalse("an edit is refused", Appearance.set("metric.cornerDp", "5"))
            assertFalse("naming is refused", Appearance.name("Kept"))
            assertArrayEquals("the file is exactly as it was", damaged.toByteArray(), saved.readBytes())
        }
        assertTrue("Reset all starts again", Appearance.resetAll())
        assertFalse(Appearance.unreadable())
        // Reset all alone wrote a new saved file, read whole on the next start.
        Appearance.load(saved)
        assertFalse("Reset all replaced the unreadable file", Appearance.unreadable())
        assertTrue(Appearance.set("metric.cornerDp", "5"))
        Appearance.load(saved)
        assertFalse(Appearance.unreadable())
        assertEquals("5", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun namingNeverDropsTheOldestOrShortensANameOntoAnother() {
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        repeat(20) { assertTrue(Appearance.name("Kept-$it")) }
        val names = Appearance.names()
        assertEquals(Appearance.NameRefusal.FULL, Appearance.nameRefusal("One more"))
        assertFalse(Appearance.name("One more"))
        assertEquals("nothing was dropped", names, Appearance.names())
        assertTrue("a name already kept is named again", Appearance.name("Kept-3"))
        assertEquals(20, Appearance.names().size)
        val long = "L".repeat(49)
        assertEquals(Appearance.NameRefusal.TOO_LONG, Appearance.nameRefusal(long))
        assertFalse(Appearance.name(long))
        assertEquals(null, Appearance.nameRefusal("Kept-5"))
    }
}
