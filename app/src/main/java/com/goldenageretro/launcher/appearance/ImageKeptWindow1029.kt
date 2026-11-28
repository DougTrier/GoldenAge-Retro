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

internal data class ImageKeptRequest1029(val after: String? = null, val before: String? = null,
    val inclusive: Boolean = false) {
    init {
        require(after == null || before == null)
        require(!inclusive || after != null || before != null)
        require(listOfNotNull(after, before).all { imageKeptRole1029(it) != null })
    }
}
internal data class ImageKeptWindow1029(val request: ImageKeptRequest1029, val names: List<String>,
    val first: String?, val last: String?, val earlier: Boolean, val later: Boolean)

/** Names only; at most129 retained candidates, with complete earlier/later navigation. */
internal class ImageKeptBounds1029(private val request: ImageKeptRequest1029) {
    private val names = TreeSet<String>()
    private var outside = false
    val size get() = names.size

    fun offer(name: String) {
        if (imageKeptRole1029(name) == null || names.contains(name)) return
        if (excluded(name)) { outside = true; return }
        val reverse = request.before != null
        if (names.size < LIMIT1029 + 1) names.add(name)
        else if (reverse && name > names.first()) { names.pollFirst(); names.add(name) }
        else if (!reverse && name < names.last()) { names.pollLast(); names.add(name) }
    }

    private fun excluded(name: String): Boolean {
        val anchor = request.before ?: request.after ?: return false
        val order = name.compareTo(anchor) * if (request.before == null) 1 else -1
        return if (request.inclusive) order < 0 else order <= 0
    }

    fun finish(): ImageKeptWindow1029 {
        val reverse = request.before != null
        val selected = if (reverse) names.toList().takeLast(LIMIT1029) else names.take(LIMIT1029)
        val more = names.size > LIMIT1029
        return ImageKeptWindow1029(request, selected,
            selected.firstOrNull() ?: request.after ?: request.before,
            selected.lastOrNull() ?: request.before ?: request.after,
            if (reverse) more else outside, if (reverse) outside else more)
    }

    companion object { private const val LIMIT1029 = 128 }
}
