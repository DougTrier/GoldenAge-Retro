/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import android.os.Bundle
import android.provider.DocumentsContract
import java.io.IOException

/** In-process diagnostic; its constant exception message never puts source names in traces. */
internal class OwnedEntryFailure private constructor(
    val entryLabel: String,
) : IOException("Owned folder entry unavailable") {
    companion object {
        const val ERROR = "goldenage.entry.unavailable.v1"
        const val LABEL = "goldenage.scan.entry.v1"
        private const val MAX_LEAF_UNITS = 255
        private const val HEX_UNITS = 4
        private const val HEX_RADIX = 16

        /** Called only after the reader proves the exact own-provider authority. Malformed errors stay generic. */
        fun read(extras: Bundle): OwnedEntryFailure? {
            val raw = extras.getString(LABEL)
            return if (extras.getString(DocumentsContract.EXTRA_ERROR) == ERROR && raw != null && valid(raw)) {
                OwnedEntryFailure(escaped(raw))
            } else null
        }

        private fun valid(raw: String) = raw.length in 1..MAX_LEAF_UNITS && '/' !in raw && '\u0000' !in raw

        private fun escaped(raw: String) = buildString {
            for (character in raw) when {
                character == '\\' -> append("\\\\")
                Character.isISOControl(character) || Character.getType(character) == Character.FORMAT.toInt() -> {
                    append("\\u")
                    val hex = character.code.toString(HEX_RADIX).uppercase(java.util.Locale.ROOT)
                    append(hex.padStart(HEX_UNITS, '0'))
                }
                else -> append(character)
            }
        }
    }
}
