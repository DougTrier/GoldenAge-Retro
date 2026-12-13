/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.storage.keptCopiesOffered
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.combinedClickable
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import android.content.Context
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectTapGestures
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import com.goldenageretro.theme.TypeRole
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchStrip
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySearchRead
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollectionScopeProof
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import java.text.NumberFormat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.goldenageretro.launcher.art.CoverRefusal
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.UnifiedLibraryGroups
import com.goldenageretro.persistence.UnifiedLibraryGroupsRefusal
import com.goldenageretro.persistence.UnifiedLibraryGroupsView
import com.goldenageretro.persistence.UnifiedLibraryScope
import com.goldenageretro.theme.ElementProperty

/**
 * A game's options, from a long press or Select (Doug, 2026-09-27: "long press on the game card and get an options
 * list";
 * Hide chosen). Hidden games stay under Hidden at the end of Platforms, where the same press shows them again.
 * Its rows are owned controls on the exact [opening] (260 C4): a press that began on an earlier, dismissed or replaced
 * opening never acts on this one, and each acts only while this dialog's own window is in front; the caller then
 * checks that [opening] is still the open one before anything is changed.
 */
@Composable
internal fun GameOptions(theme: Theme, opening: Any, game: LibraryGamePreview, hidden: Boolean, onDismiss: () -> Unit,
    onPlayWith: ((Any) -> Unit)? = null, onSelect: ((Any) -> Unit)? = null, onHide: (Any) -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        // Its controller presses follow MainActivity's shared press policy (260 C2): A or Select acts on release, once,
        // and a cancelled or withheld release never acts.
        LibraryDialogInput()
        val host = androidx.compose.ui.platform.LocalView.current
        // Within the measured viewport (260 C3): wider on a narrow screen, and scrolling when large text makes it
        // taller
        // than the screen, so Play with and Hide stay reachable; labels wrap rather than being cut.
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(if (maxWidth < NARROW) OPTIONS_NARROW_WIDTH else OPTIONS_WIDTH)
                .heightIn(max = maxHeight)
                .themedSurface(theme)
                .verticalScroll(rememberScrollState())
                .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                val release = GameTitles.release(game.title ?: "")
                val releaseName = releaseSelectionName(release)
                Column(Modifier.semantics { contentDescription = releaseName }) {
                    Copy(release.title, theme, color = ColorRole.ACCENT, weight = 600, maxLines = 2)
                    release.qualifiers?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED) }
                }
                // Play with (baseline 260): choose this game's route; shown only for a game with a system, and opened
                // only
                // while this dialog's own window is in front (260 C3/C4).
                if (onPlayWith != null) OwnedRow(theme, opening,
                    onPress = { if (host.hasWindowFocus()) onPlayWith(it) }) {
                    Copy(stringResource(R.string.card_play_with), theme, maxLines = 2)
                }
                if (onSelect != null) OwnedRow(theme, opening, onPress = { if (host.hasWindowFocus()) onSelect(it) }) {
                    Copy(stringResource(R.string.batch_select), theme, maxLines = 2)
                }
                OwnedRow(theme, opening, onPress = { if (host.hasWindowFocus()) onHide(it) }, primary = true) {
                    Copy(stringResource(if (hidden) R.string.browser_show_again else R.string.browser_hide), theme,
                        maxLines = 2)
                }
                val hideLine = if (hidden) R.string.browser_show_again_line else R.string.browser_hide_line
                Copy(stringResource(hideLine), theme, MetricRole.CAPTION, ColorRole.MUTED)
                if (com.goldenageretro.persistence.providers.GameProviderKind.ANDROID in game.providerKinds) {
                    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
                    val androidLocator by androidx.compose.runtime.produceState<
                        com.goldenageretro.persistence.providers.AndroidGameLocator?
                        >(null, game.gameId) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.goldenageretro.launcher.apps.resolveAndroidGameLocator(appContext, game)
                        }
                    }
                    androidLocator?.let { locator ->
                        OwnedRow(theme, opening, onPress = {
                            if (host.hasWindowFocus()) {
                                com.goldenageretro.launcher.apps.NativePortsCatalog.uninstallNativePort(
                                    appContext,
                                    locator.packageName,
                                )
                                onDismiss()
                            }
                        }) {
                            Copy(stringResource(R.string.action_uninstall_app), theme, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

/**
 * How many games the sidebar counts for a legacy [platform] key: the shown games, never those of a removed or unticked
 * folder. Kept for its existing callers; the Library page itself counts exact views (254 R1), since a stored key can be
 * spelled like one of these sentinels.
 */
internal fun shelfCount(platform: String?, platforms: Pair<Long, List<ShelfPlatform>>?, favorites: Long?,
    hidden: Long?): Long? =
    when (platform) {
        ALL, null -> platforms?.first
        FAVORITES -> favorites
        HIDDEN -> hidden
        NO_SYSTEM -> platforms?.second?.firstOrNull { it.platformId == null }?.games
        else -> platforms?.second?.firstOrNull { it.platformId == platform }?.games
    }

/** The narrow layout's platform button: the current platform, its count, and a pull-down to change it. */
@Composable
internal fun PlatformButton(theme: Theme, shown: Pair<String, String?>, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    // The name and the count share one band when both fit whole, else the count goes below the name (baseline 176); the
    // whole button stays the one pull-down.
    FitOrStack(Modifier.fillMaxWidth().heightIn(min = maxOf(48.dp, NARROW_ROW)).background(theme.glass(), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS).copy(alpha = if (focused) 1f else 0.6f),
            shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(role = Role.DropdownList, onClick = onClick)
        .padding(horizontal = 12.dp), gap = 8.dp, firstWants = null, secondSetsHeight = true,
        first = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.clearAndSetSemantics {}) {
                    Copy("▾", theme, color = ColorRole.FOCUS, weight = 600, scale = SEARCH_TEXT)
                }
                Copy(shown.first, theme, color = ColorRole.FOCUS, weight = 600, scale = SEARCH_TEXT)
            }
        },
        second = {
            shown.second?.let {
                Copy(stringResource(R.string.browser_change_platform, it), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        })
}

/**
 * Fit or stack (baseline 176): [first] and [second] share one band when [first]'s wanted width ([firstWants], or
 * its own single-line width) and [second]'s own single-line width fit side by side with [gap]. [first] then takes
 * the rest of the width, as a weighted row gave it, and both are centred in a band at least the incoming minimum
 * height; only [first] sets that height unless [secondSetsHeight]. Otherwise [first] takes the whole width and
 * [second] goes below it, each at its own height. The measured widths decide, never a text-size threshold; nothing
 * is shrunk, cut or hidden.
 */
@Composable
internal fun FitOrStack(modifier: Modifier, gap: Dp, firstWants: Dp?, secondSetsHeight: Boolean,
    first: @Composable () -> Unit, second: @Composable () -> Unit) {
    Layout(contents = listOf(first, second), modifier) { (firsts, seconds), constraints ->
        val one = firsts.single()
        val other = seconds.firstOrNull()
        val oneWants = firstWants?.roundToPx() ?: one.maxIntrinsicWidth(Constraints.Infinity)
        val otherWants = other?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
        val beside = if (other == null) oneWants else oneWants + gap.roundToPx() + otherWants
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else beside
        val rest = width - (beside - oneWants)
        if (beside <= width) fit(one, other, otherWants, rest, width, secondSetsHeight, constraints)
        else stack(one, other, width, constraints)
    }
}

/** [FitOrStack]'s one band: [one] takes [rest], [other] its wanted width at the end, both centred in the band. */
internal fun MeasureScope.fit(one: Measurable, other: Measurable?, otherWants: Int, rest: Int, width: Int,
    secondSetsHeight: Boolean, constraints: Constraints): MeasureResult {
    val tall = constraints.maxHeight
    val b = if (secondSetsHeight) other?.measure(Constraints(maxWidth = otherWants, maxHeight = tall)) else null
    val a = one.measure(Constraints(minWidth = rest, maxWidth = rest, maxHeight = tall))
    val band = constraints.constrainHeight(maxOf(a.height, b?.height ?: 0))
    val c = b ?: other?.measure(Constraints(maxWidth = otherWants, maxHeight = band))
    return layout(width, band) {
        a.placeRelative(0, (band - a.height) / 2)
        c?.placeRelative(width - c.width, (band - c.height) / 2)
    }
}

/** [FitOrStack]'s stack: [one] across the whole [width], [other] below it, each at its own height. */
internal fun MeasureScope.stack(one: Measurable, other: Measurable?, width: Int,
    constraints: Constraints): MeasureResult {
    val inset = STACK_GAP.roundToPx()
    val a = one.measure(Constraints(minWidth = width, maxWidth = width))
    val b = other?.measure(Constraints(maxWidth = width))
    val below = inset + a.height + inset
    val height = constraints.constrainHeight(below + (b?.height?.plus(inset) ?: 0))
    return layout(width, height) {
        a.placeRelative(0, inset)
        b?.placeRelative(0, below)
    }
}

/**
 * The page's chrome around its cards (baseline 176 C2; measurement-rule.md): [top] above, [body] (the cards), and
 * [footer] below, [gap] apart. While the top and footer fit at their natural heights beside a [reserve]-high body they
 * keep them, and the body takes the rest. On a shorter page the space left after the reserve is split fairly between
 * them, a region needing less than half giving the rest to the other, and each becomes its own clipped scrolling
 * viewport (the existing `verticalScroll`); the body, never inside either, keeps exactly the reserve. Each slot is
 * composed once, whatever its height, so the controls inside keep their state across every change of size.
 */
@Composable
internal fun ChromeViewports(modifier: Modifier, gap: Dp, reserve: Dp, top: (@Composable () -> Unit)?,
    body: @Composable () -> Unit, footer: (@Composable () -> Unit)?) {
    val topScroll = rememberScrollState()
    val footerScroll = rememberScrollState()
    Layout(contents = listOf(
        { if (top != null) Box(Modifier.verticalScroll(topScroll)) { top() } },
        body,
        { if (footer != null) Box(Modifier.verticalScroll(footerScroll)) { footer() } },
    ), modifier) { (tops, bodies, footers), constraints ->
        placeChrome(tops.firstOrNull(), bodies.single(), footers.firstOrNull(), gap.roundToPx(), reserve.roundToPx(),
            constraints, topScroll, footerScroll)
    }
}

/** The scrollers have zero minimum height, so each reports its actual height up to the assigned cap. */
internal fun MeasureScope.placeChrome(first: Measurable?, body: Measurable, last: Measurable?, space: Int, reserve: Int,
    constraints: Constraints, topScroll: ScrollState, footerScroll: ScrollState): MeasureResult {
    val width = constraints.maxWidth
    val gaps = (if (first != null) space else 0) + (if (last != null) space else 0)
    val height: Int
    val budget: Int
    val topHeight: Int
    if (constraints.hasBoundedHeight) {
        height = constraints.maxHeight
        budget = (height - reserve - gaps).coerceAtLeast(0)
        // A single slot gets the whole budget. With both slots, only the footer needs an estimate.
        // Measuring the search field and platform picker at this cap already gives their exact share.
        topHeight = if (first == null || last == null || budget == 0) budget else {
            val intrinsic = last.maxIntrinsicHeight(width)
            // Wrapped actions can occupy more than their single-line intrinsic estimate. Check for
            // growth even when the previous footer was already scrolling (INV-568).
            val overflow = footerScroll.maxValue
            val measured = if (overflow == Int.MAX_VALUE) 0 else footerScroll.viewportSize + overflow
            chromeTopCap(budget, maxOf(intrinsic, measured))
        }
    } else {
        topHeight = chromeNatural(first, topScroll, width)
        budget = topHeight + chromeNatural(last, footerScroll, width)
        height = budget + reserve + gaps
    }
    val a = first?.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = topHeight))
    val footerHeight = if (constraints.hasBoundedHeight) budget - (a?.height ?: 0) else budget - topHeight
    val c = last?.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = footerHeight))
    val rest = height - (a?.height ?: 0) - (c?.height ?: 0) - gaps
    val b = body.measure(Constraints.fixed(width, rest.coerceAtLeast(0)))
    return layout(width, height) {
        val below = a?.let { it.placeRelative(0, 0); it.height + space } ?: 0
        b.placeRelative(0, below)
        c?.placeRelative(0, below + b.height + space)
    }
}

/** The top keeps at least its half of the chrome budget, with an odd pixel going to the footer. */
internal fun chromeTopCap(budget: Int, footer: Int): Int = maxOf(budget / 2, budget - footer)

/**
 * The actual full child height once its scroller has measured; intrinsics bootstrap the first measure. A scroller
 * that says nothing overflows while its content's intrinsic height already exceeds its last viewport is stale: the
 * content grew since (its overflow is written during this very measure, too late for it), so the intrinsic height
 * stands (INV-568, October 15, 2026: on API 30 at twice-size text the empty Library's footer stayed 97 px with 168 px
 * hidden, and Add game folders cut, while the cards held the space).
 */
internal fun chromeNatural(content: Measurable?, scroll: ScrollState, width: Int): Int {
    if (content == null) return 0
    val viewport = scroll.viewportSize
    val overflow = scroll.maxValue
    if (viewport <= 0 || overflow == Int.MAX_VALUE) return content.maxIntrinsicHeight(width)
    if (overflow == 0) {
        val intrinsic = content.maxIntrinsicHeight(width)
        if (intrinsic > viewport) return intrinsic
    }
    return viewport + overflow
}

/**
 * The top's and footer's heights from their natural [top] and [footer] heights and the [budget] the cards leave: both
 * whole when they fit; otherwise a fair split, a region needing no more than half keeping its height and giving the
 * rest to the other.
 */
internal fun chromeHeights(top: Int, footer: Int, budget: Int): Pair<Int, Int> {
    val half = budget / 2
    return when {
        top + footer <= budget -> top to footer
        top <= half -> top to budget - top
        footer <= half -> budget - footer to footer
        else -> half to budget - half
    }
}

/** Why Play cannot start a game before asking the launcher (INV-197): a game with no system has no emulator to choose
    . */
/** The one action the Library page offers at the head of its footer (baseline 179),
    or Retry when part of it is unread (245). */
internal enum class Offer { ADD_FOLDERS, OPEN_HIDDEN, RETRY }

/**
 * The next JUMP group from [current] stepping by [by] (baseline 255 C2): over all groups when [enabled] is null
 * (unknown, so nothing is skipped), else only over the known non-empty groups, wrapping. Null when [enabled] is known
 * and holds no group, so a step with nothing to land on does not move.
 */
/** What a refused overlay picture says (IMP-32.09). */
internal fun overlayRefusal(refusal: CoverRefusal): Int = when (refusal) {
    CoverRefusal.NoSeeThrough -> R.string.overlays1077_no_see_through
    CoverRefusal.TooLarge -> R.string.edit1073_cover_too_large
    CoverRefusal.TooManyPixels -> R.string.edit1073_cover_too_many_pixels
    CoverRefusal.Unreadable -> R.string.edit1073_cover_unreadable
    CoverRefusal.NotAPicture -> R.string.edit1073_cover_not_picture
    CoverRefusal.NoRoom -> R.string.edit1073_cover_no_room
    CoverRefusal.NotSaved -> R.string.overlays1077_not_saved
}

internal fun stepJump(current: String?, by: Int, enabled: Set<String>?): String? {
    val keys = if (enabled == null) JUMP else JUMP.filter { it in enabled }
    if (keys.isEmpty()) return null
    val at = keys.indexOf(current)
    return keys[((if (at < 0 && by < 0) 0 else at) + by).mod(keys.size)]
}

/**
 * The Library's sort switch (baseline 255): while a game query's matches are shown in Title A–Z order, it names the
 * order and offers Restore ranking, an ordinary action reachable by touch, controller focus and TalkBack. A still
 * preparing or unavailable order says so and keeps the best-match ranking, never an empty list; it wraps whole with
 * larger text in the page's top chrome, like the active filter line beside it.
 */
@Composable
internal fun RankingLine(theme: Theme, ordered: MatchOrder?, onRestore: () -> Unit) {
    val label = stringResource(when (ordered) {
        is MatchOrder.Ready -> R.string.browser_sorted_az
        is MatchOrder.Unavailable -> R.string.browser_sort_unavailable
        else -> R.string.browser_sorting
    })
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalArrangement = Arrangement.spacedBy(theme.tight()), itemVerticalAlignment = Alignment.CenterVertically) {
        Copy(label, theme, MetricRole.CAPTION,
            if (ordered is MatchOrder.Unavailable) ColorRole.ACCENT else ColorRole.FOCUS)
        Action(stringResource(R.string.browser_restore_ranking), theme, compact = true,
            description = stringResource(R.string.browser_restore_ranking_name), action = onRestore)
    }
}

/**
 * One occurrence of the browse view (baseline 245 C1): remembered on its exact [choice], [letter], [reload] and
 * [exclusions], so a replaced view, even one that comes back unchanged, is a different object. Compared by identity.
 */
/** The bulk Favorite jobs panel, opened once: [token] is this opening, [job] the running job it shows first. */
internal data class FavoriteJobsOpening(val token: Any, val job: java.util.UUID?)

/** The capture history panel for [owner]'s selection: [token] is this opening, made under [authority]. */
internal data class CaptureHistoryOpening(val token: Any, val owner: LibrarySelectionOwner,
    val authority: PlayWithAuthority)

/** Scraping offered for [games] under [label]; [counted] adds the number of games to the label. */
internal data class BatchScrapeOffer(val label: String, val games: List<LibraryGamePreview>, val counted: Boolean)

/** Scraping offered for a sealed capture of [owner]'s selection, made under [authority]. */
internal data class CapturedScrapeOffer(val owner: LibrarySelectionOwner, val sealed: LibraryCapturedSnapshot,
    val authority: PlayWithAuthority, val freeArt: Boolean)

internal class BrowseView(val letter: String?, val reload: Int, val exclusions: Set<String>?,
    val choice: PlatformLibraryView)

/** One occurrence of the letters row's read, compared by identity (245 C1). */
internal class LettersView(val poolKey: LibrarySearchKey, val exclusions: Set<String>?, val shown: Boolean)

/** One occurrence of a platform menu's games read, for platform [id]; compared by identity (245 C1). */
/** The platform menu's id for every game shown; no platform id can hold a NUL character. */
internal const val ALL_MENU = "\u0000all"

internal class MenuView(val id: String, val reload: Int, val exclusions: Set<String>?,
    val choice: PlatformLibraryView, val proof: LibraryCollectionScopeProof?)


/** All visible games, the one view null stands for (254 R1). */
internal val ALL_VIEW = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, null)
internal val FAVORITES_VIEW = PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, null)
internal val HIDDEN_VIEW = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, null)

/**
 * The Library view a navigation Back hands back (254 R1): exactly its view when it carries one
 * ([LocalReturn.libraryViewPresent] marks the view field authoritative, null meaning All), else All.
 */
internal fun restoredView(restore: LocalReturn?): PlatformLibraryView? =
    restore?.takeIf { it.libraryViewPresent }?.libraryView?.takeUnless { it == ALL_VIEW }

/**
 * Every visible game of exactly stored platform [platformId] (a platform menu's games), all pages of one published
 * generation, read on the IO dispatcher: never a removed or unticked folder's ([excluded], INV-181/267), never a hidden
 * one, and never a sentinel mapping, so a key spelled "hidden" or "none" is that platform only (254 R1).
 */
internal suspend fun readView(context: Context, menu: MenuView, excluded: Set<String>): List<LibraryGamePreview> =
    withContext(Dispatchers.IO) {
        val games = if (menu.choice.collection == null) {
            LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, menu.id.takeIf { it != ALL_MENU })
        } else {
            val selected = LibrarySearchInput.previews(context, LibraryBrowseScope.LIBRARY_VISIBLE,
                LibraryPlatformFilter(menu.id).takeIf { menu.id != ALL_MENU },
                    menu.choice.collection) as? LibrarySearchRead.Ready
                ?: error("Selected platform menu unavailable")
            check(menu.proof != null && selected.platforms.collection == menu.proof)
            selected.games
        }
        games.filter { it.gameId.toString() !in excluded && it.hidden != true && (menu.id == ALL_MENU || it
            .platformId == menu.id) }
    }

