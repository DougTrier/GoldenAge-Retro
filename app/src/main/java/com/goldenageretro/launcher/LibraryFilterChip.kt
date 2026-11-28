/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.SearchLibrary

/**
 * The one name of a Library view (254 R1), from its exact choice scope and nullable platform membership: All, Favorites,
 * Hidden, a platform, unclassified ("No system yet"), or a scope with a platform ("Favorites · SNES", "Hidden · No
 * system yet"). Never a sentinel string; a platform's stored key appears only when the shipped table has no name.
 */
@Composable
internal fun platformViewName(view: PlatformLibraryView?): String {
    val filter = view?.filter
    val provider = com.goldenageretro.persistence.LibraryPages.providerKind(filter?.platformId)
    val member = when {
        provider != null -> providerRowName(provider)
        else -> filter?.let { it.platformId?.let(SearchLibrary::systemName) ?: stringResource(R.string.browser_no_system) }
    }
    val chosen = when (view?.scope) {
        LibraryBrowseScope.LOCAL_HIDDEN -> stringResource(R.string.browser_hidden_row)
        LibraryBrowseScope.LOCAL_FAVORITES, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE -> stringResource(R.string.browser_favorites_row)
        LibraryBrowseScope.LIBRARY_UNRESOLVED -> if (member == null) stringResource(R.string.browser_no_system) else null
        else -> null
    }
    return when {
        chosen != null && member != null -> stringResource(R.string.platform_view_filter, chosen, member)
        else -> member ?: chosen ?: stringResource(R.string.browser_all_platforms)
    }
}

/**
 * What narrows the Library now, in words (baseline 250; 254 R1): the whole scoped [view] (null: All, which narrows
 * nothing), the letter the list starts from, and the searched words with their scope when not All. Null when nothing
 * narrows it.
 */
@Composable
internal fun filterDescription(view: PlatformLibraryView?, letter: String?, words: String, scope: LocalSearchScope): String? {
    val parts = listOfNotNull(
        view?.let { platformViewName(it) },
        letter?.let { stringResource(R.string.browser_filter_letter, it) },
        words.trim().takeIf { it.isNotEmpty() }?.let {
            if (scope == LocalSearchScope.ALL) stringResource(R.string.browser_filter_words, it)
            else stringResource(R.string.browser_filter_words_in, it, stringResource(scope.label))
        },
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * The active filter line (baseline 250): what is shown, and Show all, an ordinary action reachable by touch, controller
 * focus and TalkBack. It wraps whole onto further lines with larger text, in the page's own top chrome, so neither the
 * cards nor the action are ever cut.
 */
@Composable
internal fun ActiveFilterLine(theme: Theme, description: String, onShowAll: () -> Unit) {
    val showing = stringResource(R.string.browser_filter_showing, description)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight()), itemVerticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.semantics { contentDescription = showing }) {
            Copy(showing, theme, MetricRole.CAPTION, ColorRole.FOCUS)
        }
        Action(stringResource(R.string.browser_show_all), theme, compact = true,
            description = stringResource(R.string.browser_show_all_name), action = onShowAll)
    }
}
