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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Resources are mounted only in their own book section; no index or store opens during ordinary startup. */
@Composable
internal fun HelpResourcesPane(theme: Theme, active: Boolean, onActive: () -> Unit, onInputActive: () -> Unit,
    embedded: Boolean = false, categoryRequest: HelpResourceCategoryRequest? = null,
    onCategoriesLoaded: (List<ManualDeckEntry>) -> Unit = {},
    onActiveCategoryChanged: (String?, String?) -> Unit = { _, _ -> },
    onInstructions: () -> Unit) {
    val assets = LocalContext.current.assets
    var loaded by remember(assets) { mutableStateOf<HelpResourcesLoad?>(null) }
    val reading = rememberManualReading()
    LaunchedEffect(assets) { loaded = HelpResourcesJson.load(assets) }
    LaunchedEffect(loaded) {
        val ready = loaded as? HelpResourcesLoad.Ready ?: return@LaunchedEffect
        onCategoriesLoaded(ready.catalog.categories.map { ManualDeckEntry(it.id, it.title) })
    }
    // Loading and recovery are not measurements of the saved article.
    val viewport = if (loaded is HelpResourcesLoad.Ready) Modifier.manualReading(reading)
        else Modifier.verticalScroll(rememberScrollState())
    val paddingModifier = if (embedded) Modifier.padding(horizontal = 20.dp, vertical = 10.dp) else Modifier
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
    HelpResourceContents(theme, content, status.status, notice, modifier, embedded) {
        val began = it && !typing
        typing = it
        if (began) onInputActive()
    }
}

/** Registers the original gesture and owned-key paths without adding a focus target or changing their lifetimes. */
@Composable
private fun Modifier.helpResourceBackModifier(frame: HelpResourceFrame, active: Boolean, typing: Boolean,
    actions: HelpResourceActions, typingNow: () -> Boolean): Modifier {
    BackHandler(enabled = active && !typing) { actions.owned(frame, actions.back) }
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
    notice: ManualRestoreNotice, modifier: Modifier, embedded: Boolean, onTyping: (Boolean) -> Unit) {
    val model = content.model
    val view = content.view
    val reading = content.reading
    val frame = content.frame
    val rows = content.rows
    val actions = content.actions
    Column(modifier, verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        if (view.resource == null) {
            if (embedded) {
                SearchBand(theme, view.place.query, status, reading, model::type, model::clear,
                    R.string.help_resources_search, R.string.help_resources_search_hint, onTyping = onTyping)
                PlaceCaption(theme, reading, status, notice)
                Box(Modifier.fillMaxWidth().height(1.dp)
                    .background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.18f)))
            } else Panel(theme) {
                SearchBand(theme, view.place.query, status, reading, model::type, model::clear,
                    R.string.help_resources_search, R.string.help_resources_search_hint, onTyping = onTyping)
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
        Copy(view.title ?: stringResource(R.string.help_resources), theme, MetricRole.HEAD, ColorRole.ACCENT)
        if (!view.home) OwnedAction(stringResource(R.string.help_resources_back), theme, frame) {
            actions.owned(it, actions.back)
        }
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
            verticalArrangement = Arrangement.spacedBy(theme.tight())) { inner() }
    } else Panel(theme) { inner() }
}

@Composable
private fun HelpResourceArticle(theme: Theme, catalog: HelpResourcesCatalog, resource: HelpResource,
    frame: HelpResourceFrame, actions: HelpResourceActions, onLayoutReady: (Boolean) -> Unit) {
    val context = LocalContext.current
    val host = LocalView.current
    var message by remember(frame) { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        HelpResourceDetail(theme, resource, frame) { token, youtube -> actions.owned(token) {
            actions.hideInput()
            message = helpResourceOpenMessage(HelpResourceLaunch.open(context, catalog, resource, youtube), youtube)
        } }
        HelpResourceCompanionActions(theme, frame, onLayoutReady,
            onUnavailable = { token -> actions.owned(token) { message = R.string.help_resources_companion_failed } }
        ) { token, pair, settings -> actions.owned(token) {
            val source = host.display?.displayId
            val opened = source != null && HelpResourceDisplays.open(context, catalog, resource, pair, source, settings)
            message = if (opened) R.string.help_resources_companion_requested
                else R.string.help_resources_companion_failed
        } }
        message?.let { Copy(stringResource(it), theme, color = ColorRole.ACCENT) }
    }
}

private fun helpResourceOpenMessage(result: HelpResourceLaunchResult, youtube: Boolean): Int = when (result) {
    HelpResourceLaunchResult.REQUESTED ->
        if (youtube) R.string.help_resources_cast_hint else R.string.help_resources_return_hint
    HelpResourceLaunchResult.REFUSED -> R.string.help_resources_open_failed
    HelpResourceLaunchResult.YOUTUBE_UNAVAILABLE -> R.string.help_resources_youtube_missing
}
