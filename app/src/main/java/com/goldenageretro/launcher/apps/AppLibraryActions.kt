/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.launcher.launch.BorrowedEmulatorPackages
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where an app stands with the Library: tagged as a game by its maker, added by hand, or neither. */
internal enum class AppLibraryState { GameTagged, AddedByHand, NotInLibrary }

/** Preserve game display routing for a tagged app while offering Add again after a removal. */
internal fun AppLibraryState.forActions(excluded: Boolean): AppLibraryState =
    if (this == AppLibraryState.GameTagged && excluded) AppLibraryState.NotInLibrary else this

/**
 * The apps that open on the Library's own screen, never the companion (INV-620): games, as their maker tagged them or
 * as the person added them to the Library, and every emulator Goldenage starts games in. An emulator it does not know
 * is put there by adding it to the Library.
 */
internal object GameApps {
    fun isGame(context: Context, entry: AppEntry): Boolean =
        isEmulator(entry.component.packageName) ||
            (entry.user == Process.myUserHandle() &&
                BorrowedEmulatorPackages.conditional(entry.component.packageName) &&
                BorrowedEmulatorPackages.installed(context)) ||
            AppLibrary.state(context, entry) != AppLibraryState.NotInLibrary

    fun isEmulator(packageName: String): Boolean = packageName in emulators

    private val emulators: Set<String> by lazy {
        com.goldenageretro.launcher.launch.EmulatorRoutes.ALL
            .map { it.packageName }.filterNot(BorrowedEmulatorPackages::conditional).toSet()
    }
}

/**
 * An app's Library standing and Android's own uninstall and store routes (IMP-07.07 slice 4; INV-503). Adding and
 * removing are ordinary, immediately durable choices keyed by package and profile; removing never uninstalls the app or
 * touches its Goldenage history. Uninstall and the store page are Android's screens: Goldenage only asks for them.
 */
internal object AppLibrary {
    fun serial(context: Context, entry: AppEntry): Long? =
        (context.getSystemService(Context.USER_SERVICE) as? UserManager)?.getSerialNumberForUser(entry.user)?.takeIf { it >= 0 }

    fun state(context: Context, entry: AppEntry): AppLibraryState {
        val serial = serial(context, entry) ?: return AppLibraryState.NotInLibrary
        if ((entry.component.packageName to serial) in AndroidGameChoices(context).added()) return AppLibraryState.AddedByHand
        val isGame = try {
            if (entry.user == Process.myUserHandle()) {
                val info = context.packageManager.getApplicationInfo(entry.component.packageName, 0)
                @Suppress("DEPRECATION")
                info.category == ApplicationInfo.CATEGORY_GAME ||
                    (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            } else false
        } catch (_: PackageManager.NameNotFoundException) { false }
        return if (isGame) AppLibraryState.GameTagged else AppLibraryState.NotInLibrary
    }

    /** True only when [entry] belongs to the current Android user profile and can safely target profile-scoped intents (INV-5D-12). */
    fun canManageInCurrentProfile(entryUser: android.os.UserHandle, currentUser: android.os.UserHandle): Boolean =
        entryUser == currentUser

    /** Android's uninstall confirmation for the app (current profile only; never targets another profile's package, INV-5D-12). */
    fun uninstall(context: Context, entry: AppEntry): Boolean {
        if (!canManageInCurrentProfile(entry.user, Process.myUserHandle())) return false
        return uninstallPackage(context, entry.component.packageName)
    }

    /** Android's uninstall confirmation for [packageName]; false when Android offers none. */
    fun uninstallPackage(context: Context, packageName: String): Boolean = ask(context,
        Intent(Intent.ACTION_DELETE, "package:$packageName".toUri()))

    /** The app's page in the installed store (current profile only; never targets another profile's package, INV-5D-12). */
    fun storePage(context: Context, entry: AppEntry): Boolean {
        if (!canManageInCurrentProfile(entry.user, Process.myUserHandle())) return false
        return ask(context, Intent(Intent.ACTION_VIEW, "market://details?id=${entry.component.packageName}".toUri()))
    }

    private fun ask(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) return false
        return try { com.goldenageretro.launcher.CompanionLaunches.start(context, intent); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
    }
}

/** The Apps dialog's Library, Uninstall and Store page actions for [entry], with their own status line. */
@Composable
internal fun AppLibraryActions(theme: Theme, entry: AppEntry) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val pkg = entry.component.packageName
    var state by remember(entry) { mutableStateOf<AppLibraryState?>(null) }
    var status by remember(entry) { mutableStateOf<Int?>(null) }
    var saving by remember(entry) { mutableStateOf(false) }
    val inCurrentProfile = AppLibrary.canManageInCurrentProfile(entry.user, Process.myUserHandle())
    LaunchedEffect(entry) {
        if (inCurrentProfile) state = withContext(Dispatchers.IO) {
            AppLibrary.state(context, entry).forActions(pkg in AndroidGameList.excludedPackages(context))
        }
    }
    if (inCurrentProfile && (state == AppLibraryState.NotInLibrary || state == AppLibraryState.AddedByHand)) {
        val add = state == AppLibraryState.NotInLibrary
        val label = if (add) R.string.apps_add_to_library else R.string.apps_remove_from_library
        Action(stringResource(label), theme, compact = true) {
            if (saving) return@Action
            saving = true
            status = R.string.native_ports_saving
            scope.launch {
                try {
                    val choice = if (add) LibraryAppChoice.ADD else LibraryAppChoice.REMOVE
                    status = if (choice.save(context, pkg)) {
                        state = if (add) AppLibraryState.AddedByHand else AppLibraryState.NotInLibrary
                        if (add) R.string.apps_added_to_library else R.string.apps_removed_from_library
                    } else R.string.apps_library_not_saved
                } finally {
                    saving = false
                }
            }
        }
    }
    if (inCurrentProfile) {
        Action(stringResource(R.string.apps_uninstall), theme, compact = true) {
            status = if (AppLibrary.uninstall(context, entry)) null else R.string.apps_manage_unsupported
        }
        Action(stringResource(R.string.apps_store_page), theme, compact = true) {
            status = if (AppLibrary.storePage(context, entry)) null else R.string.apps_manage_unsupported
        }
    }
    status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}
