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
internal class LibraryBrowseTitles private constructor(localeTag: String, cacheScanLabels: Boolean) {
    constructor(localeTag: String) : this(localeTag, false)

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

    private val scanTitles = if (cacheScanLabels) LinkedHashMap<String, Title>(SCAN_LABEL_LIMIT) else null
    internal val cachedScanTitleCount: Int
        get() = scanTitles?.let { synchronized(it) { it.size } } ?: 0

    fun source(label: String?): Title {
        val cache = scanTitles ?: return derive(label)
        if (label.isNullOrEmpty()) return derive(label)
        // The scan may switch dispatchers between source validation, drafting and readback.
        // Serialize the collator with its exact-label cache and never expose a cached byte array.
        return synchronized(cache) {
            cache[label]?.let { return@synchronized it.copy(sortKey = it.sortKey?.copyOf()) }
            val title = derive(label)
            if (cache.size >= SCAN_LABEL_LIMIT) cache.remove(cache.keys.first())
            cache[label] = title.copy(sortKey = title.sortKey?.copyOf())
            title
        }
    }

    private fun derive(label: String?): Title {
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

    companion object {
        internal const val SCAN_LABEL_LIMIT = 2 * UnifiedLibrarySourceQueries.PAGE_SIZE

        /** Two source pages for a single scan publisher and its fixed locale. */
        fun forScan(localeTag: String) = LibraryBrowseTitles(localeTag, true)
    }
}
