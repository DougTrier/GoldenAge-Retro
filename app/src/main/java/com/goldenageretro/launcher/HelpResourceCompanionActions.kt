/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/** A completed probe can also confirm that no companion actions are available. */
private class HelpCompanionOffer(val pair: HelpDisplayPair?)

/** Mounted only for an open resource; single-screen startup does no display work. */
@Composable
internal fun HelpResourceCompanionActions(theme: Theme, owner: Any, onLayoutReady: (Boolean) -> Unit,
    onUnavailable: (Any) -> Unit,
    onPress: (Any, HelpDisplayPair, Boolean) -> Unit) {
    val context = LocalContext.current
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var offer by remember(owner, revision) { mutableStateOf<HelpCompanionOffer?>(null) }
    HelpResourceRevisions { revision++ }
    LaunchedEffect(owner, revision) { offer = confirmedHelpOffer(context, host, lifecycle) }
    val shown = offer?.pair
    CompanionActionLayout(theme, offer, onLayoutReady) {
        if (shown == null) return@CompanionActionLayout
        fun request(settings: Boolean) {
            val generation = revision
            scope.launch {
                val source = host.display?.displayId ?: return@launch
                HelpResourceRequests.read(generation, { revision },
                    { HelpResourceDisplays.confirmed(context, source) }) {
                    fresh -> if (fresh == shown) onPress(owner, shown, settings) else onUnavailable(owner)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.MUTED).copy(alpha = 0.24f)))
        ManualGlassBadge(theme, stringResource(R.string.help_resources_dual_screen_badge), accent = false)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OwnedAction(stringResource(R.string.help_resources_companion), theme, owner) { request(false) }
            OwnedAction(stringResource(R.string.help_resources_android_settings), theme, owner) { request(true) }
        }
        Copy(stringResource(R.string.help_resources_companion_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

/** Preserve measured space, with no focus or press targets, while a live offer is checked again. */
@Composable
private fun CompanionActionLayout(theme: Theme, offer: HelpCompanionOffer?, onReady: (Boolean) -> Unit,
    content: @Composable () -> Unit) {
    val density = LocalDensity.current
    var height by remember(theme, density) { mutableIntStateOf(0) }
    SideEffect { onReady(offer != null || height > 0) }
    when {
        offer == null && height > 0 -> Spacer(Modifier.height(with(density) { height.toDp() }))
        offer?.pair != null -> Column(Modifier.onSizeChanged { height = it.height },
            verticalArrangement = Arrangement.spacedBy(theme.tight()), content = { content() })
        offer != null -> SideEffect { height = 0 }
    }
}

/** The same refresh read and foreground checks, kept separate from the request's own generation fence. */
private suspend fun confirmedHelpOffer(context: Context, host: View, lifecycle: Lifecycle): HelpCompanionOffer? {
    val source = host.display?.displayId
    val present = host.isAttachedToWindow && host.hasWindowFocus()
    return if (source != null && present && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        val fresh = HelpResourceDisplays.confirmed(context, source)
        val stillPresent = host.isAttachedToWindow && host.hasWindowFocus()
        if (stillPresent && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) HelpCompanionOffer(fresh)
        else null
    } else null
}

/** Invalidates only pending Help requests; existing lifecycle and display owners remain unchanged. */
@Composable
private fun HelpResourceRevisions(onChanged: () -> Unit) {
    val context = LocalContext.current
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val changed by rememberUpdatedState(onChanged)
    DisposableEffect(context, host, lifecycle) {
        val manager = context.getSystemService(DisplayManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        val panelMode = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) { changed() }
        }
        val watchingPanelMode = try {
            context.contentResolver.registerContentObserver(Settings.System.getUriFor(HELP_PANEL_MODE_SETTING),
                false, panelMode)
            true
        } catch (_: SecurityException) { false }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { changed() }
            override fun onDisplayRemoved(displayId: Int) { changed() }
            override fun onDisplayChanged(displayId: Int) { changed() }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_STOP) changed()
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { changed() }
        val tree = host.viewTreeObserver
        tree.takeIf { it.isAlive }?.addOnWindowFocusChangeListener(focus)
        manager?.registerDisplayListener(listener, handler)
        lifecycle.addObserver(observer)
        onDispose {
            if (watchingPanelMode) context.contentResolver.unregisterContentObserver(panelMode)
            manager?.unregisterDisplayListener(listener)
            lifecycle.removeObserver(observer)
            tree.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus)
            host.viewTreeObserver.takeIf { it.isAlive && it !== tree }?.removeOnWindowFocusChangeListener(focus)
        }
    }
}
