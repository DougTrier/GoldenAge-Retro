/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.security.MessageDigest

/** Existing byte/state conditions, with no write, journal acknowledgment or publication authority. */
internal object TransferChunk1200 {
    fun problem(item: TransferItem, offset: Long, bytes: ByteArray, length: Int, sha256: String): String? = when {
        item.state == ItemState.Failed || item.sourceSha256 == null -> "unverified"
        offset != item.offset -> "offset"
        length !in 0..bytes.size || offset > item.size - length -> "length"
        !digest(bytes, length).equals(sha256, ignoreCase = true) -> "integrity"
        else -> null
    }

    fun complete(item: TransferItem): Boolean = item.state == ItemState.Published ||
        item.state == ItemState.Verified || item.size == 0L && item.state == ItemState.Received

    private fun digest(bytes: ByteArray, length: Int): String = MessageDigest.getInstance("SHA-256").apply {
        update(bytes, 0, length)
    }.digest().joinToString("") { "%02x".format(it) }
}
