/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.util.TreeSet

internal data class ImageArchiveRequest1022(val after: String? = null, val before: String? = null,
    val inclusive: Boolean = false) {
    init {
        require(after == null || before == null)
        require(!inclusive || after != null || before != null)
        require(listOfNotNull(after, before).all { ImageHistoryKey1022.valid(it) })
    }
}
internal data class ImageArchiveWindow1022(val request: ImageArchiveRequest1022, val first: String?,
    val last: String?, val earlier: Boolean, val later: Boolean, val failed: Boolean = false,
    val empty: Boolean = false)

internal object ImageHistoryKey1022 {
    private val suffix = Regex("[0-9a-f-]{36}")
    private val prefixes = listOf("active.json.preserved-", "active.json.discarded-", "image-exports.preserved-")
    fun key(name: String, namespace: Boolean): String? {
        val kinds = if (namespace) listOf(2) else listOf(0, 1)
        val kind = kinds.firstOrNull { name.startsWith(prefixes[it]) &&
            suffix.matches(name.removePrefix(prefixes[it])) } ?: return null
        return "$kind:$name"
    }
    fun valid(value: String): Boolean = value.length > 2 && value[1] == ':' &&
        key(value.drop(2), value[0] == '2') == value
}

/** Retains129 ordered keys at most, independent of directory order or number of visited names. */
internal class ImageHistoryBounds1022(private val request: ImageArchiveRequest1022) {
    private val keys = TreeSet<String>()
    private var outside = false
    val size: Int get() = keys.size

    fun offer(key: String?) {
        if (key == null || keys.contains(key)) return
        val reverse = request.before != null
        if (excluded1022(key)) { outside = true; return }
        if (keys.size < LOOKAHEAD1022) keys.add(key)
        else if (reverse && key > keys.first()) { keys.pollFirst(); keys.add(key) }
        else if (!reverse && key < keys.last()) { keys.pollLast(); keys.add(key) }
    }

    private fun excluded1022(key: String): Boolean {
        val anchor = request.before ?: request.after ?: return false
        val order = key.compareTo(anchor) * if (request.before == null) 1 else -1
        return if (request.inclusive) order < 0 else order <= 0
    }

    fun finish(): ImageRecoveryArchives1009 {
        val reverse = request.before != null
        val selected = if (reverse) keys.toList().takeLast(WINDOW1022) else keys.take(WINDOW1022)
        val more = keys.size > WINDOW1022
        val first = selected.firstOrNull() ?: request.after ?: request.before
        val last = selected.lastOrNull() ?: request.before ?: request.after
        val window = ImageArchiveWindow1022(request, first, last,
            if (reverse) more else outside, if (reverse) outside else more, empty = selected.isEmpty())
        fun names(kind: String) = selected.filter { it.startsWith(kind) }.map { it.drop(2) }
        return ImageRecoveryArchives1009(names("0:"), window.earlier || window.later,
            names("2:"), names("1:"), window)
    }

    companion object {
        private const val WINDOW1022 = 128
        private const val LOOKAHEAD1022 = WINDOW1022 + 1
    }
}
