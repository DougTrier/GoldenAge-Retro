/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * The files a sheet or playlist names, for a verified copy of a whole game set (baseline 614). The same strict grammar
 * the scanner uses: no drive, scheme, traversal or empty segment, at most 64 members, each named once.
 */
object DescriptorMembers {
    /** Whether [displayName] is a sheet or playlist this reader understands. */
    fun handles(displayName: String): Boolean =
        displayName.substringAfterLast('.', "").lowercase() in setOf("cue", "gdi", "m3u", "m3u8")

    /** Each member's path segments, in order; null when [bytes] is not a supported, safe sheet or playlist. */
    fun of(displayName: String, bytes: ByteArray): List<List<String>>? {
        val parsed = DescriptorSyntaxReader.read(displayName, bytes) as? DescriptorSyntaxReadResult.Parsed ?: return null
        return parsed.syntax.locators.map { descriptorReferenceSegments(it) ?: return null }
    }
}
