/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Canonical GRSM framing. The bounded inspector owns ordering, shape and complete acquisition. */
internal class VaultManifestEncoder {
    private val digest = MessageDigest.getInstance("SHA-256").apply {
        update(byteArrayOf(0x47, 0x52, 0x53, 0x4d, 1))
    }

    fun directory(name: String, metadata: ByteArray, children: Int) {
        node(1, name, metadata)
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(children).array())
    }

    fun file(name: String, metadata: ByteArray, contents: VaultControlDigest) {
        node(2, name, metadata)
        digest.update(contents.copyBytes())
    }

    fun endDirectory() { digest.update(3.toByte()) }
    fun finish(): VaultControlDigest = VaultControlDigest(digest.digest())

    private fun node(kind: Int, name: String, metadata: ByteArray) {
        require(name.length <= MAX_NAME && name.all { it in 'a'..'z' || it in '0'..'9' || it in ".-" })
        require(metadata.size == METADATA_BYTES)
        digest.update(kind.toByte())
        val bytes = name.toByteArray(Charsets.US_ASCII)
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
        digest.update(bytes)
        digest.update(metadata)
    }

    companion object {
        const val METADATA_BYTES = 76
        const val MAX_NAME = 44
    }
}
