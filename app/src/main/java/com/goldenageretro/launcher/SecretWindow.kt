/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.WeakHashMap

/**
 * Secret entry (SECURITY-DESIGN.md "Sensitive UI"; IMP-17.03, baseline 493): while a secret field is on screen, its
 * window is FLAG_SECURE, so it stays out of screenshots, screen recordings and the recents thumbnail; when the last
 * secret field in that window leaves, the window is ordinary again. Nothing visible changes. Launcher screens without a
 * secret keep their normal screenshot and display behaviour.
 *
 * The window is the one the field is actually drawn in (LocalView, not LocalContext, which a screen may override):
 * a Compose dialog's own window, otherwise the activity's.
 */
@Composable
internal fun secretWindowWhileShown(): Boolean {
    val view = LocalView.current
    var secured by remember(view) { mutableStateOf(true) }
    DisposableEffect(view) {
        val window = windowOf(view)
        val release = window?.let(SecretWindows::hold)
        // Read back (INV-570): some systems refuse FLAG_SECURE outright (October 15, 2026: on the AYN Thor addFlags left
        // it clear), and a window that is not secure is never presented as one.
        secured = window != null && SecretWindows.secure(window)
        onDispose { release?.invoke() }
    }
    return secured
}

private fun windowOf(view: View): Window? {
    (view.parent as? DialogWindowProvider)?.let { return it.window }
    var context = view.context
    while (context is ContextWrapper) {
        if (context is Activity) return context.window
        context = context.baseContext
    }
    return null
}

/**
 * Counted holds per window, main thread only (composition effects). A window that was already FLAG_SECURE before the
 * first hold keeps it after the last release: only a flag this added is ever cleared.
 */
internal object SecretWindows {
    private class Held(var count: Int, val added: Boolean)

    private val held = WeakHashMap<Window, Held>()

    /** How the flag is asked for; a test simulates a system that refuses it by asking for nothing. */
    @Volatile internal var add: (Window) -> Unit = { it.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }

    /** Whether [window] is secure now, as its own attributes say. */
    fun secure(window: Window): Boolean = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    fun hold(window: Window): () -> Unit {
        val entry = held.getOrPut(window) {
            val already = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            if (!already) add(window)
            Held(0, added = !already)
        }
        entry.count++
        var released = false
        return {
            if (!released) {
                released = true
                entry.count--
                if (entry.count == 0 && held[window] === entry) {
                    held.remove(window)
                    if (entry.added) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
    }
}
