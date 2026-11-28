/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Context
import com.goldenageretro.persistence.providers.AndroidGameCandidate
import com.goldenageretro.persistence.providers.AndroidGameCatalog
import com.goldenageretro.persistence.providers.AndroidGameInventory
import com.goldenageretro.persistence.providers.AndroidGameLocator
import kotlinx.coroutines.CancellationException

internal class NativeAndroidGames(
    private val port: NativeAndroidGamePort,
    private val ownPackage: String
) {
    constructor(context: Context) : this(PlatformAndroidGamePort(context), context.packageName)

    fun read(): AndroidGameInventory {
        val rawProfiles = try {
            port.profiles()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return AndroidGameInventory.Unavailable
        }

        if (rawProfiles.size > 32) return AndroidGameInventory.Unavailable
        val profiles = rawProfiles.toList()
        if (profiles.any { it < 0 } || profiles.distinct().size != profiles.size) {
            return AndroidGameInventory.Unavailable
        }

        val candidates = mutableListOf<AndroidGameCandidate>()
        var unreadProfiles = 0
        var unreadActivities = 0
        var totalClosures = 0

        for (userSerial in profiles) {
            try {
                if (!port.readable(userSerial)) {
                    unreadProfiles++
                    continue
                }

                val closures = port.candidates(userSerial)
                if (closures.size > 8192 - totalClosures) {
                    unreadProfiles++
                    continue
                }
                totalClosures += closures.size

                for (closure in closures) {
                    try {
                        val candidate = closure()
                        if (candidate != null) {
                            if (candidate.locator.userSerial != userSerial) {
                                unreadActivities++
                                continue
                            }
                            if (candidate.locator.packageName == ownPackage) continue
                            candidates.add(candidate)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        unreadActivities++
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                unreadProfiles++
            }
        }

        if (profiles.isNotEmpty() && unreadProfiles == profiles.size) {
            return AndroidGameInventory.Unavailable
        }

        val catalogResult = AndroidGameCatalog.collect(candidates)
        unreadActivities += catalogResult.rejected

        return if (unreadProfiles == 0 && unreadActivities == 0) {
            AndroidGameInventory.Complete(catalogResult)
        } else {
            AndroidGameInventory.Partial(catalogResult, unreadProfiles, unreadActivities)
        }
    }

    fun available(locator: AndroidGameLocator): Boolean {
        if (locator.userSerial < 0) return false
        if (locator.packageName.isBlank() || locator.activityName.isBlank()) return false
        if (locator.packageName.length > 256 || locator.activityName.length > 512) return false
        if (locator.packageName.any { it.isISOControl() } || locator.activityName.any { it.isISOControl() }) return false

        if (locator.packageName == ownPackage) return false

        return try {
            port.available(locator)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }
}
