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
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.UserManager
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.text.Collator
import java.util.Collections
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * Adapter for profile-aware app management details, badged presentation, and Android Home
 * enumeration / explicit dispatch (IMPLEMENTATION-BASELINE-258; INV-16, INV-17, INV-19, INV-21,
 * INV-23, INV-40, INV-48, INV-191).
 *
 * All operations enforce strict profile and component boundaries:
 * - App details activities and badged presentation (label and icon) are resolved profile-specifically
 *   via [LauncherApps] and [PackageManager], preserving exact [android.os.UserHandle] without falling
 *   back across profiles.
 * - Android Home targets are queried for the current profile, explicitly excluding GoldenAge's own
 *   package, deduplicating by exact [ComponentName], returning defensive immutable copies, and
 *   dispatched only via explicit component intents after a fresh implicit Home membership recheck.
 * - Home settings verify an eligible, enabled, exported, and non-suspended handler, returning
 *   [AppManagementOutcome.Unsupported] when matching activities are absent.
 * - Standard exception propagation guarantees cancellation is re-thrown first and fatal [Error] is
 *   never absorbed.
 */
internal class AppManagement(context: Context) {
    private val app = context.applicationContext
    private val launcher: LauncherApps? = app.getSystemService(LauncherApps::class.java)
    private val users: UserManager? = app.getSystemService(UserManager::class.java)
    private val packageManager: PackageManager = app.packageManager

    /**
     * Prepares app management for [entry] off-main without performing any handoff or mutation.
     * Verifies system service availability, profile visibility, and that the target activity is enabled.
     * Cancellation is propagated first; platform exceptions map to typed rejected outcomes.
     */
    fun prepare(entry: AppEntry): AppManagementPreparation {
        val launcherService = launcher ?: return AppManagementPreparation.Rejected(AppManagementOutcome.Unavailable)
        val userService = users ?: return AppManagementPreparation.Rejected(AppManagementOutcome.Unavailable)

        return try {
            val profiles = userService.userProfiles
            if (profiles == null || !profiles.contains(entry.user)) {
                return AppManagementPreparation.Rejected(AppManagementOutcome.Unavailable)
            }
            if (!launcherService.isActivityEnabled(entry.component, entry.user)) {
                return AppManagementPreparation.Rejected(AppManagementOutcome.Unavailable)
            }
            AppManagementPreparation.Prepared(entry)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            AppManagementPreparation.Rejected(AppManagementOutcome.Refused)
        } catch (_: RuntimeException) {
            AppManagementPreparation.Rejected(AppManagementOutcome.Unavailable)
        }
    }

    /**
     * Hands off management of [prepared]'s app to Android's profile-aware App info screen on the main thread.
     * Performs an immediate re-check of profile visibility and activity enablement prior to calling
     * [LauncherApps.startAppDetailsActivity].
     *
     * A successful return of [AppManagementOutcome.OpenedAppInfo] indicates only that Android accepted the handoff,
     * never that any uninstallation, modification, or update was performed.
     */
    fun details(prepared: AppManagementPreparation.Prepared): AppManagementOutcome {
        val entry = prepared.entry
        val launcherService = launcher ?: return AppManagementOutcome.Unavailable
        val userService = users ?: return AppManagementOutcome.Unavailable

        return try {
            val profiles = userService.userProfiles
            if (profiles == null || !profiles.contains(entry.user)) {
                return AppManagementOutcome.Unavailable
            }
            if (!launcherService.isActivityEnabled(entry.component, entry.user)) {
                return AppManagementOutcome.Unavailable
            }

            val options = com.goldenageretro.launcher.CompanionLaunches.appOptions(app, entry.component)
            try {
                launcherService.startAppDetailsActivity(entry.component, entry.user, null, options)
            } catch (refused: SecurityException) {
                if (options == null) throw refused
                launcherService.startAppDetailsActivity(entry.component, entry.user, null, null)
            }
            AppManagementOutcome.OpenedAppInfo
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            AppManagementOutcome.Unavailable
        } catch (_: SecurityException) {
            AppManagementOutcome.Refused
        } catch (_: RuntimeException) {
            AppManagementOutcome.Refused
        }
    }

    /**
     * Enumerates enabled, exported, and non-suspended Android Home launchers for the current profile off-main.
     * GoldenAge's own package is excluded to prevent launcher recursion.
     * Targets are deduplicated by exact [ComponentName] and sorted alphabetically by localized label.
     * Cooperative thread cancellation is checked during filtering and sorting.
     *
     * Returns a defensive immutable copy. An empty list means no eligible visible Home target was returned,
     * distinct from [AndroidHomeRead.Failed]; it does not establish absence of hidden packages.
     */
    fun homes(): AndroidHomeRead {
        return try {
            checkInterrupted()
            val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val flags = PackageManager.MATCH_DEFAULT_ONLY
            val resolvedList: List<ResolveInfo> = packageManager.queryIntentActivities(queryIntent, flags)

            val ownPackage = app.packageName
            val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }
            val rawTargets = ArrayList<AndroidHomeTarget>(resolvedList.size)

            for (resolve in resolvedList) {
                checkInterrupted()
                val activityInfo = resolve.activityInfo ?: continue
                if (activityInfo.packageName == ownPackage) continue
                if (!activityInfo.exported || !activityInfo.isEnabled) continue

                val appInfo = activityInfo.applicationInfo
                if (appInfo != null && !appInfo.enabled) continue
                if (isPackageSuspended(activityInfo.packageName)) continue

                val component = ComponentName(activityInfo.packageName, activityInfo.name)
                val label = activityInfo.loadLabel(packageManager).toString().trim().ifBlank {
                    activityInfo.packageName
                }
                rawTargets.add(AndroidHomeTarget(label = label, component = component))
            }

            checkInterrupted()
            val uniqueTargets = rawTargets.distinctBy { it.component }.sortedWith { left, right ->
                checkInterrupted()
                val labelOrder = collator.compare(left.label, right.label)
                if (labelOrder != 0) labelOrder
                else left.component.flattenToString().compareTo(right.component.flattenToString())
            }

            AndroidHomeRead.Complete(Collections.unmodifiableList(ArrayList(uniqueTargets)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            throw CancellationException("AndroidHome query interrupted", interrupted)
        } catch (_: SecurityException) {
            AndroidHomeRead.Failed(AppManagementOutcome.Refused)
        } catch (_: RuntimeException) {
            AndroidHomeRead.Failed(AppManagementOutcome.Unavailable)
        }
    }

    /**
     * Dispatches an explicit [Intent] to the selected Android Home [target] on the main thread.
     *
     * Performs an immediate fresh query of implicit [Intent.ACTION_MAIN] + [Intent.CATEGORY_HOME] handlers,
     * validating that [target.component] is actively advertising Home category membership, belongs to an
     * enabled and non-suspended application, and is exported and enabled.
     *
     * Never uses an implicit Home intent to prevent looping back into GoldenAge.
     */
    fun openHome(target: AndroidHomeTarget): AppManagementOutcome {
        if (target.component.packageName == app.packageName) {
            return AppManagementOutcome.Refused
        }

        return try {
            val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolvedList = packageManager.queryIntentActivities(queryIntent, PackageManager.MATCH_DEFAULT_ONLY)

            val matchingResolve = resolvedList.firstOrNull { resolve ->
                val info = resolve.activityInfo
                info != null &&
                    info.packageName == target.component.packageName &&
                    info.name == target.component.className
            }

            val activityInfo = matchingResolve?.activityInfo
            if (activityInfo == null ||
                !activityInfo.exported ||
                !activityInfo.isEnabled
            ) {
                return AppManagementOutcome.Unavailable
            }

            val appInfo = activityInfo.applicationInfo
            if (appInfo != null && !appInfo.enabled) {
                return AppManagementOutcome.Unavailable
            }
            if (isPackageSuspended(activityInfo.packageName)) {
                return AppManagementOutcome.Unavailable
            }

            val launchIntent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(target.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            app.startActivity(launchIntent)
            AppManagementOutcome.OpenedHome
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            AppManagementOutcome.Unavailable
        } catch (_: SecurityException) {
            AppManagementOutcome.Refused
        } catch (_: RuntimeException) {
            AppManagementOutcome.Refused
        }
    }

    /**
     * Dispatches the Android Home selection settings screen ([Settings.ACTION_HOME_SETTINGS]) on the main thread.
     *
     * Queries matching activities and verifies that the resolved handler is exported, enabled, non-suspended,
     * and belongs to an enabled application. Returns [AppManagementOutcome.Unsupported] if no matching handler
     * is found.
     *
     * Successful dispatch does not infer or grant any default role changes.
     */
    fun homeSettings(): AppManagementOutcome {
        return try {
            val settingsIntent = Intent(Settings.ACTION_HOME_SETTINGS)
            val resolvedList = packageManager.queryIntentActivities(settingsIntent, PackageManager.MATCH_DEFAULT_ONLY)

            if (resolvedList.isEmpty()) {
                return AppManagementOutcome.Unsupported
            }

            val resolve = packageManager.resolveActivity(settingsIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?: return AppManagementOutcome.Unsupported

            val activityInfo = resolve.activityInfo ?: return AppManagementOutcome.Unsupported
            if (resolvedList.none {
                it.activityInfo?.packageName == activityInfo.packageName &&
                    it.activityInfo?.name == activityInfo.name
            }) return AppManagementOutcome.Unsupported
            if (!activityInfo.exported || !activityInfo.isEnabled) {
                return AppManagementOutcome.Unsupported
            }

            val appInfo = activityInfo.applicationInfo
            if (appInfo != null && !appInfo.enabled) {
                return AppManagementOutcome.Unsupported
            }
            if (isPackageSuspended(activityInfo.packageName)) {
                return AppManagementOutcome.Unsupported
            }

            val dispatchIntent = Intent(Settings.ACTION_HOME_SETTINGS)
                .setComponent(ComponentName(activityInfo.packageName, activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            com.goldenageretro.launcher.CompanionLaunches.start(app, dispatchIntent)
            AppManagementOutcome.OpenedHomeSettings
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            AppManagementOutcome.Unsupported
        } catch (_: SecurityException) {
            AppManagementOutcome.Refused
        } catch (_: RuntimeException) {
            AppManagementOutcome.Refused
        }
    }

    /**
     * Returns the profile-badged label for [entry] off-main for visible presentation.
     * Resolves the activity in the exact [entry.user] profile via [LauncherApps], extracts its raw label,
     * and badges it via [PackageManager.getUserBadgedLabel].
     * Returns null if the activity details cannot be resolved or Android refuses.
     */
    fun label(entry: AppEntry): String? {
        val launcherService = launcher ?: return null
        val userService = users ?: return null
        return try {
            if (userService.userProfiles?.contains(entry.user) != true) return null
            val intent = Intent().setComponent(entry.component)
            val info = launcherService.resolveActivity(intent, entry.user) ?: return null
            if (info.componentName != entry.component || info.user != entry.user) return null
            val rawLabel = info.label ?: return null
            val badged = packageManager.getUserBadgedLabel(rawLabel, entry.user)
            badged.toString().trim().ifBlank { null }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Returns the profile-badged icon for [entry] rendered to [sizePx] (bounded 1..1024) off-main.
     * Resolves the activity in the exact [entry.user] profile via [LauncherApps] and retrieves its badged icon.
     * Returns null if the activity details cannot be resolved or conversion fails.
     */
    fun icon(entry: AppEntry, sizePx: Int): ImageBitmap? {
        val launcherService = launcher ?: return null
        val userService = users ?: return null
        val boundedPx = sizePx.coerceIn(1, 1024)
        return try {
            if (userService.userProfiles?.contains(entry.user) != true) return null
            val intent = Intent().setComponent(entry.component)
            val info = launcherService.resolveActivity(intent, entry.user) ?: return null
            if (info.componentName != entry.component || info.user != entry.user) return null
            // The chosen icon pack's picture when it draws this app, badged for its profile; else the app's own (INV-87).
            (com.goldenageretro.launcher.appearance.IconPacks.icon(app, entry.component, app.resources.displayMetrics.densityDpi)
                ?.let { app.packageManager.getUserBadgedIcon(it, entry.user) } ?: info.getBadgedIcon(0))
                ?.toBitmap(boundedPx, boundedPx)?.asImageBitmap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun isPackageSuspended(packageName: String): Boolean {
        // An unreadable status is handled by the caller as refusal/unavailable, never as eligible.
        return packageManager.isPackageSuspended(packageName)
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Thread interrupted during AppManagement query")
        }
    }
}
