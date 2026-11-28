/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Append only schema57 tables. Recovery must retain catalogs, exact choices and receipt outcomes (baseline226). */
internal object GameProviderFingerprint {
    fun appendTo(queries: MutableMap<String, FingerprintQuery>, sourceVersion: Int) {
        if (sourceVersion < GameProviderMigration.TO) return
        queries["game_provider_instance"] = listOf("instanceId", "kind", "label",
            "configurationRevision") to "instanceId"
        queries["game_provider_target"] = listOf("targetId", "gameId", "instanceId", "itemId", "observedLabel",
            "locator", "locatorDigest", "configurationRevision", "observationRevision") to "targetId"
        queries["game_provider_preference"] = listOf("gameId", "targetId", "identityLinkRevision",
            "choiceRevision") to "gameId"
        queries["game_provider_receipt"] = listOf("operationId", "kind", "gameId", "instanceId", "targetId",
            "resultRevision", "committedAtMillis") to "operationId"
    }
}
