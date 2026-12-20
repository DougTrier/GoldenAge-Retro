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
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.goldenageretro.persistence.providers.AndroidGameCandidate
import com.goldenageretro.persistence.providers.AndroidGameLocator

/**
 * Presence-only public SDK boundary (293; INV-02/09/17/191). Explicit LauncherApps resolution is
 * not an intent-filter/export check. The current user's implicit PackageManager query supplies
 * that additional check; other profiles remain unread until a supported equivalent is qualified.
 * No observation changes Android profile state, persists availability, or dispatches an activity.
 */
internal class PlatformAndroidGamePort(context: Context) : NativeAndroidGamePort {
    private val appContext = context.applicationContext
    // Apps added to the Library by hand (IMP-07.07 slice 4; INV-503), read once per discovery pass.
    private val added by lazy { AndroidGameChoices(appContext).added() }
    private val users = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
    private val apps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
    private val packages = appContext.packageManager

    private fun visibleProfiles(): List<Pair<Long, UserHandle>> {
        val launcher = apps ?: throw UnsupportedOperationException("LauncherApps unavailable")
        val manager = users ?: throw UnsupportedOperationException("UserManager unavailable")
        val visible = launcher.profiles
        require(visible.size <= 32) { "Profile inventory exceeds bound" }
        val profiles = visible.map { manager.getSerialNumberForUser(it) to it }
        require(profiles.all { it.first >= 0 } && profiles.map { it.first }.distinct().size == profiles.size) {
            "Profile serial inventory is invalid"
        }
        return profiles
    }

    override fun profiles(): List<Long> = visibleProfiles().map { it.first }

    /** The current profile's handle when [serial] names it; another profile is never read or started through it. */
    fun currentProfile(serial: Long): UserHandle? = handleForSerial(serial)?.takeIf { it == Process.myUserHandle() }

    private fun handleForSerial(serial: Long): UserHandle? =
        visibleProfiles().singleOrNull { it.first == serial }?.second

    override fun readable(userSerial: Long): Boolean {
        val user = handleForSerial(userSerial) ?: return false
        val manager = users ?: return false
        return manager.isUserUnlocked(user) && !manager.isQuietModeEnabled(user)
    }

    /** A withdrawn/locked profile is a failed read, never a successful empty observation. */
    private fun requireReadable(serial: Long, user: UserHandle) {
        val manager = users ?: throw UnsupportedOperationException("UserManager unavailable")
        check(handleForSerial(serial) == user && manager.isUserUnlocked(user) && !manager.isQuietModeEnabled(user)) {
            "Profile is no longer readable"
        }
    }

    override fun candidates(userSerial: Long): List<() -> AndroidGameCandidate?> {
        val user = handleForSerial(userSerial) ?: throw UnsupportedOperationException("Profile not visible")
        if (user != Process.myUserHandle()) throw UnsupportedOperationException("Cross-profile proof unavailable")
        requireReadable(userSerial, user)
        val launcher = apps ?: throw UnsupportedOperationException("LauncherApps unavailable")
        val activities = launcher.getActivityList(null, user)
        require(activities.size <= 8192) { "Activity inventory exceeds bound" }
        return activities.map { activity ->
            {
                requireReadable(userSerial, user)
                val component = activity.componentName
                check(activity.user == user && activity.applicationInfo.packageName == component.packageName) {
                    "Activity does not belong to observed profile/package"
                }
                val info = currentGame(component, user, userSerial)
                val candidate = info?.let {
                    AndroidGameCandidate(
                        AndroidGameLocator(component.packageName, component.className, userSerial),
                        it.loadLabel(packages).toString(),
                    )
                }
                requireReadable(userSerial, user)
                candidate
            }
        }
    }

    /** Fresh exact SDK observation only. NativeAndroidGames owns ordinary exception/cancellation mapping. */
    override fun available(locator: AndroidGameLocator): Boolean {
        val user = handleForSerial(locator.userSerial) ?: return false
        if (user != Process.myUserHandle()) return false
        requireReadable(locator.userSerial, user)
        val present = currentGame(ComponentName(locator.packageName, locator.activityName), user, locator.userSerial) != null
        requireReadable(locator.userSerial, user)
        return present
    }

    private fun currentGame(component: ComponentName, user: UserHandle, serial: Long): ApplicationInfo? =
        launchable(component, user, requireGame = (component.packageName to serial) !in added)

    /**
     * The exact component as it can be started now in [user]: installed, enabled, not suspended or archived, its
     * activity enabled, resolved and exported. [requireGame] adds the game category, checked first so discovery
     * spends nothing more on ordinary apps; a launch (INV-501) checks the same gates without it, since a person may
     * add any app (INV-503).
     */
    fun launchable(component: ComponentName, user: UserHandle, requireGame: Boolean): ApplicationInfo? {
        val launcher = apps ?: throw UnsupportedOperationException("LauncherApps unavailable")
        val info = launcher.getApplicationInfo(component.packageName, 0, user) ?: return null
        check(info.packageName == component.packageName) { "Application package mismatch" }
        if (Build.VERSION.SDK_INT >= 35 && info.isArchived) return null
        if (requireGame && isExcludedFromAutoAndroidGames(component.packageName, homeLauncherPackages())) return null
        @Suppress("DEPRECATION")
        val isGameTagged = info.category == ApplicationInfo.CATEGORY_GAME ||
            (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        if (requireGame && !isGameTagged || !info.enabled ||
            info.flags and ApplicationInfo.FLAG_INSTALLED == 0 ||
            info.flags and ApplicationInfo.FLAG_SUSPENDED != 0
        ) return null
        if (!launcher.isActivityEnabled(component, user)) return null
        val explicit = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
        val resolved = launcher.resolveActivity(explicit, user) ?: return null
        check(resolved.user == user && resolved.componentName == component &&
            resolved.applicationInfo.packageName == component.packageName
        ) { "Resolved activity profile/package/component mismatch" }
        val implicit = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(component.packageName)
        val matches = packages.queryIntentActivities(implicit, 0)
        require(matches.size <= 8192) { "Resolution inventory exceeds bound" }
        val exported = matches.any { match ->
            val activity = match.activityInfo
            activity != null && activity.packageName == component.packageName && activity.name == component.className &&
                activity.applicationInfo?.packageName == component.packageName && activity.enabled && activity.exported
        }
        return if (exported) info else null
    }

    /** Queries public Home/launcher packages via the manifest's existing CATEGORY_HOME <queries> filter (INV-ONB-03). */
    private fun homeLauncherPackages(): Set<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val matches = try { packages.queryIntentActivities(homeIntent, 0) } catch (_: RuntimeException) { emptyList() }
        require(matches.size <= 8192) { "Home launcher inventory exceeds bound" }
        return matches.mapNotNull { it.activityInfo?.packageName }.toSet()
    }
}

/**
 * INV-ONB-03: All Android Home launchers (discovered dynamically via CATEGORY_HOME) plus known competing
 * frontends and file managers that declare Android's game category are excluded from automatic Android-game
 * discovery (manual user-added apps via INV-503 remain allowed).
 */
internal val EXCLUDED_AUTO_ANDROID_GAME_PACKAGES: Set<String> = setOf(
    "org.es_de.frontend",
    "com.magneticchen.daijishou",
    "com.digdroid.alman.dig",
    "org.pegasus_frontend.android",
    "com.beacon.launcher",
    "com.rd.beacon",
    "com.resetcollection.app",
    "com.proudpixel.consolelauncher",
    "net.kdt.pojavlaunch",
    "com.mixplorer",
    "com.mixplorer.beta",
    "com.mixplorer.silver",
    "com.speedsoftware.rootexplorer",
    "com.ghisler.android.TotalCommander",
    "pl.solidexplorer2",
    "com.alphainventor.filemanager",
)

internal fun isExcludedFromAutoAndroidGames(
    packageName: String,
    homeLauncherPackages: Set<String> = emptySet(),
): Boolean = packageName in homeLauncherPackages ||
    packageName in EXCLUDED_AUTO_ANDROID_GAME_PACKAGES ||
    packageName.startsWith("com.mixplorer.")
