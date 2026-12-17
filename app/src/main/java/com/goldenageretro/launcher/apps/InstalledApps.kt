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
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchMatcher
import java.text.Collator
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/** One app the Apps page offers: its name, activity, user profile, and stable profile serial (INV-5D-12). */
internal data class AppEntry(
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val userSerial: Long = user.hashCode().toLong(),
)

/**
 * [block]'s value, or null when Android refuses with an ordinary platform exception (a locked profile, an app mid-
 * install, a refused registration). Cancellation is rethrown first, and an Error is never caught (baseline 244 C1).
 */
private inline fun <T> refusedAsNull(block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    null
}

/**
 * The four Android calls [InstalledApps] makes for its list and its package callback (baseline 388), each given the
 * already-present service it calls. [NATIVE] calls Android directly and holds nothing; it is the only production
 * implementation. A qualification test may supply another to inject a labelled failure at exactly this boundary.
 * Launching, icons and app management never pass through here.
 */
internal interface AppsNativeCalls {
    /** The profiles [users] shows Goldenage. */
    fun profiles(users: UserManager): List<UserHandle>?

    /** Every launcher activity [launcher] reports for [user]; null when it has none to report. */
    fun activities(launcher: LauncherApps, user: UserHandle): List<LauncherActivityInfo>?

    /** Registers exactly [callback] with [launcher], called back on [handler]. */
    fun register(launcher: LauncherApps, callback: LauncherApps.Callback, handler: Handler)

    /** Unregisters exactly [callback] from [launcher]. */
    fun unregister(launcher: LauncherApps, callback: LauncherApps.Callback)

    companion object {
        /** Android itself: each call goes straight to the given service. */
        val NATIVE: AppsNativeCalls = object : AppsNativeCalls {
            override fun profiles(users: UserManager): List<UserHandle>? = users.userProfiles
            override fun activities(launcher: LauncherApps, user: UserHandle): List<LauncherActivityInfo>? =
                launcher.getActivityList(null, user)
            override fun register(launcher: LauncherApps, callback: LauncherApps.Callback, handler: Handler) =
                launcher.registerCallback(callback, handler)
            override fun unregister(launcher: LauncherApps, callback: LauncherApps.Callback) =
                launcher.unregisterCallback(callback)
        }
    }
}

/**
 * The apps Goldenage can open (IMPLEMENTATION-BASELINE-54, Apps page; INV-191; baseline 244): every app with a launcher
 * icon in every profile Android lets Goldenage see, except Goldenage itself, A to Z. Read through Android's launcher
 * service, which reports apps on the SD card once they are available after boot and tells the page of installs,
 * updates and removals. Only ordinary platform exceptions are caught; an Error or a cancellation is never turned into
 * an answer, and a read that fails as a whole is [AppsRead.Unavailable], never an empty list. [calls] is Android itself
 * ([AppsNativeCalls.NATIVE]) except in a qualification test (baseline 388).
 */
internal class InstalledApps(context: Context, private val calls: AppsNativeCalls = AppsNativeCalls.NATIVE) {
    private val app = context.applicationContext
    private val launcher: LauncherApps? = app.getSystemService(LauncherApps::class.java)
    private val users: UserManager? = app.getSystemService(UserManager::class.java)

    /**
     * One read of every profile Android shows Goldenage. A profile that cannot be read now (locked, being set up) and an
     * app whose details cannot be read now (mid-install, mid-update) are left out and counted, so the page can say the
     * list may be incomplete; when no profile can be read at all, or the services themselves cannot, it is unavailable.
     */
    fun read(): AppsRead {
        val service = launcher
        val profiles = refusedAsNull { users?.let(calls::profiles) }
        if (service == null || profiles == null) return AppsRead.Unavailable
        var unreadProfiles = 0
        val reads = profiles.flatMap { user ->
            val activities = refusedAsNull { calls.activities(service, user) }
            if (activities == null) unreadProfiles++
            activities.orEmpty().map { info -> { entry(info) } }
        }
        val collected = collect(reads, app.packageName)
        return when {
            profiles.isNotEmpty() && unreadProfiles == profiles.size -> AppsRead.Unavailable
            unreadProfiles == 0 && collected.unreadApps == 0 -> AppsRead.Complete(collected.apps)
            else -> AppsRead.Partial(collected.apps, unreadProfiles, collected.unreadApps)
        }
    }

    /** The readable apps, for callers that only need the list (the page itself uses [read]). */
    fun list(): List<AppEntry> = when (val read = read()) {
        is AppsRead.Complete -> read.apps
        is AppsRead.Partial -> read.apps
        AppsRead.Unavailable -> emptyList()
    }

    private fun entry(info: LauncherActivityInfo): AppEntry {
        val serial = refusedAsNull { users?.getSerialNumberForUser(info.user) }
            ?.takeIf { it >= 0L }
            ?: info.user.hashCode().toLong()
        return AppEntry(info.label.toString(), info.componentName, info.user, serial)
    }

    /**
     * The app's icon at [sizePx]: the chosen icon pack's when it draws this app (badged for its profile, INV-87), else
     * the app's own; null when neither can be read (the tile shows its initial instead).
     */
    fun icon(entry: AppEntry, sizePx: Int): ImageBitmap? = refusedAsNull {
        val info = launcher?.resolveActivity(Intent().setComponent(entry.component), entry.user)
        com.goldenageretro.launcher.appearance.IconPacks.icon(app, entry.component, app.resources.displayMetrics.densityDpi)
            ?.let { app.packageManager.getUserBadgedIcon(it, entry.user) }?.toBitmap(sizePx, sizePx)?.asImageBitmap()
            ?: info?.getIcon(0)?.toBitmap(sizePx, sizePx)?.asImageBitmap()
    }

    /**
     * Opens exactly [entry]'s activity in exactly its profile, as the Android launcher would, after checking with
     * Android that it is still there and enabled. False when it is not, or when Android refuses (just removed, disabled,
     * suspended or a locked profile); nothing else is ever opened instead and nothing is retried. True means only that
     * Android accepted the start, not that the app is running.
     */
    fun open(entry: AppEntry): Boolean {
        val service = launcher ?: return false
        return refusedAsNull {
            service.isActivityEnabled(entry.component, entry.user) &&
                run { startOnCompanion(service, entry); true }
        } ?: false
    }

    /**
     * The start on the companion screen when there is one (INV-613), a game or an emulator on the Library's own screen
     * (INV-620); a refusal there goes once more with none.
     */
    private fun startOnCompanion(service: android.content.pm.LauncherApps, entry: AppEntry) {
        val options = if (GameApps.isGame(app, entry)) {
            com.goldenageretro.launcher.hop.HopHandoff.beforeGame()
            com.goldenageretro.launcher.CompanionLaunches.gameOptions(app, entry.component)
        } else {
            com.goldenageretro.launcher.CompanionLaunches.appOptions(app, entry.component)
        }
        try {
            service.startMainActivity(entry.component, entry.user, null, options)
        } catch (refused: SecurityException) {
            if (options == null) throw refused
            service.startMainActivity(entry.component, entry.user, null, null)
        }
    }

    /**
     * Calls [changed] on the main thread whenever an app is installed, removed, updated or becomes available or
     * unavailable. Returns the stop, which first retires this callback's authority (a change already queued is dropped
     * and nothing can re-enable it), then unregisters exactly this callback; an ordinary refusal to unregister is
     * absorbed, so leaving the page never crashes. Null when Android refuses the registration (the page then offers
     * Refresh only).
     */
    fun watch(changed: () -> Unit): (() -> Unit)? {
        val service = launcher ?: return null
        var active = true
        fun report() {
            if (active) changed()
        }
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) = report()
            override fun onPackageAdded(packageName: String?, user: UserHandle?) = report()
            override fun onPackageChanged(packageName: String?, user: UserHandle?) = report()
            override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) =
                report()
            override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) =
                report()
        }
        return refusedAsNull {
            calls.register(service, callback, Handler(Looper.getMainLooper()))
            val stop: () -> Unit = {
                active = false
                refusedAsNull { calls.unregister(service, callback) }
            }
            stop
        }
    }

    /** The apps [collect] kept and how many reads it left out because their details threw. */
    internal class Collected(val apps: List<AppEntry>, val unreadApps: Int)

    companion object {
        /**
         * The page's list from [reads], one per activity: an app whose details throw while being read (mid-install, mid-
         * update) is left out rather than failing the list; Goldenage is never listed; sorted by name as people read it.
         */
        fun entries(reads: List<() -> AppEntry>, ownPackage: String): List<AppEntry> = collect(reads, ownPackage).apps

        /** [entries] with the count of reads left out because they threw, so a read can say it is incomplete. */
        internal fun collect(reads: List<() -> AppEntry>, ownPackage: String): Collected {
            val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }
            val read = reads.map { refusedAsNull(it) }
            val apps = read.filterNotNull()
                .filter { it.component.packageName != ownPackage && it.label.isNotBlank() }
                .distinctBy { it.component to it.user }
                .sortedWith(compareBy(collator) { it.label })
            return Collected(apps, read.count { it == null })
        }

        /** Open words for voice: "open YouTube", "launch Chrome", "start Settings", or just the app's name. */
        private val OPEN_WORDS = listOf("open", "launch", "start", "run", "go to")

        /** The app's name in what was [heard], without the open word or a trailing "app"; null when nothing is left. */
        private fun request(heard: String): String? {
            var words = SearchInterpreter.normalise(heard)
            OPEN_WORDS.firstOrNull { words == it || words.startsWith("$it ") }?.let { words = words.removePrefix(it).trim() }
            words = words.removeSuffix(" app").trim()
            return words.ifEmpty { null }
        }

        /**
         * The app [heard] names, by the same scoring as game search (INV-166): the single best target, or every target
         * sharing the best score when they differ in activity or profile (never an arbitrary one), or none.
         */
        fun match(heard: String, apps: List<AppEntry>): SpokenApp {
            val words = request(heard)
            val scored = if (words == null) emptyList()
                else apps.map { it to SearchMatcher.score(words, SearchMatcher.titleKey(it.label)) }.filter { it.second > 0 }
            val best = scored.maxOfOrNull { it.second }
            val top = scored.filter { it.second == best }.map { it.first }.distinctBy { it.component to it.user }
            return when (top.size) {
                0 -> SpokenApp.None
                1 -> SpokenApp.Unique(top.single())
                else -> SpokenApp.Ambiguous(top)
            }
        }

        /** The one app [heard] names, or null when none is close enough or several are equally close. */
        fun spoken(heard: String, apps: List<AppEntry>): AppEntry? = (match(heard, apps) as? SpokenApp.Unique)?.entry
    }
}
