/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display

/**
 * Apps and Android's own settings open on the companion screen, so the game screen stays clear (Doug, 2026-10-25:
 * "anything in settings open on the bottom screen so that we always leave the top screen clear for game playing";
 * INV-613). The screen is the one the Library last resolved as its companion ([rememberCompanionSurface]: exactly two
 * usable screens and no saved single-screen choice); games keep the Library's own screen. No screen is named when there
 * is none, when it has gone or is off, or when Android says the start is not allowed there; a start Android refuses on
 * it is sent once more with no screen named, so a press is never lost.
 */
internal object CompanionLaunches {
    @Volatile private var companion: Int? = null
    @Volatile private var library: Int? = null

    /** The Library's resolved companion screen, or null for none; called by the shell as it resolves. */
    fun publish(displayId: Int?) {
        companion = displayId
    }

    /** The Library's own screen, where its games start; called by the shell as it is shown (INV-620). */
    fun publishLibrary(displayId: Int?) {
        library = displayId
    }

    /** The screen to name for starting [intent] now, or null to start it as before. */
    fun screen(context: Context, intent: Intent): Int? = allowedOn(context, intent, companion)

    /** [id] when it is a live screen that is on and Android allows [intent] to start there; otherwise null. */
    private fun allowedOn(context: Context, intent: Intent, id: Int?): Int? {
        if (id == null) return null
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(id) ?: return null
        if (!display.isValid || display.state == Display.STATE_OFF) return null
        val allowed = try {
            context.getSystemService(ActivityManager::class.java)?.isActivityStartAllowedOnDisplay(context, id, intent)
        } catch (_: RuntimeException) {
            false
        }
        return id.takeIf { allowed == true }
    }

    /** Launch options naming [displayId], or null for none. */
    fun options(displayId: Int?): Bundle? = displayId?.let { ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() }

    /** Explicit Help placement never retries over another display after refusal (INV-613 Help exception). */
    fun startHelp(context: Context, intent: Intent, displayId: Int): Boolean {
        val placed = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId)
        if (display?.state != Display.STATE_ON || allowedOn(context, placed, displayId) == null) return false
        return try {
            context.startActivity(placed, options(displayId))
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
    }

    /**
     * `context.startActivity(intent)`, on the companion screen when there is one. It gets a task of its own there, so it
     * never joins Goldenage's task on the game screen. Any refusal without a screen named is the caller's, as before.
     */
    fun start(context: Context, intent: Intent) {
        val placed = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val screen = screen(context, placed) ?: return context.startActivity(intent)
        try {
            context.startActivity(placed, options(screen))
        } catch (_: SecurityException) {
            context.startActivity(intent)
        }
    }

    /** Options for an app opened through `LauncherApps` (Apps page, App info): the companion screen, or none. */
    fun appOptions(context: Context, component: ComponentName): Bundle? = options(screen(context, launcherIntent(component)))

    /**
     * Options for a game or an emulator opened from the Apps page (Doug, 2026-10-27: "if I launch a game it should open
     * on the top screen, the bigger one not the bottom one. Emulators should open on top screen too"; INV-620): the
     * Library's own screen, where its games start, named only while there is a companion screen; none otherwise.
     */
    fun gameOptions(context: Context, component: ComponentName): Bundle? =
        options(allowedOn(context, launcherIntent(component), library.takeIf { companion != null }))

    private fun launcherIntent(component: ComponentName) =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
