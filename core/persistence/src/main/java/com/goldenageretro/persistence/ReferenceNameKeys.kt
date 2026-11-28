/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.icu.lang.UCharacter
import android.icu.text.Normalizer2
import android.icu.util.VersionInfo
import java.security.MessageDigest

/** Android Unicode adapter for ambiguity searches only; the key is never content or document identity. */
internal object ReferenceNameKeys {
    val version: String = "nfc-fullfold-sha256-v1/icu-${VersionInfo.ICU_VERSION}/unicode-${UCharacter.getUnicodeVersion()}"
    private val nfc = Normalizer2.getNFCInstance()

    fun key(name: String?): String? {
        if (name == null || name.length > 4_096 || name.indexOf('\u0000') >= 0 || !validUnicode(name)) return null
        val normalized = nfc.normalize(UCharacter.foldCase(nfc.normalize(name), true))
        if (normalized.length > 12_288) return null
        return MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun validUnicode(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val char = value[index++]
            if (char.isHighSurrogate()) {
                if (index == value.length || !value[index++].isLowSurrogate()) return false
            } else if (char.isLowSurrogate()) return false
        }
        return true
    }
}
