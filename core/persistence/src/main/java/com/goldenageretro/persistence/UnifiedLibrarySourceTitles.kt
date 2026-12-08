/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import java.util.UUID

internal object UnifiedLibrarySourceTitles {

    fun draft(game: UnifiedLibrarySourceGame, titles: LibraryBrowseTitles): UnifiedLibrarySourceDraft {
        require(game.identityLinkRevision > 0)
        require(game.providerTargets.size <= 128)

        val targetIds = HashSet<UUID>()
        val instanceItems = HashSet<Pair<UUID, String>>()
        var lowestTarget: ProviderTargetView? = null

        for (targetView in game.providerTargets) {
            val target = targetView.target
            require(target.gameId == game.gameId)
            require(targetView.configurationRevision > 0L)
            require(targetView.observationRevision > 0L)

            require(GameProviderCommands.validText(target.instance.label, ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES))
            require(GameProviderCommands.validText(targetView.observedLabel, ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES))
            require(target.itemId.length <= 1024 && GameProviderCommands.validText(target.itemId, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES))

            val bytes = GameProviderLocatorCodec.encode(target.locator)
            requireNotNull(bytes)
            require(bytes.isNotEmpty() && bytes.size <= ProviderStoreLimits.MAX_LOCATOR_BYTES)
            val decoded = GameProviderLocatorCodec.decode(bytes)
            requireNotNull(decoded)
            require(decoded == target.locator && decoded.kind == target.locator.kind)

            require(targetIds.add(target.targetId))
            require(instanceItems.add(Pair(target.instance.instanceId, target.itemId)))

            if (lowestTarget == null || target.targetId.toString() < lowestTarget.target.targetId.toString()) {
                lowestTarget = targetView
            }
        }

        require(game.local != null || game.providerTargets.isNotEmpty())
        if (game.firstSeenMillis != null) {
            require(game.firstSeenMillis >= 0L)
        }

        val origin = if (game.local != null) UnifiedLibrarySourceOrigin.LOCAL else UnifiedLibrarySourceOrigin.PROVIDER

        val label: String?
        val platform: String?
        val classification: String
        val unavailable: Boolean?

        if (origin == UnifiedLibrarySourceOrigin.LOCAL) {
            val local = checkNotNull(game.local) { "LOCAL unified title requires local entry" }
            label = local.displayTitle
            platform = local.platformId
            classification = local.classification
            unavailable = local.unavailable
        } else {
            val provider = checkNotNull(lowestTarget) { "Provider unified title requires lowest target" }
            label = provider.observedLabel
            platform = null
            classification = "provider-library"
            unavailable = null
        }

        val title = titles.source(label)
        val providerKinds = game.providerTargets.map { it.target.locator.kind.wire }.distinct().sorted()

        return UnifiedLibrarySourceDraft(
            gameId = game.gameId,
            identityLinkRevision = game.identityLinkRevision,
            origin = origin,
            local = game.local,
            firstSeenMillis = game.firstSeenMillis,
            providerKinds = providerKinds,
            platformId = platform,
            classification = classification,
            unavailable = unavailable,
            displayTitle = title.display,
            titleOrigin = title.origin,
            normalizedTitle = title.normalized,
            alphaGroup = title.alphaGroup,
            unknownOrder = title.unknownOrder,
            sortKey = title.sortKey
        )
    }
}
