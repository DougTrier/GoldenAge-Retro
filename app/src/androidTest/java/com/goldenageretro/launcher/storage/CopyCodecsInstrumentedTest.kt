/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android `org.json` behavioral verification of [CopyCodecs] record codecs and malformed-field hardening. */
@RunWith(AndroidJUnit4::class)
class CopyCodecsInstrumentedTest {

    @Test fun appendCopyAndParseCopiesRoundTripWithMembersAndSkipMalformedEntries() {
        val root = JSONObject()
        val copy = GameCopy(
            gameId = "g-1",
            title = "Chrono Trigger",
            sourceTree = "smb://nas/roms",
            sourceDoc = "smb://nas/roms/ct.ccd",
            size = 4_096L,
            modified = 1_700_000_000L,
            sha256 = "a".repeat(64),
            copyTree = "primary:Goldenage Copies",
            copyDoc = "primary:Goldenage Copies/g-1/ct.ccd",
            lastUsed = 1_700_000_500L,
            pinned = true,
            members = listOf(
                CopyFile(
                    sourceDoc = "smb://nas/roms/ct.img",
                    copyDoc = "primary:Goldenage Copies/g-1/ct.img",
                    size = 650_000L,
                    modified = 1_700_000_001L,
                    sha256 = "b".repeat(64),
                ),
            ),
        )
        CopyCodecs.appendCopy(root, copy)
        root.getJSONArray("copies").put(JSONObject().put("gameId", "broken-entry"))
        root.getJSONArray("copies").put("not-an-object")

        val parsed = CopyCodecs.parseCopies(root)
        assertEquals(1, parsed.size)
        assertEquals(copy, parsed.single())
    }

    @Test fun parseEarlierHandlesWholePartialAndCorruptNonStringFieldsWithoutCoercion() {
        val whole = JSONObject()
            .put("folder", "primary:Goldenage Copies")
            .put(
                "copies",
                JSONArray().put(
                    JSONObject()
                        .put("title", "Sonic")
                        .put("copyDoc", "primary:Goldenage Copies/g1/sonic.md")
                        .put("size", 2048L)
                        .put(
                            "members",
                            JSONArray().put(JSONObject().put("copyDoc", "primary:Goldenage Copies/g1/sonic.bin")),
                        ),
                ),
            )
            .put(
                "staged",
                JSONObject()
                    .put("g2", JSONArray().put("primary:Goldenage Copies/g2/part.tmp"))
                    .put("g3", JSONArray().put(JSONObject().put("doc", "primary:Goldenage Copies/g3/part2.tmp"))),
            )

        val good = CopyCodecs.parseEarlier(whole)
        assertTrue(good.whole)
        assertEquals("primary:Goldenage Copies", good.folder)
        assertEquals(1, good.kept.size)
        assertEquals(
            listOf("primary:Goldenage Copies/g1/sonic.md", "primary:Goldenage Copies/g1/sonic.bin"),
            good.kept.single().docs,
        )
        assertEquals(
            listOf("primary:Goldenage Copies/g2/part.tmp", "primary:Goldenage Copies/g3/part2.tmp"),
            good.unfinished,
        )

        // Non-string values (numbers, booleans) must NOT be coerced into filenames and must mark whole=false.
        val corrupt = JSONObject()
            .put("folder", 12345)
            .put(
                "copies",
                JSONArray()
                    .put(JSONObject().put("title", "Partial").put("copyDoc", 999).put("size", -5L))
                    .put("bad-row"),
            )
            .put("staged", JSONObject().put("g4", JSONArray().put(42).put(JSONObject().put("doc", false))))

        val bad = CopyCodecs.parseEarlier(corrupt)
        assertFalse(bad.whole)
        assertNull(bad.folder)
        assertEquals(1, bad.kept.size)
        assertEquals("Partial", bad.kept.single().title)
        assertNull(bad.kept.single().size)
        assertTrue(bad.kept.single().docs.isEmpty())
        assertTrue(bad.unfinished.isEmpty())
    }
}
