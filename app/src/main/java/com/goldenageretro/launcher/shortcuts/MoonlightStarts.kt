/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator

/** How starting a Sunshine title went. Sent means only that Android accepted the request (INV-18). */
internal enum class MoonlightStart { Sent, NoMoonlight, NoHost, Refused }

/**
 * A paired Sunshine host's title, started through Moonlight's own shortcut entry point (baseline 1147, INV-836):
 * `ShortcutTrampoline` with the PC (its unique ID, else its name) and the title's numeric GameStream ID and name, as
 * Moonlight's maintainers give it (moonlight-android #668). Only Moonlight's own packages are sent to; nothing in
 * Moonlight or on the PC is changed, and the stream itself is Moonlight's.
 */
internal object MoonlightStarts {
    /** The official build and its root build, each by its own package (moonlight-android #668). */
    val PACKAGES = listOf("com.limelight", "com.limelight.root")
    private const val TRAMPOLINE = "com.limelight.ShortcutTrampoline"

    /** The host Goldenage last sent a title to, in this run; asked once back whether it is still streaming (INV-838). */
    @Volatile var lastSent: java.util.UUID? = null

    /** The request for [appId] on [host] in [packageName]. */
    fun intent(packageName: String, host: GameStreamHost, appId: Int): Intent {
        require(appId > 0)
        return Intent(Intent.ACTION_MAIN).setClassName(packageName, TRAMPOLINE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply {
                if (host.uniqueId != null) putExtra("UUID", host.uniqueId) else putExtra("Name", host.name)
                putExtra("AppId", appId.toString())
                host.apps[appId]?.let { putExtra("AppName", it) }
            }
    }

    /** The installed Moonlight that has the entry point, or null. */
    fun installed(context: Context): String? = PACKAGES.firstOrNull { name ->
        try { context.packageManager.resolveActivity(Intent().setClassName(name, TRAMPOLINE), 0) != null }
        catch (_: RuntimeException) { false }
    }

    /** The paired host [locator] names, or null when it was forgotten. */
    fun host(context: Context, locator: MoonlightGameLocator): GameStreamHost? =
        GameStreamHosts.all(context).firstOrNull { it.libraryId == locator.hostId }

    fun startable(context: Context, locator: MoonlightGameLocator): Boolean =
        locator.app is MoonlightApplication.VerifiedId && installed(context) != null && host(context, locator) != null

    fun start(context: Context, locator: MoonlightGameLocator): MoonlightStart {
        val app = locator.app as? MoonlightApplication.VerifiedId ?: return MoonlightStart.Refused
        val packageName = installed(context) ?: return MoonlightStart.NoMoonlight
        val host = host(context, locator) ?: return MoonlightStart.NoHost
        return try {
            context.startActivity(intent(packageName, host, app.id)); lastSent = host.id; MoonlightStart.Sent
        } catch (_: ActivityNotFoundException) { MoonlightStart.NoMoonlight } catch (_: SecurityException) { MoonlightStart.Refused }
    }
}
