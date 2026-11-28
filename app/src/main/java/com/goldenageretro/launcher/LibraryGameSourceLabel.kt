/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.providers.GameProviderKind

/** Presentation only: a provider source is neither a missing retro system nor proof that its app can start. */
internal fun libraryGameSourceLabel(resources: Resources, game: LibraryGamePreview): String =
    game.platformId?.let(SearchLibrary::systemName) ?: if (game.hasCurrentLocalSource)
        resources.getString(R.string.browser_no_system) else providerSourceLabel(resources, game.providerKinds)

private fun providerSourceLabel(resources: Resources, kinds: List<GameProviderKind>): String {
    val sources = kinds.filter { it != GameProviderKind.LOCAL }.map { kind ->
        resources.getString(when (kind) {
            GameProviderKind.ANDROID -> R.string.unified_provider_android
            GameProviderKind.MOONLIGHT -> R.string.unified_provider_moonlight
            GameProviderKind.STEAM -> R.string.unified_provider_steam
            GameProviderKind.APP_SHORTCUT -> R.string.shortcuts_title
            else -> R.string.source848_other_app
        })
    }.distinct()
    return sources.joinToString(" · ").ifEmpty { resources.getString(R.string.source848_unavailable) }
}
