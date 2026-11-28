/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.goldenageretro.launcher.CompanionEntries
import com.goldenageretro.launcher.CompanionEntry
import com.goldenageretro.launcher.LocalCompanionEntry
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.Theme

/** The existing noninteractive scene; temporary selection never writes the native device preference. */
@Composable
internal fun ThemeCompanionView(theme: Theme, wall: Boolean, content: @Composable (Boolean) -> Unit) {
    val root by ThemeContexts.registry.registrations.collectAsState()
    val entry = LocalCompanionEntry.current
    val anchor = remember(root, entry) { root?.let { owner -> entry?.let { ThemeCompanionAnchor(owner, it) } } }
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(root, anchor, view, lifecycle) {
        val owner = root?.host?.companionPreview
        var producer: ThemeCompanionPreview.Producer? = null
        val presence = anchor?.let { bound -> observeThemeCompanionPresence(view, lifecycle, bound) { available ->
            if (available && producer == null) producer = owner?.producer()
            producer?.publish(available)
        } }
        onDispose { presence?.close(); producer?.close() }
    }
    val shownWall = (root?.host?.companionPreview?.scene ?: ThemeCompanionScene.DEFAULT).wall(wall)
    val privacy = root?.wallPrivacy.takeIf { shownWall }
    CompositionLocalProvider(LocalThemeWallPrivacy provides privacy) {
        ThemeViewSurface(theme, ScreenScope.COMPANION, if (shownWall) "wall" else "resting",
            stringResource(if (shownWall) R.string.theme_view_wall else R.string.theme_view_companion),
            Modifier.fillMaxSize(), enabled = anchor != null, privacy = privacy,
            companion = anchor) { content(shownWall) }
    }
}

/** Native exact-root proof. Worker reads consult atomic registration/session state, never Android Views. */
internal class ThemeCompanionAnchor(private val root: ThemeContextRegistration, private val entry: CompanionEntry) {
    val sceneEpoch: Long get() = root.host.companionPreview.epoch
    val present: Boolean get() = root.host.companionPreview.present
    val controller: View get() = entry.source
    val display: Int get() = entry.displayId
    fun current(): Boolean = ThemeContexts.registry.owns(root) && root.host.snapshot()?.companionAvailable == true
    fun valid(view: View): Boolean = ThemeContexts.registry.registered(root) && !entry.interactive &&
        root.host.rootIdentity === controller && CompanionEntries.find(entry.token) === entry &&
        view.display?.displayId == display && controller.display?.displayId != display
}

/** The resting view need not take focus, but its exact controller and both real surfaces must remain present. */
internal fun observeThemeCompanionPresence(view: View, lifecycle: Lifecycle, anchor: ThemeCompanionAnchor,
    show: (Boolean) -> Unit): AutoCloseable {
    val controllerLife = anchor.controller.findViewTreeLifecycleOwner()?.lifecycle
    val manager = view.context.getSystemService(DisplayManager::class.java)
    var own = false
    var controller = false
    fun refresh() {
        val display = manager?.getDisplay(anchor.display)
        show(own && controller && display?.isValid == true && display.state == Display.STATE_ON && anchor.valid(view))
    }
    if (controllerLife == null || manager == null) { show(false); return AutoCloseable { show(false) } }
    val ownLease = observeThemeViewPresence(view, lifecycle, { own = it; refresh() }, needsFocus = false)
    val controllerLease = observeThemeViewPresence(anchor.controller, controllerLife, { controller = it; refresh() })
    val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) { if (displayId == anchor.display) refresh() }
        override fun onDisplayChanged(displayId: Int) { if (displayId == anchor.display) refresh() }
        override fun onDisplayRemoved(displayId: Int) { if (displayId == anchor.display) show(false) }
    }
    manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
    refresh()
    return AutoCloseable {
        show(false); ownLease.close(); controllerLease.close(); manager.unregisterDisplayListener(listener)
    }
}
