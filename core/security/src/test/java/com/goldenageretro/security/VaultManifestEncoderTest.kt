/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class VaultManifestEncoderTest {
    @Test fun independentPythonBigEndianVector() {
        val encoder = VaultManifestEncoder()
        encoder.directory("", hex(DIRECTORY), 1)
        encoder.file("journal.db", hex(FILE), hash("abc".toByteArray()))
        encoder.endDirectory()
        assertArrayEquals(hex("1e97d54ca35ddb8a5ecb154f9dfffbeac451b09a6f6223f70389c69c7fef1bee"),
            encoder.finish().copyBytes())
    }

    @Test fun emptyAndMissingEntriesAndNameMetadataContentChangesDiffer() {
        fun frame(name: String?, stamp: ByteArray = hex(FILE), contents: ByteArray = byteArrayOf()): VaultControlDigest {
            val encoder = VaultManifestEncoder()
            encoder.directory("", hex(DIRECTORY), if (name == null) 0 else 1)
            if (name != null) encoder.file(name, stamp, hash(contents))
            encoder.endDirectory()
            return encoder.finish()
        }
        val original = frame("journal.db")
        assertNotEquals(original, frame(null))
        assertNotEquals(original, frame("journal.db-wal"))
        assertNotEquals(original, frame("journal.db", hex(FILE).also { it[0] = 1 }))
        assertNotEquals(original, frame("journal.db", contents = byteArrayOf(1)))
        assertEquals("VaultControlDigest", original.toString())
    }

    @Test fun rejectsUnboundedNamesAndMetadataBeforeHashing() {
        for (name in listOf("a".repeat(45), "../journal.db", "é", "a\u0000")) {
            assertThrows(IllegalArgumentException::class.java) {
                VaultManifestEncoder().directory(name, hex(DIRECTORY), 0)
            }
        }
        for (size in listOf(0, 75, 77)) assertThrows(IllegalArgumentException::class.java) {
            VaultManifestEncoder().directory("", ByteArray(size), 0)
        }
    }

    private fun hash(bytes: ByteArray) = VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        private const val DIRECTORY = "00000000000000030000000000000007000041c0000027110000271100000000000000020000000000001000000000000000000a000000000000000b000000000000000c000000000000000d"
        private const val FILE = "00000000000000030000000000000008000081000000271100002711000000000000000100000000000000030000000000000014000000000000001500000000000000160000000000000017"
    }
}
