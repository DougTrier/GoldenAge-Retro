/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.TypeRole
import java.text.NumberFormat

/** Launch guard reason when a game entry does not yet have a recognized platform. */
internal object PlayBlock {
    fun reason(platformId: String?): Int? = if (platformId.isNullOrBlank()) R.string.launch_needs_system else null
}

/** The line a talk outcome shows over the cards, or null while idle, listening or when words were heard. */
internal fun talkLine(talk: TalkState): Int? = when (talk) {
    TalkState.NeedsPermission -> R.string.voice_choose_while_using
    TalkState.Unavailable(Unavailability.NoRecognizer) -> R.string.voice_no_recognizer
    is TalkState.Failed -> if (talk.reason == TalkFailure.NoResult) R.string.voice_no_result else R.string.voice_error
    else -> null
}

@Composable
internal fun SearchBox(
    theme: Theme,
    words: String,
    talk: TalkState,
    voice: TalkHold,
    onFocus: () -> Unit,
    onLetters: (() -> Unit)?,
    onSubmit: () -> Unit,
    primary: Boolean,
    onWords: (String) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val element = ThemeElement.SEARCH_FIELD
    val style = theme.element(element)
    val minimumBand = style.height?.dp ?: SEARCH_HEIGHT
    fun set(p: ElementProperty) = theme.elementValue(element, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round) else RoundedCornerShape(12.dp)
    val boxFill = if (set(ElementProperty.FILL)) {
        style.fill?.let { Color(theme.surfaceFill(it)) } ?: theme.glass()
    } else theme.glass()
    val restEdge = if (set(ElementProperty.BORDER)) {
        Color(style.border ?: theme.color(ColorRole.ACCENT))
    } else theme.glass()
    val listening = talk is TalkState.Listening || talk is TalkState.Finishing
    val body = theme.typography(TypeRole.BODY)
    val searchMeasurer = rememberTextMeasurer()
    val hint = searchMeasurer.measure(
        theme.label(ThemeLabel.SEARCH) ?: stringResource(R.string.browser_search),
        TextStyle(
            fontSize = (theme.metric(MetricRole.BODY) * SEARCH_TEXT).sp,
            fontFamily = fontFamily(body),
            fontWeight = FontWeight(body.weight),
        ),
    ).size.width
    val talkLabel = searchTalkLabel()
    FitOrStack(
        Modifier.fillMaxWidth().heightIn(min = minimumBand).background(boxFill, shape)
            .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else restEdge, shape)
            .padding(horizontal = 14.dp),
        gap = 10.dp,
        firstWants = if (words.isEmpty()) null else with(LocalDensity.current) { hint.toDp() },
        secondSetsHeight = searchActionTextNeedsHeight(theme, minimumBand, searchMeasurer, talkLabel),
        first = { SearchField(theme, words, listening, onFocus, onSubmit, primary, onWords) { focused = it } },
        second = { SearchActions(theme, words, voice, onFocus, onLetters, onWords, talkLabel) },
    )
}

/** The empty field can show a hint. A live query keeps its editor and gets a separate listening status. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SearchField(
    theme: Theme,
    words: String,
    listening: Boolean,
    onFocus: () -> Unit,
    onSubmit: () -> Unit,
    primary: Boolean,
    onWords: (String) -> Unit,
    onFocused: (Boolean) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    // The keyboard opens only when asked: A or a touch on the search, never focus alone (INV-307).
    val entry = rememberKeyboardOnRequest()
    Box(
        Modifier.then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
            .onFocusChanged {
                if (it.isFocused) { onFocused(true); onFocus() } else if (!entry.typing) onFocused(false)
            }
            .keyboardHost(entry),
        contentAlignment = Alignment.CenterStart,
    ) {
        // The theme's BODY role, as the hint above it is drawn (baseline 179; INV-80).
        val body = theme.typography(TypeRole.BODY)
        val style = TextStyle(
            color = theme.ink(ColorRole.TEXT),
            fontSize = (theme.metric(MetricRole.BODY) * SEARCH_TEXT).sp,
            fontFamily = fontFamily(body),
            fontWeight = FontWeight(body.weight),
            fontStyle = FontStyle.Normal,
        )
        if (listening && words.isEmpty()) {
            Copy(stringResource(R.string.browser_listening), theme, color = ColorRole.FOCUS, scale = SEARCH_TEXT)
        } else if (words.isEmpty()) {
            Copy(
                theme.label(ThemeLabel.SEARCH) ?: stringResource(R.string.browser_search),
                theme, color = ColorRole.MUTED, scale = SEARCH_TEXT,
            )
        }
        val searchLabel = stringResource(R.string.a11y510_search_field)
        Column {
            InterceptPlatformTextInput(
                interceptor = { request, nextHandler ->
                    nextHandler.startInputMethod(
                        PlatformTextInputMethodRequest { outAttributes ->
                            val connection = request.createInputConnection(outAttributes)
                            outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                            connection
                        },
                    )
                },
            ) {
                BasicTextField(
                    words,
                    onWords,
                    Modifier.fillMaxWidth().keyboardField(entry)
                        .onFocusChanged { onFocused(it.isFocused); if (it.isFocused) onFocus() }
                        .semantics { contentDescription = searchLabel },
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSubmit() }),
                )
            }
            if (listening && words.isNotEmpty()) {
                Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Copy(stringResource(R.string.voice_listening), theme, MetricRole.CAPTION, ColorRole.FOCUS)
                }
            }
        }
    }
}

/** The search box's actions: Clear, A-Z jump mode, and Hold Y voice control (INV-517, INV-518). */
@Composable
internal fun SearchActions(
    theme: Theme,
    words: String,
    voice: TalkHold,
    onFocus: () -> Unit,
    onLetters: (() -> Unit)?,
    onWords: (String) -> Unit,
    talkLabel: String,
) {
    WrapRow(gap = 10.dp, lineGap = STACK_GAP) {
        if (words.isNotEmpty()) {
            Action(
                stringResource(R.string.browser_clear), theme, compact = true,
                action = { onWords("") },
            )
        }
        // The inline app shelves support text filtering. Letter jumps and voice act on the underlying game grid.
        if (onLetters == null) return@WrapRow
        Action(
            stringResource(R.string.browser_letters), theme, compact = true,
            description = stringResource(R.string.browser_letters_name), action = onLetters,
        )
        // Hold Y to talk, or touch/press and hold here (INV-51: no controller needed).
        val talkName = stringResource(R.string.voice_hold)
        var talkFocused by remember { mutableStateOf(false) }
        val talkShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
        Row(
            Modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
                .border(
                    theme.metric(MetricRole.OUTLINE).dp,
                    if (talkFocused) theme.ink(ColorRole.FOCUS) else Color.Transparent,
                    talkShape,
                )
                .onFocusChanged { talkFocused = it.isFocused }
                .onKeyEvent { keyEvent ->
                    val native = keyEvent.nativeKeyEvent
                    val confirm = native.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        native.keyCode == KeyEvent.KEYCODE_ENTER ||
                        native.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                        native.keyCode == KeyEvent.KEYCODE_SPACE ||
                        native.keyCode == KeyEvent.KEYCODE_BUTTON_A
                    if (!confirm) return@onKeyEvent false
                    when (native.action) {
                        KeyEvent.ACTION_DOWN -> if (native.repeatCount == 0) { onFocus(); voice.down() }
                        KeyEvent.ACTION_UP -> voice.controller.release()
                    }
                    true
                }
                .focusable()
                .pointerInput(voice) {
                    detectTapGestures(onPress = {
                        onFocus()
                        voice.down()
                        tryAwaitRelease()
                        voice.controller.release()
                    })
                }.semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = talkName
                    onClick(label = talkName) {
                        if (voice.controller.talk is TalkState.Listening) {
                            voice.controller.release()
                        } else {
                            onFocus()
                            voice.down()
                        }
                        true
                    }
                }.padding(horizontal = 6.dp, vertical = SEARCH_TALK_INSET),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.clearAndSetSemantics {}) {
                Copy(
                    talkLabel, theme, MetricRole.CAPTION,
                    if (talkFocused) ColorRole.FOCUS else ColorRole.ACCENT,
                )
            }
        }
    }
}

/** Letter-jump strip (# and A-Z) replacing the search row on demand. */
@Composable
internal fun LetterRow(
    theme: Theme,
    letter: String?,
    withGames: Set<String>?,
    narrow: Boolean,
    enabled: Set<String>? = null,
    words: String? = null,
    onSearch: () -> Unit,
    onLetter: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val start = letter?.takeIf { enabled == null || it in enabled }
        ?: JUMP.firstOrNull { enabled == null || it in enabled } ?: JUMP.first()
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().heightIn(min = maxOf(48.dp, SEARCH_HEIGHT)),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchGlass(theme, onSearch)
        words?.takeIf { it.isNotBlank() }?.let {
            Box(Modifier.widthIn(max = WORDS_IN_LETTERS)) {
                Copy("“$it”", theme, MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1)
            }
        }
        @Composable
        fun Key(key: String, modifier: Modifier) = JumpKey(
            theme, key, letter == key,
            modifier.then(if (key == start) Modifier.focusRequester(focus) else Modifier),
            dim = withGames != null && key !in withGames,
            enabled = enabled == null || key in enabled,
        ) { onLetter(key) }
        if (narrow) {
            LazyRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { items(JUMP) { key -> Key(key, Modifier.width(NARROW_JUMP)) } }
        } else {
            JUMP.forEach { key -> Key(key, Modifier.weight(1f)) }
        }
    }
}

/** The magnifier that switches the letter strip back to the search field. */
@Composable
internal fun SearchGlass(theme: Theme, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    val name = stringResource(R.string.browser_back_to_search)
    Box(
        Modifier.width(SEARCH_HEIGHT * 1.2f).defaultMinSize(minHeight = maxOf(48.dp, SEARCH_HEIGHT))
            .background(theme.glass(), RoundedCornerShape(10.dp))
            .border(theme.metric(MetricRole.OUTLINE).dp, ink, RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val stroke = 2.2.dp.toPx()
            val radius = size.minDimension * 0.32f
            val centre = Offset(size.width * 0.42f, size.height * 0.42f)
            drawCircle(ink, radius, centre, style = Stroke(stroke))
            val from = centre + Offset(radius * 0.72f, radius * 0.72f)
            drawLine(ink, from, Offset(size.width * 0.92f, size.height * 0.92f), stroke, cap = StrokeCap.Round)
        }
    }
}

/** One JUMP letter chip with selected semantics so the mark is never color alone (INV-51). */
@Composable
internal fun JumpKey(
    theme: Theme,
    key: String,
    on: Boolean,
    modifier: Modifier,
    dim: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier.defaultMinSize(minHeight = maxOf(48.dp, SEARCH_HEIGHT)).background(theme.glass(), shape)
            .border(
                if (on || focused) theme.metric(MetricRole.OUTLINE).dp else 0.dp,
                theme.ink(ColorRole.FOCUS).copy(alpha = if (on || focused) 1f else 0f),
                shape,
            )
            .onFocusChanged { focused = it.isFocused }
            .semantics { selected = on }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Copy(
            key, theme, MetricRole.CAPTION,
            when {
                on || focused -> ColorRole.FOCUS
                dim || !enabled -> ColorRole.MUTED
                else -> ColorRole.TEXT
            },
            maxLines = 1, scale = JUMP_TEXT,
        )
    }
}

/** Measure the existing content once before its outer height clamp; retire its report with that content. */
@Composable
internal fun LibraryNaturalHeight(units: HeaderUnits?, role: Any, content: @Composable () -> Unit) {
    if (units == null) content()
    else CompositionLocalProvider(LocalHeaderUnits provides units) {
        val report = rememberHeaderUnit(role)
        Box(Modifier.wrapContentHeight(unbounded = true).onSizeChanged { report(it.height) }) { content() }
    }
}

@Composable
internal fun PlatformRow(
    theme: Theme,
    name: String,
    games: Long?,
    selected: Boolean,
    naturalHeights: HeaderUnits? = null,
    accentKey: String? = null,
    onMore: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val naturalRole = remember { Any() }
    val style = theme.element(ThemeElement.PLATFORM_ROW)
    val customFill = theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.FILL) != null
    val customBorder = theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.BORDER) != null
    val shape = if (theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.ROUND) != null) {
        elementShape(theme, style.round)
    } else RoundedCornerShape(10.dp)
    val accentArgb = PlatformButtonPalette.accentArgb(accentKey) ?: theme.color(ColorRole.ACCENT)
    val accent = Color(accentArgb)
    val surfaceArgb = style.fill ?: theme.color(ColorRole.INSET)
    val readableAccent = com.goldenageretro.theme.ThemeColor.readable(accentArgb, surfaceArgb, 4.5)
    val ink = when {
        focused -> com.goldenageretro.theme.ThemeColor.readable(theme.color(ColorRole.FOCUS), surfaceArgb, 4.5)
        selected -> readableAccent
        else -> style.content ?: theme.color(ColorRole.TEXT)
    }
    val backgroundModifier = if (customFill) {
        val rest = style.fill?.let { Color(it) } ?: theme.ink(ColorRole.INSET).copy(alpha = 0.72f)
        Modifier.background(if (selected) theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f) else rest, shape)
    } else {
        val baseInset = theme.ink(ColorRole.INSET)
        val gradient = if (selected) {
            Brush.horizontalGradient(
                listOf(accent.copy(alpha = 0.34f), accent.copy(alpha = 0.14f), baseInset.copy(alpha = 0.84f)),
            )
        } else {
            Brush.horizontalGradient(
                listOf(accent.copy(alpha = 0.18f), baseInset.copy(alpha = 0.78f), baseInset.copy(alpha = 0.72f)),
            )
        }
        Modifier.background(gradient, shape)
    }
    val borderWidth = when {
        focused -> theme.metric(MetricRole.OUTLINE).dp
        selected -> 1.5.dp
        else -> 1.dp
    }
    val borderColor = when {
        focused -> theme.ink(ColorRole.FOCUS)
        customBorder -> Color(style.border ?: accentArgb)
        selected -> accent.copy(alpha = 0.90f)
        else -> accent.copy(alpha = 0.42f)
    }
    LibraryNaturalHeight(naturalHeights, naturalRole) {
        Row(
            Modifier.fillMaxWidth()
                .defaultMinSize(minHeight = maxOf(48.dp, style.height?.dp ?: 0.dp))
                .then(backgroundModifier)
                .border(borderWidth, borderColor, shape)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent {
                    if (onMore == null || it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) {
                        return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyUp) onMore()
                    true
                }
                .combinedClickable(role = Role.Button, onLongClick = onMore, onClick = onClick)
                .semantics { this.selected = selected }
                .padding(start = 5.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.clearAndSetSemantics {}
                    .width(3.dp)
                    .height(22.dp)
                    .background(
                        if (focused) theme.ink(ColorRole.FOCUS)
                        else accent.copy(alpha = if (selected) 1f else 0.85f),
                        RoundedCornerShape(2.dp),
                    ),
            )
            Box(Modifier.weight(1f)) {
                Copy(
                    name, theme, MetricRole.CAPTION, ink = ink,
                    weight = if (selected || focused) 700 else 600, maxLines = 1, scale = SIDEBAR_TEXT,
                )
            }
            if (games != null) {
                val badgeShape = RoundedCornerShape(6.dp)
                Box(
                    Modifier.background(
                        accent.copy(alpha = if (selected || focused) 0.28f else 0.16f),
                        badgeShape,
                    )
                        .border(
                            1.dp,
                            accent.copy(alpha = if (selected || focused) 0.72f else 0.36f),
                            badgeShape,
                        )
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Copy(
                        NumberFormat.getIntegerInstance().format(games), theme, MetricRole.CAPTION,
                        ink = if (selected || focused) ink else readableAccent,
                        weight = 700, maxLines = 1, scale = 0.82f,
                    )
                }
            }
        }
    }
}
