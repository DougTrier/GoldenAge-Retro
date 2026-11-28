/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.io.File
import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Positive and negative regression tests for TASK-016 (U-018 / GA-IND-013):
 * RememberedComputers memory caching and write-failure propagation in TransferGate.pair().
 */
class RememberedComputersCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun repeatedReadsHitMemoryCacheAndReloadOnFileChange() {
        val file = File(temp.root, "transfer-remembered.json")
        var diskReads = 0
        var backing = mapOf("Desk" to "hash-1")
        file.writeText("v1")
        val cache = RememberedTokenCache(
            backingFile = file,
            loadFromDisk = { diskReads++; backing },
            saveToDisk = { next ->
                backing = next
                file.writeText("v-${next.size}-${System.nanoTime()}")
                true
            },
        )

        assertEquals(mapOf("Desk" to "hash-1"), cache.read())
        repeat(50) { assertEquals(mapOf("Desk" to "hash-1"), cache.read()) }
        assertEquals("repeated matches/reads must hit in-memory cache", 1, diskReads)

        // Write-through updates cache immediately without extra disk read.
        assertTrue(cache.write(mapOf("Desk" to "hash-1", "Laptop" to "hash-2")))
        assertEquals(2, cache.read().size)
        assertEquals(1, diskReads)

        // External file update invalidates cached stamp and triggers reload.
        backing = mapOf("Laptop" to "hash-2")
        file.writeText("externally-updated-payload-longer")
        assertEquals(mapOf("Laptop" to "hash-2"), cache.read())
        assertEquals(2, diskReads)
    }

    @Test fun writeFailurePropagatesAndRefusesRememberedSessionCookie() {
        val file = File(temp.root, "readonly-remembered.json")
        val cache = RememberedTokenCache(
            backingFile = file,
            loadFromDisk = { emptyMap() },
            saveToDisk = { false },
        )
        assertFalse(cache.write(mapOf("Desk" to "hash-1")))

        val failingMemory = object : TokenMemory {
            override fun matches(token: String): Boolean = false
            override fun add(token: String, label: String): Boolean = false
        }
        val gate = TransferGate(SecureRandom(), failingMemory)
        val result = gate.pair(gate.code, remember = true, name = "Desk")
        assertEquals("failed durable persistence must refuse issuing a remembered session",
            TransferGate.Paired.RememberFailed, result)
        assertNull("no live session may be admitted when persistence failed", gate.token("gt=" + "a".repeat(64)))

        // Non-remembered pairing still works even if remembered-device storage fails.
        val ephemeral = gate.pair(gate.code, remember = false, name = "Desk")
        assertTrue(ephemeral is TransferGate.Paired.Session)
    }

    @Test fun corruptDiskContentRecoversSafelyToEmptyMap() {
        val file = File(temp.root, "corrupt-remembered.json").apply { writeText("{corrupt json") }
        val cache = RememberedTokenCache(
            backingFile = file,
            loadFromDisk = { emptyMap() },
            saveToDisk = { true },
        )
        assertEquals(emptyMap<String, String>(), cache.read())
    }

    /** Codex release audit 06: the device ends a remembered computer's trust after a year, as the cookie does. */
    @Test fun aRememberedComputerExpiresOnTheDeviceAfterAYear() {
        val issued = 1_700_000_000_000L
        val value = RememberedEntry.of("abc123", issued)
        assertEquals("abc123", RememberedEntry.liveHash(value, issued))
        assertEquals("abc123", RememberedEntry.liveHash(value, issued + RememberedEntry.MAX_AGE_MS - 1))
        assertNull("a year on, the device no longer accepts it",
            RememberedEntry.liveHash(value, issued + RememberedEntry.MAX_AGE_MS))
        assertNull("remembered before the rule: no time, so expired", RememberedEntry.liveHash("abc123", issued))
        assertNull("a clock set back before the time it was remembered", RememberedEntry.liveHash(value, issued - 1))
        assertNull("no hash", RememberedEntry.liveHash("|$issued", issued))
    }
}
