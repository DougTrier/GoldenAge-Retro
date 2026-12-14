/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

/**
 * A file name that can only ever name one file inside the folder it is given to (INV-143, INV-263): the lessons of
 * Dirty Stream (Microsoft, 2024 — apps trusting a peer's file name as a path) and Zip Slip (`../` in names). Control and
 * format characters are removed (a right-to-left override disguises `exe` as `gpj`), path separators and characters no
 * file system accepts become `_`, leading dots and spaces are dropped, `.` and `..` are refused, and the name is at most
 * [MAX] characters with its extension kept. A peer's name is display text first; this is only what it may be saved as.
 */
object SafeName {
    const val MAX = 100
    private val FORBIDDEN = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    fun of(raw: String): String? {
        val cleaned = CallFrame.stripUnsafe(raw)
        val chars = StringBuilder()
        for (c in cleaned) chars.append(if (c in FORBIDDEN || c.code < 32) '_' else c)
        var name = chars.toString().trim().trimStart('.', ' ').trimEnd('.', ' ')
        // Trimming leading/trailing dots also turns ".", "..", and FAT-illegal trailing-dot names safe (DEEPSEEK-041).
        if (name.isEmpty()) return null
        if (name.length > MAX) {
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 10) name.substring(dot) else ""
            var cut = MAX - ext.length
            // Never between the two halves of one character: an emoji is two UTF-16 units (INV-616).
            if (cut > 0 && Character.isHighSurrogate(name[cut - 1])) cut--
            // Ending in spaces or dots would fail FAT/exFAT or break SafeName idempotency (FileAreas, FileInbox).
            name = (name.substring(0, cut).trimEnd('.', ' ') + ext).trimEnd('.', ' ')
            if (name.isEmpty()) return null
        }
        return name
    }
}
