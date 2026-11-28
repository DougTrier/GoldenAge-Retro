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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-585: the person's reel switches as the slot machine reads them. */
class ReelSwitchesReadTest {
    /** An editor, as the screen's ReelSystemsEditor is: only its identity matters here. */
    private class Editor

    private val switches = ReelSwitchesRead<Editor>()

    @Test
    fun nothingIsKnownWhileReading() {
        assertNull(switches.readable)
        assertFalse("reading is not unreadable", switches.unreadable)
        assertNull(switches.editor)
    }

    @Test
    fun anOpenedEditorIsReadable() {
        val editor = Editor()
        switches.opened(editor)
        assertSame(editor, switches.editor)
        assertEquals(true, switches.readable)
        assertFalse(switches.unreadable)
    }

    @Test
    fun switchesThatCannotBeReadSaySoAndRetryOpensThemAgain() {
        switches.opened(null)
        assertTrue(switches.unreadable)
        assertEquals(ReelRetry.OpenAgain, switches.retry())
        assertEquals("a new opening", 1, switches.attempt)
    }

    @Test
    fun retryWithAnOpenEditorRetriesItsReadAndOpensNothingNew() {
        switches.opened(Editor())
        assertEquals(ReelRetry.RetryEditor, switches.retry())
        assertEquals("no new opening", 0, switches.attempt)
    }

    @Test
    fun aLaterOpeningReplacesTheEditorAndItsReadability() {
        switches.opened(null)
        switches.retry()
        val editor = Editor()
        switches.opened(editor)
        assertSame(editor, switches.editor)
        assertFalse(switches.unreadable)
    }
}
