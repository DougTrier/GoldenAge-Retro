/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException

internal enum class HelpResourceLaunchResult { REQUESTED, REFUSED, YOUTUBE_UNAVAILABLE }

/** A foreground caller supplies the selected immutable record, never a restored command or search text. */
internal object HelpResourceLaunch {
    private const val YOUTUBE = "com.google.android.youtube"

    fun open(context: Context, catalog: HelpResourcesCatalog, resource: HelpResource,
        youtube: Boolean = false): HelpResourceLaunchResult {
        val current = catalog.resource(resource.navigationId) === resource &&
            HelpResourceUrls.admitted(resource.url, catalog.approvedHosts)
        val video = !youtube || (resource.kind == HelpResourceKind.VIDEO &&
            HelpResourceUrls.youtubeVideo(resource.url) != null)
        if (!current || !video) return HelpResourceLaunchResult.REFUSED
        val intent = Intent(Intent.ACTION_VIEW, resource.url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (youtube) intent.setPackage(YOUTUBE)
        return try {
            val launched = if (HelpResourceDisplays.lowerPanelCovered(context)) {
                CompanionLaunches.startHelp(context, intent, context.display.displayId)
            } else {
                CompanionLaunches.start(context, intent)
                true
            }
            if (launched) HelpResourceLaunchResult.REQUESTED else HelpResourceLaunchResult.REFUSED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            if (youtube) HelpResourceLaunchResult.YOUTUBE_UNAVAILABLE else HelpResourceLaunchResult.REFUSED
        } catch (_: RuntimeException) {
            HelpResourceLaunchResult.REFUSED
        }
    }
}
