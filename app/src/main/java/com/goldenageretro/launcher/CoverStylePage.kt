/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleEditor
import com.goldenageretro.persistence.CoverStyleOpen
import com.goldenageretro.persistence.CoverStyleView
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Current foreground only: no hidden/gameplay preference observer or polling. */
@Composable
private fun coverStyleForeground(): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return resumed && LocalWindowInfo.current.isWindowFocused
}

/** Durable preference drives art. A read failure uses the flat effective fallback without any write. */
@Composable
internal fun rememberCoverStyle(): CoverStyle {
    val context = LocalContext.current.applicationContext
    val foreground = coverStyleForeground()
    val style by produceState(CoverStyle.Flat, context, foreground) {
        if (foreground) {
            try { CoverStyleEditor.observe(context).collect { value = it ?: CoverStyle.Flat } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { value = CoverStyle.Flat }
        }
    }
    return style
}

/** One editor occurrence; asynchronous opening and old rendered callbacks cannot acquire a replacement editor. */
@Composable
internal fun CoverStylePage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val foreground = rememberUpdatedState(coverStyleForeground())
    var readRequest by remember { mutableIntStateOf(0) }
    var editor by remember { mutableStateOf<CoverStyleEditor?>(null) }
    LaunchedEffect(context, readRequest) {
        var acquired: CoverStyleEditor? = null
        var adopted = false
        try {
            withContext(Dispatchers.IO) {
                val opened = CoverStyleEditor.open(context)
                if (opened is CoverStyleOpen.Opened) acquired = opened.editor
            }
            currentCoroutineContext().ensureActive()
            editor = acquired
            adopted = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            editor = null
        } finally {
            if (!adopted) acquired?.close()
        }
    }
    val current = editor
    DisposableEffect(current) { onDispose { current?.close() } }
    val view: CoverStyleView? = current?.state?.collectAsState()?.value
    fun owned(): Boolean = foreground.value && editor === current && (current == null || current.state.value === view)
    CoverStyleViewport(theme, view,
        onSelect = { style -> if (owned() && current != null) scope.launch { current.select(style) } },
        onRetry = {
            if (owned()) {
                if (current == null) readRequest++ else scope.launch { current.retry() }
            }
        },
        onUseCurrent = { if (owned() && current != null) scope.launch { current.useCurrent() } })
}
