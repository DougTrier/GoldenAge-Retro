/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections

/** File-backed titles are part of searched membership, not merely a card's decoration. */
internal object LibraryDisplayedTitles {
    fun freeze(titles: Map<String, String>): Map<String, String> = Collections.unmodifiableMap(HashMap(titles))

    fun fingerprint(titles: Map<String, String>): String {
        val hash = MessageDigest.getInstance("SHA-256")
        update(hash, titles)
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Sorted, length-framed UTF-8 fields preserve exact identity regardless of map insertion order. */
    fun update(hash: MessageDigest, titles: Map<String, String>) {
        val length = ByteBuffer.allocate(4)
        for ((id, title) in titles.toSortedMap()) {
            for (value in listOf(id, title)) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                length.clear()
                hash.update(length.putInt(bytes.size).array())
                hash.update(bytes)
            }
        }
    }
}
