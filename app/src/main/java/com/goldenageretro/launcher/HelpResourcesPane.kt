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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/** Stable live search holder hosted in the dual-screen Manual top header bar without triggering recomposition loops. */
@androidx.compose.runtime.Stable
internal class HelpResourceHeaderSearch(
    val reading: ManualReading,
    initialQuery: String,
    initialStatus: ManualKeepStatus,
    onQuery: (String) -> Unit,
    onClear: () -> Unit,
    onTyping: (Boolean) -> Unit,
) {
    var query by mutableStateOf(initialQuery)
    var status by mutableStateOf(initialStatus)
    var onQuery: (String) -> Unit = onQuery
    var onClear: () -> Unit = onClear
    var onTyping: (Boolean) -> Unit = onTyping
}

/** Resources are mounted only in their own book section; no index or store opens during ordinary startup. */
@Composable
internal fun HelpResourcesPane(theme: Theme, active: Boolean, onActive: () -> Unit, onInputActive: () -> Unit,
    embedded: Boolean = false, categoryRequest: HelpResourceCategoryRequest? = null,
    onCategoriesLoaded: (List<ManualDeckEntry>) -> Unit = {},
    onActiveCategoryChanged: (String?, String?) -> Unit = { _, _ -> },
    inlineHeaderSearch: Boolean = false,
    onHeaderSearchChanged: (HelpResourceHeaderSearch?) -> Unit = {},
    onInstructions: () -> Unit) {
    val assets = LocalContext.current.assets
    var loaded by remember(assets) { mutableStateOf<HelpResourcesLoad?>(null) }
    val reading = rememberManualReading()
    LaunchedEffect(assets) { loaded = HelpResourcesJson.load(assets) }
    LaunchedEffect(loaded) {
        val ready = loaded as? HelpResourcesLoad.Ready ?: return@LaunchedEffect
        onCategoriesLoaded(ready.catalog.categories.map { ManualDeckEntry(it.id, it.title) })
    }
    DisposableEffect(Unit) { onDispose { onHeaderSearchChanged(null) } }
    // Loading and recovery are not measurements of the saved article.
    val viewport = if (loaded is HelpResourcesLoad.Ready) Modifier.manualReading(reading)
        else Modifier.verticalScroll(rememberScrollState())
    val paddingModifier = if (embedded) Modifier.padding(horizontal = 18.dp, vertical = 6.dp) else Modifier
    Box(Modifier.fillMaxSize().then(viewport).then(paddingModifier)) {
        when (val found = loaded) {
            null -> if (embedded) Copy(stringResource(R.string.help_resources_loading), theme)
                else Panel(theme) { Copy(stringResource(R.string.help_resources_loading), theme) }
            HelpResourcesLoad.Unavailable -> {
                val unavailableBody: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                        Copy(stringResource(R.string.help_resources_unavailable), theme)
                        Action(stringResource(R.string.help_instructions), theme, action = onInstructions)
                    }
                }
                if (embedded) unavailableBody() else Panel(theme) { unavailableBody() }
            }
            is HelpResourcesLoad.Ready ->
                ReadyResources(theme, found.catalog, reading, active, embedded, categoryRequest,
                    inlineHeaderSearch, onHeaderSearchChanged,
                    onActive, onInputActive, onActiveCategoryChanged, onInstructions)
        }
    }
}

private class HelpResourceActions(val owned: (Any, () -> Unit) -> Unit,
    val back: () -> Unit, val hideInput: () -> Unit, val open: (HelpResource) -> Unit)

/** References for rendering only; all remembered state and action ownership remain in ReadyResources. */
private class HelpResourceContent(val model: HelpResourcePlace, val view: HelpResourceView,
    val reading: ManualReading, val frame: HelpResourceFrame, val rows: HelpResourceRows,
    val actions: HelpResourceActions)

@Composable
private fun ReadyResources(theme: Theme, catalog: HelpResourcesCatalog, reading: ManualReading, active: Boolean,
    embedded: Boolean, categoryRequest: HelpResourceCategoryRequest?,
    inlineHeaderSearch: Boolean,
    onHeaderSearchChanged: (HelpResourceHeaderSearch?) -> Unit,
    onActive: () -> Unit, onInputActive: () -> Unit,
    onActiveCategoryChanged: (String?, String?) -> Unit, onInstructions: () -> Unit) {
    val context = LocalContext.current
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val keeper = remember(context.applicationContext) { HelpResourcePlaces.shared(context) }
    val saved = rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf(ManualPlace()) }
    val known = rememberSaveable { mutableStateOf(false) }
    val model = remember(keeper, catalog, saved, known) { HelpResourcePlace(keeper, catalog, saved, known) }
    val place = model.place
    val answer = remember(place.query, catalog) { catalog.search(place.query) }
    val view = HelpResourceView(catalog, place, model.category, model.device, answer)
    SideEffect { onActiveCategoryChanged(view.category, view.title) }
    LaunchedEffect(categoryRequest?.nonce) {
        val req = categoryRequest ?: return@LaunchedEffect
        keyboard?.hide()
        focus.clearFocus()
        if (req.categoryId == null) model.resetHome() else model.choose(req.categoryId)
    }
    val viewKey = remember(catalog, model.category, model.device, place.query, place.open) { Any() }
    val frame = remember(theme, viewKey, active) { HelpResourceFrame(viewKey, active) }
    val current = rememberUpdatedState(frame)
    val rows = rememberHelpResourceRows(model, view, reading, frame, current)
    var typing by remember { mutableStateOf(false) }
    val status by keeper.keep.collectAsState()
    val notice by keeper.notice.collectAsState()
    fun owned(token: Any, action: () -> Unit) {
        if (frame.owns(token, current.value, host, lifecycle)) {
            onActive()
            action()
        }
    }
    fun hideInput() { keyboard?.hide(); focus.clearFocus() }
    fun back() {
        hideInput()
        if (!model.back()) onInstructions()
    }
    val actions = HelpResourceActions(::owned, ::back, ::hideInput) { row ->
        rows.anchors.capture(reading, ManualView.Results, null)?.let { model.moved(it, false) }
        hideInput()
        model.open(row)
    }
    val modifier = Modifier.helpResourceBackModifier(frame, active, typing, actions) { typing }
    val content = HelpResourceContent(model, view, reading, frame, rows, actions)
    val onTypingChange: (Boolean) -> Unit = {
        val began = it && !typing
        typing = it
        if (began) onInputActive()
    }
    val headerSearch = remember(reading) {
        HelpResourceHeaderSearch(
            reading = reading,
            initialQuery = view.place.query,
            initialStatus = status.status,
            onQuery = model::type,
            onClear = model::clear,
            onTyping = onTypingChange,
        )
    }
    val showHeaderSearch = inlineHeaderSearch && view.resource == null
    SideEffect {
        if (headerSearch.query != view.place.query) headerSearch.query = view.place.query
        if (headerSearch.status != status.status) headerSearch.status = status.status
        headerSearch.onQuery = model::type
        headerSearch.onClear = model::clear
        headerSearch.onTyping = onTypingChange
        onHeaderSearchChanged(if (showHeaderSearch) headerSearch else null)
    }
    HelpResourceContents(theme, content, status.status, notice, modifier, embedded, inlineHeaderSearch, onTypingChange)
}

/** Registers the original gesture and owned-key paths without adding a focus target or changing their lifetimes. */
@Composable
private fun Modifier.helpResourceBackModifier(frame: HelpResourceFrame, active: Boolean, typing: Boolean,
    actions: HelpResourceActions, typingNow: () -> Boolean): Modifier {
    BackHandler(enabled = active) {
        if (typingNow()) actions.hideInput() else actions.owned(frame, actions.back)
    }
    val backInput = rememberHelpResourceBackInput()
    val backOwner = remember(frame, typing) { Any() }
    val backPress = rememberOwnedPress(backOwner) {
        if (active && !typingNow()) actions.owned(frame, actions.back)
    }
    return fillMaxWidth().onPreviewKeyEvent {
        backInput.key(it.nativeKeyEvent, active && !typingNow(), backPress)
    }
}

@Composable
private fun HelpResourceContents(theme: Theme, content: HelpResourceContent, status: ManualKeepStatus,
    notice: ManualRestoreNotice, modifier: Modifier, embedded: Boolean, inlineHeaderSearch: Boolean,
    onTyping: (Boolean) -> Unit) {
    val model = content.model
    val view = content.view
    val reading = content.reading
    val frame = content.frame
    val rows = content.rows
    val actions = content.actions
    Column(modifier, verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        if (view.resource == null) {
            if (embedded && inlineHeaderSearch) {
                PlaceCaption(theme, reading, status, notice)
            } else if (embedded) {
                SearchBand(theme, view.place.query, status, reading, model::type, model::clear,
                    label = R.string.help_resources_search, hint = R.string.help_resources_search_hint,
                    onTyping = onTyping)
                PlaceCaption(theme, reading, status, notice)
                Box(Modifier.fillMaxWidth().height(1.dp)
                    .background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.18f)))
            } else Panel(theme) {
                SearchBand(theme, view.place.query, status, reading, model::type, model::clear,
                    label = R.string.help_resources_search, hint = R.string.help_resources_search_hint,
                    onTyping = onTyping)
                PlaceCaption(theme, reading, status, notice)
            }
        }
        if (view.resource != null) PlaceCaption(theme, reading, status, notice)
        key(frame.viewKey) {
            // Wait for the action group before measuring the panel's total height and normalized anchor.
            val resource = view.resource
            val measured = if (resource != null && rows.articleLayoutReady) {
                Modifier.onGloballyPositioned { coordinates ->
                    rows.anchors.article(resource.navigationId, coordinates)
                    rows.articlePlaced = true
                }
            } else Modifier
            Box(measured) { HelpResourceBody(theme, model, view, frame, rows, actions, embedded) }
        }
        Copy(stringResource(R.string.help_resources_external), theme, MetricRole.CAPTION, ColorRole.MUTED)
        Copy(stringResource(R.string.help_resources_notice), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (embedded) Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun HelpResourceBody(theme: Theme, model: HelpResourcePlace, view: HelpResourceView,
    frame: HelpResourceFrame, rows: HelpResourceRows, actions: HelpResourceActions, embedded: Boolean) {
    val inner: @Composable () -> Unit = {
        HelpResourceHeaderStrip(theme, view, frame, actions)
        val resource = view.resource
        when {
            resource != null -> HelpResourceArticle(theme, view.catalog, resource, frame, actions) {
                rows.articleLayoutReady = it
            }
            view.home -> HelpResourceCategories(theme, view, rows, frame) { token, category ->
                actions.owned(token) { model.choose(category) }
            }
            view.devices -> HelpResourceDeviceRows(theme, view.catalog, rows.anchors, frame, rows.focusers) {
                    token, device -> actions.owned(token) { model.chooseDevice(device) }
            }
            else -> HelpResourceMatches(theme, view, rows, frame) { token, row ->
                actions.owned(token) {
                    actions.open(row)
                }
            }
        }
    }
    if (embedded) {
        Column(Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) { inner() }
    } else Panel(theme) { inner() }
}

@Composable
private fun HelpResourceHeaderStrip(
    theme: Theme,
    view: HelpResourceView,
    frame: HelpResourceFrame,
    actions: HelpResourceActions,
) {
    val rootTitle = stringResource(R.string.help_resources)
    val categoryTitle = view.catalog.categories.firstOrNull { it.id == view.category }?.title
    val resourceCategoryTitle = view.resource?.let { res ->
        view.catalog.categories.firstOrNull { it.id == res.category }?.title
    }
    val breadcrumb = buildList {
        add(rootTitle)
        val cat = categoryTitle ?: resourceCategoryTitle
        if (!cat.isNullOrBlank() && cat != view.title) add(cat)
        view.device?.title?.takeIf { it != view.title }?.let { add(it) }
    }.joinToString(" › ")
    val countLabel = when {
        view.resource != null -> null
        view.home -> null
        view.devices -> pluralStringResource(
            R.plurals.help_resources_device_count, view.catalog.devices.size, view.catalog.devices.size,
        )
        else -> pluralStringResource(
            R.plurals.help_resources_item_count, view.matches.size, view.matches.size,
        )
    }
    val shape = RoundedCornerShape(10.dp)
    val bg = theme.ink(ColorRole.INSET).copy(alpha = 0.72f)
    val borderColor = if (view.resource != null) {
        theme.ink(ColorRole.ACCENT).copy(alpha = 0.55f)
    } else {
        theme.ink(ColorRole.FOCUS).copy(alpha = 0.30f)
    }
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        val compactStrip = maxWidth < 520.dp
        if (compactStrip) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (view.resource != null) {
                        ManualGlassBadge(theme, stringResource(R.string.help_resources_reading_badge), accent = true)
                    }
                    if (countLabel != null) {
                        ManualGlassBadge(theme, countLabel, accent = false)
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    if (!view.home) {
                        OwnedAction(stringResource(R.string.help_resources_back), theme, frame, compact = true) {
                            actions.owned(it, actions.back)
                        }
                    }
                }
                Copy(view.title ?: rootTitle, theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 2)
                if (!view.home && breadcrumb.isNotBlank()) {
                    Copy(breadcrumb, theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1, scale = 0.85f)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (view.resource != null) {
                    ManualGlassBadge(theme, stringResource(R.string.help_resources_reading_badge), accent = true)
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.weight(1f, fill = false)) {
                        Copy(view.title ?: rootTitle, theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
                    }
                    if (!view.home && breadcrumb.isNotBlank()) {
                        Copy("· $breadcrumb", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1, scale = 0.85f)
                    }
                }
                if (countLabel != null) {
                    ManualGlassBadge(theme, countLabel, accent = false)
                }
                if (!view.home) {
                    OwnedAction(stringResource(R.string.help_resources_back), theme, frame, compact = true) {
                        actions.owned(it, actions.back)
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpResourceArticle(theme: Theme, catalog: HelpResourcesCatalog, resource: HelpResource,
    frame: HelpResourceFrame, actions: HelpResourceActions, onLayoutReady: (Boolean) -> Unit) {
    val context = LocalContext.current
    val host = LocalView.current
    var message by remember(frame) { mutableStateOf<Int?>(null) }
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.PANEL)
    val cardShape = RoundedCornerShape(12.dp)
    val actionBoxModifier = if (polished) {
        Modifier.fillMaxWidth().clip(cardShape)
            .goldDialogFrame(cardShape, theme.ink(ColorRole.INSET).copy(alpha = 0.86f), borderWidth = 1.6.dp)
            .padding(14.dp)
    } else {
        Modifier.fillMaxWidth().clip(cardShape)
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.82f), cardShape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.35f), cardShape)
            .padding(14.dp)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HelpResourceOverviewCard(theme, resource)
        Column(actionBoxModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ManualGlassBadge(theme, stringResource(R.string.help_resources_actions_badge), accent = true)
            HelpResourceActionButtons(theme, resource, frame) { token, youtube -> actions.owned(token) {
                actions.hideInput()
                val outcome = HelpResourceLaunch.open(context, catalog, resource, youtube)
                if (outcome != HelpResourceLaunchResult.REQUESTED) {
                    HapticFeedbackEngine.emit(host, context, HapticCue.ERROR_INVALID)
                }
                message = helpResourceOpenMessage(outcome, youtube)
            } }
            HelpResourceCompanionActions(theme, frame, onLayoutReady,
                onUnavailable = { token -> actions.owned(token) {
                    HapticFeedbackEngine.emit(host, context, HapticCue.ERROR_INVALID)
                    message = R.string.help_resources_companion_failed
                } }
            ) { token, pair, settings -> actions.owned(token) {
                val source = host.display?.displayId
                val opened = source != null && HelpResourceDisplays.open(context, catalog, resource, pair, source, settings)
                if (!opened) HapticFeedbackEngine.emit(host, context, HapticCue.ERROR_INVALID)
                message = if (opened) R.string.help_resources_companion_requested
                    else R.string.help_resources_companion_failed
            } }
            message?.let { Copy(stringResource(it), theme, color = ColorRole.ACCENT, weight = 600) }
        }
    }
}

private fun helpResourceOpenMessage(result: HelpResourceLaunchResult, youtube: Boolean): Int = when (result) {
    HelpResourceLaunchResult.REQUESTED ->
        if (youtube) R.string.help_resources_cast_hint else R.string.help_resources_return_hint
    HelpResourceLaunchResult.REFUSED -> R.string.help_resources_open_failed
    HelpResourceLaunchResult.YOUTUBE_UNAVAILABLE -> R.string.help_resources_youtube_missing
}
