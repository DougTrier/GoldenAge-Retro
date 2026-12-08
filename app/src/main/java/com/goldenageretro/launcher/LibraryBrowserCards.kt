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

internal object PlayBlock {
    fun reason(platformId: String?): Int? = if (platformId.isNullOrBlank()) R.string.launch_needs_system else null
}

/** The line a talk outcome shows over the cards, or null while idle, listening or when words were heard. */
internal fun talkLine(talk: TalkState): Int? = when (talk) {
    // While Android asks for the microphone, the one answer that is not asked again (Doug on the Odin 2026-09-28).
    TalkState.NeedsPermission -> R.string.voice_choose_while_using
    TalkState.Unavailable(Unavailability.NoRecognizer) -> R.string.voice_no_recognizer
    is TalkState.Failed -> if (talk.reason == TalkFailure.NoResult) R.string.voice_no_result else R.string.voice_error
    else -> null
}

@Composable
internal fun SearchBox(theme: Theme, words: String, talk: TalkState, voice: TalkHold, onFocus: () -> Unit,
    onLetters: () -> Unit,
    onSubmit: () -> Unit, primary: Boolean, onWords: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // The search-field element where the person set it (baseline 1052); otherwise the box's own glass look, unchanged.
    val element = ThemeElement.SEARCH_FIELD
    val style = theme.element(element)
    val minimumBand = style.height?.dp ?: SEARCH_HEIGHT
    fun set(p: ElementProperty) = theme.elementValue(element, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round) else RoundedCornerShape(12.dp)
    val boxFill = if (set(ElementProperty.FILL)) style.fill?.let { androidx.compose.ui.graphics.Color(theme
        .surfaceFill(it)) }
        ?: theme.glass() else theme.glass()
    val restEdge = if (set(ElementProperty.BORDER)) androidx.compose.ui.graphics.Color(style.border ?: theme
        .color(ColorRole.ACCENT))
        else theme.glass()
    val listening = talk is TalkState.Listening || talk is TalkState.Finishing
    // While words are typed no hint shows; the field keeps the empty hint's width, measured as its Copy sets it, so a
    // first typed letter never pulls the actions up beside a field the hint did not fit (baseline 176).
    val body = theme.typography(TypeRole.BODY)
    val searchMeasurer = rememberTextMeasurer()
    val hint = searchMeasurer.measure(theme.label(ThemeLabel.SEARCH) ?: stringResource(R.string.browser_search),
        TextStyle(
        fontSize = (theme.metric(MetricRole.BODY) * SEARCH_TEXT).sp, fontFamily = fontFamily(body),
        fontWeight = FontWeight(body.weight))).size.width
    // The field and its actions share one band when they fit whole, else the actions go below the field.
    FitOrStack(Modifier.fillMaxWidth().heightIn(min = minimumBand).background(boxFill, shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else restEdge, shape)
        .padding(horizontal = 14.dp), gap = 10.dp,
        firstWants = if (listening || words.isEmpty()) null else with(LocalDensity.current) { hint.toDp() },
        secondSetsHeight = searchActionTextNeedsHeight(theme, minimumBand, searchMeasurer),
        first = { SearchField(theme, words, listening, onFocus, onSubmit, primary, onWords) { focused = it } },
        second = { SearchActions(theme, words, voice, onFocus, onLetters, onWords) })
}

/** The search box's field: its hint while empty or listening, over the typed words in one line. */
@Composable
internal fun SearchField(theme: Theme, words: String, listening: Boolean, onFocus: () -> Unit, onSubmit: () -> Unit,
    primary: Boolean, onWords: (String) -> Unit, onFocused: (Boolean) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    // The keyboard opens only when asked: A or a touch on the search, never focus alone (INV-307).
    val entry = rememberKeyboardOnRequest()
    // [primary]: after a navigation Back the field is where a controller starts, so its words are in reach again;
    // focusing it never opens the keyboard (baseline 248 C1).
    Box(Modifier.then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
        .onFocusChanged { if (it.isFocused) { onFocused(true); onFocus() } else if (!entry.typing) onFocused(false) }
        .keyboardHost(entry), contentAlignment = Alignment.CenterStart) {
        // The theme's BODY role, as the hint above it is drawn (baseline 179; INV-80): family, weight and the one style
        // the role mapping resolves, at the search's own scale.
        val body = theme.typography(TypeRole.BODY)
        val style = TextStyle(color = theme.ink(ColorRole.TEXT),
            fontSize = (theme.metric(MetricRole.BODY) * SEARCH_TEXT).sp, fontFamily = fontFamily(body),
            fontWeight = FontWeight(body.weight), fontStyle = FontStyle.Normal)
        if (listening) Copy(stringResource(R.string.browser_listening), theme, color = ColorRole.FOCUS,
            scale = SEARCH_TEXT)
        else if (words.isEmpty()) Copy(theme.label(ThemeLabel.SEARCH) ?: stringResource(R.string.browser_search), theme,
            color = ColorRole.MUTED, scale = SEARCH_TEXT)
        val searchLabel = stringResource(R.string.a11y510_search_field)
        BasicTextField(words, onWords, Modifier.fillMaxWidth().keyboardField(entry)
            .onFocusChanged { onFocused(it.isFocused); if (it.isFocused) onFocus() }
            .semantics { contentDescription = searchLabel }, singleLine = true, textStyle = style,
            cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
            // The keyboard's search key closes it, so the matches it was covering show (found on the Odin 2026-09-27);
            // for a typed exact "go to" it is also the explicit submit that opens the place (baseline 248).
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSubmit() }))
    }
}

/**
 * The search box's actions, Clear (while words are typed), A–Z and Hold Y, wrapping among themselves if need be. A
 * [WrapRow], not FlowRow: [FitOrStack] measures them at their own intrinsic width, which FlowRow understated by a gap's
 * fraction of a pixel and then dropped Hold Y (INV-517, INV-518).
 */
@Composable
internal fun SearchActions(theme: Theme, words: String, voice: TalkHold, onFocus: () -> Unit, onLetters: () -> Unit,
    onWords: (String) -> Unit) {
    WrapRow(gap = 10.dp, lineGap = STACK_GAP) {
        if (words.isNotEmpty()) Box(Modifier.clickable(role = Role.Button) { onWords("") }.padding(horizontal = 6.dp,
            vertical = 4.dp)) {
            Copy(stringResource(R.string.browser_clear), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600)
        }
        // A–Z turns this row into the letters (approved 2026-09-28).
        Action(stringResource(R.string.browser_letters), theme, compact = true,
            description = stringResource(R.string.browser_letters_name), action = onLetters)
        // Hold Y to talk, or touch and hold here (INV-51: no controller needed).
        val talkName = stringResource(R.string.voice_hold)
        Row(Modifier.pointerInput(voice) {
            detectTapGestures(onPress = { onFocus(); voice.down(); tryAwaitRelease(); voice.controller.release() })
        }.semantics { role = Role.Button; contentDescription = talkName }.padding(vertical = SEARCH_TALK_INSET),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Copy(stringResource(R.string.browser_hold_y), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
    }
}

/**
 * The search row as letters (approved 2026-09-28): the magnifier switches back to search; # and A to Z start the list
 * at
 * their first game; a letter with no game is dimmed. On a phone the letters scroll sideways in the same row. Focus
 * lands on
 * the chosen letter, or the first, so a controller can pick at once.
 */
@Composable
internal fun LetterRow(theme: Theme, letter: String?, withGames: Set<String>?, narrow: Boolean,
    enabled: Set<String>? = null, words: String? = null, onSearch: () -> Unit, onLetter: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    // Focus lands on the chosen key, else the first key that can be picked (255 C2), so a controller is never parked on
    // a disabled group; with no [enabled] set every key is pickable, as the legacy browse letters are.
    val start = letter?.takeIf { enabled == null || it in enabled }
        ?: JUMP.firstOrNull { enabled == null || it in enabled } ?: JUMP.first()
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().height(SEARCH_HEIGHT), horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SearchGlass(theme, onSearch)
        words?.takeIf { it.isNotBlank() }?.let {
            Box(Modifier.widthIn(max = WORDS_IN_LETTERS)) {
                Copy("“$it”", theme, MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1)
            }
        }
        @Composable fun Key(key: String, modifier: Modifier) =
            JumpKey(theme, key, letter == key,
                modifier.then(if (key == start) Modifier.focusRequester(focus) else Modifier),
                dim = withGames != null && key !in withGames,
                    enabled = enabled == null || key in enabled) { onLetter(key) }
        if (narrow) LazyRow(Modifier.weight(1f).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically) { items(JUMP) { key -> Key(key,
                Modifier.width(NARROW_JUMP)) } }
        else JUMP.forEach { key -> Key(key, Modifier.weight(1f)) }
    }
}

/** The magnifier that turns the letters back into the search: a plain outline in the theme's accent, no picture. */
@Composable
internal fun SearchGlass(theme: Theme, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    val name = stringResource(R.string.browser_back_to_search)
    Box(Modifier.width(SEARCH_HEIGHT * 1.2f).fillMaxHeight().background(theme.glass(), RoundedCornerShape(10.dp))
        .border(theme.metric(MetricRole.OUTLINE).dp, ink, RoundedCornerShape(10.dp))
        .onFocusChanged { focused = it.isFocused }
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
            val stroke = 2.2.dp.toPx()
            val radius = size.minDimension * 0.32f
            val centre = androidx.compose.ui.geometry.Offset(size.width * 0.42f, size.height * 0.42f)
            drawCircle(ink, radius, centre, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            val from = centre + androidx.compose.ui.geometry.Offset(radius * 0.72f, radius * 0.72f)
            drawLine(ink, from, androidx.compose.ui.geometry.Offset(size.width * 0.92f, size.height * 0.92f), stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

/**
 * One JUMP letter: the list starts from its first game; the chosen one is marked in the focus colour and reports
 * itself selected to accessibility services, as the header's tabs do, so the mark is never colour alone (544; INV-51).
 */
@Composable
internal fun JumpKey(theme: Theme, key: String, on: Boolean, modifier: Modifier, dim: Boolean = false,
    enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.fillMaxHeight().background(theme.glass(), shape)
        .border(if (on || focused) theme.metric(MetricRole.OUTLINE).dp else 0.dp,
            theme.ink(ColorRole.FOCUS).copy(alpha = if (on || focused) 1f else 0f), shape)
        .onFocusChanged { focused = it.isFocused }
        // The chosen letter only, never the focused one: focus draws the same outline but is not the choice. A Button
        // role keeps the chosen key's click, which lets the letter go (a selected Tab is reported not clickable).
        .semantics { selected = on }
        // A known-empty group within a game query is disabled, so it can be neither clicked nor focused (255 C2); the
        // default keeps every legacy JUMP key pickable.
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Copy(key, theme, MetricRole.CAPTION,
            when { on || focused -> ColorRole.FOCUS; dim || !enabled -> ColorRole.MUTED; else -> ColorRole.TEXT },
            maxLines = 1, scale = JUMP_TEXT)
    }
}

/** Measure the existing content once before its outer height clamp; retire its report with that content. */
@Composable
internal fun LibraryNaturalHeight(units: HeaderUnits?, role: Any, content: @Composable () -> Unit) {
    if (units == null) content()
    else androidx.compose.runtime.CompositionLocalProvider(LocalHeaderUnits provides units) {
        val report = rememberHeaderUnit(role)
        Box(Modifier.wrapContentHeight(unbounded = true).onSizeChanged { report(it.height) }) { content() }
    }
}

@Composable
internal fun PlatformRow(theme: Theme, name: String, games: Long?, selected: Boolean,
    naturalHeights: HeaderUnits? = null, onMore: (() -> Unit)? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val naturalRole = remember { Any() }
    // The platform-row element where the person set it (baseline 1052); otherwise the rows' own look, unchanged.
    val style = theme.element(ThemeElement.PLATFORM_ROW)
    val shape = if (theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.ROUND) != null)
        elementShape(theme, style.round) else RoundedCornerShape(8.dp)
    val ink = if (selected || focused) theme.color(ColorRole.FOCUS) else style.content ?: theme.color(ColorRole.TEXT)
    val rest = style.fill?.let { androidx.compose.ui.graphics.Color(it) } ?: theme.ink(ColorRole.SURFACE)
        .copy(alpha = 0f)
    LibraryNaturalHeight(naturalHeights, naturalRole) {
        Row(Modifier.fillMaxWidth()
            .then(if (style.height != null) Modifier.defaultMinSize(minHeight = style.height!!.dp) else Modifier)
            .background(if (selected) theme.ink(ColorRole.FOCUS).copy(alpha = 0.12f) else rest, shape)
            .border(if (focused) theme.metric(MetricRole.OUTLINE).dp else 0.dp,
                theme.ink(ColorRole.FOCUS).copy(alpha = if (focused) 1f else 0f), shape)
            .onFocusChanged { focused = it.isFocused }
            // Long press, or Select on a controller, opens the platform's menu (approved design 2026-09-28).
            .onPreviewKeyEvent {
                if (onMore == null || it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT)
                    return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyUp) onMore()
                true
            }
            .combinedClickable(role = Role.Button, onLongClick = onMore, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Copy(name, theme, MetricRole.CAPTION, ink = ink,
                    weight = if (selected) 600 else null, maxLines = 1, scale = SIDEBAR_TEXT)
            }
            if (games != null) Copy(NumberFormat.getIntegerInstance().format(games), theme, MetricRole.CAPTION,
                if (selected) ColorRole.FOCUS else ColorRole.MUTED, maxLines = 1,
                scale = SIDEBAR_TEXT)
        }
    }
}

/**
 * One card, two to a screen so the art can be seen (Doug, 2026-09-27, approved at the Odin's size): the picture fills
 * the
 * top; the name, system and year · publisher sit under it with Favorite and Play. A tap or A opens the game view; Play
 * plays.
 */
/** An inert picture of the last visible cards. It is never placed in a live game grid. */
@Composable
internal fun ProofRefreshPicture(theme: Theme, cards: List<ProofCardPlacement>) {
    Box(Modifier.fillMaxSize()) {
        Layout(
            modifier = Modifier.fillMaxSize().clipToBounds().clearAndSetSemantics {},
            content = {
                for (card in cards) {
                    val picture = card.picture
                    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
                    Column(Modifier.fillMaxSize().background(theme.glass(), shape).padding(theme.tight()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val cover = picture.cover
                            if (cover != null) Image(cover, contentDescription = null, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize())
                            else Copy(picture.title, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3,
                                centred = true)
                        }
                        if (picture.cover != null) Copy(picture.title, theme, MetricRole.CAPTION, maxLines = 1)
                        Copy(picture.system, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
                    }
                }
            },
        ) { items, constraints ->
            val placed = items.mapIndexed { index, item ->
                val size = cards[index].size
                item.measure(Constraints.fixed(size.width, size.height))
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placed.forEachIndexed { index, item ->
                    val offset = cards[index].offset
                    item.place(offset.x, offset.y)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(theme.tight())) {
            Copy(stringResource(R.string.browser_verifying_results), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
    }
}

@Composable
internal fun ShelfCard(theme: Theme, game: LibraryGamePreview, art: GameArt, coverStyle: CoverStyle, ordinal: Long,
    modifier: Modifier, primary: Boolean,
    footerHeights: HeaderUnits, ticked: Boolean? = null, selectionOccurrence: Any? = null, active: Boolean = false,
    onOptions: () -> Unit, onOpen: () -> Unit, onPlay: () -> Unit, onFavorite: () -> Unit,
    proofRender: ProofCardRender? = null) {
    var focused by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(0) }
    val id = game.gameId.toString()
    val card by produceState<GameCardArt?>(null, id, width, art.version(id),
        coverStyle) { value = if (width > 0) art.cardOrEmpty(id, width, coverStyle) else null }
    val system = libraryGameSourceLabel(androidx.compose.ui.platform.LocalResources.current, game)
    val label = GameTitles.release(game.title ?: "", card?.media?.title)
    val title = label.title
    if (proofRender != null) SideEffect { proofRender.picture = ProofCardPicture(title, system, card?.picture) }
    // Presentation only: this view number never replaces the UUID or rendered press owner.
    val selectionName = releaseSelectionName(label, ordinal)
    // The game-card element where the person set it (baseline 1052); otherwise the card's own glass look, unchanged.
    val style = theme.element(ThemeElement.GAME_CARD)
    fun set(p: ElementProperty) = theme.elementValue(ThemeElement.GAME_CARD, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round)
        else RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val cardFill = if (set(ElementProperty.FILL)) style.fill?.let { androidx.compose.ui.graphics.Color(theme
        .surfaceFill(it)) }
        ?: theme.glass() else theme.glass()
    val restEdge = if (set(ElementProperty.BORDER)) androidx.compose.ui.graphics.Color(style.border ?: theme
        .color(ColorRole.SURFACE))
        else theme.ink(ColorRole.SURFACE).copy(alpha = 0.35f)
    val open = stringResource(R.string.browser_open_game, selectionName)
    val selectionPress = rememberOwnedPress(selectionOccurrence ?: game) { onOpen() }
    val borderWidth = if (focused || active) {
        (theme.metric(MetricRole.OUTLINE) + 1).dp
    } else theme.metric(MetricRole.OUTLINE).dp
    val edge by rememberAnimatedColor(
        when {
            focused || active -> theme.ink(ColorRole.FOCUS)
            ticked == true -> theme.ink(ColorRole.ACCENT)
            else -> restEdge
        },
    )
    val surface by rememberAnimatedColor(
        if (focused || active) cardFill.copy(alpha = (cardFill.alpha + 0.08f).coerceAtMost(1f)) else cardFill,
    )
    Column(modifier.fillMaxWidth().background(surface, shape)
        .border(borderWidth, edge, shape)
        .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
        .onFocusChanged { focused = it.isFocused }
        // Long press, or Select on a controller, opens the game's options (Doug, 2026-09-27: Hide).
        .then(if(selectionOccurrence!=null)Modifier.ownedPress(selectionPress, Role.Button)
            else Modifier.combinedClickable(role = Role.Button, onLongClick = onOptions, onClick = onOpen))
        .onPreviewKeyEvent {
            if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyUp) onOptions()
            true
        }
        .semantics { contentDescription = open }
        .padding(theme.tight() / 1.5f), verticalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f)) {
        Box(Modifier.weight(1f).fillMaxWidth().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.35f),
            RoundedCornerShape(9.dp))
            .onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
            val picture = card?.picture
            if (picture != null) Image(picture, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize())
            // The cartridge or case overlay over the picture, never over a name shown in its place (IMP-32.09,
            // INV-696).
            if (picture != null) CoverOverlay(theme, game, art, width)
            // No picture: the name takes the picture's place, large and on as many lines as it needs, so a long name
            // can be
            // read; the system moves to the line under it (Doug, 2026-09-27).
            else if (card != null) Column(Modifier.padding(horizontal = theme.tight()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Copy(title, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 4, scale = NO_ART_TITLE,
                    centred = true)
                Copy(stringResource(R.string.browser_no_picture), theme, MetricRole.CAPTION, ColorRole.MUTED,
                    maxLines = 1)
            }
            if (active) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)
                .background(theme.ink(ColorRole.FOCUS), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp)) {
                Copy(stringResource(R.string.card_viewing_badge), theme, MetricRole.CAPTION, ColorRole.BACKGROUND,
                    weight = 700, maxLines = 1, scale = 0.72f)
            }
            // While picking, a tick box in the corner (approved design 2026-09-28); after the picture or name, so a
            // ticked card keeps
            // its name (found on the Odin recording 2026-09-28).
            val tickLabel = stringResource(if (ticked == true) R.string.a11y510_ticked else R.string.a11y510_not_ticked)
            if (ticked != null) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(TICK)
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                .border(2.dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(8.dp))
                .semantics { contentDescription = tickLabel }, contentAlignment = Alignment.Center) {
                if (ticked) Copy("✓", theme, color = ColorRole.ACCENT, weight = 700, maxLines = 1)
            }
        }
        val named = card != null && card?.picture == null
        LibraryNaturalHeight(footerHeights, game.gameId) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
                verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    ReleaseTitle(theme, if (named) system else title, ordinal,
                        weight = 700, maxLines = 1, scale = CARD_TITLE)
                    // The dump's region and language tags sit with the system, so the name reads first
                    // and versions stay apart.
                    Copy(listOfNotNull(if (named) null else system, label.qualifiers)
                        .joinToString(" · ").ifEmpty { " " }, theme, MetricRole.CAPTION,
                        ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
                    val details = listOfNotNull(card?.media?.year, card?.media?.publisher).joinToString(" · ")
                    if (game.unavailable) Copy(stringResource(R.string.browser_unavailable_game), theme,
                        MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1, scale = CARD_LINE)
                    else if (details.isNotEmpty()) Copy(details, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                        maxLines = 1, scale = CARD_LINE)
                }
                if(selectionOccurrence==null) {
                    // A renamed label is only shown; screen readers keep the original name (INV-636).
                    CardButton(theme, if (game.favorite == true) "★" else "☆", ThemeElement.FAVORITE_BUTTON,
                        theme.label(ThemeLabel.FAVORITE) ?: stringResource(R.string.browser_favorite),
                        Modifier, stringResource(R.string.browser_favorite).takeIf {
                            theme.label(ThemeLabel.FAVORITE) != null
                        },
                        onFavorite)
                    CardButton(theme, "▶", ThemeElement.PLAY_BUTTON,
                        theme.label(ThemeLabel.PLAY) ?: stringResource(R.string.card_play), Modifier,
                        stringResource(R.string.card_play_game, selectionName), onPlay)
                } else OwnedAction(stringResource(R.string.selection266_details), theme,
                    selectionOccurrence, compact = true) { onOptions() }
            }
        }
    }
}

@Composable
internal fun CardButton(theme: Theme, mark: String, element: ThemeElement, label: String,
    modifier: Modifier, description: String? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // Its element's values where the person set them (baseline 1052); otherwise the card's own faint look, unchanged.
    val style = theme.element(element)
    fun set(property: ElementProperty) = theme.elementValue(element, property) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round) else RoundedCornerShape(theme.tight())
    val fill = style.fill?.let { androidx.compose.ui.graphics.Color(it) }
        ?: theme.ink(ColorRole.TEXT).copy(alpha = 0.07f)
    val edge = when {
        focused -> theme.ink(ColorRole.FOCUS)
        set(ElementProperty.BORDER) -> androidx.compose.ui.graphics.Color(style.border ?: theme.color(ColorRole.MUTED))
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.3f)
    }
    Column(modifier.width(style.width?.dp ?: ACTIONS).heightIn(min = style.height?.dp ?: CARD_BUTTON)
        .background(fill, shape)
        .border(theme.metric(MetricRole.OUTLINE).dp / 2, edge, shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(role = Role.Button, onClick = onClick)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Copy(mark, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
        Copy(label, theme, MetricRole.CAPTION, maxLines = 1, scale = 0.85f,
            ink = if (focused) theme.color(ColorRole.FOCUS) else style.content ?: theme.color(ColorRole.TEXT))
    }
}

/** A card's title: 16 sp at the default theme's 18 sp body, so a long name fits the Odin's card. */
internal const val CARD_TITLE = 16f / 18f

// The legacy sentinel keys, for [shelfCount]'s existing callers only; the page's own views never use them (254 R1).
internal const val ALL = "all"
internal const val FAVORITES = "favorites"
internal const val HIDDEN = "hidden"
internal const val NO_SYSTEM = "none"

/** Sidebar list keys, prefixed so no stored platform key can equal another row's (254 R1). */
internal const val ROW_PLATFORM = "row:platform:"
internal const val ROW_UNCLASSIFIED = "row:unclassified"
internal const val ROW_PROVIDER = "row:provider:"
internal const val ROW_ARRANGED_HIDDEN = "row:arranged-hidden:"
internal const val ROW_PLACES = "row:places"
internal const val ROW_VIEWS = "row:views"

internal val SIDEBAR = 176.dp

/** The narrow layout (IMPLEMENTATION-BASELINE-55, phone design): its card height, letter keys,
    pull-down row and sheet. */
internal val NARROW_CARD = 300.dp

/** How often, in games, hiding a platform updates its progress line. */
internal const val HIDE_REPORT = 25

/** The tick box a card shows while picking. */
internal val TICK = 30.dp
internal val NARROW_JUMP = 30.dp
internal val NARROW_ROW = 40.dp
internal const val PICKER_HEIGHT = 0.8f
internal const val SHEET_GLASS = 0.97f

/** The card's Favorite and Play buttons, side by side under the picture. */
internal val CARD_BUTTON = 38.dp

/** The card's system and year lines: 13 sp at the default theme's 15 sp caption. */
internal const val CARD_LINE = 13f / 15f

/** A card without a picture shows its name at 20 sp (at the default theme's 26 sp heading) in the picture's place. */
internal const val NO_ART_TITLE = 20f / 26f

/** The approved render's search row and JUMP strip heights, and their text at the theme's sizes. */
internal val SEARCH_HEIGHT = 38.dp
internal val JUMP_HEIGHT = 26.dp
internal const val SEARCH_TEXT = 16f / 18f
internal const val JUMP_TEXT = 12f / 15f

/** Where the search, platform and footer chrome stacks for larger text: its inset and the space between its lines. */
internal val STACK_GAP = 4.dp
/** The widest the typed words may be beside the letters (decision 20). */
internal val WORDS_IN_LETTERS = 120.dp

/** The browse catalog's letter groups: # (numbers and symbols) first, as titles sort, then A to Z. */
internal val JUMP = listOf("#") + ('A'..'Z').map { it.toString() }

/** Typing settles this long before the library is searched, so each key press does not start a read. */
internal const val SEARCH_SETTLE_MS = 250L
internal const val GENRE_COVERAGE_SETTLE_MS = 750L

/** The game search's own line among local results; never a game's id. */
internal const val GAMES_STATUS = "games:status"

/**
 * One fresh focus-return request to the card [gameKey] after a Play with sheet opened from its options (260 C3), under
 * the [authority] the sheet was opened with, and the page's input turn [since] the request was made.
 */
internal class CardReturn(val gameKey: String, val authority: PlayWithAuthority, val since: Long)

/**
 * One opening of a game's options dialog (260 C4): the exact rendered [game] and the [authority] its card was rendered
 * under. Compared by identity, so a dismissed or replaced opening's queued action never acts on a later one.
 */
internal class OptionsOpening(val game: LibraryGamePreview, val authority: PlayWithAuthority)

/** The game options dialog's share of the screen's width, and on a narrow screen (260 C3). */
internal const val OPTIONS_WIDTH = 0.6f
internal const val OPTIONS_NARROW_WIDTH = 0.92f

/**
 * What an explicit "go to" title check reads (baseline 248 C1): the search pool of exactly this platform, reload and
 * exclusions instance, the one the game search beside the rows uses. Compared by value: a new reload or exclusions
 * read is another source.
 */
internal data class TitleSource(val reload: Int, val exclusions: Set<String>?, val choice: PlatformLibraryView)

/**
 * A library reader composed only while [active] (baseline 248 C2): until the page has shown a scope with games, no
 * read starts and nothing is known (always Loading, which never counts as a value). Once active it is
 * [rememberLibraryRead] itself, unchanged; it never becomes inactive again for the same page.
 */
@Composable
internal fun <T : Any> rememberGameRead(active: Boolean, key: Any, read: suspend () -> T): State<LibraryRead<T>> =
    if (active) rememberLibraryRead(key, read) else remember { mutableStateOf<LibraryRead<T>>(LibraryRead.Loading(key,
        null)) }

/** The sidebar's rows: 14 sp at the default theme's 15 sp caption, as the approved render sets them. */
internal const val SIDEBAR_TEXT = 14f / 15f
internal val ACTIONS = 64.dp

/** Selected reader authority only; counts/rows/search must agree and refusal never means an empty collection. */
internal class LibraryCollectionInputFence(private val selected: LibraryCollectionSelector) {
    var proof by mutableStateOf<LibraryCollectionScopeProof?>(null)
        private set
    var blocked by mutableStateOf(false)
        private set

    fun admits(value: LibraryCollectionScopeProof?): Boolean = !blocked && value != null &&
        value.collectionId == selected.collectionId && value == proof

    /** A real qualified Page or Ready can establish the first baseline, but cannot replace another one. */
    fun admit(value: LibraryCollectionScopeProof?): Boolean {
        if (blocked || value == null || value.collectionId != selected.collectionId) return false
        if (proof == null) proof = value
        return admits(value)
    }

    /** Only the current observer read replaces authority, before the caller retires existing inputs synchronously. */
    fun observe(value: LibraryCollectionScopeProof?): Boolean {
        if (value == null || value.collectionId != selected.collectionId) return invalidate()
        if (admits(value)) return false
        val changed = proof != null || blocked
        proof = value; blocked = false
        return changed
    }

    /** Repeated missing/inactive/unreadable results do not create a reset/reload loop. */
    fun invalidate(): Boolean {
        if (blocked) return false
        blocked = true
        return true
    }
}

/** Favorites counts use the same canonical membership as its cards; a refusal is never a zero. */
internal suspend fun favoriteMetadata1211(context: Context, shelf: LibraryShelf,
    collection: LibraryCollectionSelector?): Pair<Long, LibraryCollectionScopeProof?> {
    val read = UnifiedLibraryGroups.read(context,
        scope = UnifiedLibraryScope.FAVORITES_VISIBLE, collection = collection)
    if (read is UnifiedLibraryGroupsView.Ready)
        return read.summary.totals.games to read.summary.stamp.collection
    check(read is UnifiedLibraryGroupsView.Refused &&
        read.reason == UnifiedLibraryGroupsRefusal.NO_VIEW) { "Favorite metadata unavailable" }
    // Before the first unified publication, retain the original actual local count read, not an inferred empty.
    if (collection == null) return shelf.favorites() to null
    val legacy = LibrarySearchInput.platforms(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE,
        collection = collection) as? LibraryPlatformRead.Ready ?: error("Selected favorite metadata unavailable")
    return legacy.summary.visibleCount to legacy.collection
}

internal fun LibraryRead<Pair<Long, LibraryCollectionScopeProof?>>.mapFavoriteCount1211(
    fence: LibraryCollectionInputFence?): LibraryRead<Long> = when (this) {
    is LibraryRead.Loading -> LibraryRead.Loading(key, last?.first)
    is LibraryRead.Unavailable -> LibraryRead.Unavailable(key, last?.first)
    is LibraryRead.Ready -> if (if (fence == null) value.second == null else fence.admits(value.second))
        LibraryRead.Ready(key, value.first) else LibraryRead.Unavailable(key, last.first)
}

internal fun <T : Any> LibraryRead<LibraryPlatformRead.Ready>.mapCollectionRead(
    fence: LibraryCollectionInputFence?, map: (LibraryPlatformRead.Ready) -> T): LibraryRead<T> {
    val previous = last?.let(map)
    return when (this) {
        is LibraryRead.Loading -> LibraryRead.Loading(key, previous)
        is LibraryRead.Unavailable -> LibraryRead.Unavailable(key, previous)
        is LibraryRead.Ready -> if (fence?.admits(value.collection) == true) LibraryRead.Ready(key, map(value))
            else LibraryRead.Unavailable(key, previous)
    }
}

/** Optional internal instrumentation seam, with no storage/action replay or production caller. */
internal data class LibraryCollectionBrowserProbe(val choice: PlatformLibraryView, val count: Long?,
    val proof: LibraryCollectionScopeProof?, val choose: (PlatformLibraryView?) -> Unit,
    val explicitAll: () -> Unit, val changed: () -> Unit, val heldCurrent: () -> Boolean)

/** A refusal from one live game/source occurrence; changing the rendered authority retires its presentation (398). */
internal data class LibraryLaunchNotice(val gameId: String, val authority: PlayWithAuthority, val text: String,
    val help: EmulatorInstallHelp?, val copyAndPlay: Boolean = false)

internal data class TransientNotice(val nonce: Int, val text: String)

internal data class RescanWatch(val label: String, val allPlatforms: Boolean, val startSequence: Long,
    val startedMessage: String)

internal const val RESCAN_MESSAGE_MS = 3_000L
