/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A descriptor can select one configured target but cannot supply a URI, argument list or hidden extra line. */
class ScummVmTargetsTest {
    @Test fun oneExactTargetIsRetained() {
        for (text in listOf("sky", "lure\n", "monkey-vga-1\r\n", "Game_2")) {
            assertEquals(text.trimEnd('\r', '\n'), ScummVmTargets.parse(text.toByteArray(Charsets.US_ASCII)))
        }
    }

    @Test fun ambiguousOrExecutableTextNeverBecomesATarget() {
        for (text in listOf("", " sky", "sky ", "sky\n\n", "sky\nlure", "-sky", "scummvm:sky", "../sky",
            "sky?file=other", "sky%0alure", "sky;quit", "sky\u0000", "[sky]", "a".repeat(65))) {
            assertNull(text, ScummVmTargets.parse(text.toByteArray(Charsets.UTF_8)))
        }
        assertNull(ScummVmTargets.parse(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "sky".toByteArray()))
    }
}
