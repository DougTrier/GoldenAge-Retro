/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Input identity oracles only; no claim about provider names, durable reception or game publication. */
class TransferManifest1200Test {
    private val cue = TransferSource1200("Game/disc.cue", 63, 7, "1".repeat(64))
    private val member = TransferSource1200("Game/game.bin", 4096, 8, "2".repeat(64))

    @Test fun canonicalIdentityMatchesAnIndependentLengthDelimitedWireVector() {
        val manifest = accepted(listOf(member, cue))
        assertEquals("159ef905159ea2e40b24f4e51337fc179a6adb7511e7347aaa3c60c87c006910", manifest.id)
        assertEquals(listOf(cue, member), manifest.files)
    }

    @Test fun reversingArrivalAndHexCaseKeepsTheSameIdentity() {
        val upper = cue.copy(sha256 = "AB".repeat(32))
        val lower = upper.copy(sha256 = "ab".repeat(32))
        assertEquals(accepted(listOf(upper, member)).id, accepted(listOf(member, lower)).id)
        assertEquals(lower, accepted(listOf(upper)).files.single())
    }

    @Test fun changingOnlyWholeSourceBytesChangesIdentityDespiteEqualNameSizeAndTime() {
        val changed = member.copy(sha256 = "3".repeat(64))
        assertNotEquals(accepted(listOf(member, cue)).id, accepted(listOf(changed, cue)).id)
    }

    @Test fun pathSizeAndTimeAreEachPartOfTheIdentity() {
        val original = accepted(listOf(member)).id
        for (changed in listOf(member.copy(path = "Other/game.bin"), member.copy(size = 4097),
                member.copy(modified = 9))) {
            assertNotEquals(original, accepted(listOf(changed)).id)
        }
    }

    @Test fun exactUnicodeSpellingIsPreservedRatherThanNormalizedInTheDestination() {
        val composed = member.copy(path = "Café/日本語🎮.bin")
        val decomposed = composed.copy(path = "Cafe\u0301/日本語🎮.bin")
        assertEquals(composed.path, accepted(listOf(composed)).files.single().path)
        assertEquals(decomposed.path, accepted(listOf(decomposed)).files.single().path)
        assertNotEquals(accepted(listOf(composed)).id, accepted(listOf(decomposed)).id)
    }

    @Test fun duplicateCaseAndNormalizationAliasesRefuseTheWholeDeclaration() {
        for (other in listOf(member, member.copy(path = "GAME/GAME.BIN"))) {
            refused(listOf(member, other), FolderRefusal1200.NameConflict)
        }
        refused(listOf(member.copy(path = "Café/game.bin"), member.copy(path = "Cafe\u0301/game.bin")),
            FolderRefusal1200.NameConflict)
    }

    @Test fun aFileCannotAlsoBeAFolderEvenWithAnInterveningSortedName() {
        refused(listOf(member.copy(path = "a"), member.copy(path = "a-b"), member.copy(path = "a/b")),
            FolderRefusal1200.NameConflict)
        refused(listOf(member.copy(path = "Folder/A"), member.copy(path = "folder/a/child.bin")),
            FolderRefusal1200.NameConflict)
    }

    @Test fun unsafePathsRefuseWithoutCleaningThemIntoDifferentNames() {
        for (path in listOf("", "/game.bin", "C:/game.bin", "../game.bin", "folder/../game.bin",
                "folder//game.bin", "folder\\game.bin", ".hidden/game.bin", "folder/con.bin", "a\u0000.bin",
                "bad\uD800.bin", "bad\uDC00.bin")) {
            refused(listOf(member.copy(path = path)), FolderRefusal1200.BadName)
        }
    }

    @Test fun invalidIdentityAndMetadataRefuseWhileTheExactFileSizeBoundsRemain() {
        for (hash in listOf("", "0".repeat(63), "0".repeat(65), "x".repeat(64), " " + "0".repeat(63))) {
            refused(listOf(member.copy(sha256 = hash)), FolderRefusal1200.UnverifiedSource)
        }
        refused(listOf(member.copy(modified = -1)), FolderRefusal1200.InvalidMetadata)
        refused(listOf(member.copy(size = -1)), FolderRefusal1200.TooLarge)
        refused(listOf(member.copy(size = 256L * 1024 * 1024 * 1024 + 1)), FolderRefusal1200.TooLarge)
        assertEquals(0L, accepted(listOf(member.copy(size = 0))).files.single().size)
        assertEquals(256L * 1024 * 1024 * 1024,
            accepted(listOf(member.copy(size = 256L * 1024 * 1024 * 1024))).files.single().size)
    }

    @Test fun emptyAndOverBoundSelectionsRefuseAndSixtyThousandMetadataRowsFit() {
        refused(emptyList(), FolderRefusal1200.Empty)
        val files = (0 until 60_000).map { member.copy(path = "Folder/$it.bin") }
        assertEquals(60_000, accepted(files).files.size)
        refused(files + member.copy(path = "Folder/extra.bin"), FolderRefusal1200.TooMany)
    }

    @Test fun neitherTheInputListNorTheReturnedListCanChangeAnAcceptedIdentity() {
        val input = mutableListOf(member, cue)
        val manifest = accepted(input)
        input.clear()
        assertEquals(listOf(cue, member), manifest.files)
        try {
            (manifest.files as MutableList<TransferSource1200>).clear()
            fail("the accepted declaration was mutable")
        } catch (_: UnsupportedOperationException) { assertTrue(manifest.files.isNotEmpty()) }
        assertEquals("159ef905159ea2e40b24f4e51337fc179a6adb7511e7347aaa3c60c87c006910", manifest.id)
    }

    private fun accepted(files: List<TransferSource1200>): TransferManifest1200 {
        val result = TransferManifest1200.validate(files)
        assertNull(result.second)
        return checkNotNull(result.first)
    }

    private fun refused(files: List<TransferSource1200>, expected: FolderRefusal1200) {
        val result = TransferManifest1200.validate(files)
        assertNull(result.first)
        assertEquals(expected, result.second)
    }
}
