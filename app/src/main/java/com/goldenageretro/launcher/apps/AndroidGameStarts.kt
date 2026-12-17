/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import com.goldenageretro.persistence.providers.AndroidGameLocator
import kotlin.coroutines.cancellation.CancellationException

/** Where an installed game is checked and started; a fake in tests, Android's LauncherApps otherwise. */
internal interface AndroidGameStartPort {
    /** True when the exact component can be started now in its own profile (INV-501's gates, without the category). */
    fun startable(locator: AndroidGameLocator): Boolean

    /** Asks Android to start exactly this component in its profile; throws what Android throws. */
    fun start(locator: AndroidGameLocator)
}

/** What a start did. HandoffSent means only that Android accepted the request, never that the game is playing. */
internal sealed interface AndroidGameStart {
    data object HandoffSent : AndroidGameStart
    data class Refused(val reason: AndroidGameRefusal) : AndroidGameStart
}

internal enum class AndroidGameRefusal {
    /** Goldenage was not in front, so nothing was started (INV-19/20). */
    NOT_IN_FRONT,

    /** Not installed, disabled, suspended, archived, locked or quiet in its profile, or not startable as stored. */
    UNAVAILABLE,

    /** Android refused Goldenage permission to start it. */
    NOT_ALLOWED,

    /** Android failed in another way; nothing is claimed to have started. */
    FAILED,
}

/**
 * Starts an installed Android game from a person's press (IMP-07.07 slice 5; INV-501): only while Goldenage is in front,
 * re-checking the exact stored component and profile immediately before asking Android, and through
 * `LauncherApps.startMainActivity` with no caller-built options. Every refusal is returned, never thrown; another
 * profile's copy is never tried in its place.
 */
internal class AndroidGameStarts(private val port: AndroidGameStartPort, private val inFront: () -> Boolean) {
    fun start(locator: AndroidGameLocator): AndroidGameStart {
        if (!inFront()) return AndroidGameStart.Refused(AndroidGameRefusal.NOT_IN_FRONT)
        return try {
            if (!port.startable(locator)) return AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE)
            port.start(locator)
            AndroidGameStart.HandoffSent
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            AndroidGameStart.Refused(AndroidGameRefusal.NOT_ALLOWED)
        } catch (_: ActivityNotFoundException) {
            AndroidGameStart.Refused(AndroidGameRefusal.UNAVAILABLE)
        } catch (_: Exception) {
            AndroidGameStart.Refused(AndroidGameRefusal.FAILED)
        }
    }
}

/** Android's own checks and start for the current profile, as discovery reads it (baseline 293). */
internal class PlatformAndroidGameStartPort(context: Context) : AndroidGameStartPort {
    private val appContext = context.applicationContext
    private val games = PlatformAndroidGamePort(appContext)
    private val apps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps

    override fun startable(locator: AndroidGameLocator): Boolean {
        val user = profile(locator) ?: return false
        return try {
            games.launchable(ComponentName(locator.packageName, locator.activityName), user, requireGame = false) != null
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    override fun start(locator: AndroidGameLocator) {
        val user = profile(locator) ?: throw ActivityNotFoundException("Profile not startable")
        val launcher = apps ?: throw ActivityNotFoundException("LauncherApps unavailable")
        com.goldenageretro.launcher.hop.HopHandoff.beforeGame()
        launcher.startMainActivity(ComponentName(locator.packageName, locator.activityName), user, null, null)
    }

    /** The current profile when it is the locator's and is unlocked and not quiet; other profiles are never started. */
    private fun profile(locator: AndroidGameLocator): UserHandle? =
        games.currentProfile(locator.userSerial)?.takeIf { games.readable(locator.userSerial) }
}
