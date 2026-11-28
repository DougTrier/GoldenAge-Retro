/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The licence boundary (docs/critical/LICENSING.md; INV-258): BBS policy and behaviour live under `bbs/` (MPL-2.0); the Apache-2.0
 * peer core holds only infrastructure anything could use. Found 2026-09-28: the SYSOP desk, trust store, caller, announcement
 * and number rules had been written into this module with Apache headers; the path-based header check could not see it.
 */
class LicenceBoundaryTest {
    @Test fun thePeerCoreHoldsNoBbsPolicy() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").exists() }
        assumeTrue("no source tree on this machine", root != null)
        val bbsName = Regex("\\bBbs[A-Z]")
        val offenders = File(root, "core/peer/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val hit = bbsName.containsMatchIn(line) || "goldenage-bbs-" in line || "com.goldenageretro.bbs" in line
                if (hit) "${f.relativeTo(root!!)}:${i + 1}" else null
            }
        }.toList()
        assertTrue("BBS policy in the Apache peer core: $offenders", offenders.isEmpty())
    }
}
