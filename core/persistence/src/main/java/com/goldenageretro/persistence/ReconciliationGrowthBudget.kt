/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import java.io.IOException

/** Optional growth guard, not a filesystem reservation or authority to mutate durable evidence. */
internal class ReconciliationGrowthAllowance internal constructor(private val allowed: Boolean,
    private val observedAt: Long, private val clockNanos: () -> Long) {
    fun allowsGrowth(): Boolean {
        val now = clockNanos()
        return allowed && observedAt >= 0 && now >= observedAt && now - observedAt <= 30_000_000_000L
    }
}

/** Samples outside the writer; bounded estimation never counts all retained library outcomes. */
internal class ReconciliationGrowthBudget(
    private val inspectSpace: suspend (estimatedPeakBytes: Long) -> Boolean,
    private val clockNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
) {
    suspend fun capture(layout: UnclassifiedContentLayoutResult.Layout?, additionalPeakBytes: Long = 0): ReconciliationGrowthAllowance {
        val observedAt = clockNanos()
        val peak = estimate(layout, additionalPeakBytes)
        val allowed = if (peak == null || observedAt < 0) false else try { inspectSpace(peak) }
            catch (_: IOException) { false }
            catch (_: SecurityException) { false }
            catch (_: IllegalArgumentException) { false }
        return ReconciliationGrowthAllowance(allowed, observedAt, clockNanos)
    }

    companion object {
        /** Keep the suspend space adapter outside default-argument lowering in callers. */
        internal fun forStore(store: DurableStore): ReconciliationGrowthBudget =
            ReconciliationGrowthBudget({ peak -> store.reconciliationHeadroom(peak) })

        internal const val MAX_ESTIMATED_PEAK = 512L * 1024 * 1024
        private const val FIXED_MARGIN = 1024L * 1024
        private const val ROW_MARGIN = 16L * 1024

        /** Conservative initial working estimate; actual SQLite/physical-device peak qualification remains separate. */
        internal fun estimate(layout: UnclassifiedContentLayoutResult.Layout?, additionalPeakBytes: Long = 0): Long? {
            return try {
                if (additionalPeakBytes < 0) return null
                var bytes = Math.addExact(FIXED_MARGIN, additionalPeakBytes)
                if (bytes > MAX_ESTIMATED_PEAK) return null
                fun addRow(vararg lengths: Int): Boolean {
                    var row = ROW_MARGIN
                    for (length in lengths) row = Math.addExact(row, Math.multiplyExact(length.toLong(), 12L))
                    bytes = Math.addExact(bytes, row)
                    return bytes <= MAX_ESTIMATED_PEAK
                }
                for (set in layout?.sets.orEmpty()) {
                    if (!addRow(72)) return null
                    for (member in set.members) if (!addRow(member.role.length, member.documentIdentity.length,
                            member.relativeLocator?.length ?: 0, member.evidenceHash.length)) return null
                    for (track in set.tracks) if (!addRow(track.mode.length, track.evidenceHash.length)) return null
                }
                bytes
            } catch (_: ArithmeticException) { null }
        }

        /** Same reserve as other optional app-private work; ordinary user-state writes are not gated here. */
        internal fun hasHeadroom(availableBytes: Long, totalBytes: Long, peakBytes: Long): Boolean {
            if (totalBytes <= 0 || availableBytes < 0 || availableBytes > totalBytes || peakBytes !in 1..MAX_ESTIMATED_PEAK) return false
            val reserve = maxOf(128L * 1024 * 1024, totalBytes / 50)
            return try { availableBytes >= Math.addExact(reserve, peakBytes) } catch (_: ArithmeticException) { false }
        }
    }
}
