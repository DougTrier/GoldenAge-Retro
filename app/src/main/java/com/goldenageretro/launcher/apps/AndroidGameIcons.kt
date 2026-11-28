/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserManager
import android.util.LruCache
import androidx.core.graphics.createBitmap
import com.goldenageretro.persistence.providers.AndroidGameLocator
import kotlin.coroutines.cancellation.CancellationException

/** Where an installed app's launcher icon and version come from; a fake in tests, Android's LauncherApps otherwise. */
internal interface AndroidGameIconPort {
    /** The exact activity's icon, or null when it is not installed in that profile. */
    fun icon(locator: AndroidGameLocator): Drawable?

    /** The installed version, so an update draws the icon again; null when it is not installed. */
    fun version(locator: AndroidGameLocator): Long?

    /** Decoration can change independently of the game's identity or installed version. */
    fun decoration(locator: AndroidGameLocator): String = ""
}

/**
 * An Android game card's picture until artwork is added (Doug, October 12, 2026; INV-502): the app's own launcher icon,
 * drawn at the size the card asks for but never above [MAX_ICON_PX], and kept in a bounded cache by package, activity,
 * profile, version and size. A missing app or any failure gives null, so the card shows its title instead; nothing here
 * throws to the screen. Call it off the main thread.
 */
internal class AndroidGameIcons(private val port: AndroidGameIconPort, cacheBytes: Int = CACHE_BYTES) {
    constructor(context: Context) : this(PlatformAndroidGameIconPort(context))

    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun icon(locator: AndroidGameLocator, sizePx: Int): Bitmap? {
        if (sizePx <= 0) return null
        val size = sizePx.coerceAtMost(MAX_ICON_PX)
        return try {
            val version = port.version(locator) ?: return null
            val decoration = port.decoration(locator)
            val key = "${locator.packageName}/${locator.activityName}/${locator.userSerial}/$version/$size/$decoration"
            cache.get(key)?.let { return it }
            val drawable = port.icon(locator) ?: return null
            val bitmap = createBitmap(size, size)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            if (decoration == port.decoration(locator)) cache.put(key, bitmap)
            bitmap
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** The largest icon drawn, in pixels; a card asking for more gets this size scaled up by the screen. */
        const val MAX_ICON_PX = 512

        /** The icon cache's share of the proposed in-memory image budget (RESOURCE-EFFICIENCY.md). */
        const val CACHE_BYTES = 8 * 1024 * 1024
    }
}

/** Android's own icons for the current profile only, as discovery reads them (baseline 293). */
internal class PlatformAndroidGameIconPort(context: Context) : AndroidGameIconPort {
    private val appContext = context.applicationContext
    private val apps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
    private val users = appContext.getSystemService(Context.USER_SERVICE) as? UserManager

    override fun icon(locator: AndroidGameLocator): Drawable? {
        if (!currentProfile(locator)) return null
        val launcher = apps ?: return null
        val component = ComponentName(locator.packageName, locator.activityName)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
        val activity = launcher.resolveActivity(intent, Process.myUserHandle()) ?: return null
        if (activity.componentName != component) return null
        val density = appContext.resources.displayMetrics.densityDpi
        // The chosen icon pack's picture when it draws this game, else the game's own (INV-87).
        return com.goldenageretro.launcher.appearance.IconPacks.icon(appContext, component, density) ?: activity.getIcon(density)
    }

    override fun version(locator: AndroidGameLocator): Long? {
        if (!currentProfile(locator)) return null
        return try {
            appContext.packageManager.getPackageInfo(locator.packageName, 0).longVersionCode
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    override fun decoration(locator: AndroidGameLocator): String =
        com.goldenageretro.launcher.appearance.IconPacks.decoration984(appContext,
            ComponentName(locator.packageName, locator.activityName))

    private fun currentProfile(locator: AndroidGameLocator): Boolean =
        users?.getSerialNumberForUser(Process.myUserHandle()) == locator.userSerial
}
