/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualRestored
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.text.NumberFormat
import kotlinx.coroutines.flow.first

/**
 * The Manual pane with its own offline search (baseline 178; IMP-13.01): a search band over the reading page, the
 * results of the bundled Manual's literal search and reviewed English phrases, a useful page when nothing matches, and
 * one topic opened at a time with Back to the words that found it. Searching covers the bundled help only and never
 * selects or changes a setting. Focus alone never opens the keyboard (INV-307), and there is no microphone. The place
 * is remembered automatically through [ManualPlaceKeeper]: query, selection, and reading and article anchors, each
 * measured against its own topic; a restored place shows passively and takes no focus.
 */
@Composable
internal fun ManualSearchPane(theme: Theme, reading: ManualReading,
    // A topic local navigation asked to open (baseline 248): taken once through [onRequestTaken], then opened by the
    // reader's own ordinary open only if it is still wanted. None by default: the pane behaves exactly as before.
    request: ManualTopicRequest? = null, onRequestTaken: (ManualTopicRequest) -> Unit = {},
    embedded: Boolean = false,
    onOpenTopicTitle: (String?) -> Unit = {},
    onTyping: (Boolean) -> Unit = {},
    // The topic shown, or null, for the workspace's Go to setting (IMP-13.02). Reporting only; it changes nothing.
    onOpenTopic: (String?) -> Unit = {}) {
    val resources = LocalResources.current
    val literal = remember(resources) { ManualSearchTopics.catalog(resources) as? ManualCatalog.Ready }
    val search = remember(literal) {
        literal?.let { ManualSynonymTopics.fromLiteral(it) as? ManualSynonymCatalog.Ready }
    }
    Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
        if (literal == null || search == null) {
            // Never an empty search standing in for a broken one: say so and keep every topic readable. A navigation
            // request is still taken, so it cannot open anything later.
            request?.let { asked -> LaunchedEffect(asked) { onRequestTaken(asked) } }
            if (embedded) Copy(stringResource(R.string.manual_search_unavailable), theme, color = ColorRole.ACCENT)
            else Panel(theme) {
                Copy(stringResource(R.string.manual_search_unavailable), theme, color = ColorRole.ACCENT)
            }
            ManualTopicsPanel(theme, embedded = embedded)
        } else SearchablePane(theme, reading, literal.index.topics, search.search, request, onRequestTaken,
            embedded, onOpenTopicTitle, onTyping, onOpenTopic)
    }
}

/**
 * Hears the Manual page's own scroll owner (baseline 178C2): a seam for native tests that move the real page
 * programmatically. Production provides none.
 */
internal val LocalManualReadingProbe = staticCompositionLocalOf<((ManualReading) -> Unit)?> { null }

/** A place as saved with the activity: query, selection, reading anchor, open topic, article and result anchors. */
internal val PlaceSaver = listSaver<ManualPlace, Any?>(
    save = {
        listOf(it.query, it.selected, it.reading?.topic, it.reading?.fraction, it.open, it.article?.fraction,
            it.results?.topic, it.results?.fraction)
    },
    restore = {
        val open = it[4] as String?
        ManualPlace(it[0] as String, it[1] as String?,
            (it[2] as String?)?.let { topic -> ManualAnchor(topic, it[3] as Int) }, open,
            open?.let { topic -> (it[5] as Int?)?.let { fraction -> ManualAnchor(topic, fraction) } },
            (it[6] as String?)?.let { topic -> ManualAnchor(topic, it[7] as Int) })
    },
)

@Composable
private fun SearchablePane(theme: Theme, reading: ManualReading, topics: List<ManualTopic>,
    search: ManualSynonymSearch, request: ManualTopicRequest?, onRequestTaken: (ManualTopicRequest) -> Unit,
    embedded: Boolean = false, onOpenTopicTitle: (String?) -> Unit = {}, onTyping: (Boolean) -> Unit = {},
    onOpenTopic: (String?) -> Unit = {}) {
    val context = LocalContext.current
    val provided = LocalManualPlaceKeeper.current
    val probe = LocalManualReadingProbe.current
    SideEffect { probe?.invoke(reading) }
    val keeper = remember(provided) { provided ?: ManualPlaceKeeper.shared(context) }
    val saved = rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf(ManualPlace()) }
    val recreated = rememberSaveable { mutableStateOf(false) }
    val pane = remember(keeper, reading, topics) { SearchPlace(keeper, reading, topics, saved, recreated) }
    val place = pane.place
    val answer = remember(place.query, search) { search.search(place.query) }
    val view = ManualPlaceRules.view(place, answer)
    val found = (answer as? ManualSearchResult.Matches)?.topics.orEmpty()
    val showsList = view == ManualView.Results || view == ManualView.NoResults
    val listed = if (showsList) found.ifEmpty { topics } else emptyList()
    SideEffect { pane.anchors.listed = listed.map { it.id } }
    SideEffect {
        val openId = place.open.takeIf { view == ManualView.Article }
        onOpenTopic(openId)
        onOpenTopicTitle(openId?.let { id -> topics.firstOrNull { it.id == id }?.title })
    }
    // The reader's own press, wheel, key or scroll makes a remembered place still being read obsolete, synchronously.
    DisposableEffect(pane, reading) {
        val listener = pane::readerActed
        reading.onReader = listener
        onDispose { if (reading.onReader === listener) reading.onReader = null }
    }
    LaunchedEffect(pane) { pane.restore() }
    LaunchedEffect(pane, view, pane.restored) { pane.follow(view) }
    // A navigation request (baseline 248), seen first now: the reader's movement count at this moment is its baseline.
    // Only once the remembered place is restored is it taken, once, and opened through the ordinary open (keeper,
    // anchors, Back to the place before), and only when it names a current shipped topic and the reader has not acted
    // since. Otherwise nothing changes: the prior place stays as it was. At that moment it must also still be the
    // shell's current request, read live (baseline 248 C1): a replaced or cleared request never opens anything.
    val acted = remember(pane, request) { pane.readerActs }
    val liveRequest by rememberUpdatedState(request)
    LaunchedEffect(pane, request, pane.restored) {
        val asked = request ?: return@LaunchedEffect
        if (!pane.restored) return@LaunchedEffect
        onRequestTaken(asked)
        val current = liveRequest === asked && pane.readerActs == acted && topics.any { it.id == asked.topicId }
        if (current) pane.open(asked.topicId)
    }
    BackHandler(enabled = place.open != null) { pane.back() }

    val keep by keeper.keep.collectAsState()
    val status = pane.visibleStatus(keep.status)
    val notice by keeper.notice.collectAsState()
    val searchBody: @Composable () -> Unit = {
        // The band with the place's captions under it, spaced as the panel spaces them (baseline 546).
        Column {
            SearchBand(theme, place.query, status, reading, onQuery = pane::type, onClear = pane::clear,
                onTyping = onTyping)
            PlaceCaption(theme, reading, status,
                notice.takeIf { pane.noticeShown } ?: ManualRestoreNotice.None)
        }
        when (view) {
            ManualView.Reading -> if (embedded) {
                Box(Modifier.fillMaxWidth().height(1.dp)
                    .background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.18f)))
            }
            ManualView.TooLong -> Copy(stringResource(R.string.manual_too_long), theme, color = ColorRole.ACCENT)
            ManualView.InvalidQuery -> Copy(stringResource(R.string.manual_invalid), theme, color = ColorRole.ACCENT)
            ManualView.Results, ManualView.NoResults ->
                Found(theme, place, found, listed, Returning(pane.backs, reading), pane.anchors::row, pane::open)
            ManualView.Article -> topics.firstOrNull { it.id == place.open }?.let { topic ->
                Article(theme, topic, found.isNotEmpty(), { pane.anchors.article(topic.id, it) }, pane::back)
            }
        }
    }
    if (embedded) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) { searchBody() }
    } else Panel(theme) { searchBody() }
    if (view == ManualView.Reading) {
        ManualTopicsPanel(theme, embedded = embedded) { position, coordinates ->
            pane.anchors.topic(position, coordinates)
        }
    }
    if (embedded) Spacer(Modifier.height(12.dp))
}

/**
 * The search pane's place and how the reader changes it (baselines 178 and 178C1). Every change first makes any
 * restore still reading obsolete and cancels a waiting position or anchor, then is kept once the stored place was
 * restored; before that, the restore decides. A restore shows passively: it sets the place and asks for its anchor,
 * nothing else. Each change of view asks for the anchor of the view it shows: Back the result list's own place (or
 * the reading page's), Clear the reading page's, opening a topic its top.
 */
private class SearchPlace(
    private val keeper: ManualPlaceKeeper,
    private val reading: ManualReading,
    topics: List<ManualTopic>,
    saved: MutableState<ManualPlace>,
    recreatedState: MutableState<Boolean>,
) {
    private val facts = ManualCatalogFacts(MANUAL_CONTENT_REVISION, topics.map { it.id })
    private var recreated by recreatedState
    var place by saved
        private set
    val anchors = ManualAnchors(topics.map { it.id }, reading::measured)
    var restored by mutableStateOf(false)
        private set

    /**
     * The reader's consumed movement already seen (baseline 180), taken when this place is made, before its
     * asynchronous restore: movement completed while the restore was on its way is still remembered once it is done.
     * Never reset by a change of view.
     */
    private var seenMoves = Snapshot.withoutReadObservation { reading.moves }
    var noticeShown by mutableStateOf(true)
        private set
    var backs by mutableIntStateOf(0)
        private set

    /**
     * How many times the reader has acted on this pane (baseline 248): a navigation request seen before a newer count
     * is older than the reader's own intent and opens nothing. Counted only, never kept.
     */
    var readerActs = 0
        private set

    /** The reader's own intent on the page, told synchronously by [ManualReading]. */
    fun readerActed() {
        readerActs++
        keeper.userActed()
    }

    // The keeper survives navigation. A rejected query belongs to the pane that submitted it,
    // not the valid search restored when the Manual is opened again.
    private var submitted by mutableStateOf(false)

    fun visibleStatus(status: ManualKeepStatus): ManualKeepStatus =
        if (!submitted && status == ManualKeepStatus.NotKeepable) ManualKeepStatus.Idle else status

    private fun submit(continuous: Boolean) {
        submitted = true
        keeper.keep(place, facts, continuous)
    }

    fun change(next: ManualPlace, continuous: Boolean) {
        if (next != place) {
            readerActs++
            keeper.userActed()
            reading.readerMoved()
            noticeShown = false
            place = next
            if (restored) submit(continuous)
        }
    }

    fun type(query: String) = change(ManualPlaceRules.typed(place, query), true)

    fun clear() {
        change(ManualPlaceRules.cleared(place), false)
        anchors.request(reading, place)
    }

    fun open(topic: String) {
        change(ManualPlaceRules.opened(place, topic), false)
        anchors.requestTop(reading, topic)
    }

    fun back() {
        ManualPlaceRules.back(place)?.let {
            change(it, false)
            anchors.request(reading, place)
            backs++
        }
    }

    suspend fun restore() {
        if (recreated) {
            // The activity's own saved place is this session's newest intent; it is kept again, never replaced.
            submit(false)
        } else {
            recreated = true
            when (val found = keeper.restore(facts)) {
                is ManualRestored.Place -> place = found.place
                is ManualRestored.Contents -> place = ManualPlace(query = found.query)
                ManualRestored.FirstUse -> Unit
                ManualRestored.Superseded -> submit(false)
                // The stored place is unknown, never empty: nothing is written until the reader's own newer change.
                ManualRestored.Unavailable -> Unit
            }
        }
        anchors.request(reading, place)
        restored = true
    }

    /**
     * Remembers where the reader is in the [view] showing, only from the reader's own consumed movement (baselines
     * 178C1, 178C2 and 180): the page really moved by a drag, fling, accessibility scroll or focus reveal, outside the
     * app's own reveal, since the last movement seen. A press, wheel or key that moves nothing, a scroll merely in
     * progress, and a programmatic or transient change (scroll-to, an animation, an anchor applied, a layout clamp)
     * are never taken, and nothing is taken while a position or anchor waits. Each movement is counted after it is
     * applied, so the last one seen is the settled position.
     */
    suspend fun follow(view: ManualView) {
        if (!restored) return
        snapshotFlow { reading.scroll.value to reading.moves }
            .collect { (_, moves) ->
                val readerMoved = moves != seenMoves
                seenMoves = moves
                val taken = if (readerMoved && reading.settled) anchors.capture(reading, view, place.open) else null
                val next = taken?.let { ManualPlaceRules.moved(place, it, view) } ?: place
                if (next != place) {
                    place = next
                    submit(true)
                }
            }
    }
}

/** Usable measurement only: attached and with a real height (baseline 178C1). */
private val LayoutCoordinates.usable: Boolean get() = isAttached && size.height > 0

/**
 * Topic-relative anchors (baselines 178 and 178C1): each topic's, each listed result row's and the open article's
 * placed coordinates, read against the Manual's real scrolling viewport. A place is taken only from usable layout, and
 * restored only by asking [ManualReading] to apply it once the very topic or row it names is measured; the article's
 * coordinates count only for the topic they were measured for.
 */
internal class ManualAnchors(private val ids: List<String>, private val measured: () -> Unit = {},
    private val resultsPrefixId: String? = null) {
    private val topics = arrayOfNulls<LayoutCoordinates>(ids.size)
    private val rows = mutableMapOf<String, LayoutCoordinates>()
    private var article: Pair<String, LayoutCoordinates>? = null

    /** The result rows shown now, top to bottom; empty when no list is shown. */
    var listed: List<String> = emptyList()

    // Each placement is told on (baseline 180), so an anchor waiting for exactly this layout gets its pre-draw.
    fun topic(position: Int, coordinates: LayoutCoordinates) {
        if (position in topics.indices) topics[position] = coordinates
        measured()
    }

    fun row(id: String, coordinates: LayoutCoordinates) {
        rows[id] = coordinates
        measured()
    }

    private val firstResult get() = listed.firstOrNull()?.let(rows::get)?.takeIf { it.usable }

    fun article(topic: String, coordinates: LayoutCoordinates) {
        article = topic to coordinates
        measured()
    }

    /** Where the viewport's top falls in the [view] showing: in which topic or row, and how far into its height. */
    fun capture(reading: ManualReading, view: ManualView, open: String?): ManualAnchor? {
        val viewport = reading.viewport?.takeIf { it.usable } ?: return null
        val body = article?.takeIf { (topic, coordinates) -> topic == open && coordinates.usable }?.second
        return when (view) {
            ManualView.Article -> body?.let { ManualAnchor(checkNotNull(open), fraction(viewport, it)) }
            ManualView.Reading -> within(viewport, ids, ids.indices.map { topics[it] })
            ManualView.Results, ManualView.NoResults -> resultsPrefixId?.let {
                captureHelpResultsPrefix(it, reading, viewport, firstResult)
            } ?: within(viewport, listed, listed.map { rows[it] })
            ManualView.TooLong, ManualView.InvalidQuery -> null
        }
    }

    /** Taken only when every one of [order] is usable: the first whose bottom is below the viewport's top. */
    private fun within(viewport: LayoutCoordinates, order: List<String>,
        placed: List<LayoutCoordinates?>): ManualAnchor? {
        val usable = placed.filterNotNull().filter { it.usable }
        if (order.isEmpty() || usable.size != order.size) return null
        val first = usable.indexOfFirst { top(viewport, it) + it.size.height > 0 }.takeIf { it >= 0 }
            ?: usable.lastIndex
        return ManualAnchor(order[first], fraction(viewport, usable[first]))
    }

    /**
     * Restores [place]'s anchor for the view it will show, once that layout is usable: the article's own, the reading
     * page's, or the result list's. The first topic or row at its very start is the page's own start, search band
     * included; a result anchor on a row no longer listed returns to the list's start.
     */
    fun request(reading: ManualReading, place: ManualPlace) {
        val open = place.open
        val inReading = place.reading
        when {
            open != null -> place.article?.let { at -> reading.requestAnchor {
                wanted(reading, article?.takeIf { it.first == open }?.second, at)
            } }
            place.query.isBlank() -> inReading?.let { at ->
                val position = ids.indexOf(at.topic)
                if (position > 0 || (position == 0 && at.fraction > 0)) {
                    reading.requestAnchor { wanted(reading, topics[position], at) }
                }
            }
            else -> requestResults(reading, place.results)
        }
    }

    /** Resource lists keep their own row anchor even when no search words are entered. */
    fun requestResults(reading: ManualReading, anchor: ManualAnchor?) = reading.requestAnchor {
        if (anchor != null && anchor.topic == resultsPrefixId && listed.isNotEmpty()) {
            val viewport = reading.viewport?.takeIf { it.usable } ?: return@requestAnchor null
            return@requestAnchor helpResultsPrefixExtent(viewport, reading, firstResult)?.let {
                val position = (it.coerceAtLeast(0) * (anchor.fraction.toFloat() / ManualPlaces.WHOLE)).toInt()
                reading.above.positionWithCaption(position)
            }
        }
        val at = anchor?.takeIf { it.topic in listed && !(it.topic == listed.first() && it.fraction == 0) }
        if (at != null) wanted(reading, rows[at.topic], at)
        else 0.takeIf { listed.isEmpty() || rows[listed.first()]?.usable == true }
    }

    /** An article just opened starts at its own top, once that very topic is measured. */
    fun requestTop(reading: ManualReading, topic: String) =
        reading.requestAnchor {
            wanted(reading, article?.takeIf { it.first == topic }?.second, ManualAnchor(topic, 0))
        }

    private fun wanted(reading: ManualReading, coordinates: LayoutCoordinates?, at: ManualAnchor): Int? {
        val viewport = reading.viewport?.takeIf { it.usable && coordinates?.usable == true } ?: return null
        val placed = checkNotNull(coordinates)
        return (reading.scroll.value + top(viewport, placed) + placed.size.height * at.fraction / ManualPlaces.WHOLE)
            .toInt()
    }

    private fun top(viewport: LayoutCoordinates, coordinates: LayoutCoordinates) =
        viewport.localPositionOf(coordinates, Offset.Zero).y

    private fun fraction(viewport: LayoutCoordinates, coordinates: LayoutCoordinates): Int =
        (-top(viewport, coordinates) * ManualPlaces.WHOLE / coordinates.size.height).toInt()
            .coerceIn(0, ManualPlaces.WHOLE)
}

/**
 * The search field's text style (baseline 178C1): the theme's own BODY typography, weight, size and ink, exactly as
 * body text is drawn, so a bundled or imported theme's face reaches the field (INV-80).
 */
internal fun manualFieldStyle(theme: Theme): TextStyle {
    val type = theme.typography(TypeRole.BODY)
    return TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.BODY).sp,
        fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight))
}

// Keep the IME edit buffer independent of search-result recompositions. Only an external
// change (Clear or a restored place) should replace the keyboard's live composing range.
private class ManualQueryBuffer(initial: String) {
    val field = TextFieldState(initial)
    private var sent = initial
    private var rendered = initial

    fun sync(query: String) {
        // An unrelated recomposition can still carry the preceding search result.
        if (query == rendered) return
        rendered = query
        if (query == sent) return
        sent = query
        if (field.text.toString() != query) field.setTextAndPlaceCursorAtEnd(query)
    }

    suspend fun observe(send: (String) -> Unit) {
        snapshotFlow { field.text.toString() }.collect { next ->
            if (next != sent) {
                sent = next
                send(next)
            }
        }
    }
}

/** The search field, with Clear once words are typed. The keyboard opens only when asked (INV-307); no microphone. */
@Composable
internal fun SearchBand(theme: Theme, query: String, status: ManualKeepStatus, reading: ManualReading,
    onQuery: (String) -> Unit, onClear: () -> Unit,
    modifier: Modifier = Modifier,
    label: Int = R.string.manual_search_name, hint: Int = R.string.manual_search_hint,
    onTyping: (Boolean) -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    val entry = rememberKeyboardOnRequest()
    val edits = remember(reading) { ManualQueryBuffer(query) }
    val send by rememberUpdatedState(onQuery)
    LaunchedEffect(edits) { edits.observe { send(it) } }
    SideEffect { edits.sync(query) }
    val typingChanged by rememberUpdatedState(onTyping)
    SideEffect { typingChanged(entry.typing) }
    DisposableEffect(Unit) { onDispose { typingChanged(false) } }
    val imeReveal = rememberManualImeReveal1205(entry, reading, query)
    val keyboard = LocalSoftwareKeyboardController.current
    val name = stringResource(label)
    val waiting = status == ManualKeepStatus.Queued || status == ManualKeepStatus.Pending
    val state = stringResource(if (waiting) R.string.manual_place_pending else R.string.manual_place_kept)
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.onSizeChanged(rememberManualFloorListener(ROLE_BAND))
        .fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp)
        .background(theme.ink(ColorRole.INSET), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, outline(theme, focused), shape)
        .semantics { if (waiting || status == ManualKeepStatus.Kept) stateDescription = state }
        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // The field's activation host fills the band's own compact height (baseline 180), not only its text line.
        Box(Modifier.weight(1f).defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp)
            .manualOwnReveal(reading).bringIntoViewRequester(imeReveal)
            .onFocusChanged {
                focused = it.isFocused || entry.typing
                reading.observe { focus("host", it.isFocused) } // passive, isolated evidence (baseline 188 C1)
            }.keyboardHost(entry),
            contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Copy(stringResource(hint), theme, color = ColorRole.MUTED)
            // The field's own reveals are the app's own page movement, never the reader's (baseline 186).
            BasicTextField(edits.field, Modifier.fillMaxWidth().keyboardField(entry)
                .onFocusChanged {
                    focused = it.isFocused
                    reading.observe { focus("field", it.isFocused) } // passive, isolated evidence (baseline 188 C1)
                }.semantics { contentDescription = name }, lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = manualFieldStyle(theme),
                cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { keyboard?.hide() })
        }
        if (query.isNotEmpty()) FloorTarget(ROLE_CLEAR) {
            Box(Modifier.defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp)
                .clickable(role = Role.Button, onClick = onClear).padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center) {
                Copy(stringResource(R.string.browser_clear), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600)
            }
        }
    }
}

/**
 * The remembered place's state in words: quiet while waiting, plain when it could not be kept or read. They appear
 * and leave by themselves above the reader's place, so they are one region the page keeps from moving the text being
 * read ([manualAboveReader], baseline 546). The panel's gap above each caption is the region's own (top padding, then
 * its spacing), so the region takes no space at all when it says nothing, and the page looks exactly as before.
 */
@Composable
internal fun PlaceCaption(theme: Theme, reading: ManualReading, status: ManualKeepStatus, notice: ManualRestoreNotice) {
    val noticed = noticeText(notice)
    val stated = statusText(status, notice)
    val gap = theme.metric(MetricRole.GAP).dp
    Column(Modifier.manualAboveReader(reading).padding(top = if (noticed != null || stated != null) gap else 0.dp),
        verticalArrangement = Arrangement.spacedBy(gap)) {
        noticed?.let {
            FloorTarget(ROLE_NOTICE) { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        }
        stated?.let {
            val waiting = status == ManualKeepStatus.Queued || status == ManualKeepStatus.Pending
            FloorTarget(ROLE_STATUS) {
                Copy(stringResource(it), theme, MetricRole.CAPTION, if (waiting) ColorRole.MUTED else ColorRole.ACCENT)
            }
        }
    }
}

/** How many explicit Backs there have been, and the reading whose anchor must settle before focus returns. */
private class Returning(val backs: Int, val reading: ManualReading)

/** Results in the engine's own order, or, when nothing matches, every topic to open instead. */
@Composable
private fun Found(theme: Theme, place: ManualPlace, found: List<ManualTopic>, listed: List<ManualTopic>,
    returning: Returning, measured: (String, LayoutCoordinates) -> Unit, onOpen: (String) -> Unit) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    // This list's own rows, coordinates and focus alike (baseline 186 C1); retired when the list is replaced.
    val list = rememberManualListGeneration(listed.map { it.id })
    if (found.isNotEmpty()) FloorTarget(ROLE_COUNT) {
        Copy(pluralStringResource(R.plurals.manual_results, found.size, numbers.format(found.size)), theme,
            MetricRole.CAPTION, ColorRole.FOCUS)
    } else {
        FloorTarget(ROLE_NO_RESULTS) { Copy(stringResource(R.string.manual_no_results, place.query), theme) }
        FloorTarget(ROLE_NO_RESULTS_HINT) {
            Copy(stringResource(R.string.manual_no_results_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
    listed.forEach { topic ->
        TopicRow(theme, topic, if (found.isEmpty()) null else ManualSnippets.of(topic.body, place.query),
            Modifier.manualListRow(list, topic.id) { measured(topic.id, it) }) {
            onOpen(topic.id)
        }
    }
    // Only an explicit Back returns to the result it left, once the list's own place is back; a restore or a late
    // search never takes focus. The reveal is the app's own page movement (baseline 186), so it never replaces the
    // list's own remembered place, and the reader's scrolling during it is the reader's from its first delta: the
    // reader pre-empts it, and focus then never moves. It is bound to the list it began on (baseline 186 C1): once
    // that list is replaced, even by one listing the same topic, or leaves, the reveal neither moves nor focuses
    // again. A genuinely newer explicit Back starts a new reveal on the list then shown.
    LaunchedEffect(returning.backs) {
        val selected = place.selected?.takeIf { returning.backs > 0 } ?: return@LaunchedEffect
        val reading = returning.reading
        snapshotFlow { reading.anchorPending }.first { !it }
        reading.revealSelected(list, selected)
    }
}

/** One result or topic: one target, its title and, for a result, the sentence that matched. */
@Composable
private fun TopicRow(theme: Theme, topic: ManualTopic, snippet: ManualSnippet?, modifier: Modifier,
    onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val name = stringResource(R.string.manual_open_topic, topic.title)
    // Its whole activation bounds are one floor target (baseline 180C2), never its title alone.
    Column(modifier.onSizeChanged(rememberManualFloorListener(ROLE_ROW + topic.id))
        .fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .onFocusChanged { focused = it.isFocused }
        .border(theme.metric(MetricRole.OUTLINE).dp, outline(theme, focused), shape)
        .clickable(role = Role.Button, onClickLabel = name, onClick = onOpen)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Copy(topic.title, theme, color = ColorRole.ACCENT, weight = 600)
        snippet?.let { SnippetText(theme, it) }
    }
}

/** The snippet in the caption style, its matched words in the body face's semibold (style only). */
@Composable
private fun SnippetText(theme: Theme, snippet: ManualSnippet) {
    val type = theme.typography(TypeRole.BODY)
    val strong = type.copy(weight = STRONG)
    val text = remember(snippet, theme) {
        AnnotatedString.Builder(snippet.text).apply {
            snippet.words.forEach {
                addStyle(SpanStyle(fontFamily = fontFamily(strong), fontWeight = FontWeight(STRONG),
                    color = theme.ink(ColorRole.TEXT)), it.first, it.last + 1)
            }
        }.toAnnotatedString()
    }
    BasicText(text, style = TextStyle(color = theme.ink(ColorRole.MUTED),
        fontSize = theme.metric(MetricRole.CAPTION).sp, fontFamily = fontFamily(type),
        fontWeight = FontWeight(type.weight)))
}

/** One topic, read whole, with Back to the words that found it. */
@Composable
private fun Article(theme: Theme, topic: ManualTopic, matched: Boolean, measured: (LayoutCoordinates) -> Unit,
    onBack: () -> Unit) {
    // Back names where it goes: the results that found the topic, or every topic when nothing matched.
    val back = if (matched) R.string.manual_back_to_results else R.string.manual_back_to_topics
    FloorTarget(ROLE_BACK) { Action(stringResource(back), theme, action = onBack) }
    Column(Modifier.onGloballyPositioned(measured),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
        FloorTarget(ROLE_ARTICLE_TITLE) { Copy(topic.title, theme, MetricRole.HEAD, ColorRole.ACCENT) }
        Copy(topic.body, theme)
    }
}

/**
 * [content], measured whole as one of the Manual's floor targets under [role] (baseline 180C2), for as long as it
 * is shown; the wrapping box takes exactly its content's size and changes no layout.
 */
@Composable
private fun FloorTarget(role: String, content: @Composable () -> Unit) {
    Box(Modifier.onSizeChanged(rememberManualFloorListener(role))) { content() }
}

// The floor targets' stable roles (baseline 180C2): never a label, so a language change replaces them in place.
private const val ROLE_BAND = "band"
private const val ROLE_CLEAR = "clear"
private const val ROLE_NOTICE = "caption:notice"
private const val ROLE_STATUS = "caption:status"
private const val ROLE_COUNT = "caption:count"
private const val ROLE_NO_RESULTS = "noresults:text"
private const val ROLE_NO_RESULTS_HINT = "noresults:hint"
private const val ROLE_ROW = "row:"
private const val ROLE_BACK = "back"
private const val ROLE_ARTICLE_TITLE = "article:title"

/** A focusable band's outline: the focus colour while focused, else the quiet muted one. */
private fun outline(theme: Theme, focused: Boolean) = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.MUTED)

/** The weight of matched snippet words: the bundled body face's semibold. */
private const val STRONG = 600
