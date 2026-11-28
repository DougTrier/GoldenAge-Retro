/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import android.content.Context

/**
 * Which systems a file is a BIOS image for, by its size and MD5 alone, so a renamed file is still recognised and a file
 * that only borrows a BIOS name is not (baseline 1051, INV-632). The images are libretro's ([BiosCatalog.ASSET]).
 */
internal interface BiosIdentity {
    /** Every size an image in the table has; a file of any other size is never read. */
    val sizes: Set<Long>

    /** The platforms [md5] of a [size]-byte file is a BIOS image for; empty when it is none. */
    fun platforms(size: Long, md5: String): Set<String>
}

/**
 * The table, read once from the app's assets/bios-checksums.txt (CC BY-SA 4.0, derived from libretro-database; see
 * NOTICE and the file's own header). [load] before use; an unloaded table recognises nothing.
 */
internal object BiosCatalog : BiosIdentity {
    const val ASSET = "bios-checksums.txt"

    private class Table(val byKey: Map<Pair<Long, String>, Set<String>>, val sizes: Set<Long>, val platforms: Set<String>,
        val count: Int)

    @Volatile private var table = Table(emptyMap(), emptySet(), emptySet(), 0)

    /** Reads "platform<TAB>size<TAB>md5" lines from [text]; lines starting with "#" are its notice. */
    fun load(text: String) {
        val rows = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
            val parts = line.trim().split('\t')
            val size = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size != 3 || size == null) null else Triple(parts[0], size, parts[2].lowercase())
        }.toList()
        table = Table(rows.groupBy({ it.second to it.third }, { it.first }).mapValues { it.value.toSet() },
            rows.mapTo(HashSet()) { it.second }, rows.mapTo(HashSet()) { it.first }, rows.size)
    }

    fun load(context: Context) {
        if (table.count == 0) load(context.assets.open(ASSET).use { String(it.readBytes(), Charsets.UTF_8) })
    }

    override val sizes: Set<Long> get() = table.sizes

    /** Every platform the table has a BIOS image for. */
    val platforms: Set<String> get() = table.platforms

    val count: Int get() = table.count

    override fun platforms(size: Long, md5: String): Set<String> = table.byKey[size to md5.lowercase()] ?: emptySet()
}
