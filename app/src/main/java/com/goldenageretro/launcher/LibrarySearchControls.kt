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
import com.goldenageretro.launcher.hop.hopSearchAnchor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
import java.util.Locale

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
            .padding(horizontal = 12.dp, vertical = 6.dp),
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
    var fieldFocused by remember { mutableStateOf(false) }
    val wellShape = RoundedCornerShape(10.dp)
    val wellBorderColor = if (fieldFocused || entry.typing) {
        theme.ink(ColorRole.FOCUS)
    } else {
        theme.ink(ColorRole.ACCENT).copy(alpha = 0.72f)
    }
    val wellFill = theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.62f)
    val iconColor = if (fieldFocused || entry.typing) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.ACCENT)

    Row(
        Modifier
            .fillMaxWidth()
            .hopSearchAnchor(entry.typing)
            .defaultMinSize(minHeight = 42.dp)
            .clip(wellShape)
            .background(wellFill, wellShape)
            .border(if (fieldFocused || entry.typing) 2.dp else 1.25.dp, wellBorderColor, wellShape)
            .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
            .onFocusChanged {
                fieldFocused = it.isFocused
                if (it.isFocused) { onFocused(true); onFocus() } else if (!entry.typing) onFocused(false)
            }
            .keyboardHost(entry)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // Crisp vector magnifying glass icon so the tappable search input box is unmistakable on phones & handhelds.
        Canvas(Modifier.size(16.dp)) {
            val r = size.minDimension * 0.34f
            val cx = size.width * 0.40f
            val cy = size.height * 0.40f
            drawCircle(
                color = iconColor,
                radius = r,
                center = Offset(cx, cy),
                style = Stroke(width = 2.2f),
            )
            drawLine(
                color = iconColor,
                start = Offset(cx + r * 0.72f, cy + r * 0.72f),
                end = Offset(size.width * 0.90f, size.height * 0.90f),
                strokeWidth = 2.4f,
                cap = StrokeCap.Round,
            )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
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
                            .onFocusChanged {
                                fieldFocused = it.isFocused
                                onFocused(it.isFocused)
                                if (it.isFocused) onFocus()
                            }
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
            SearchSpriteOrAction(
                spriteKey = "ui-clear",
                label = stringResource(R.string.browser_clear),
                description = stringResource(R.string.browser_clear),
                theme = theme,
                widthDp = 82,
            ) { onWords("") }
        }
        // The inline app shelves support text filtering. Letter jumps and voice act on the underlying game grid.
        if (onLetters == null) return@WrapRow
        SearchSpriteOrAction(
            spriteKey = "ui-az-chip",
            label = stringResource(R.string.browser_letters),
            description = stringResource(R.string.browser_letters_name),
            theme = theme,
            widthDp = 74,
            onClick = onLetters,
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

@Composable
private fun SearchSpriteOrAction(
    spriteKey: String,
    label: String,
    description: String,
    theme: Theme,
    widthDp: Int,
    onClick: () -> Unit,
) {
    val sprite = rememberPlatformButtonSprite(spriteKey, enabled = useButtonArtwork(theme))
    if (sprite == null) {
        Action(label, theme, compact = true, description = description, action = onClick)
        return
    }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.defaultMinSize(minHeight = maxOf(48.dp, theme.metric(MetricRole.ACTION).dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.width(widthDp.dp)
                .height(30.dp)
                .clip(shape)
                .then(if (focused) Modifier.border(2.dp, theme.ink(ColorRole.FOCUS), shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = sprite,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Letter-jump strip (# and A-Z) replacing the search row on demand. */
@Composable
internal fun LetterRow(
    theme: Theme,
    letter: String?,
    withGames: Set<String>?,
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
        // Keep each touch target usable even when 27 keys cannot fit side by side.
        // A non-lazy row supports intrinsic sizing and lets the current key request focus off screen.
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { JUMP.forEach { key -> Key(key, Modifier.widthIn(min = 48.dp)) } }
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

private val GOLD_RIM_IDLE = listOf(
    Color(0xFFF6D97A),
    Color(0xFFC5891F),
    Color(0xFF915C0D),
    Color(0xFFE7B64C),
    Color(0xFFFBE79C),
)
private val GOLD_RIM_ACTIVE = listOf(
    Color(0xFFFFF4BD),
    Color(0xFFF5C451),
    Color(0xFFD9941E),
    Color(0xFFFFE082),
    Color(0xFFFFF9D6),
)
private val SPRITE_MIN_HEIGHT = 38.dp
private val SPRITE_MAX_HEIGHT = 46.dp
private const val SPRITE_MAX_STRETCH = 1.15f
private const val OVAL_LEFT_WEIGHT = 0.706f
private const val OVAL_WELL_WEIGHT = 0.234f
private const val OVAL_RIGHT_WEIGHT = 0.060f

/**
 * Formats platform game counts for the compact right-side oval counter window:
 * exact up to 9,999 (auto-scaled inside the oval), compact `12.4K` / `125K` / `1.2M` at 10,000+.
 */
internal fun formatOvalCount(games: Long): String {
    if (games <= 0L) return "0"
    if (games < 10_000L) return NumberFormat.getIntegerInstance().format(games)
    if (games < 1_000_000L) {
        val tenths = (games + 50L) / 100L
        if (tenths >= 10_000L) return "1M"
        if (tenths >= 1_000L) return "${(games + 500L) / 1_000L}K"
        val whole = tenths / 10L
        val frac = tenths % 10L
        return if (frac == 0L) "${whole}K" else String.format(Locale.US, "%d.%dK", whole, frac)
    }
    val tenthsM = (games + 50_000L) / 100_000L
    if (tenthsM >= 1_000L) return "${(games + 500_000L) / 1_000_000L}M"
    val wholeM = tenthsM / 10L
    val fracM = tenthsM % 10L
    return if (fracM == 0L) "${wholeM}M" else String.format(Locale.US, "%d.%dM", wholeM, fracM)
}

private fun fitOvalFontSizePx(
    text: String,
    measurer: TextMeasurer,
    family: FontFamily,
    maxWidthPx: Int,
    maxHeightPx: Int,
    density: Density,
): Float {
    if (maxWidthPx <= 0 || maxHeightPx <= 0) return 12f
    val maxPx = (maxHeightPx * 0.56f).coerceIn(10f, 44f)
    val minPx = (maxHeightPx * 0.22f).coerceIn(7f, maxPx)
    var lo = minPx
    var hi = maxPx
    var best = minPx
    repeat(8) {
        val mid = (lo + hi) * 0.5f
        val measured = measurer.measure(
            text = text,
            style = TextStyle(
                fontSize = with(density) { mid.toSp() },
                fontFamily = family,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            softWrap = false,
        )
        if (measured.size.width <= maxWidthPx && measured.size.height <= maxHeightPx && !measured.didOverflowWidth) {
            best = mid
            lo = mid
        } else {
            hi = mid
        }
    }
    return best
}

@Composable
private fun OvalCountText(
    text: String,
    theme: Theme,
    ink: Long,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val body = theme.typography(TypeRole.BODY)
    val family = fontFamily(body)
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier.padding(horizontal = 3.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val fittedPx = remember(text, maxW, maxH, density.density, density.fontScale, family) {
            fitOvalFontSizePx(text, measurer, family, maxW, maxH, density)
        }
        BasicText(
            text = text,
            style = TextStyle(
                color = Color(ink),
                fontSize = with(density) { fittedPx.toSp() },
                fontFamily = family,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
internal fun PlatformRow(
    theme: Theme,
    name: String,
    games: Long?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    naturalHeights: HeaderUnits? = null,
    accentKey: String? = null,
    onMore: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val view = LocalView.current
    val context = LocalContext.current
    val naturalRole = remember { Any() }
    val style = theme.element(ThemeElement.PLATFORM_ROW)
    val polished = rememberPolishedButtons()
    val customFill = theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.FILL) != null
    val customBorder = theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.BORDER) != null
    val customRowOverride = theme.hasElementOverride(ThemeElement.PLATFORM_ROW) ||
        (accentKey == "all" && theme.label(ThemeLabel.ALL_PLATFORMS) != null) ||
        (accentKey == "favorites" && theme.label(ThemeLabel.FAVORITES) != null)
    val shape = if (theme.elementValue(ThemeElement.PLATFORM_ROW, ElementProperty.ROUND) != null) {
        elementShape(theme, style.round)
    } else RoundedCornerShape(10.dp)
    val accentArgb = PlatformButtonPalette.accentArgb(accentKey) ?: theme.color(ColorRole.ACCENT)
    val sprite = rememberPlatformButtonSprite(accentKey, enabled = useButtonArtwork(theme) && !customRowOverride)
    val exactCountText = games?.let { NumberFormat.getIntegerInstance().format(it) }
    val ovalCountText = games?.let { formatOvalCount(it) }
    val rowModifier = modifier.fillMaxWidth()
        .defaultMinSize(minHeight = maxOf(48.dp, style.height?.dp ?: 0.dp))
        .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent {
            if (onMore == null || it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) {
                return@onPreviewKeyEvent false
            }
            if (it.type == KeyEventType.KeyUp) onMore()
            true
        }
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onLongClick = onMore,
            onClick = {
                HapticFeedbackEngine.emit(view, context, HapticCue.PLATFORM_SWITCH)
                onClick()
            },
        )
        .semantics {
            this.selected = selected
            if (sprite != null) {
                contentDescription = if (exactCountText != null) "$name, $exactCountText" else name
            }
        }
    LibraryNaturalHeight(naturalHeights, naturalRole) {
        if (sprite != null) {
            PlatformSpriteRow(
                theme = theme,
                sprite = sprite,
                countText = ovalCountText,
                selected = selected,
                focused = focused,
                accent = Color(accentArgb),
                modifier = rowModifier,
            )
        } else {
            PlatformProceduralRow(
                theme = theme,
                name = name,
                countText = ovalCountText,
                selected = selected,
                focused = focused,
                polished = polished,
                accentArgb = accentArgb,
                customFill = customFill,
                customBorder = customBorder,
                shape = shape,
                modifier = rowModifier,
            )
        }
    }
}

@Composable
private fun PlatformSpriteRow(
    theme: Theme,
    sprite: ImageBitmap,
    countText: String?,
    selected: Boolean,
    focused: Boolean,
    accent: Color,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val nativeAspect = (sprite.width.toFloat() / sprite.height.toFloat()).coerceIn(2.5f, 6.5f)
        val compactSlot = maxWidth <= 190.dp
        val bezelHeight = if (compactSlot) {
            SPRITE_MIN_HEIGHT
        } else {
            (maxWidth / nativeAspect).coerceIn(SPRITE_MIN_HEIGHT, SPRITE_MAX_HEIGHT)
        }
        val bezelWidth = if (compactSlot) maxWidth else minOf(maxWidth, bezelHeight * nativeAspect * SPRITE_MAX_STRETCH)
        val bezelShape = RoundedCornerShape((bezelHeight * 0.24f).coerceIn(8.dp, 14.dp))
        val ringModifier = when {
            focused -> Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), bezelShape)
            selected -> Modifier.border(1.5.dp, accent.copy(alpha = 0.95f), bezelShape)
            else -> Modifier
        }
        Box(
            Modifier.width(bezelWidth)
                .height(bezelHeight)
                .clip(bezelShape)
                .then(ringModifier),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = sprite,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().alpha(if (selected || focused) 1f else 0.92f),
            )
            if (countText != null) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                ) {
                    Row(
                        Modifier.fillMaxSize().clearAndSetSemantics {},
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.weight(OVAL_LEFT_WEIGHT))
                        OvalCountText(
                            text = countText,
                            theme = theme,
                            ink = if (focused) theme.color(ColorRole.FOCUS) else 0xFFFFF8E1L,
                            modifier = Modifier.weight(OVAL_WELL_WEIGHT).height(bezelHeight * 0.64f),
                        )
                        Spacer(Modifier.weight(OVAL_RIGHT_WEIGHT))
                    }
                }
            }
        }
    }
}

@Composable
private fun PlatformProceduralRow(
    theme: Theme,
    name: String,
    countText: String?,
    selected: Boolean,
    focused: Boolean,
    polished: Boolean,
    accentArgb: Long,
    customFill: Boolean,
    customBorder: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier,
) {
    val style = theme.element(ThemeElement.PLATFORM_ROW)
    val accent = Color(accentArgb)
    val surfaceArgb = style.fill ?: theme.color(ColorRole.INSET)
    val readableAccent = com.goldenageretro.theme.ThemeColor.readable(accentArgb, surfaceArgb, 4.5)
    val ink = when {
        focused -> com.goldenageretro.theme.ThemeColor.readable(theme.color(ColorRole.FOCUS), surfaceArgb, 4.5)
        selected -> if (polished) readableAccent else theme.color(ColorRole.FOCUS)
        else -> style.content ?: theme.color(ColorRole.TEXT)
    }
    if (!polished) {
        val classicFill = when {
            customFill -> style.fill?.let { Color(it) } ?: Color.Transparent
            selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f)
            else -> Color.Transparent
        }
        val classicBorder = when {
            focused -> Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), shape)
            customBorder -> Modifier.border(1.dp, Color(style.border ?: accentArgb), shape)
            else -> Modifier
        }
        Row(
            modifier.background(classicFill, shape).then(classicBorder)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                Copy(
                    name, theme, MetricRole.CAPTION, ink = ink,
                    weight = if (selected || focused) 600 else null,
                    maxLines = if (usesEnlargedLabels(theme)) 3 else 1, scale = SIDEBAR_TEXT,
                )
            }
            if (countText != null) {
                Copy(
                    countText, theme, MetricRole.CAPTION,
                    ink = if (selected || focused) ink else theme.color(ColorRole.MUTED),
                    maxLines = 1, scale = SIDEBAR_TEXT,
                )
            }
        }
        return
    }
    val fillModifier = if (customFill) {
        val rest = style.fill?.let { Color(it) } ?: theme.ink(ColorRole.INSET).copy(alpha = 0.72f)
        Modifier.background(if (selected) theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f) else rest, shape)
    } else {
        // Rich glossy hardware-tinted interior matching the arcade sprite buttons (deep saturated core + top sheen)
        val deepTone = androidx.compose.ui.graphics.lerp(Color(0xFF0A0E18), accent, if (selected || focused) 0.48f else 0.36f)
        val topSheen = androidx.compose.ui.graphics.lerp(Color(0xFF182234), accent, if (selected || focused) 0.64f else 0.50f)
        val bottomEdge = androidx.compose.ui.graphics.lerp(Color(0xFF060910), accent, if (selected || focused) 0.34f else 0.24f)
        val gradient = Brush.verticalGradient(
            0.00f to topSheen,
            0.46f to deepTone,
            1.00f to bottomEdge,
        )
        Modifier.background(gradient, shape)
    }
    val borderModifier = when {
        focused -> Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), shape)
        customBorder -> Modifier.border(if (selected) 1.5.dp else 1.dp, Color(style.border ?: accentArgb), shape)
        else -> Modifier.border(
            if (selected) 2.dp else 1.5.dp,
            Brush.verticalGradient(if (selected) GOLD_RIM_ACTIVE else GOLD_RIM_IDLE),
            shape,
        )
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = SPRITE_MIN_HEIGHT)
                .then(fillModifier)
                .then(borderModifier)
                .padding(start = 6.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.clearAndSetSemantics {}
                    .width(3.5.dp)
                    .height(22.dp)
                    .background(
                        if (focused) theme.ink(ColorRole.FOCUS)
                        else accent.copy(alpha = if (selected) 1f else 0.90f),
                        RoundedCornerShape(2.dp),
                    ),
            )
            Box(Modifier.weight(1f)) {
                Copy(
                    name, theme, MetricRole.CAPTION, ink = ink,
                    weight = if (selected || focused) 600 else null,
                    maxLines = if (usesEnlargedLabels(theme)) 3 else 1, scale = SIDEBAR_TEXT,
                )
            }
            if (countText != null) {
                val ovalShape = RoundedCornerShape(50)
                Box(
                    Modifier.width(38.dp)
                        .height(23.dp)
                        .background(Color(0xD6050914), ovalShape)
                        .border(
                            1.2.dp,
                            if (focused) theme.ink(ColorRole.FOCUS)
                            else accent.copy(alpha = if (selected) 0.95f else 0.72f),
                            ovalShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    OvalCountText(
                        text = countText,
                        theme = theme,
                        ink = if (focused) theme.color(ColorRole.FOCUS) else 0xFFFFF8E1L,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
