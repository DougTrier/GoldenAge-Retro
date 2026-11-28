/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** The Look/geometry actually recorded by an attached native subtree, not a requested browser scene. */
internal data class ThemeViewTag(
    val look: Look, val width: Int, val height: Int, val display: Int, val epoch: Long = 0,
) {
    fun bounded(): Boolean = width in 1..MAX_SOURCE_SIDE && height in 1..MAX_SOURCE_SIDE &&
        width.toLong() * height <= MAX_SOURCE_PIXELS && display >= 0 && epoch >= 0
    fun outputWidth(): Int = output(width)
    fun outputHeight(): Int = output(height)
    private fun output(side: Int): Int = if (maxOf(width, height) <= MAX_OUTPUT_SIDE) side
        else (side.toLong() * MAX_OUTPUT_SIDE / maxOf(width, height)).toInt().coerceAtLeast(1)

    companion object {
        const val MAX_SOURCE_SIDE = 4096
        const val MAX_SOURCE_PIXELS = 4_194_304L
        const val MAX_OUTPUT_SIDE = 960
    }
}

/** Fresh, owned PNG bytes; no source path, Android window handle or live authorization. */
internal data class ThemeViewPixels(val tag: ThemeViewTag, val png: ByteArray)

/** A cancelled HTTP wait must not release GPU capacity before the underlying native work actually finishes. */
internal data class ThemeViewRequest(
    val result: CompletableFuture<ThemeViewPixels?>, val finished: CompletableFuture<Unit>, val cancel: () -> Unit,
)

internal class ThemeViewSource(
    val screen: ScreenScope, val display: Int, val kind: String, val label: String,
    val current: () -> ThemeViewTag?, val read: (ThemeViewTag) -> ThemeViewRequest,
) {
    val id: String = UUID.randomUUID().toString().replace("-", "")
}

/** Native-only leases. Registry membership confers no peer permission and stores no frames or durable setting. */
internal class ThemeViewRegistry {
    private val sources = mutableMapOf<ScreenScope, ThemeViewSource>()

    @Synchronized fun register(source: ThemeViewSource): AutoCloseable {
        require(source.screen != ScreenScope.BOTH && source.display >= 0)
        require(source.kind.matches(Regex("[a-z]{1,24}")) && source.label.length in 1..MAX_LABEL_LENGTH)
        // Arrangement changes retire conflicting old leases rather than ever describing one display as two screens.
        sources.entries.removeAll { it.value.display == source.display }
        sources[source.screen] = source
        return AutoCloseable { remove(source) }
    }

    @Synchronized private fun remove(source: ThemeViewSource) {
        if (sources[source.screen] === source) sources.remove(source.screen)
    }

    @Synchronized fun find(screen: ScreenScope, id: String): ThemeViewSource? =
        sources[screen]?.takeIf { it.id == id }

    @Synchronized fun snapshot(): List<ThemeViewSource> = sources.values.toList()

    @Synchronized fun retire(screen: ScreenScope) { sources.remove(screen) }

    fun valid(source: ThemeViewSource, tag: ThemeViewTag, look: Look): Boolean =
        find(source.screen, source.id) === source && tag.bounded() && tag.display == source.display &&
            tag.look == look && source.current() == tag

    private companion object { const val MAX_LABEL_LENGTH = 100 }
}

internal object ThemeViewSources {
    val registry = ThemeViewRegistry()
}

/** One process-wide GPU readout, at most two starts per second across all peers/screens. */
internal object ThemeViewReadBudget {
    private val reading = AtomicBoolean(false)
    private val next = AtomicLong(0)
    fun claim(now: Long): Boolean {
        if (!reading.compareAndSet(false, true)) return false
        val allowed = now >= next.get()
        if (allowed) next.set(now + INTERVAL_MS) else reading.set(false)
        return allowed
    }
    fun release() { reading.set(false) }
    private const val INTERVAL_MS = 500L
}
