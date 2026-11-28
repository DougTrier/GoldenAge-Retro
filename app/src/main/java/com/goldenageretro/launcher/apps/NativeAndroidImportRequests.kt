/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.persistence.NativeGameImportRequest
import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.AndroidGameKeys
import java.util.UUID

/**
 * Copied request adapter mapping public AndroidGameGroup to an immutable NativeGameImportRequest.
 * This adapter has zero storage or runtime effects; it acts as a no-effect validation boundary,
 * ensuring truthful inputs and bounding proposals before persistence preparation.
 */
internal object NativeAndroidImportRequests {
    fun fromGroup(
        instanceId: UUID,
        group: AndroidGameGroup,
        operationId: UUID,
        committedAtMillis: Long,
        proposedGameId: UUID,
        proposedTargetIds: Map<AndroidGameLocator, UUID>
    ): NativeGameImportRequest? {
        if (committedAtMillis < 0) return null
        if (group.targets.isEmpty() || group.targets.size > 64) return null
        if (proposedTargetIds.size != group.targets.size) return null

        val distinctTargets = group.targets.toSet()
        if (distinctTargets.size != group.targets.size) return null

        if (AndroidGameKeys.group(group.packageName, group.userSerial) == null) return null
        if (!validTitle(group.observedTitle)) return null

        for (target in group.targets) {
            if (target.packageName != group.packageName) return null
            if (target.userSerial != group.userSerial) return null
            if (AndroidGameKeys.target(target) == null) return null
        }

        if (proposedTargetIds.keys != distinctTargets) return null
        val distinctUuids = proposedTargetIds.values.toSet()
        if (distinctUuids.size != proposedTargetIds.size) return null

        return NativeGameImportRequest(
            instanceId = instanceId,
            group = group,
            operationId = operationId,
            committedAtMillis = committedAtMillis,
            proposedGameId = proposedGameId,
            proposedTargetIds = proposedTargetIds
        )
    }

    private fun validTitle(value: String): Boolean {
        if (value.isBlank() || value.length > 256) return false
        var index = 0
        var bytes = 0
        while (index < value.length) {
            val c = value[index]
            val point = when {
                Character.isHighSurrogate(c) && index + 1 < value.length &&
                    Character.isLowSurrogate(value[index + 1]) -> Character.toCodePoint(c, value[index + 1])
                Character.isSurrogate(c) -> return false
                else -> c.code
            }
            if (Character.isISOControl(point)) return false
            bytes += when {
                point < 0x80 -> 1
                point < 0x800 -> 2
                point < 0x10000 -> 3
                else -> 4
            }
            if (bytes > 1024) return false
            index += Character.charCount(point)
        }
        return true
    }
}
