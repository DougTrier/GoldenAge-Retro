/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import com.goldenageretro.launcher.CompanionLaunches
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog

/** One vetted HTTPS discovery site for native Android game ports, recompilations, and fan games. */
internal data class NativePortDiscoverySite(
    val id: String,
    val name: String,
    val url: String,
    val badge: String,
    val standalonePlayReady: Boolean,
    val summary: String,
    val companionPackage: String? = null,
    val companionReleaseApiUrl: String? = null,
    val companionCertSha256Allowlist: Set<String> = emptySet(),
)

/** One installed Android app recognized (or pinned by the user) as a Native Port. */
internal data class InstalledNativePort(
    val packageName: String,
    val label: String,
    val component: ComponentName,
    val autoDetected: Boolean,
    val pinnedByUser: Boolean,
    val versionName: String? = null,
)

/**
 * Clean-room local registry & user-pinning store for native Android ports, decompilations, and
 * static recompilations (Apache 2.0; zero third-party catalog redistribution or network calls).
 */
internal object NativePortsCatalog {
    val DISCOVERY_SITES: List<NativePortDiscoverySite> = listOf(
        NativePortDiscoverySite(
            id = "fangamesdb",
            name = "FanGamesDB",
            url = "https://fangamesdb.com/android.html",
            badge = "NO EXTRA FILES",
            standalonePlayReady = true,
            summary = "Standalone Android fan games & remakes — install the APK and play right away.",
        ),
        NativePortDiscoverySite(
            id = "recompa",
            name = "Recompa",
            url = "https://recompa.app/",
            badge = "USES YOUR ROM",
            standalonePlayReady = false,
            summary = "Android recompilations, decompilations & source ports — pick your own ROM/game file once on first launch.",
            companionPackage = "io.github.kalasyan.recompa",
            companionReleaseApiUrl = "https://api.github.com/repos/kalasyan/recompa/releases/latest",
            companionCertSha256Allowlist = setOf("ece8e1f6600132283a734b03dfe3880fe555561afe1b7e1d1a0adc7235204203"),
        ),
        NativePortDiscoverySite(
            id = "recompsoftware",
            name = "RecompSoftware",
            url = "https://recompsoftware.com/",
            badge = "USES YOUR ROM",
            standalonePlayReady = false,
            summary = "Static recompilation releases & news — most builds ask for your own game file once on first run.",
        ),
        NativePortDiscoverySite(
            id = "androidrecomp",
            name = "AndroidRecomp",
            url = "https://androidrecomp.com/android-ports",
            badge = "USES YOUR ROM",
            standalonePlayReady = false,
            summary = "Curated guide to Android native game ports — most ports use your own legally owned ROM or PC game files.",
        ),
    )

    /** Known genuine native Android port / decomp / source-port exact package names. */
    private val KNOWN_EXACT_PACKAGES = setOf(
        "com.dishii.soh",
        "com.waterdish.soh",
        "com.dishii.mm",
        "com.waterdish.mm",
        "org.diasurgical.devilutionx",
        "is.xyz.omw",
        "is.xyz.omw_nightly",
        "com.libopenmw.openmw",
        "com.opentouchgaming.deltatouch",
        "com.opentouchgaming.quadtouch",
        "com.opentouchgaming.zetatouch",
        "com.opentouchgaming.razetouch",
        "org.eukaryot.sonic3air",
        "com.xproger.openlara",
        "org.openttd.sdl",
        "io.openrct2",
        "com.vcmi",
        "org.vcmi",
        "is.xyz.vcmi",
        "com.companyname.AM2RWrapper",
        "com.am2r.game",
        "com.rsdkv4",
        "com.rsdkv5",
        "com.sonicmania.android",
        "com.sm64coopdx.app",
        "com.sm64ex.app",
        "io.github.fgsfdsfgs.perfect_dark",
        "com.zelda64recomp.android",
        "com.unleashedrecomp.android",
        "com.corsixth.android",
        "org.openjazz.android",
        "com.izzy.kart",
        "net.freyta.smw",
    )

    /** Known native port package prefixes (matched strictly after excluding emulators and system apps). */
    private val KNOWN_PREFIXES = listOf(
        "org.harbourmasters.",
        "com.waterdish.",
        "com.dishii.",
        "com.sm64",
        "org.sm64",
        "org.openmw.",
        "com.opentouchgaming.",
        "io.openrct2.",
        "com.recomp.",
        "org.recomp.",
        "com.zelda64recomp.",
        "com.unleashedrecomp.",
    )

    /** Companion manager apps excluded from playable native port listings. */
    private val COMPANION_PACKAGES = setOf(
        "dev.imranr.obtainium",
        "io.github.kalasyan.recompa",
    )

    fun isCompanionAppInstalled(context: Context, site: NativePortDiscoverySite): Boolean {
        val pkg = site.companionPackage ?: return false
        return isPackageInstalled(context, pkg)
    }

    /** Opens an installed companion manager app (such as Recompa) on the companion (bottom) screen when available. */
    fun openCompanionApp(context: Context, site: NativePortDiscoverySite): Boolean {
        val pkg = site.companionPackage ?: return false
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return false
        return try {
            CompanionLaunches.start(context, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Downloads and verifies an official companion APK via our hardened PackageInstaller pipeline (INV-916). */
    fun downloadAndInstallCompanionApp(context: Context, site: NativePortDiscoverySite): String {
        val pkg = site.companionPackage ?: return "No Android app package configured for ${site.name}."
        val apiUrl = site.companionReleaseApiUrl ?: return "No direct release feed configured for ${site.name}."
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(permIntent)
            } catch (_: Exception) {
            }
            return "Allow 'Install unknown apps' for Goldenage Retro, then press Back and tap Install App again."
        }
        val entry = EmulatorReleaseEntry(
            id = "companion_${site.id}",
            label = site.name,
            packageName = pkg,
            systemsSummary = site.summary,
            starterPack = false,
            channel = EmulatorInstallChannel.DIRECT_GITHUB_APK,
            releaseApiUrl = apiUrl,
            officialPageUrl = site.url,
            supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"),
            directCertSha256Allowlist = site.companionCertSha256Allowlist,
        )
        val latest = EmulatorUpdateCatalog.fetchLatestGithubRelease(entry, previousEtag = null)
            ?: return "Could not fetch latest ${site.name} release. Try opening the website instead."
        return EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, latest.downloadUrl)
    }

    /** Opens Android App Info for [packageName] on the companion (bottom) screen when dual-screen is active. */
    fun openAppInfo(context: Context, packageName: String): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            CompanionLaunches.start(context, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens Android's native uninstall confirmation prompt for [packageName] directly on the active
     * foreground screen so the confirmation dialog is never obscured behind a companion deck.
     */
    fun uninstallNativePort(context: Context, packageName: String): Boolean {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            AppLibrary.uninstallPackage(context, packageName)
        }
    }

    /** True when [packageName] is currently installed on this device. */
    fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Adds or removes a Native Port from GoldenAge Retro's unified Android games list so it also appears
     * as a full card (with artwork, Favorites, Search, and Details) inside the main Library grid.
     */
    suspend fun syncPortToUnifiedLibrary(context: Context, packageName: String, include: Boolean) {
        val serial = runCatching {
            context.getSystemService(UserManager::class.java)
                ?.getSerialNumberForUser(Process.myUserHandle())
                ?.takeIf { it >= 0L }
        }.getOrNull() ?: return
        AndroidGameChoices(context).set(packageName, serial, add = include)
        try {
            AndroidGameList.read(context)
        } catch (_: Exception) {
        }
        AndroidGameList.refreshUnified(context.applicationContext)
    }

    /** Copies a local ROMs folder path to Android's clipboard for quick pasting into a port's file picker. */
    fun copyPathToClipboard(context: Context, label: String, path: String): Boolean = try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, path))
            true
        } else {
            false
        }
    } catch (_: Exception) {
        false
    }

    fun isKnownNativePortPackage(packageName: String): Boolean {
        val norm = packageName.trim()
        if (norm.isEmpty()) return false
        if (norm in KNOWN_EXACT_PACKAGES) return true
        return KNOWN_PREFIXES.any { norm.startsWith(it, ignoreCase = true) }
    }

    /** True when [url] is an admitted HTTPS discovery site from [DISCOVERY_SITES]. */
    fun isAllowedSiteUrl(url: String): Boolean =
        url.startsWith("https://") && DISCOVERY_SITES.any { it.url == url }

    /**
     * Opens a vetted discovery website on the companion (bottom) screen when a dual-screen
     * arrangement is active (INV-613), falling back cleanly to the normal browser on single-screen devices.
     */
    fun openDiscoverySite(context: Context, site: NativePortDiscoverySite): Boolean {
        if (!isAllowedSiteUrl(site.url)) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(site.url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            CompanionLaunches.start(context, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** True if a live companion (bottom) display is currently resolved for opening discovery sites. */
    fun hasCompanionScreen(context: Context): Boolean {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://recompa.app/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return CompanionLaunches.screen(context, probe) != null
    }

    /**
     * Launches an installed Native Port game on the primary (top) game screen when dual-screen is active
     * (INV-620), or normally on single-screen devices.
     */
    fun launchNativePort(context: Context, port: InstalledNativePort): Boolean {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(port.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = CompanionLaunches.gameOptions(context, port.component)
        return try {
            if (opts != null) context.startActivity(intent, opts)
            else context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Lists installed native ports (auto-detected + user-pinned, minus user-hidden & emulators). */
    fun listInstalledPorts(context: Context, store: NativePortsStore): List<InstalledNativePort> {
        val pinned = store.pinnedPackages()
        val hidden = store.hiddenPackages()
        val emulators = AndroidGameList.emulatorPackages(context)
        val selfPkg = context.packageName
        return queryLaunchableApps(context)
            .filter { app ->
                val pkg = app.packageName
                if (pkg == selfPkg || pkg in COMPANION_PACKAGES) return@filter false
                if (pkg in hidden) return@filter false
                val isPinned = pkg in pinned
                val isAuto = pkg !in emulators && isKnownNativePortPackage(pkg)
                isPinned || isAuto
            }
            .map { app ->
                val isPinned = app.packageName in pinned
                val isAuto = app.packageName !in emulators && isKnownNativePortPackage(app.packageName)
                app.copy(autoDetected = isAuto, pinnedByUser = isPinned)
            }
            .sortedBy { it.label.lowercase() }
    }

    /** Lists non-emulator user-installed launchable apps that the user can pin to Native Ports in 1 tap. */
    fun listPinCandidates(context: Context, store: NativePortsStore): List<InstalledNativePort> {
        val pinned = store.pinnedPackages()
        val emulators = AndroidGameList.emulatorPackages(context)
        val selfPkg = context.packageName
        val pm = context.packageManager
        return queryLaunchableApps(context)
            .filter { app ->
                val pkg = app.packageName
                if (pkg == selfPkg || pkg in COMPANION_PACKAGES) return@filter false
                if (pkg in emulators) return@filter false
                val isSystem = try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                } catch (_: Exception) {
                    false
                }
                !isSystem || pkg in pinned
            }
            .map { app ->
                app.copy(
                    autoDetected = isKnownNativePortPackage(app.packageName),
                    pinnedByUser = app.packageName in pinned,
                )
            }
            .sortedWith(compareByDescending<InstalledNativePort> { it.pinnedByUser || it.autoDetected }.thenBy { it.label.lowercase() })
    }

    fun loadAppIconBitmap(context: Context, packageName: String, sizePx: Int): Bitmap? = try {
        val drawable = context.packageManager.getApplicationIcon(packageName)
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        } else {
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            bmp
        }
    } catch (_: Exception) {
        null
    }

    private fun queryLaunchableApps(context: Context): List<InstalledNativePort> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val seen = LinkedHashMap<String, InstalledNativePort>()
        for (ri in activities) {
            val act = ri.activityInfo ?: continue
            val pkg = act.packageName ?: continue
            if (pkg in seen) continue
            val label = try {
                ri.loadLabel(pm).toString().trim().ifEmpty { pkg }
            } catch (_: Exception) {
                pkg
            }
            val version = try {
                pm.getPackageInfo(pkg, 0).versionName?.trim()?.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
            seen[pkg] = InstalledNativePort(
                packageName = pkg,
                label = label.take(48),
                component = ComponentName(pkg, act.name),
                autoDetected = false,
                pinnedByUser = false,
                versionName = version,
            )
        }
        return seen.values.toList()
    }
}

/** Thread-safe local SharedPreferences store for user-pinned and hidden Native Ports (zero external I/O). */
internal class NativePortsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun pinnedPackages(): Set<String> = synchronized(LOCK) {
        prefs.getStringSet(KEY_PINNED, emptySet())?.toSet() ?: emptySet()
    }

    fun hiddenPackages(): Set<String> = synchronized(LOCK) {
        prefs.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()
    }

    fun pin(packageName: String) {
        synchronized(LOCK) {
            val nextPinned = pinnedPackages() + packageName
            val nextHidden = hiddenPackages() - packageName
            prefs.edit().putStringSet(KEY_PINNED, nextPinned).putStringSet(KEY_HIDDEN, nextHidden).apply()
        }
    }

    fun unpinOrHide(packageName: String, autoDetected: Boolean) {
        synchronized(LOCK) {
            val nextPinned = pinnedPackages() - packageName
            val nextHidden = if (autoDetected) hiddenPackages() + packageName else hiddenPackages()
            prefs.edit().putStringSet(KEY_PINNED, nextPinned).putStringSet(KEY_HIDDEN, nextHidden).apply()
        }
    }

    fun hide(packageName: String) {
        synchronized(LOCK) {
            val nextPinned = pinnedPackages() - packageName
            val nextHidden = hiddenPackages() + packageName
            prefs.edit().putStringSet(KEY_PINNED, nextPinned).putStringSet(KEY_HIDDEN, nextHidden).apply()
        }
    }

    fun unhide(packageName: String) {
        synchronized(LOCK) {
            val nextHidden = hiddenPackages() - packageName
            prefs.edit().putStringSet(KEY_HIDDEN, nextHidden).apply()
        }
    }

    companion object {
        private val LOCK = Any()
        private const val PREFS_NAME = "goldenage_native_ports_v1"
        private const val KEY_PINNED = "pinned_packages"
        private const val KEY_HIDDEN = "hidden_packages"
    }
}
