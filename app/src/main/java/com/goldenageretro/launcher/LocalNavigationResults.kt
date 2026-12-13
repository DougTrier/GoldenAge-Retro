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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat

/**
 * The scopes a search can look through, as one row of the theme's compact buttons in the search band (baseline 248):
 * the chosen one drawn as the primary, All first. Choosing one changes only what is searched; nothing opens.
 */
@Composable
internal fun ScopeChips(theme: Theme, selected: LocalSearchScope, onSelect: (LocalSearchScope) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        LocalSearchScope.entries.forEach { scope ->
            Action(stringResource(scope.label), theme, primary = scope == selected, compact = true) { onSelect(scope) }
        }
    }
}

/**
 * What a screen shows of its local lookup (baseline 248): the current [lookup], whether a go-to was typed (it then
 * waits for the keyboard's Search or this row), whether an opening was just refused as no longer available, and the
 * callbacks. Rows open only through [onOpen]; [onSettings] and [onManual] are the explanation's two safe pages.
 */
internal class LocalSection(val lookup: LocalLookup?, val typedGoTo: Boolean, val refused: Boolean,
    val onOpen: (LocalRow) -> Unit, val onSettings: () -> Unit, val onManual: () -> Unit,
    val platforms: PlatformSection? = null) {
    /**
     * The lines and rows to show, in order; empty when there is nothing to say. A stale opening, an explicit go-to, its
     * ambiguity or a refusal keeps its place first (254 R1: existing NAV precedence); the Platforms group follows,
     * then the Pages, Settings and Help groups. Games, when shown, come after the whole section.
     */
    internal val entries: List<LocalEntry> = buildList {
        if (refused) add(LocalEntry.Stale)
        val found = lookup
        if (found is LocalLookup.Hits || found == null) platforms?.appendTo(this)
        when (found) {
            null -> Unit
            LocalLookup.Unavailable -> add(LocalEntry.Line("unavailable", R.string.nav_unavailable))
            LocalLookup.Missing -> add(LocalEntry.Line("missing", R.string.nav_missing))
            is LocalLookup.Refused -> add(LocalEntry.Line("refused", when (found.reason) {
                LocalRefusal.TOO_LONG -> R.string.nav_too_long
                LocalRefusal.TOO_MANY_WORDS -> R.string.nav_too_many_words
                LocalRefusal.INVALID -> R.string.nav_invalid
            }))
            is LocalLookup.Ambiguous -> {
                add(LocalEntry.Line("ambiguous", R.string.nav_ambiguous))
                found.rows.forEach { add(LocalEntry.Row(it)) }
            }
            is LocalLookup.GoTo -> {
                if (typedGoTo) add(LocalEntry.Line("goto", R.string.nav_go_to_typed, found.row.label))
                add(LocalEntry.Row(found.row))
            }
            is LocalLookup.Hits -> {
                group(R.string.nav_group_pages, found.pages)
                group(R.string.nav_group_settings, found.settings)
                group(R.string.nav_group_help, found.help)
                if (found.helpUnavailable) add(LocalEntry.Line("help-unavailable", R.string.nav_help_unavailable))
            }
        }
        // After the explicit NAV lines and rows above, never before them.
        if (found != null && found !is LocalLookup.Hits) platforms?.appendTo(this)
    }

    private fun MutableList<LocalEntry>.group(label: Int, rows: List<LocalRow>) {
        if (rows.isEmpty()) return
        add(LocalEntry.Header(label, rows.size))
        rows.forEach { add(LocalEntry.Row(it)) }
    }
}

/** One line or row of a local section; [key] is unique in its list and never a game's id. */
internal sealed interface LocalEntry {
    val key: String

    data class Line(val id: String, val text: Int, val arg: String? = null) : LocalEntry {
        override val key: String get() = "nav:line:$id"
    }

    data class Header(val label: Int, val count: Int) : LocalEntry {
        override val key: String get() = "nav:group:$label"
    }

    data class Row(val row: LocalRow) : LocalEntry {
        override val key: String get() = "nav:row:" + row.place.key
    }

    data object Stale : LocalEntry {
        override val key: String get() = "nav:stale"
    }

    data class PlatformHeader(val count: Int) : LocalEntry {
        override val key: String get() = "platform:header"
    }
    data class PlatformRow(val row: PlatformMatch, val answer: PlatformAnswer.Ready) : LocalEntry {
        override val key: String get() = "platform:row:" + (row.group.platformId?.let { "id:$it" } ?: "unknown")
    }
    data class PlatformWindow(val shown: Int, val total: Int, val canExpand: Boolean) : LocalEntry {
        override val key: String get() = "platform:window"
    }
    data object PlatformRetry : LocalEntry {
        override val key: String get() = "platform:retry"
    }
}

/** The section's entries as full-width items of a lazy grid, before its game cards. */
internal fun LazyGridScope.localItems(theme: Theme, section: LocalSection) {
    section.entries.forEach { entry ->
        item(key = entry.key, span = { GridItemSpan(maxLineSpan) }) { LocalEntryView(theme, entry, section) }
    }
}

/** The section's entries as items of a lazy list, after its numbered game rows. */
internal fun LazyListScope.localItems(theme: Theme, section: LocalSection) {
    section.entries.forEach { entry -> item(key = entry.key) { LocalEntryView(theme, entry, section) } }
}

@Composable
private fun LocalEntryView(theme: Theme, entry: LocalEntry, section: LocalSection) {
    when (entry) {
        is LocalEntry.PlatformHeader -> Copy(stringResource(R.string.platform_search_group,
            NumberFormat.getIntegerInstance().format(entry.count)), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
        is LocalEntry.PlatformRow -> InsetRow(theme, onClick = {
            section.platforms?.onOpen?.invoke(entry.answer, entry.row)
        }) {
            Column(Modifier.weight(1f)) {
                Copy(entry.row.label, theme, maxLines = 2)
                Copy(pluralStringResource(R.plurals.platform_search_count,
                    entry.row.group.games.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    NumberFormat.getIntegerInstance().format(entry.row.group.games)), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            Copy(stringResource(R.string.nav_scope_platforms), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        is LocalEntry.PlatformWindow -> Column(verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Copy(stringResource(R.string.platform_search_capped, NumberFormat.getIntegerInstance().format(entry.shown),
                NumberFormat.getIntegerInstance().format(entry.total)), theme, MetricRole.CAPTION, ColorRole.MUTED)
            if (entry.canExpand) Action(stringResource(R.string.platform_search_more), theme, compact = true) {
                section.platforms?.lookup?.more?.invoke()
            }
        }
        LocalEntry.PlatformRetry -> Action(stringResource(R.string.browser_retry), theme, compact = true) {
            section.platforms?.retry()
        }
        is LocalEntry.Line -> Copy(entry.arg?.let { stringResource(entry.text, it) } ?: stringResource(entry.text), theme,
            MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
        is LocalEntry.Header -> Copy(stringResource(R.string.nav_group, stringResource(entry.label),
            NumberFormat.getIntegerInstance().format(entry.count)), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
        is LocalEntry.Row -> InsetRow(theme, onClick = { section.onOpen(entry.row) }) {
            // Unnumbered: a number is only ever a game's place in the game list (VoiceChoice, INV-163).
            Box(Modifier.weight(1f)) { Copy(entry.row.label, theme, maxLines = 2) }
            Copy(stringResource(kindLabel(entry.row.place)), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        }
        LocalEntry.Stale -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Copy(stringResource(R.string.nav_stale), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(R.string.settings), theme, compact = true, action = section.onSettings)
                Action(stringResource(R.string.manual), theme, compact = true, action = section.onManual)
            }
        }
    }
}

/** The group a place belongs to, said beside its row so mixed rows (an ambiguous go-to) stay distinct. */
private fun kindLabel(place: LocalPlace): Int = when (place) {
    is LocalPlace.Page -> R.string.nav_group_pages
    is LocalPlace.Setting -> R.string.nav_group_settings
    is LocalPlace.Help -> R.string.nav_group_help
}
