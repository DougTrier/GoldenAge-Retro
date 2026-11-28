/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.graphics.scale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Records only this displayed safe subtree, excluding parents, pairing fields and other windows/apps. */
@Composable
internal fun ThemeViewSurface(base: Theme, screen: ScreenScope, kind: String, label: String,
    modifier: Modifier = Modifier, enabled: Boolean = true, privacy: ThemeViewPrivacy? = null,
    companion: ThemeCompanionAnchor? = null, content: @Composable (Theme) -> Unit) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val configuration = LocalConfiguration.current
    val display = view.display?.displayId
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val state = remember { ThemeViewDrawState() }
    val look by Appearance.shown.collectAsState()
    val theme = Appearance.theme(base, look)
    val privacyEpoch = privacy?.revision
    val companionEpoch = companion?.sceneEpoch
    val companionPresent = companionPresence(companion)
    fun permitted(): Boolean = permitsThemeView(privacy, privacyEpoch, companion)
    fun current(): ThemeViewTag? = state.current().takeIf { permitted() }
    DisposableEffect(view, lifecycle, display, configuration, screen, kind, label, enabled,
        privacy, privacyEpoch, companion, companionEpoch) {
        val recording = enabled && permitsThemePrivacy(privacy, privacyEpoch)
        val presence = if (enabled) observeThemeSurfacePresence(view, lifecycle, companion, state::show) else null
        if (!enabled) state.show(false)
        val lease = display?.takeIf { canRegisterThemeView(recording, companion, view) }?.let { physical ->
            ThemeViewSources.registry.register(ThemeViewSource(screen, physical, kind, label, ::current) {
                readThemeLayer(scope, layer, ::current, it, themeViewProof(privacy, privacyEpoch))
            })
        }
        if (lease != null && privacy != null) privacy.attach(checkNotNull(privacyEpoch), lease)
        onDispose { state.show(false); lease?.close(); presence?.close() }
    }
    Box(modifier.drawWithContent {
        val physical = view.display?.displayId
        val tag = physical?.let {
            ThemeViewTag(look, size.width.toInt(), size.height.toInt(), it, state.epoch.get())
        }
        val ready = state.canDraw(enabled && companionPresent && permitted(), tag)
        if (ready && physical == display) {
            layer.record { this@drawWithContent.drawContent() }
            state.drawn.set(tag); drawLayer(layer)
        } else { state.drawn.set(null); drawContent() }
    }.background(theme.ink(ColorRole.BACKGROUND))) { content(theme) }
}

/** Visibility is synchronous; an earlier tag cannot revive across a focus/lifecycle ABA. */
private class ThemeViewDrawState {
    val drawn = AtomicReference<ThemeViewTag?>(null)
    val active = AtomicBoolean(false)
    val ready = mutableStateOf(false)
    val epoch = AtomicLong(0)
    fun show(value: Boolean) {
        if (active.getAndSet(value) != value) epoch.incrementAndGet()
        if (!value) drawn.set(null)
        ready.value = value
    }
    fun current(): ThemeViewTag? = drawn.get().takeIf { active.get() }
    fun canDraw(enabled: Boolean, tag: ThemeViewTag?): Boolean {
        // Keep the redraw dependency observed while atomic native authority is temporarily withdrawn.
        val visible = ready.value
        return enabled && visible && tag?.bounded() == true
    }
}

private fun canRegisterThemeView(recording: Boolean, companion: ThemeCompanionAnchor?, view: View): Boolean =
    recording && (companion == null || companion.valid(view))

private fun companionPresence(companion: ThemeCompanionAnchor?): Boolean = companion?.present ?: true

private fun permitsThemePrivacy(privacy: ThemeViewPrivacy?, epoch: Long?): Boolean =
    privacy == null || privacy.permits(checkNotNull(epoch))

private fun themeViewProof(privacy: ThemeViewPrivacy?, epoch: Long?): suspend () -> Boolean = {
    if (privacy == null) true else privacy.verify(checkNotNull(epoch))
}

private fun permitsThemeView(privacy: ThemeViewPrivacy?, epoch: Long?, companion: ThemeCompanionAnchor?): Boolean =
    permitsThemePrivacy(privacy, epoch) && (companion == null || companion.current())

private fun observeThemeSurfacePresence(view: View, lifecycle: Lifecycle, companion: ThemeCompanionAnchor?,
    show: (Boolean) -> Unit): AutoCloseable = if (companion == null) observeThemeViewPresence(view, lifecycle, show)
        else observeThemeCompanionPresence(view, lifecycle, companion, show)

internal fun observeThemeViewPresence(view: View, lifecycle: Lifecycle, show: (Boolean) -> Unit,
    needsFocus: Boolean = true): AutoCloseable {
    fun visibility() {
        val attached = view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE
        show(attached && (!needsFocus || view.hasWindowFocus()) &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val focus = ViewTreeObserver.OnWindowFocusChangeListener { visibility() }
    val tree = view.viewTreeObserver
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) show(false)
        else visibility()
    }
    val attached = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { visibility() }
        override fun onViewDetachedFromWindow(v: View) { show(false) }
    }
    tree.addOnWindowFocusChangeListener(focus); view.addOnAttachStateChangeListener(attached)
    lifecycle.addObserver(observer); visibility()
    return AutoCloseable {
        show(false); lifecycle.removeObserver(observer); view.removeOnAttachStateChangeListener(attached)
        if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
    }
}

private fun readThemeLayer(scope: CoroutineScope, layer: GraphicsLayer, current: () -> ThemeViewTag?,
    expected: ThemeViewTag, proof: suspend () -> Boolean): ThemeViewRequest {
    val result = CompletableFuture<ThemeViewPixels?>()
    val finished = CompletableFuture<Unit>()
    val job = scope.launch {
        var bitmap: Bitmap? = null
        try {
            if (verifiedThemeView(current, expected, proof)) {
                bitmap = layer.toImageBitmap().asAndroidBitmap()
                val image = withContext(Dispatchers.Default) { encodeThemeView(checkNotNull(bitmap), expected) }
                if (verifiedThemeView(current, expected, proof)) result.complete(image)
            }
        // Native layer/GPU/bitmap refusal belongs to this readout, never the launcher's UI job.
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: RuntimeException) { result.complete(null) }
          catch (_: OutOfMemoryError) { result.complete(null) }
          finally { bitmap?.recycle(); if (!result.isDone) result.complete(null) }
    }
    job.invokeOnCompletion { finished.complete(Unit); if (!result.isDone) result.complete(null) }
    return ThemeViewRequest(result, finished) { job.cancel() }
}

/** Never trust a native identity across a suspension, including a late store/provenance read. */
private suspend fun verifiedThemeView(current: () -> ThemeViewTag?, expected: ThemeViewTag,
    proof: suspend () -> Boolean): Boolean = current() == expected &&
        withContext(Dispatchers.IO) { proof() } && current() == expected

/** A bounded still; changed dimensions refuse instead of stretching an old frame. */
private fun encodeThemeView(bitmap: Bitmap, tag: ThemeViewTag): ThemeViewPixels? {
    if (bitmap.width != tag.width || bitmap.height != tag.height) return null
    val smaller = bitmap.scale(tag.outputWidth(), tag.outputHeight(), true)
    return try {
        val bytes = ByteArrayOutputStream().also { check(smaller.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            .toByteArray()
        ThemeViewPixels(tag, bytes)
    } finally { if (smaller !== bitmap) smaller.recycle() }
}
