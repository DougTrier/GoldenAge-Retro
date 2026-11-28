/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameLocator
import java.util.Collections
import java.util.UUID

/** Copied native observation and caller-owned proposals; construction neither writes nor authorizes launch. */
class NativeGameImportRequest(
    val instanceId: UUID,
    group: AndroidGameGroup,
    val operationId: UUID,
    val committedAtMillis: Long,
    val proposedGameId: UUID,
    proposedTargetIds: Map<AndroidGameLocator, UUID>,
) {
    init {
        require(group.targets.size <= 64 && proposedTargetIds.size <= 64) { "Native import is bounded to64 targets" }
    }

    val packageName: String = group.packageName
    val userSerial: Long = group.userSerial
    val observedTitle: String = group.observedTitle
    val targets: List<AndroidGameLocator> = Collections.unmodifiableList(ArrayList(group.targets))
    val proposedTargetIds: Map<AndroidGameLocator, UUID> = Collections.unmodifiableMap(LinkedHashMap(proposedTargetIds))
}

/** Why an installed game could not be prepared for import. */
enum class NativeGameImportRefusal { INVALID_GROUP, SOURCE_MISSING, SOURCE_KIND, CHANGED, INELIGIBLE_BINDING }

/** One read preparation; only the existing admitted provider writer can establish a durable outcome. */
sealed interface NativeGameImportPreparation {
    data class Ready(val command: GameProviderCommand, val newGame: Boolean) : NativeGameImportPreparation
    data class Refused(val reason: NativeGameImportRefusal) : NativeGameImportPreparation
}

/** Truthful import feedback, independent of installed availability or gameplay qualification. */
enum class NativeImportFeedback { PREPARED, STORED, CHANGED, REFUSED, OUTCOME_UNKNOWN }
