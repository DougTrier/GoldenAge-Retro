/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.AndroidGameLocator

/**
 * Android apps the unified Library leaves out of its cards and counts (INV-540): emulators admitted by the Android
 * sync before the emulator list existed, or listed in a later update. Their retained targets stay exactly as they
 * are (provider targets are never retired); only the publication passes over a provider-only game whose every target
 * this answers true for. The launcher supplies the answer; persistence knows no package names.
 */
fun interface UnifiedLibraryLeftOut {
    fun leftOut(locator: AndroidGameLocator): Boolean

    /** Fixed policies can be reused. A long-lived scanner may need a fresh policy for each one-shot writer. */
    fun forPublication(): UnifiedLibraryLeftOut = this

    companion object {
        val NONE = UnifiedLibraryLeftOut { false }

        /** Defer package and preference reads until a provider-only Android target is checked off the writer. */
        fun perPublication(load: () -> UnifiedLibraryLeftOut): UnifiedLibraryLeftOut = object : UnifiedLibraryLeftOut {
            override fun leftOut(locator: AndroidGameLocator) = load().leftOut(locator)

            override fun forPublication(): UnifiedLibraryLeftOut {
                val policy by lazy(load)
                return UnifiedLibraryLeftOut { policy.leftOut(it) }
            }
        }

        /**
         * The Android sync's own rule ([com.goldenageretro.persistence.providers.leavingOut]): a listed package, unless
         * the person added that app as a game in that profile. [kept] is read at each answer, so a later choice counts.
         */
        fun listed(packages: Set<String>, kept: () -> Set<Pair<String, Long>>) = UnifiedLibraryLeftOut {
            it.packageName in packages && (it.packageName to it.userSerial) !in kept()
        }
    }
}
