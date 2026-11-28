/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.icu.text.Collator
import android.icu.util.VersionInfo
import java.text.Normalizer
import java.util.Locale

/** Resolves only qualified presentation evidence; it cannot assign identity or launch authority. */
internal class LibraryBrowseTitles(localeTag: String) {
    internal class InvalidLocale : IllegalArgumentException()
    internal class LimitReached : IllegalArgumentException()
    internal data class Title(val display: String?, val origin: String, val normalized: String?,
        val alphaGroup: String?, val unknownOrder: Long, val sortKey: ByteArray?)

    val locale: Locale = try {
        Locale.Builder().setLanguageTag(localeTag).build().also {
            if(it.language.isEmpty() || it.toLanguageTag()!=localeTag) throw InvalidLocale()
        }
    } catch(_: java.util.IllformedLocaleException) { throw InvalidLocale() }
    val sortVersion: String = "android-icu-${VersionInfo.ICU_VERSION}-tertiary-nfkc1"
    val normalizerVersion: Long = 1
    private val collator=Collator.getInstance(locale).apply {
        strength=Collator.TERTIARY
        decomposition=Collator.CANONICAL_DECOMPOSITION
    }

    fun source(label: String?): Title {
        if(label==null || label.isEmpty()) return Title(null,"unknown",null,null,1,null)
        if(label.toByteArray(Charsets.UTF_8).size>4_096) throw LimitReached()
        val normalized=Normalizer.normalize(label,Normalizer.Form.NFKC).lowercase(locale)
        if(normalized.toByteArray(Charsets.UTF_8).size>8_192) throw LimitReached()
        val key=collator.getCollationKey(label).toByteArray()
        if(key.size>16_384) throw LimitReached()
        return Title(label,"source-label",normalized,group(label),0,key)
    }

    private fun group(label: String): String {
        val compatibility=Normalizer.normalize(label,Normalizer.Form.NFKC)
        val first=compatibility.codePointAt(0)
        if(Character.getType(first)==Character.DECIMAL_DIGIT_NUMBER.toInt()) {
            val digit=Character.digit(first,10)
            if(digit in 0..9) return digit.toString()
        }
        // The Library's one A-Z rule, shared with its letter keys and a game query's Title A-Z (INV-421).
        return LibraryTitleInitial.latin(label)?.toString() ?: "#"
    }
}
