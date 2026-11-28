/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import com.goldenageretro.persistence.GameProviderCommands

/**
 * Generates exact literal native group and target keys, defining their exact key identity.
 * Keys use canonical strings, length prefixes to safely embed delimiters, and bounds checking.
 */
object AndroidGameKeys {
    fun group(packageName: String, userSerial: Long): String? {
        if (userSerial < 0) return null
        if (packageName.length > 256) return null
        if (!GameProviderCommands.validText(packageName, 256, 1024)) return null

        val key = "android-group-v1:$userSerial:${packageName.length}:$packageName"
        if (key.length > 1024) return null
        if (!GameProviderCommands.validText(key, 1024, 4096)) return null
        return key
    }

    fun target(locator: AndroidGameLocator): String? {
        if (locator.userSerial < 0) return null
        if (locator.packageName.length > 256) return null
        if (locator.activityName.length > 512) return null
        if (!GameProviderCommands.validText(locator.packageName, 256, 1024)) return null
        if (!GameProviderCommands.validText(locator.activityName, 512, 2048)) return null

        val key = "android-target-v1:${locator.userSerial}:${locator.packageName.length}:${locator.packageName}:${locator.activityName.length}:${locator.activityName}"
        if (key.length > 1024) return null
        if (!GameProviderCommands.validText(key, 1024, 4096)) return null
        return key
    }
}
