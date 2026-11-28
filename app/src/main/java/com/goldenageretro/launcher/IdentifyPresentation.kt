/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import com.goldenageretro.theme.Theme

/**
 * What the second screen shows during "Arrange your screens" (AS-01b and AS-03, IMPLEMENTATION-BASELINE-27): its large
 * number while identifying, and the same Keep / Undo question with the countdown while previewing, so the confirm is
 * reachable on either screen. Colours and sizes come from theme roles; text from string resources.
 */
internal class IdentifyPresentation(context: Context, display: Display, private val theme: Theme) : Presentation(context, display) {
    var onKeep: () -> Unit = {}
    var onUndo: () -> Unit = {}
    private lateinit var content: IdentifyPanel884

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Never take key focus. On Android with per-display focus (seen on API 37), a focusable window here makes this
        // screen the focused one, and every controller button then goes to it instead of the setup page
        // (IMPLEMENTATION-BASELINE-45, INV-66). Touch still reaches Keep and Undo.
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        content = IdentifyPanel884(context, theme, { onKeep() }, { onUndo() })
        setContentView(content.view)
    }

    /**
     * Shows this window, or returns false when its display is already gone (removed between observing it and now);
     * the caller then counts the screens again. A window that never appeared ignores later updates.
     */
    fun showOnScreen(): Boolean = try { show(); true }
        catch (_: WindowManager.InvalidDisplayException) { false }
        catch (_: WindowManager.BadTokenException) { false }

    /** Identification may arrive before Android creates this window. */
    fun showIdentify(screen: Int) { if (::content.isInitialized) content.showIdentify(screen) }

    /** Preview wording and actions remain owned by the caller's current timed confirmation. */
    fun showPreview(seconds: Int, roles: String) { if (::content.isInitialized) content.showPreview(seconds, roles) }
}
