/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwnedGameContainmentTest {
    @get:Rule val fixture = TemporaryFolder()
    @Test fun existingChildAndRootRemainExactAndUnchanged() {
        val root = fixture.newFolder("games"); val game = File(root, "game.nes").apply { writeText("fixture") }
        assertEquals(root.canonicalFile, ownedGameFile(root, ""))
        assertEquals(game.canonicalFile, ownedGameFile(root, "game.nes"))
        assertEquals("fixture", game.readText())
    }
    @Test fun traversalAndAbsoluteAndBackslashNamesNeverEscape() {
        val root = fixture.newFolder("games")
        for (name in listOf("../secret", "sub/../../secret", "/secret", "sub\\secret", "./game", "a\u0000b")) {
            assertThrows(FileNotFoundException::class.java) { ownedGameFile(root, name) }
        }
    }
    @Test fun missingFileNeverLooksReadable() {
        val root = fixture.newFolder("games")
        assertThrows(FileNotFoundException::class.java) { ownedGameFile(root, "missing.nes") }
    }
}
