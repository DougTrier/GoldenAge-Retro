/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.Context
import android.os.UserHandle
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.AppManagement
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.AppsStatus
import com.goldenageretro.launcher.apps.InstalledApps
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException

/**
 * Outcome of attempting to open an installed application in recovery mode.
 */
internal sealed interface RecoveryOpenOutcome {
    /** Android accepted the request to launch the application. */
    data object Accepted : RecoveryOpenOutcome

    /** Android refused to launch the application, or the activity could not be found or started. */
    data object Failed : RecoveryOpenOutcome
}

/**
 * An immutable presentation item representing an installed application for safe mode.
 * Contains pre-computed display labels and profile tags to avoid querying during composition.
 */
internal data class RecoveryAppItem(
    val entry: AppEntry,
    val displayLabel: String,
    val profileTag: String?
)

/**
 * Immutable read snapshot for recovery applications.
 */
internal data class RecoveryAppsSnapshot(
    val items: List<RecoveryAppItem>,
    val status: AppsStatus,
    val unreadProfiles: Int = 0,
    val unreadApps: Int = 0
)

/**
 * Minimal installed apps loader and runner for recovery safe mode (IMPLEMENTATION-BASELINE-260; INV-16, INV-191).
 *
 * All service construction, queries, and label resolutions occur off-main.
 * Same-name, multi-profile, and same-package apps remain distinguishable without exposing raw UserHandle numbers.
 * Cancellation is rethrown first; fatal Errors propagate naturally.
 */
internal object RecoveryApps {

    /**
     * Reads installed applications off-main.
     * Retains previously loaded apps upon refresh failure, while updating status to [AppsStatus.RefreshFailed].
     */
    fun read(context: Context, previousSnapshot: RecoveryAppsSnapshot?): RecoveryAppsSnapshot {
        val (installed, management) = try {
            val appCtx = context.applicationContext
            InstalledApps(appCtx) to AppManagement(appCtx)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return previousSnapshot?.copy(status = AppsStatus.RefreshFailed)
                ?: RecoveryAppsSnapshot(emptyList(), AppsStatus.Unavailable)
        }

        val readOutcome = try {
            installed.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AppsRead.Unavailable
        }

        return when (readOutcome) {
            is AppsRead.Complete -> {
                val items = buildPresentationItems(readOutcome.apps, management)
                RecoveryAppsSnapshot(items, AppsStatus.Complete)
            }
            is AppsRead.Partial -> {
                val items = buildPresentationItems(readOutcome.apps, management)
                RecoveryAppsSnapshot(items, AppsStatus.Partial, readOutcome.unreadProfiles, readOutcome.unreadApps)
            }
            AppsRead.Unavailable -> {
                if (previousSnapshot != null) {
                    previousSnapshot.copy(status = AppsStatus.RefreshFailed)
                } else {
                    RecoveryAppsSnapshot(emptyList(), AppsStatus.Unavailable)
                }
            }
        }
    }

    /**
     * Pre-resolves labels and profile differentiators off-main into immutable items.
     * Distinguishes duplicate names across profiles, packages, and components (className).
     */
    private fun buildPresentationItems(
        apps: List<AppEntry>,
        management: AppManagement
    ): List<RecoveryAppItem> {
        val distinctUsers = apps.map { it.user }.distinct()
        val userMap = mutableMapOf<UserHandle, String>()
        if (distinctUsers.size > 1) {
            distinctUsers.forEachIndexed { index, user ->
                userMap[user] = "Profile ${index + 1}"
            }
        }

        val rawLabels = apps.map { entry ->
            val resolved = try {
                management.label(entry) ?: entry.label
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                entry.label
            }
            entry to resolved
        }

        val labelGroups = rawLabels.groupBy { it.second }

        val items = rawLabels.map { (entry, label) ->
            val group = labelGroups[label].orEmpty()
            val profileTag = if (group.size > 1) {
                val sameUserEntries = group.filter { it.first.user == entry.user }
                val baseTag = if (sameUserEntries.size > 1) {
                    val samePkgEntries = sameUserEntries.filter { it.first.component.packageName == entry.component.packageName }
                    if (samePkgEntries.size > 1) {
                        entry.component.shortClassName.removePrefix(".")
                    } else {
                        entry.component.packageName
                    }
                } else {
                    userMap[entry.user]
                }
                val profilePrefix = userMap[entry.user]
                if (profilePrefix != null && baseTag != null && baseTag != profilePrefix) {
                    "$profilePrefix · $baseTag"
                } else {
                    baseTag ?: profilePrefix
                }
            } else {
                userMap[entry.user]
            }

            RecoveryAppItem(entry = entry, displayLabel = label, profileTag = profileTag)
        }

        return Collections.unmodifiableList(items)
    }

    /**
     * Attempts to launch [entry] via [InstalledApps.open].
     * Returns [RecoveryOpenOutcome.Accepted] only when Android accepts the launch request.
     */
    fun open(context: Context, entry: AppEntry): RecoveryOpenOutcome {
        return try {
            val installed = InstalledApps(context.applicationContext)
            if (installed.open(entry)) {
                RecoveryOpenOutcome.Accepted
            } else {
                RecoveryOpenOutcome.Failed
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RecoveryOpenOutcome.Failed
        }
    }
}
