/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.AndroidGameLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedLibraryExclusionsTest {
    @Test fun eachWriterLoadsOnceOnDemandAndTheNextSeesChangedChoicesAndInstallState() {
        val app = AndroidGameLocator("app.example", "app.example.Main", 0)
        var installed = true
        var hidden = false
        var reads = 0
        val scanner = UnifiedLibraryLeftOut.perPublication {
            reads++
            val omit = hidden || !installed
            UnifiedLibraryLeftOut { omit }
        }
        val first = scanner.forPublication()
        assertEquals(0, reads)
        assertFalse(first.leftOut(app))
        hidden = true
        assertFalse(first.leftOut(app))
        assertEquals(1, reads)
        assertTrue(scanner.forPublication().leftOut(app))
        hidden = false
        installed = false
        assertTrue(scanner.forPublication().leftOut(app))
        installed = true
        assertFalse(scanner.forPublication().leftOut(app))
        assertEquals(4, reads)
        assertSame(UnifiedLibraryLeftOut.NONE, UnifiedLibraryLeftOut.NONE.forPublication())
    }
}
