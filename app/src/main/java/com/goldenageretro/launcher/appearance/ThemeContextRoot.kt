/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.launcher.Page
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.transfer.Receiving
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val CONTEXT_REFRESH_MS = 1_000L

internal val LocalThemeContextHost = compositionLocalOf<ThemeContextHost?> { null }

/** The root survives the deliberate Controls/Library handoff; its lifecycle owns the retained foreground session. */
@Composable
internal fun rememberThemeContextRoot(context: ThemeContext?, select: (ThemeContext) -> Unit): ThemeContextHost {
    val view = LocalView.current
    val application = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(context)
    val dispatch by rememberUpdatedState(select)
    val receiving by ComputerThemeEditor.now.collectAsState()
    val open = receiving is Receiving.Open
    val isOpen by rememberUpdatedState(open)
    val front = remember(view, lifecycle) { AtomicBoolean(false) }
    val host = remember(view, lifecycle, scope) { ThemeContextHost(scope, live = {
        front.get() && ComputerThemeEditor.now.value is Receiving.Open
    }, rootIdentity = view) { dispatch(it) } }
    LaunchedEffect(open) {
        while (open) {
            delay(CONTEXT_REFRESH_MS)
            withContext(Dispatchers.IO) { ComputerThemeEditor.refresh(application) }
        }
    }
    DisposableEffect(host, open) {
        val binding = bindThemeContextRoot(host, lifecycle, view, open && context != null) { visible ->
            updateThemeContextVisibility(host, front, visible && isOpen && current != null)
        }
        onDispose { binding.close() }
    }
    SideEffect {
        updateThemeContextVisibility(host, front, open && context != null && view.isAttachedToWindow &&
            view.hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        if (open) host.observe(context)
    }
    return host
}

/** Focus loss and return cannot revive a context command issued before the interruption. */
private fun updateThemeContextVisibility(host: ThemeContextHost, front: AtomicBoolean, visible: Boolean) {
    if (front.getAndSet(visible) != visible) host.invalidate()
}

private fun bindThemeContextRoot(host: ThemeContextHost, lifecycle: Lifecycle, view: View, active: Boolean,
    visible: (Boolean) -> Unit): AutoCloseable {
    val presence = observeThemeViewPresence(view, lifecycle, visible)
    val lease = if (active) ThemeContexts.registry.register(host) else null
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            host.retire(); ComputerThemeEditor.stop()
        }
    }
    lifecycle.addObserver(observer)
    return AutoCloseable {
        presence.close(); lifecycle.removeObserver(observer); lease?.close()
        if (lease != null && ComputerThemeEditor.now.value is Receiving.Open) ComputerThemeEditor.stop()
    }
}

/** Native root state only; no remotely supplied route is interpreted here. */
internal fun themeContextForRoot(page: Page, section: String, libraryPaused: Boolean,
    overlays: List<Boolean>): ThemeContext? = if (overlays.any { it }) null else when {
        page == Page.LIBRARY && !libraryPaused -> ThemeContext.LIBRARY
        page == Page.SETTINGS && section == "appearance" -> ThemeContext.CONTROLS
        else -> null
    }
