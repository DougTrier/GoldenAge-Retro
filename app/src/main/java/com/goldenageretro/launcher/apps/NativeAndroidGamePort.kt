/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.persistence.providers.AndroidGameCandidate
import com.goldenageretro.persistence.providers.AndroidGameLocator

/**
 * Public native-game discovery only. Serial numbers address currently visible profiles; implementations must
 * revalidate them. Null candidates are deliberate exclusions; refused reads throw, never invent an empty catalog.
 * This narrow seam also allows controlled fixtures without pretending they observed actual Android packages.
 */
internal interface NativeAndroidGamePort {
    fun profiles(): List<Long>
    fun readable(userSerial: Long): Boolean
    fun candidates(userSerial: Long): List<() -> AndroidGameCandidate?>
    fun available(locator: AndroidGameLocator): Boolean
}
